package jme3test.sdf;

import com.jme3.app.SimpleApplication;
import com.jme3.environment.gi.GiProbeData;
import com.jme3.environment.gi.GiProbeVolume;
import com.jme3.environment.gi.GiSceneBaker;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.filters.TemporalAAFilter;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Mobility;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.plugins.sdf.SDFGIAppState;
import com.jme3.scene.plugins.sdf.SDFGISettings;
import com.jme3.scene.shape.Box;
import com.jme3.shader.VarType;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.terrain.geomipmap.TerrainLodControl;
import com.jme3.terrain.geomipmap.TerrainQuad;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureArray;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;

/**
 * Run jme3test.sdf.TestRayFluxTerrain on desktop OpenGL 4.3 or Vulkan with
 * compute and floating-point targets. Fly with WASD and the mouse. Run
 * {@code gradlew :jme3-examples:rayFluxTerrainSmoke} or
 * {@code gradlew :jme3-examples:rayFluxTerrainVulkanSmoke} for an
 * offscreen sweep of the five built-in materials in Forward and deferred.
 * Add {@code --vulkan} for Vulkan. No SDF bake or terrain proxy is needed.
 * Run {@code java -cp <runtime-classpath> jme3test.sdf.TestRayFluxTerrain --velocity --vulkan}
 * for a separate offscreen camera motion check without GI or user input.
 * Omit {@code --vulkan} for OpenGL. The test checks all five materials on
 * four paths with base-pass velocity on and off, including history rejection
 * and recovery after a height edit. Six MRT slots enable deferred
 * patch velocity. Forward and smaller MRT layouts use the separate pass.
 * Add {@code --shader} for per-fragment sampling or {@code --triangle}
 * for GPU triangle colors including mixed terrain layers. Add
 * {@code --incremental} to update a moving block in GPU triangle mode.
 * Run {@code java -cp <runtime-classpath> jme3test.sdf.TestRayFluxTerrain --vulkan --fast-gi --verify}
 * for the optional fast deferred receiver. Forward retains full resolution.
 * Add {@code --half-gi} to test half resolution independently.
 * Omit {@code --fast-gi} to restore regular GI. No additional input is needed.
 * Run {@code java -cp <runtime-classpath> jme3test.sdf.TestRayFluxTerrain --vulkan --shader --incremental --verify}
 * to exercise this path during the triangle sweep. No input is required.
 * The automated
 * {@code gradlew :jme3-examples:rayFluxVoxelVulkanSmoke} checks both APIs,
 * four render paths, Phong, PBR, foliage and terrain, then restores CPU sampling.
 * Rebinding probe receiver parameters must leave static voxel snapshots resident.
 * Requires GLSL 430 and fragment storage atomics on the selected device.
 * Verification checks an indirect-only image, then compares a static UV2
 * lightmap and a small baked probe volume against the unbound materials.
 *
 * <pre>{@code
 * // 第一步：在应用更新线程挂入不透明地形，保留 TerrainLodControl。
 * terrain.setMaterial(material);
 * terrain.addControl(new TerrainLodControl(terrain, cam));
 * rootNode.attachChild(terrain);
 * // 第二步：开启 RayFlux，已有自动状态时直接修改其配置。
 * SDFGISettings options = new SDFGISettings();
 * options.setEnabled(true);
 * SDFGIAppState gi = new SDFGIAppState(rootNode, viewPort, options);
 * stateManager.attach(gi);
 * // 第三步：检查间接光，恢复正常光照。卸载时移除自己创建的状态。
 * gi.setDebugMode(1);
 * gi.setDebugMode(0);
 * // 在更新线程切换取色方式，默认使用 CPU。布局不变时只重建近场体素，保留探针。
 * options.setShaderVoxelization(true);
 * gi.setSettings(options);
 * // 第一步：启用单色，地形通过一个点调用原材质，混合三角形重心处的各层。
 * options.setTriangleColor(true);
 * gi.setSettings(options);
 * // 第二步：取消勾选恢复逐片元取色，关闭 GPU 材质体素化恢复 CPU 路径。
 * options.setTriangleColor(false);
 * gi.setSettings(options);
 * options.setShaderVoxelization(false);
 * gi.setSettings(options);
 * stateManager.detach(gi);
 * // 第四步：静态地块有 UV2 时可挂接烘焙光照贴图，传 null 卸载。
 * patch.setMobility(Mobility.Static);
 * patch.setResidentProbeLightmap(lightmap);
 * patch.setResidentProbeLightmap(null);
 * // 第五步：动态接收者使用已烘焙的探针体积，卸载前关闭绑定。
 * patch.setMobility(Mobility.Dynamic);
 * GiProbeData.Binding binding = data.bind(material, volume.getWorldTranslation(), 0.03f);
 * binding.close();
 * }</pre>
 * The renderer selects receivers per draw. A resident UV2 lightmap or a
 * movable receiver with a baked probe volume takes precedence. With RayFlux
 * disabled (default), normal environment and baked lighting remain available.
 * The legacy splat and height materials retain their unlit base.
 */
