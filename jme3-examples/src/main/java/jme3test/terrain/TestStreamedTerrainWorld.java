package jme3test.terrain;

import com.jme3.app.SimpleApplication;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Box;
import com.jme3.scene.world.WorldContent;
import com.jme3.scene.world.WorldFileStore;
import com.jme3.scene.world.WorldNode;
import com.jme3.scene.world.WorldObject;
import com.jme3.scene.world.WorldStreamingState;
import com.jme3.system.AppSettings;
import com.jme3.terrain.geomipmap.TerrainPatch;
import com.jme3.terrain.geomipmap.TerrainQuad;
import com.jme3.terrain.geomipmap.WorldTerrainState;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Runnable independent-world-tile example, with a native rendering/lifecycle check.
 * Entry: main; gradlew :jme3-examples:streamedTerrainWorldCheck runs --check.
 * Uses existing terrain/PBR materials and desktop OpenGL4.3; no VT or CDLOD required.
 * Normal mode: WASD/mouse fly camera, with streaming around the camera. The generated
 * eight-by-eight fixture is temporary local data, never an installed SDK project.
 * Check mode automatically selects disjoint regions, teleports, unloads/reloads,
 * checks unique cross-region objects and coincident rendered vertex normals.
 * This small procedural correctness fixture is not a 65km memory/FPS benchmark.
 * <pre>{@code
 * // 第一步：世界入口只保存索引及常驻灯光；每个内容 ID 只能对应一个逻辑对象。
 * WorldNode world = (WorldNode) assetManager.loadModel("World.j3o");
 * rootNode.attachChild(world);
 * // 第二步：普通模型和地形共用世界调度；默认相机附近活动3x3。
 * WorldStreamingState streaming = new WorldStreamingState(world);
 * stateManager.attach(streaming);
 * // 第三步：独立地形块由共享邻接与LOD服务连接，资产不要包含自己的LOD相机。
 * WorldTerrainState terrain = new WorldTerrainState(streaming);
 * stateManager.attach(terrain);
 * // 第四步：编辑器可手动框选，退出时先移除terrain，再移除streaming。
 * streaming.selectRegion(0, 0, 1, 1);
 * stateManager.detach(terrain);
 * stateManager.detach(streaming);
 * }</pre>
 */
public final class TestStreamedTerrainWorld extends SimpleApplication {
    private boolean checking;
    private CompletableFuture<WorldNode> creating;
    private WorldNode world;
    private WorldStreamingState streaming;
    private WorldTerrainState terrain;
    private int stage;
    private int stableFrames;
    private long started;
    private java.nio.ByteBuffer readback;

    public static void main(String[] args) {
        TestStreamedTerrainWorld app = new TestStreamedTerrainWorld();
        app.checking = java.util.Arrays.asList(args).contains("--check");
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setResolution(800, 600);
        settings.setAudioRenderer(null);
        settings.setVSync(false);
        settings.setFrameRate(-1);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setPauseOnLostFocus(false);
        app.start();
    }

