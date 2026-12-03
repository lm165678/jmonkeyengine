package jme3test.terrain;

import com.jme3.app.SimpleApplication;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.scene.shape.Box;
import com.jme3.scene.world.WorldContent;
import com.jme3.scene.world.WorldDistantState;
import com.jme3.scene.world.WorldFileStore;
import com.jme3.scene.world.WorldNode;
import com.jme3.scene.world.WorldObject;
import com.jme3.scene.world.WorldStreamingState;
import com.jme3.system.AppSettings;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.concurrent.CompletableFuture;

/**
 * Static distant-tier rendering and detailed-content handoff, using existing PBR materials.
 * Entry: main. Requires desktop OpenGL 3.3+, no compute, VT or CDLOD. Normal controls:
 * WASD/mouse fly camera. Automated command: gradlew :jme3-examples:distantWorldCheck.
 * --check teleports through ten indexed objects, checks unique visible IDs, inherited
 * world lighting, async errors and complete residency retirement outside coverage.
 * This fixture verifies correctness, not a production-world frame-time target.
 * <pre>{@code
 * // 第一步：烘焙静态远景代理，WorldContent 使用与近景相同的世界和对象 ID。
 * world.updateObjects(java.util.List.of(object.withDistantAsset(proxyKey, proxyBytes)));
 * // 第二步：先挂载近景，再挂载独立预算的远景；碰撞服务仅配置在 near 上。
 * WorldStreamingState near = new WorldStreamingState(world);
 * stateManager.attach(near);
 * WorldDistantState far = new WorldDistantState(world, near);
 * stateManager.attach(far);
 * // 第三步：详细内容就绪后代理自动移除；退出时先 detach far，再 detach near。
 * // 修改近景内容后重新烘焙代理；WorldFileStore 会清除已修改对象的旧代理引用。
 * }</pre>
 */
public final class TestDistantWorld extends SimpleApplication {
    private boolean checking;
    private CompletableFuture<WorldNode> creating;
    private WorldNode world;
    private WorldStreamingState near;
    private WorldDistantState far;
    private int stage;
    private int stable;
    private long started;

    public static void main(String[] args) {
        TestDistantWorld app = new TestDistantWorld();
        app.checking = java.util.Arrays.asList(args).contains("--check");
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL33);
        settings.setResolution(800, 600);
        settings.setAudioRenderer(null);
        settings.setVSync(false);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setPauseOnLostFocus(false);
        app.start();
    }

    @Override
    public void simpleInitApp() {
        started = System.nanoTime();
        flyCam.setEnabled(!checking);
        flyCam.setMoveSpeed(80);
        try {
            Path root = Files.createTempDirectory("jme-distant-world-");
            assetManager.registerLocator(root.toString(), FileLocator.class);
            creating = CompletableFuture.supplyAsync(() -> {
                try {
                    WorldNode plan = new WorldNode("Near and distant world", 64);
                    plan.addLight(new DirectionalLight(new Vector3f(-1, -2, -1).normalizeLocal(), ColorRGBA.White));
                    for (int x = 0; x < 10; x++) {
                        plan.addObject(new WorldObject("object-" + x, "pending/" + x + ".j3o",
                                x * 64 + 16, 16, x * 64 + 48, 48, 16384));
                    }
                    WorldFileStore store = new WorldFileStore(assetManager, root);
                    WorldNode saved = store.create("World.j3o", plan, descriptor -> content(plan, descriptor, false));
                    Path directory = root.resolve("World.j3o.world-data/far");
                    Files.createDirectories(directory);
                    ArrayList<WorldObject> detailed = new ArrayList<>();
                    for (WorldObject object : saved.getObjects()) {
                        String key = "World.j3o.world-data/far/" + object.getId() + ".j3o";
                        new BinaryExporter().save(content(saved, object, true), root.resolve(key).toFile());
                        detailed.add(object.withDistantAsset(key, 4096));
                    }
                    saved.updateObjects(detailed);
                    return store.commit("World.j3o", saved, java.util.Collections.emptyMap());
                } catch (Exception failure) {
                    throw new java.util.concurrent.CompletionException(failure);
                }
            });
        } catch (Exception failure) {
            throw new RuntimeException(failure);
        }
    }

    private WorldContent content(WorldNode owner, WorldObject object, boolean proxy) {
        WorldContent content = new WorldContent(owner.getWorldId(), object.getId());
        Geometry geometry = new Geometry(proxy ? "Proxy" : "Detailed", new Box(16, proxy ? 8 : 12, 16));
        Material material = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
        material.setColor("BaseColor", proxy ? ColorRGBA.Brown : ColorRGBA.Orange);
        material.setFloat("Roughness", .85f);
        geometry.setMaterial(material);
        geometry.setLocalTranslation((float) (object.getMinX() + 16), 0, 32);
        content.attachChild(geometry);
        return content;
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (world == null && creating.isDone()) {
            world = creating.join();
            rootNode.attachChild(world);
            near = new WorldStreamingState(world);
            near.setRadius(0);
            stateManager.attach(near);
            far = new WorldDistantState(world, near);
            stateManager.attach(far);
            cameraAt(0);
        }
        if (checking && System.nanoTime() - started > 90_000_000_000L) {
            throw new AssertionError("Distant-world acceptance timed out stage=" + stage);
        }
    }

    private void cameraAt(int cell) {
        cam.setLocation(new Vector3f(cell * 64 + 32, 55, 40));
        cam.lookAt(new Vector3f(cell * 64 + 32, 0, 32), Vector3f.UNIT_Y);
    }

    @Override
    public void simpleRender(com.jme3.renderer.RenderManager manager) {
        if (!checking || world == null || !far.getStreaming().isInitialized()) {
            return;
        }
        WorldStreamingState distant = far.getStreaming();
        if (!near.getFailedIds().isEmpty() || !distant.getFailedIds().isEmpty()) {
            throw new AssertionError("Distant fixture load failed");
        }
        HashSet<String> ids = new HashSet<>();
        for (WorldStreamingState tier : new WorldStreamingState[]{near, distant}) {
            for (Spatial spatial : tier.getRuntimeRoot().getChildren()) {
                WorldContent content = (WorldContent) spatial;
                if (!ids.add(content.getObjectId())) {
                    throw new AssertionError("Near and distant content draw twice: " + content.getObjectId());
                }
                if (content.getChild(0).getWorldLightList().size() != 1) {
                    throw new AssertionError("A distance tier lost world lighting scope");
                }
            }
        }
        int expectedNear = stage == 3 ? 0 : 1;
        int expectedFar = stage == 3 ? 0 : stage == 1 ? 9 : 8;
        if (near.getActiveCount() != expectedNear || distant.getActiveCount() != expectedFar
                || near.getPendingLoadCount() != 0 || distant.getPendingLoadCount() != 0) {
            stable = 0;
            return;
        }
        if (++stable < 30) {
            return;
        }
        stable = 0;
        if (stage == 3) {
            if (near.getReservedBytes() != 0 || distant.getReservedBytes() != 0) {
                throw new AssertionError("Retired tiers retain residency reservations");
            }
            stateManager.detach(far);
            stateManager.detach(near);
            System.out.println("DISTANT_WORLD_PASS unique-visible-ids teleport near-far lighting budget-retirement");
            stop();
        } else {
            stage++;
            cameraAt(stage == 1 ? 4 : stage == 2 ? 9 : 50);
        }
    }
}