public final class TestRayFluxTerrain extends SimpleApplication {
    private static final String[] MATERIALS = {
        "Terrain", "HeightBasedTerrain", "TerrainLighting", "PBRTerrain", "AdvancedPBRTerrain"
    };
    private boolean verify;
    private boolean shader;
    private boolean triangle;
    private boolean incremental;
    private boolean fastGi;
    private boolean halfGi;
    private boolean velocity;
    private TemporalAAFilter taa;
    private FrameBuffer motion;
    private ByteBuffer motionPixels;
    private Geometry movingBlock;
    private float elapsed;
    private static final RenderPath[] PATHS = {RenderPath.Forward, RenderPath.Deferred,
        RenderPath.TiledDeferredCPU, RenderPath.TiledDeferredGPU};
    private static final int SWEEP = PATHS.length * MATERIALS.length;
    private TerrainQuad terrain;
    private SDFGIAppState gi;
    private Material probeReceiver;
    private DirectionalLight sun;
    private GiProbeData probes;
    private GiProbeData.Binding binding;
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(640 * 360 * 4);
    private double unbound;
    private int frame;
    private int stage;

    public static void main(String[] args) {
        var app = new TestRayFluxTerrain();
        var flags = Arrays.asList(args);
        app.velocity = flags.contains("--velocity");
        app.verify = app.velocity || flags.contains("--verify");
        app.triangle = flags.contains("--triangle") && !app.verify;
        app.shader = flags.contains("--shader") || flags.contains("--triangle");
        app.incremental = flags.contains("--incremental");
        app.fastGi = flags.contains("--fast-gi");
        app.halfGi = flags.contains("--half-gi");
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(flags.contains("--vulkan") ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL43);
        settings.setResolution(640, 360);
        settings.setAudioRenderer(null);
        settings.setVSync(false);
        settings.setFrameRate(-1);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setPauseOnLostFocus(false);
        app.start(app.verify ? JmeContext.Type.OffscreenSurface : JmeContext.Type.Display);
    }

    private static Texture2D pixel(int rgba) {
        ByteBuffer bytes = BufferUtils.createByteBuffer(4);
        bytes.put((byte) (rgba >>> 24)).put((byte) (rgba >>> 16)).put((byte) (rgba >>> 8)).put((byte) rgba);
        bytes.flip();
        return new Texture2D(new Image(Image.Format.RGBA8, 1, 1, bytes, ColorSpace.Linear));
    }