    @Override
    public void simpleInitApp() {
        started = System.nanoTime();
        flyCam.setMoveSpeed(70);
        flyCam.setEnabled(!checking);
        setDisplayFps(!checking);
        setDisplayStatView(!checking);
        viewPort.setBackgroundColor(new ColorRGBA(.12f, .18f, .25f, 1));
        try {
            Path directory = Files.createTempDirectory("jme-streamed-world-");
            assetManager.registerLocator(directory.toString(), FileLocator.class);
            creating = CompletableFuture.supplyAsync(() -> {
                try {
                    WorldNode plan = new WorldNode("Streamed terrain", 64);
                    DirectionalLight sun = new DirectionalLight(new Vector3f(-1, -2, -1).normalizeLocal(), ColorRGBA.White);
                    plan.addLight(sun);
                    for (int z = 0; z < 8; z++) {
                        for (int x = 0; x < 8; x++) {
                            String id = "terrain-" + x + "-" + z;
                            plan.addObject(new WorldObject(id, "pending/" + id + ".j3o", x * 64, z * 64,
                                    Math.nextDown((x + 1) * 64.0), Math.nextDown((z + 1) * 64.0)));
                        }
                    }
                    plan.addObject(new WorldObject("bridge", "pending/bridge.j3o", 60, 8, 68, 12));
                    new WorldFileStore(assetManager, directory).create("World.j3o", plan, descriptor -> {
                        WorldContent content = new WorldContent(plan.getWorldId(), descriptor.getId());
                        if (descriptor.getId().equals("bridge")) {
                            Geometry bridge = new Geometry("Cross-region bridge", new Box(4, 1, 2));
                            Material material = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
                            material.setColor("BaseColor", ColorRGBA.Orange);
                            material.setFloat("Roughness", .8f);
                            bridge.setMaterial(material);
                            bridge.setLocalTranslation(64, 8, 10);
                            content.attachChild(bridge);
                        } else {
                            int x = (int) descriptor.getMinX();
                            int z = (int) descriptor.getMinZ();
                            float[] heights = new float[65 * 65];
                            for (int row = 0; row <= 64; row++) {
                                for (int column = 0; column <= 64; column++) {
                                    heights[row * 65 + column] = (float) (3 * Math.sin((x + column) * .04)
                                            + 2 * Math.cos((z + row) * .03));
                                }
                            }
                            TerrainQuad tile = new TerrainQuad(descriptor.getId(), 17, 65, heights);
                            tile.setLocalTranslation(x + 32, 0, z + 32);
                            Material material = new Material(assetManager, "Common/MatDefs/Terrain/PBRTerrain.j3md");
                            material.setTexture("AlbedoMap_0", pixel(160, 130, 90, 255, ColorSpace.sRGB));
                            material.setTexture("AlphaMap", pixel(255, 0, 0, 0, ColorSpace.Linear));
                            material.setFloat("AlbedoMap_0_scale", 16);
                            material.setFloat("Roughness_0", .85f);
                            material.setFloat("Metallic_0", 0);
                            tile.setMaterial(material);
                            content.attachChild(tile);
                        }
                        return content;
                    });
                    return WorldNode.load(assetManager, "World.j3o");
                } catch (Exception failure) {
                    throw new java.util.concurrent.CompletionException(failure);
                }
            });
        } catch (Exception failure) {
            throw new RuntimeException(failure);
        }
    }

    private static Texture2D pixel(int r, int g, int b, int a, ColorSpace space) {
        java.nio.ByteBuffer buffer = BufferUtils.createByteBuffer(4);
        buffer.put((byte) r).put((byte) g).put((byte) b).put((byte) a).flip();
        return new Texture2D(new Image(Image.Format.RGBA8, 1, 1, buffer, space));
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (world == null && creating != null && creating.isDone()) {
            world = creating.join();
            if (world.getQuantity() != 0 || world.getObjects().size() != 65) {
                throw new AssertionError("World entry eagerly loaded payloads or lost its index");
            }
            rootNode.attachChild(world);
            streaming = new WorldStreamingState(world);
            if (checking) {
                streaming.selectRegion(0, 0, 1, 1);
            }
            stateManager.attach(streaming);
            terrain = new WorldTerrainState(streaming);
            stateManager.attach(terrain);
            cameraAt(0);
        }
        if (checking && System.nanoTime() - started > 90_000_000_000L) {
            throw new AssertionError("Timed out awaiting native streamed world acceptance stage=" + stage);
        }
    }

    private void cameraAt(int cell) {
        cam.setLocation(new Vector3f(cell * 64 + 115, 85, cell * 64 + 135));
        cam.lookAt(new Vector3f(cell * 64 + 64, 0, cell * 64 + 64), Vector3f.UNIT_Y);
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (!checking || world == null || !streaming.isInitialized() || !terrain.isInitialized()) {
            return;
        }
        if (!streaming.getFailedIds().isEmpty() || terrain.getProblem() != null) {
            throw new AssertionError("World service failed: " + streaming.getFailedIds() + " " + terrain.getProblem());
        }
        int expected = stage == 1 ? 4 : stage == 3 ? 0 : 5;
        if (streaming.getActiveCount() != expected || streaming.getPendingLoadCount() != 0
                || terrain.getTerrainCount() != (stage == 3 ? 0 : 4)) {
            stableFrames = 0;
            return;
        }
        if (++stableFrames < 25) {
            return;
        }
        stableFrames = 0;
        Set<String> ids = new HashSet<>();
        for (Spatial child : streaming.getRuntimeRoot().getChildren()) {
            WorldContent payload = (WorldContent) child;
            for (Spatial authored : payload.getChildren()) {
                if (authored instanceof TerrainQuad && authored.getLocalCullHint() == Spatial.CullHint.Always) {
                    throw new AssertionError("Prepared terrain stayed hidden after seam/LOD readiness");
                }
            }
            if (!ids.add(payload.getObjectId())) {
                throw new AssertionError("Duplicate cross-region content " + payload.getObjectId());
            }
        }
        if (stage != 3) {
            verifyNormals();
            verifyFrameContrast();
        }
        System.out.println("STREAMED_WORLD_STAGE " + stage + " active=" + streaming.getActiveCount()
                + " resident=" + streaming.getResidentCount() + " completedLoads=" + streaming.getCompletedLoads());
        if (stage == 0) {
            streaming.selectRegion(5, 5, 6, 6);
            cameraAt(5);
        } else if (stage == 1) {
            streaming.selectRegion(0, 0, 1, 1);
            cameraAt(0);
        } else if (stage == 2) {
            streaming.deselectRegions();
        } else if (stage == 3) {
            if (streaming.getResidentCount() != 0) {
                throw new AssertionError("Empty selection retained private scene payloads");
            }
            streaming.selectRegion(0, 0, 1, 1);
        } else {
            stateManager.detach(terrain);
            stateManager.detach(streaming);
            System.out.println("STREAMED_TERRAIN_WORLD_PASS tiles=64 unique-cross-region-object lazy-entry async teleport partial-unload reload normals");
            stop();
        }
        stage++;
    }