    private Material material(String name) {
        var mat = new Material(assetManager, "Common/MatDefs/Terrain/" + name + ".j3md");
        // Neither layer alone satisfies the green > red > blue readback.
        boolean mixed = shader && !name.equals("HeightBasedTerrain");
        Texture2D color = pixel(mixed ? 0xe03040ff : 0x759753ff);
        Texture2D second = mixed ? pixel(0x10ff60ff) : color;
        // The first layer is multiplied by R before the second lerps by G.
        Texture2D mask = pixel(mixed ? 0xff800000 : 0xff0000ff);
        if (name.equals("Terrain")) {
            mat.setTexture("Alpha", mask);
            for (int i = 1; i <= 3; i++) {
                mat.setTexture("Tex" + i, i == 2 ? second : color);
                mat.setFloat("Tex" + i + "Scale", 1);
            }
        } else if (name.equals("HeightBasedTerrain")) {
            mat.setFloat("terrainSize", 129);
            mat.setFloat("slopeTileFactor", 1);
            mat.setTexture("slopeColorMap", color);
            for (int i = 1; i <= 4; i++) {
                mat.setTexture("region" + i + "ColorMap", color);
                mat.setVector3("region" + i, new Vector3f(10 * i - 20, 10 * i - 10, 1));
            }
        } else if (name.equals("TerrainLighting")) {
            mat.setTexture("AlphaMap", mask);
            mat.setTexture("DiffuseMap", color);
            mat.setFloat("DiffuseMap_0_scale", 1);
            if (mixed) {
                mat.setTexture("DiffuseMap_1", second);
                mat.setFloat("DiffuseMap_1_scale", 1);
            }
        } else {
            mat.setTexture("AlphaMap", mask);
            mat.setFloat("AlbedoMap_0_scale", 1);
            if (mixed) {
                mat.setFloat("AlbedoMap_1_scale", 1);
            }
            if (name.equals("PBRTerrain")) {
                mat.setTexture("AlbedoMap_0", color);
                if (mixed) {
                    mat.setTexture("AlbedoMap_1", second);
                }
            } else {
                mat.setParam("AlbedoTextureArray", VarType.TextureArray,
                        new TextureArray(List.of(color.getImage(), second.getImage())));
                mat.setInt("AlbedoMap_0", 0);
                if (mixed) {
                    mat.setInt("AlbedoMap_1", 1);
                }
            }
        }
        return mat;
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        if (velocity) {
            initVelocity();
            return;
        }
        cam.setLocation(new Vector3f(0, 4, 7));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        float[] heights = new float[129 * 129];
        for (int z = 0; z < 129; z++) {
            for (int x = 0; x < 129; x++) {
                heights[z * 129 + x] = (float) (0.4 * Math.sin(x * 0.15) * Math.cos(z * 0.12));
            }
        }
        terrain = new TerrainQuad("Hills", 65, 129, heights);
        terrain.setLocalScale(0.25f, 1, 0.25f);
        terrain.addControl(new TerrainLodControl(terrain, cam));
        rootNode.attachChild(terrain);
        Geometry wall = new Geometry("Bounce", new Box(4, 2, 0.25f));
        Material paint = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
        paint.setColor("BaseColor", new ColorRGBA(1, 0.25f, 0.1f, 1));
        wall.setMaterial(paint);
        wall.setLocalTranslation(0, 1.5f, -3);
        rootNode.attachChild(wall);
        sun = new DirectionalLight(new Vector3f(-0.3f, -1, -0.7f).normalizeLocal(),
                new ColorRGBA(4, 4, 4, 1));
        rootNode.addLight(sun);
        SDFGISettings options = new SDFGISettings();
        options.setEnabled(true);
        // 第一步：在挂载状态前选择快速重建，默认保留原有采样。
        options.setFastReconstruction(fastGi);
        options.setHalfResolution(halfGi);
        // 第二步：在更新线程用 gi.getEffectiveSettings() 取得副本，
        // 对副本调用 setFastReconstruction(false)，再用 gi.setSettings 恢复。
        options.setBaseProbeSpacing(0.5f);
        options.setProbeCascades(2);
        if (shader) {
            options.setShaderVoxelization(true);
            options.setTriangleColor(triangle);
            // 第一步：选择 --triangle --incremental，去掉 --incremental 恢复完整重建。
            options.setIncrementalTransforms(incremental);
            Material leaf = new Material(assetManager, "Common/MatDefs/Foliage/FoliagePBRLighting.j3md");
            leaf.setTexture("BaseColorMap", pixel(0x40a020ff));
            leaf.setFloat("AlphaDiscardThreshold", 0.5f);
            Material phong = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
            probeReceiver = phong;
            phong.setTexture("DiffuseMap", pixel(0x2050ffff));
            phong.setTexture("GlowMap", pixel(0x102040ff));
            phong.setColor("GlowColor", new ColorRGBA(0.1f, 0.3f, 0.6f, 1f));
            Mesh box = new Box(0.5f, 1, 0.5f);
            for (int i = 0; i < 3; i++) {
                Geometry block = new Geometry("Material " + i, box);
                if (i == 0) {
                    movingBlock = block;
                }
                block.setMaterial(i == 0 ? phong : leaf);
                block.setLocalTranslation(i == 0 ? -3 : i + 1, 1, 0);
                rootNode.attachChild(block);
            }
        }
        gi = stateManager.getState(SDFGIAppState.class);
        if (gi == null) {
            gi = new SDFGIAppState(rootNode, viewPort, options);
            stateManager.attach(gi);
        } else {
            gi.setSettings(options);
        }
        if (verify) {
            gi.setDebugMode(1);
        } else {
            stage = 3;
        }
        selectMaterial();
    }

    private void selectMaterial() {
        if (shader) {
            viewPort.setRenderPath(PATHS[stage / MATERIALS.length % PATHS.length]);
            terrain.setMaterial(material(MATERIALS[stage % MATERIALS.length]));
            return;
        }
        viewPort.setRenderPath(stage / MATERIALS.length % 2 == 0 ? RenderPath.TiledDeferredGPU : RenderPath.Forward);
        terrain.setMaterial(material(MATERIALS[stage % MATERIALS.length]));
    }

    private void prepareBakedLighting() {
        gi.setEnabled(false);
        sun.setEnabled(false);
        // A constant capture makes the test independent of scene occlusion.
        Node capture = new Node("Reference sky");
        GiProbeVolume volume = new GiProbeVolume();
        volume.configure(new Vector3f(16, 4, 16), 2, 2, 2);
        capture.attachChild(volume);
        capture.updateGeometricState();
        var quality = new GiSceneBaker.Settings();
        quality.captureSize = 16;
        quality.radianceSamples = 128;
        quality.captureShadows = false;
        quality.background = new ColorRGBA(0.6f, 0.5f, 0.4f, 1);
        probes = GiSceneBaker.bake(renderManager, capture, volume, quality, view -> { }, () -> false, count -> { });
        terrain.depthFirstTraversal(spatial -> {
            if (spatial instanceof Geometry) {
                var mesh = ((Geometry) spatial).getMesh();
                mesh.setBuffer(VertexBuffer.Type.TexCoord2, 2, BufferUtils.clone(mesh.getFloatBuffer(VertexBuffer.Type.TexCoord)));
            }
        });
    }