    private void verifyNormals() {
        Map<String, Vector3f> shared = new HashMap<>();
        Map<String, String> owners = new HashMap<>();
        float[] worst = {0};
        String[] location = {""};
        streaming.getRuntimeRoot().depthFirstTraversal(spatial -> {
            if (spatial instanceof Geometry && spatial.getWorldLightList().size() == 0) {
                throw new AssertionError("Streamed geometry lost its world-owned light");
            }
            if (!(spatial instanceof TerrainPatch)) {
                return;
            }
            TerrainPatch patch = (TerrainPatch) spatial;
            FloatBuffer positions = patch.getMesh().getFloatBuffer(VertexBuffer.Type.Position);
            FloatBuffer normals = patch.getMesh().getFloatBuffer(VertexBuffer.Type.Normal);
            for (int i = 0; i < patch.getMesh().getVertexCount(); i++) {
                Vector3f point = patch.localToWorld(new Vector3f(positions.get(i * 3), positions.get(i * 3 + 1), positions.get(i * 3 + 2)), null);
                String key = Math.round(point.x * 1024) + ":" + Math.round(point.z * 1024);
                Vector3f normal = new Vector3f(normals.get(i * 3), normals.get(i * 3 + 1), normals.get(i * 3 + 2));
                Vector3f previous = shared.putIfAbsent(key, normal);
                owners.putIfAbsent(key, patch.getName());
                if (previous != null) {
                    float error = previous.distance(normal);
                    if (error > worst[0]) {
                        worst[0] = error;
                        location[0] = point + " " + owners.get(key) + " / " + patch.getName();
                    }
                }
            }
        });
        if (worst[0] > .001f) {
            throw new AssertionError("Coincident streamed terrain vertex normals disagree: " + worst[0] + " at " + location[0]);
        }
    }

    private void verifyFrameContrast() {
        if (readback == null) {
            readback = BufferUtils.createByteBuffer(cam.getWidth() * cam.getHeight() * 4);
        }
        readback.clear();
        renderer.readFrameBufferWithFormat(null, readback, Image.Format.RGBA8);
        int[] minimum = {255, 255, 255};
        int[] maximum = {0, 0, 0};
        int changed = 0;
        for (int i = 0; i < readback.capacity(); i += 4) {
            boolean different = false;
            for (int channel = 0; channel < 3; channel++) {
                int value = readback.get(i + channel) & 255;
                minimum[channel] = Math.min(minimum[channel], value);
                maximum[channel] = Math.max(maximum[channel], value);
                different |= Math.abs(value - (readback.get(channel) & 255)) > 12;
            }
            if (different) {
                changed++;
            }
        }
        int contrast = Math.max(maximum[0] - minimum[0], Math.max(maximum[1] - minimum[1], maximum[2] - minimum[2]));
        if (changed < cam.getWidth() * cam.getHeight() / 100 || contrast < 24) {
            throw new AssertionError("Streamed scene was blank or uniform: contrast=" + contrast + " pixels=" + changed);
        }
        System.out.println("STREAMED_WORLD_FRAME stage=" + stage + " contrast=" + contrast + " nonuniformPixels=" + changed);
    }

    @Override
    public void handleError(String message, Throwable failure) {
        failure.printStackTrace();
        System.exit(1);
    }
}