    private void bindBakedLighting() {
        Material mat = ((Geometry) terrain.getChild(0)).getMaterial();
        if (stage < MATERIALS.length * 4) {
            terrain.setMobility(Mobility.Static);
            mat.setTexture("GiStaticLightmap", pixel(0xc08040ff));
            mat.setTexture("GiDirectionalLightmap", pixel(0x00100000));
        } else {
            terrain.setMobility(Mobility.Dynamic);
            binding = probes.bind(mat, new Vector3f(-8, -2, -8), 0.03f);
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (velocity) {
            if (frame == 0) {
                viewPort.setRenderPath(PATHS[stage / MATERIALS.length % PATHS.length]);
                terrain.setMaterial(material(MATERIALS[stage % MATERIALS.length]));
                taa.setBasePassOutputsVelocity(stage < SWEEP);
                taa.resetHistory();
            }
            if (frame == 4) {
                // The shared central vertex belongs to all four patches.
                terrain.setHeight(Vector2f.ZERO, stage % 2 == 0 ? 0.01f : 0f);
            }
            cam.setLocation(new Vector3f(frame >= 3 ? 0.125f : 0, 4, 0));
            return;
        }
        // 第二步：只移动一个刚性实例，保留地形和其他实例的几何缓存。
        if (incremental && movingBlock != null) {
            if (!verify && triangle) {
                elapsed += tpf;
                movingBlock.setLocalTranslation(-3 + (float) Math.sin(elapsed), 1, 0);
            } else if (verify && stage == SWEEP && (frame == 12 || frame == 24)) {
                movingBlock.setLocalTranslation(frame == 12 ? -2 : -3, 1, 0);
            }
        }
        if (!verify) {
            return;
        }
        if (shader) {
            // The editor binds and restores GiProbeSet parameters every frame.
            probeReceiver.setInt("GiVolumeCount", 0);
            if (stage < 2 * SWEEP) {
                if (frame == 40) {
                    gi.setDebugMode(10);
                } else if (frame == 44) {
                    gi.setDebugMode(1);
                }
            }
            if (frame == 60) {
                frame = 0;
                stage++;
                if (stage > 2 * SWEEP) {
                    stop();
                    return;
                }
                if (stage == SWEEP) {
                    SDFGISettings centroid = gi.getEffectiveSettings();
                    centroid.setTriangleColor(true);
                    gi.setSettings(centroid);
                } else if (stage == 2 * SWEEP) {
                    SDFGISettings cpu = gi.getEffectiveSettings();
                    cpu.setShaderVoxelization(false);
                    gi.setSettings(cpu);
                }
                selectMaterial();
            }
            return;
        }
        if (stage >= MATERIALS.length * 2 && frame == 4) {
            bindBakedLighting();
        }
        if (frame == (stage < MATERIALS.length * 2 ? 60 : 8)) {
            if (binding != null) {
                binding.close();
                binding = null;
            }
            stage++;
            frame = 0;
            if (stage == MATERIALS.length * 6) {
                probes.dispose();
                stop();
            } else {
                if (stage == MATERIALS.length * 2) {
                    prepareBakedLighting();
                }
                selectMaterial();
            }
        }
    }

    private void initVelocity() {
        // 第一步：创建平坦地形并垂直俯视，便于计算平移对应的屏幕速度。
        cam.lookAtDirection(Vector3f.UNIT_Y.negate(), Vector3f.UNIT_Z.negate());
        terrain = new TerrainQuad("Velocity", 65, 129, new float[129 * 129]);
        terrain.setMaterial(material(MATERIALS[0]));
        rootNode.attachChild(terrain);
        rootNode.addLight(new DirectionalLight(new Vector3f(0, -1, 0), ColorRGBA.White));
        // 第二步：在渲染线程安装单采样 TAA。默认随 GBuffer 输出，关闭后改用独立通道。
        FilterPostProcessor filters = new FilterPostProcessor(assetManager);
        filters.setFrameBufferFormat(Image.Format.RGBA16F);
        taa = new TemporalAAFilter();
        filters.addFilter(taa);
        viewPort.addProcessor(filters);
        motionPixels = BufferUtils.createByteBuffer(640 * 360 * 16);
    }

    private void verifyVelocity() {
        if (frame < 3) {
            return;
        }
        // 第三步：读取静止和移动两帧。有效速度不包含 TAA 抖动。
        Texture2D texture = viewPort.getTemporalScene().getVelocity();
        if (motion == null || motion.getColorTarget(0).getTexture() != texture) {
            if (motion != null) {
                motion.dispose();
            }
            motion = new FrameBuffer(640, 360, 1);
            motion.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(texture));
        }
        motionPixels.clear();
        renderer.readFrameBufferWithFormat(motion, motionPixels, Image.Format.RGBA32F);
        float expected = frame == 4 ? -0.125f * cam.getProjectionMatrix().m00 / 8f : 0;
        int offset = (640 * 145 + 272) * 16;
        float x = motionPixels.getFloat(offset);
        float y = motionPixels.getFloat(offset + 4);
        float valid = motionPixels.getFloat(offset + 12);
        String label = viewPort.getRenderPath() + " " + MATERIALS[stage % MATERIALS.length]
                + " base=" + taa.isBasePassOutputsVelocity() + " frame=" + frame;
        boolean validHistory = frame == 5 ? valid == 0f : valid > 0.5f;
        if (!(validHistory && Math.abs(x - expected) < 0.0001f && Math.abs(y) < 0.0001f)) {
            throw new AssertionError(label + " expected " + expected + " got " + x + "," + y + " valid=" + valid);
        }
        System.out.println("Velocity OK " + label);
        if (frame == 6) {
            frame = 0;
            stage++;
            if (stage == 2 * SWEEP) {
                motion.dispose();
                stop();
            }
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (!verify) {
            return;
        }
        frame++;
        if (velocity) {
            verifyVelocity();
            return;
        }
        if (incremental && stage == SWEEP && (frame == 13 || frame == 25)) {
            String status = gi.getStatus();
            if (!status.contains(", 48 B uploaded,") || status.contains(", 0 voxels,")) {
                throw new AssertionError("Expected one updated transform: " + status);
            }
        }
        boolean live = shader || stage < MATERIALS.length * 2;
        if (shader && frame == 1 && (stage == SWEEP || stage == 2 * SWEEP)) {
            // Both cascades must remain populated on the very first frame
            // after changing the sampler. A late readback misses a cold start.
            if (!gi.getStatus().startsWith("RayFlux 8192/8192 scheduled")) {
                throw new AssertionError("Probe history lost on sampler switch: " + gi.getStatus());
            }
        }
        if (shader && frame == 44 && stage < 2 * SWEEP) {
            verifyTerrainAlbedo();
            return;
        }
        if (live ? frame != 60 : frame != 4 && frame != 8) {
            return;
        }
        if (live && (viewPort.getSdfGiLighting() == null || gi.getStatus().contains("unavailable"))) {
            throw new IllegalStateException(gi.getStatus());
        }
        pixels.clear();
        renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), pixels, Image.Format.RGBA8);
        int sum = 0;
        for (int y = 112; y < 144; y++) {
            for (int x = 288; x < 352; x++) {
                sum += pixels.get(4 * (y * 640 + x)) & 255;
            }
        }
        double red = sum / 2048.0;
        if (frame == 4) {
            unbound = red;
            return;
        }
        String source = live ? gi.getStatus() : stage < MATERIALS.length * 4 ? "Lightmap" : "ProbeVolume";
        String result = viewPort.getRenderPath() + " " + MATERIALS[stage % MATERIALS.length]
                + " red=" + red + " reference=" + unbound + " " + source;
        if (shader && !source.contains(", 0 voxels, 0 B uploaded,")) {
            throw new AssertionError("Static voxel snapshot rebuilt for a receiver binding: " + result);
        }
        if (shader && (source.contains("shader meshes 8, CPU triangles 0, shader batches 7") != (stage < SWEEP)
                || source.contains("triangle color") != (stage >= SWEEP && stage < 2 * SWEEP))) {
            throw new AssertionError(result);
        }
        if (red <= unbound + 0.5) {
            throw new AssertionError(result);
        }
        System.out.println(result);
    }

    private void verifyTerrainAlbedo() {
        pixels.clear();
        renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), pixels, Image.Format.RGBA8);
        int green = 0;
        for (int y = 112; y < 144; y++) {
            for (int x = 288; x < 352; x++) {
                int offset = 4 * (y * 640 + x);
                int r = pixels.get(offset) & 255;
                int g = pixels.get(offset + 1) & 255;
                int b = pixels.get(offset + 2) & 255;
                if (g > r + 5 && r > b + 5) {
                    green++;
                }
            }
        }
        // The CPU fallback cannot read the terrain layer and would show white.
        if (green < 1536) {
            throw new AssertionError(viewPort.getRenderPath() + " " + MATERIALS[stage % MATERIALS.length]
                    + " terrain albedo pixels " + green + "/2048");
        }
    }
}
