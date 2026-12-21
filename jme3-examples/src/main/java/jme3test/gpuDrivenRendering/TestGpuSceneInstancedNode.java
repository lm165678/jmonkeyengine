package jme3test.gpuDrivenRendering;

import com.jme3.app.SimpleApplication;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Caps;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.gpuscene.GpuScenePipeline;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.instancing.InstancedGeometry;
import com.jme3.scene.instancing.InstancedNode;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.texture.Image;
import com.jme3.texture.FrameBuffer;
import com.jme3.util.BufferUtils;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * Real GPU/legacy InstancedNode parity and lifecycle regression. Entry: main;
 * run gradlew :jme3-examples:gpuInstancedNodeCheck or gpuInstancedNodePbrCheck.
 * For managed shadows use --pbr --managed and optionally --clustered.
 * The fixture includes an identical secondary index level to check command
 * offsets against the direct reference. Use the JVM property
 * {@code -DshadowLodBias=2} to force a coarser shadow threshold.
 * Add -PgpuInstances=100000 for the larger correctness fixture. Pass --clustered
 * to main to exercise ClusteredInstancedNode with the same oracle. Add
 * --managed to compare two GPU shadow cascades after a source edit against
 * resident legacy draws. Run with --offscreen to omit the desktop window.
 * Requires OpenGL 4.3 and
 * desktop rendering. Task gpuVegetationNodeCheck uses VegetationInstancedNode and
 * its stable placement IDs with the same oracle; its type references a procedural
 * demo model name and embeds the actual procedural meshes in the saved fixture.
 * --lighting-bindings adds procedural secondary-UV baked textures and a ready
 * EnvironmentLight through existing APIs; no lighting implementation is changed.
 * --probe-volume also bakes a small GiProbeVolume through GiSceneBaker and restores
 * automatic scene services before the same instance/camera/shadow oracle.
 * Uses procedural models and writes no scene assets. Runs
 * automatically and exits; no input required. Tests two instance types, exact
 * GPU visible counts, first-frame toggles, edits, custom-data/predicate fallback,
 * simulated missing capabilities (both OpenGL 4.3 and the compute feature
 * path are masked and restored), unload, clone, J3O reload, independent camera
 * visibility and the original shadow-processor fallback. Blocking pixel
 * and command readback belongs to verification, never the production draw loop.
 * <pre>{@code
 * // 第一步：照常创建 InstancedNode，模型共享网格与材质。
 * material.setBoolean("UseInstancing", true);
 * InstancedNode plants = new InstancedNode("Plants");
 * plants.attachChild(model);
 * plants.instance();
 * rootNode.attachChild(plants);
 * // 第二步：GPU Scene 自动接管兼容实例组，不改变节点类型及模型所有权。
 * renderManager.setGpuSceneEnabled(true);
 * // 第三步：继续使用普通变换、增删和保存；关闭自动恢复传统实例化。
 * model.move(1, 0, 0);
 * renderManager.setGpuSceneEnabled(false);
 * // 第四步：启用 GPU Scene 时，托管阴影按光源和级联独立剔除。
 * renderManager.setGpuSceneEnabled(true);
 * renderManager.getShadowManager(viewPort).setIndirectDrawingEnabled(true);
 * // 第五步：托管光源按独立阴影相机选择细节，不修改主视图。
 * sun.getShadowSettings().setMeshCameraLod(true); // 让普通网格也按阴影相机选级。
 * sun.getShadowSettings().setLodBias(1f);
 * sun.getShadowSettings().setLodBias(0f);
 * sun.getShadowSettings().setMeshCameraLod(false);
 * // 第六步：退出场景正常 detach；不要保存管线临时 GPU 数据。
 * plants.removeFromParent();
 * }</pre>
 */
public final class TestGpuSceneInstancedNode extends SimpleApplication {
    private InstancedNode plants;
    private Geometry moved;
    private Geometry added;
    private boolean managed;
    private GpuScenePipeline gpu;
    private ByteBuffer reference;
    private int legacyVisible;
    private int frame;
    private final java.util.EnumSet<Caps> maskedCaps = java.util.EnumSet.noneOf(Caps.class);
    private Camera otherCamera;
    private ViewPort otherView;
    private GpuScenePipeline otherGpu;
    private FrameBuffer otherOutput;
    private long registrations;
    private boolean pbr;
    private boolean clustered;
    private boolean vegetation;
    private boolean lightingBindings;
    private boolean probeVolume;
    private com.jme3.environment.gi.GiBakeJob probeBake;
    private long probeStarted;
    private long clusterRebuilds;
    private static final int TOTAL = Integer.getInteger("jme.instanceCheckCount", 8192);
    private static final int VISIBLE = 256;
    private final java.util.function.BiFunction<com.jme3.renderer.Camera, Geometry, Boolean> predicate =
            InstancedGeometry.getInstanceCullingFunction();

    public static void main(String[] args) {
        TestGpuSceneInstancedNode app = new TestGpuSceneInstancedNode();
        app.pbr = java.util.Arrays.asList(args).contains("--pbr");
        app.clustered = java.util.Arrays.asList(args).contains("--clustered");
        app.managed = java.util.Arrays.asList(args).contains("--managed");
        app.vegetation = java.util.Arrays.asList(args).contains("--vegetation");
        app.lightingBindings = java.util.Arrays.asList(args).contains("--lighting-bindings");
        app.probeVolume = java.util.Arrays.asList(args).contains("--probe-volume");
        app.lightingBindings |= app.probeVolume;
        app.pbr |= app.lightingBindings;
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setResolution(320, 320);
        settings.setAudioRenderer(null);
        settings.setVSync(false);
        settings.setFrameRate(-1);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setPauseOnLostFocus(false);
        if (java.util.Arrays.asList(args).contains("--offscreen")) {
            app.start(com.jme3.system.JmeContext.Type.OffscreenSurface);
        } else {
            app.start();
        }
    }

    @Override
    public void simpleInitApp() {
        if (TOTAL < VISIBLE || TOTAL % 2 != 0) {
            throw new IllegalArgumentException("Instance check count must be even and at least " + VISIBLE);
        }
        if (flyCam != null) {
            flyCam.setEnabled(false);
        }
        setDisplayFps(false);
        setDisplayStatView(false);
        cam.setParallelProjection(true);
        cam.setFrustum(1, 100, -10, 10, 10, -10);
        cam.setLocation(Vector3f.ZERO);
        cam.lookAtDirection(new Vector3f(0, 0, -1), Vector3f.UNIT_Y);
        plants = vegetation ? new com.jme3.scene.vegetation.VegetationInstancedNode(
                com.jme3.scene.vegetation.VegetationType.defaults("Demo vegetation", "Models/ProceduralPlant.j3o"),
                "Vegetation/Demo.j3v", 0, 0, 128)
                : clustered ? new com.jme3.scene.instancing.ClusteredInstancedNode("Spatial clusters")
                : new InstancedNode("Vegetation-like groups");
        Mesh[] meshes = {new Box(.3f, .3f, .3f), new Box(.2f, .4f, .2f)};
        if (managed) {
            for (Mesh mesh : meshes) {
                VertexBuffer indices = mesh.getBuffer(VertexBuffer.Type.Index);
                mesh.setLodLevels(new VertexBuffer[]{indices, indices});
            }
        }
        if (lightingBindings) {
            for (Mesh mesh : meshes) {
                java.nio.FloatBuffer uv = mesh.getFloatBuffer(VertexBuffer.Type.TexCoord).duplicate();
                java.nio.FloatBuffer copy = BufferUtils.createFloatBuffer(uv.capacity());
                uv.clear();
                copy.put(uv).flip();
                mesh.setBuffer(VertexBuffer.Type.TexCoord2, 2, copy);
            }
        }
        Material[] materials = new Material[2];
        for (int type = 0; type < 2; type++) {
            materials[type] = new Material(assetManager, pbr
                    ? "Common/MatDefs/Light/PBRLighting.j3md" : "Common/MatDefs/Misc/Unshaded.j3md");
            materials[type].setColor(pbr ? "BaseColor" : "Color", type == 0 ? ColorRGBA.Green : ColorRGBA.Orange);
            if (pbr) {
                materials[type].setFloat("Metallic", .1f);
                materials[type].setFloat("Roughness", .7f);
                if (lightingBindings) {
                    materials[type].setTexture(type == 0 ? "LightMap" : "GiStaticLightmap", lightmap(type));
                    materials[type].setBoolean("SeparateTexCoord", true);
                }
            }
            materials[type].setBoolean("UseInstancing", true);
        }
        for (int i = 0; i < TOTAL; i++) {
            Geometry source = new Geometry("Plant " + i, meshes[i % 2]);
            source.setMaterial(materials[i % 2]);
            source.setLocalTranslation(i < VISIBLE ? i % 16 - 7.5f : 200 + i % 200,
                    i < VISIBLE ? i / 16 - 7.5f : 0, -10);
            attachPlant(source);
            if (i == 0) {
                moved = source;
            }
        }
        plants.instance();
        rootNode.attachChild(plants);
        if (pbr) {
            com.jme3.light.DirectionalLight sun = new com.jme3.light.DirectionalLight();
            sun.setDirection(new Vector3f(-1, -2, -1).normalizeLocal());
            rootNode.addLight(sun);
            if (lightingBindings) {
                com.jme3.light.EnvironmentLight environment = new com.jme3.light.EnvironmentLight();
                Vector3f[] sh = new Vector3f[9];
                for (int i = 0; i < sh.length; i++) {
                    sh[i] = new Vector3f();
                }
                sh[0].set(.3f, .25f, .2f);
                environment.setShCoeffs(sh);
                java.util.ArrayList<ByteBuffer> faces = new java.util.ArrayList<>();
                for (int face = 0; face < 6; face++) {
                    ByteBuffer color = BufferUtils.createByteBuffer(4);
                    color.put(new byte[]{20, 24, 30, (byte) 255}).flip();
                    faces.add(color);
                }
                environment.setPrefilteredMap(new com.jme3.texture.TextureCubeMap(new Image(Image.Format.RGBA8,
                        1, 1, 0, faces, com.jme3.texture.image.ColorSpace.Linear)));
                environment.setNbMipMaps(1);
                environment.setReady(true);
                rootNode.addLight(environment);
            }
        }
        if (probeVolume) {
            // 第一步：临时由测试拥有烘焙，使用现有公共接口，不修改 GI 模块。
            getSceneServices().setEnabled(false);
            com.jme3.environment.gi.GiProbeVolume volume = new com.jme3.environment.gi.GiProbeVolume();
            volume.configure(new Vector3f(440, 32, 12), 3, 2, 2);
            volume.setLocalTranslation(-20, -16, -16);
            rootNode.attachChild(volume);
            rootNode.updateGeometricState();
            var quality = new com.jme3.environment.gi.GiSceneBaker.Settings();
            quality.sceneRevision = "instanced-node-probe-regression";
            quality.captureSize = 16;
            quality.radianceSamples = 64;
            quality.far = 500;
            probeStarted = System.nanoTime();
            probeBake = com.jme3.environment.gi.GiSceneBaker.start(renderManager, rootNode, volume,
                    quality, capture -> { }, () -> false, completed -> { });
        }
        gpu = new GpuScenePipeline(assetManager, rootNode);
        gpu.setEnabled(true);
        gpu.setMultiDrawIndirect(true);
        gpu.setLodThresholds();
        renderManager.setPipeline(viewPort, gpu);
    }

    private static com.jme3.texture.Texture2D lightmap(int type) {
        ByteBuffer data = BufferUtils.createByteBuffer(4 * 4 * 4);
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                data.put((byte) (40 + x * 30));
                data.put((byte) (50 + y * 20));
                data.put((byte) (type == 0 ? 90 : 30));
                data.put((byte) 255);
            }
        }
        data.flip();
        return new com.jme3.texture.Texture2D(new Image(Image.Format.RGBA8, 4, 4, data,
                com.jme3.texture.image.ColorSpace.Linear));
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (probeBake != null) {
            if (System.nanoTime() - probeStarted > 120_000_000_000L) {
                throw new AssertionError("Instance probe-volume bake timed out");
            }
            if (!probeBake.step(2_000_000L)) {
                return;
            }
            if (probeBake.getResult() == null) {
                throw new AssertionError("Instance probe-volume bake produced no data");
            }
            probeBake = null;
            // 第二步：恢复普通场景服务，让体积按现有 J3O 工作流自动绑定。
            getSceneServices().setEnabled(true);
            System.out.println("GPU_INSTANCED_NODE_PROBE_BAKE_PASS");
        }
        frame++;
        if (frame == 4 || frame == 10 || frame == 32) {
            gpu.setEnabled(false);
        } else if (frame == 6 || frame == 12) {
            gpu.setEnabled(true);
        } else if (frame == 8) {
            moved.setLocalTranslation(100, 0, -10);
        } else if (frame == 14) {
            added = new Geometry("New plant", moved.getMesh());
            added.setMaterial(moved.getMaterial());
            added.setLocalTranslation(-7.5f, -7.5f, -10);
            attachPlant(added);
            plants.instance();
        } else if (frame == 16) {
            added.removeFromParent();
        } else if (frame == 18) {
            VertexBuffer attribute = new VertexBuffer(VertexBuffer.Type.TexCoord8);
            attribute.setInstanced(true);
            attribute.setupData(VertexBuffer.Usage.Static, 1, VertexBuffer.Format.Float,
                    BufferUtils.createFloatBuffer(TOTAL));
            plants.getInstanceBatch(moved).setGlobalUserInstanceData(new VertexBuffer[]{attribute});
        } else if (frame == 20) {
            plants.getInstanceBatch(moved).setGlobalUserInstanceData(null);
        } else if (frame == 22) {
            InstancedGeometry.setInstanceCullingFunction((camera, geometry) -> true);
        } else if (frame == 24) {
            InstancedGeometry.setInstanceCullingFunction(predicate);
        } else if (frame == 26) {
            gpu.setEnabled(false);
            // Disable both capability routes accepted by GpuScenePipeline.supportsBackend().
            for (Caps cap : java.util.EnumSet.of(Caps.OpenGL43, Caps.ComputeShader)) {
                if (renderer.getCaps().remove(cap)) {
                    maskedCaps.add(cap);
                }
            }
            gpu.setEnabled(true);
        } else if (frame == 28) {
            renderer.getCaps().addAll(maskedCaps);
            maskedCaps.clear();
            gpu.setEnabled(true);
        } else if (frame == 30) {
            moved.getMaterial().setColor(pbr ? "BaseColor" : "Color", ColorRGBA.Cyan);
        } else if (frame == 34) {
            gpu.setEnabled(true);
            plants.removeFromParent();
        } else if (frame == 36) {
            plants = plants.clone(false);
            rootNode.attachChild(plants);
        } else if (frame == 38) {
            reload();
        } else if (frame == 40) {
            otherCamera = cam.clone();
            otherCamera.setLocation(new Vector3f(200, 0, 0));
            otherView = renderManager.createMainView("Other instance camera", otherCamera);
            otherOutput = new FrameBuffer(320, 320, 1);
            otherOutput.setDepthBuffer(Image.Format.Depth);
            otherOutput.setColorBuffer(Image.Format.RGBA8);
            otherView.setOutputFrameBuffer(otherOutput);
            otherView.setClearFlags(true, true, true);
            otherView.attachScene(rootNode);
            otherGpu = new GpuScenePipeline(assetManager, rootNode);
            otherGpu.setEnabled(true);
            renderManager.setPipeline(otherView, otherGpu);
        } else if (frame == 42) {
            gpu.setEnabled(false);
        } else if (frame == 44) {
            gpu.setEnabled(true);
            otherGpu.setEnabled(false);
        } else if (frame == 46) {
            otherGpu.setEnabled(true);
            ((Geometry) plants.getChild(1)).setLocalTranslation(200, 0, -10);
        } else if (frame == 48) {
            renderManager.removeMainView(otherView);
            otherOutput.dispose();
        } else if (frame == 50) {
            com.jme3.light.DirectionalLight sun = new com.jme3.light.DirectionalLight();
            sun.setDirection(new Vector3f(-1, -2, -1).normalizeLocal());
            rootNode.addLight(sun);
            plants.setShadowMode(com.jme3.renderer.queue.RenderQueue.ShadowMode.CastAndReceive);
            if (managed) {
                sun.setCastShadow(true);
                sun.getShadowSettings().setMapSize(256);
                sun.getShadowSettings().setCascadeCount(2);
                sun.getShadowSettings().setShadowDistance(50f);
                sun.getShadowSettings().setMeshCameraLod(Boolean.getBoolean("shadowMeshCameraLod"));
                sun.getShadowSettings().setLodBias(Float.parseFloat(System.getProperty("shadowLodBias", "0")));
                renderManager.getShadowManager(viewPort).setEnabled(true);
            } else {
                com.jme3.shadow.DirectionalLightShadowRenderer shadows =
                        new com.jme3.shadow.DirectionalLightShadowRenderer(assetManager, 256, 1);
                shadows.setLight(sun);
                viewPort.addProcessor(shadows);
            }
        } else if (frame == 51 && managed) {
            plants.getChild(2).move(.5f, 0, 0);
        } else if (frame == 53) {
            gpu.setEnabled(false);
            if (managed) {
                renderManager.getShadowManager(viewPort).setIndirectDrawingEnabled(false);
            }
        }
    }

    private void attachPlant(Geometry source) {
        if (plants instanceof com.jme3.scene.vegetation.VegetationInstancedNode) {
            ((com.jme3.scene.vegetation.VegetationInstancedNode) plants).addInstance(source);
        } else {
            plants.attachChild(source);
        }
    }

    private void reload() {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            new BinaryExporter().save(plants, bytes);
            BinaryImporter importer = new BinaryImporter();
            importer.setAssetManager(assetManager);
            InstancedNode restored = (InstancedNode) importer.load(bytes.toByteArray());
            plants.removeFromParent();
            plants = restored;
            rootNode.attachChild(plants);
        } catch (java.io.IOException failure) {
            throw new AssertionError("InstancedNode round trip failed", failure);
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (probeBake != null) {
            return;
        }
        if (probeVolume && frame >= 10 && (getSceneServices().getGiStreamer() == null
                || getSceneServices().getGiStreamer().getResidentCount() == 0)) {
            throw new AssertionError("Probe fixture never activated automatic volume residency/bindings");
        }
        if (plants instanceof com.jme3.scene.instancing.ClusteredInstancedNode) {
            com.jme3.scene.instancing.ClusteredInstancedNode clusters = (com.jme3.scene.instancing.ClusteredInstancedNode) plants;
            if (frame == 5) {
                clusterRebuilds = clusters.getHierarchyRebuildCount();
                if (clusterRebuilds == 0) {
                    throw new AssertionError("Legacy viewport did not prepare spatial clusters");
                }
            } else if (frame >= 6 && frame <= 9 && clusters.getHierarchyRebuildCount() != clusterRebuilds) {
                throw new AssertionError("CPU spatial hierarchy rebuilt while GPU Scene owned all packets");
            }
        }
        if (frame == 3) {
            reference = capture();
            legacyVisible = plants.getInstanceBatch(moved).getNumVisibleInstances();
        }
        if ((frame == 3 || frame == 6 || frame == 8 || frame == 20 || frame == 38)
                && !gpu.handlesSceneQueue(plants)) {
            throw new AssertionError("GPU-owned InstancedNode still requires per-source CPU traversal");
        }
        if (frame == 4 || frame == 6 || frame == 10 || frame == 12 || frame == 18
                || frame == 20 || frame == 24 || frame == 26 || frame == 28 || frame == 32
                || frame == 36 || frame == 38) {
            compare();
        }
        if (frame == 8) {
            if (plants.getInstanceBatch(moved).getNumVisibleInstances() != legacyVisible) {
                throw new AssertionError("CPU filtering ran on a GPU-owned instance group");
            }
            reference = capture();
        } else if (frame == 30) {
            reference = capture();
        }
        if (frame == 12) {
            registrations = gpu.getFullRegistrationCount();
        }
        if (frame == 20 && registrations != gpu.getFullRegistrationCount()) {
            throw new AssertionError("Editing instances rebuilt the complete scene");
        }
        if (frame == 3 || frame == 6 || frame == 8 || frame == 12 || frame == 14 || frame == 16
                || frame == 18 || frame == 20 || frame == 22 || frame == 24 || frame == 28
                || frame == 30 || frame == 34 || frame == 36 || frame == 38) {
            int expected = frame == 22 || frame == 34 ? 0 : frame == 18 ? VISIBLE / 2
                    : frame < 8 || frame == 14 ? VISIBLE : VISIBLE - 1;
            int actual = gpu.readVisibleCount();
            if (actual != expected) {
                throw new AssertionError("GPU visible frame=" + frame + " actual=" + actual + " expected=" + expected);
            }
            int count = frame == 22 || frame == 34 ? 0 : frame == 18 ? TOTAL / 2
                    : frame == 14 ? TOTAL + 1 : TOTAL;
            if (gpu.getInstanceCount() != count) {
                throw new AssertionError("GPU registered frame=" + frame + " count=" + gpu.getInstanceCount());
            }
            System.out.println("GPU_INSTANCED_NODE_FRAME " + frame + " inputs=" + count + " visible=" + actual);
        }
        if (frame == 40 || frame == 42 || frame == 44 || frame == 46) {
            if (gpu.isEnabled() && gpu.readVisibleCount() != cpuVisible(cam)) {
                throw new AssertionError("Main camera GPU visibility is not independent");
            }
            if (otherGpu.isEnabled() && otherGpu.readVisibleCount() != cpuVisible(otherCamera)) {
                throw new AssertionError("Second camera GPU visibility is not independent");
            }
            if (frame == 42 || frame == 44) {
                compare();
            }
            if (frame == 44 && legacyVisibleCount() != TOTAL) {
                throw new AssertionError("Second viewport did not restore resident instance slots");
            }
            System.out.println("GPU_INSTANCED_NODE_MULTIVIEW frame=" + frame + " main="
                    + cpuVisible(cam) + " second=" + cpuVisible(otherCamera));
        }
        if (frame == 51) {
            if (managed) {
                int indirect = manager.getShadowManager(viewPort).getIndirectCasterCount();
                if (indirect == 0) {
                    throw new AssertionError("Managed shadows did not use indirect instance packets");
                }
                System.out.println("GPU_INSTANCED_SHADOW_PACKETS " + indirect);
            } else if (legacyVisibleCount() != TOTAL) {
                throw new AssertionError("Shadow processor viewport did not prepare legacy instance data");
            }
            reference = capture();
        }
        if (frame == 53) {
            compare();
            System.out.println("GPU_INSTANCED_NODE_PASS types=2 instances=" + TOTAL + " pbr=" + pbr + " clustered=" + clustered + " vegetation=" + vegetation + " lightingBindings=" + lightingBindings + " probeVolume=" + probeVolume);
            stop();
        }
    }

    private int legacyVisibleCount() {
        int count = 0;
        for (com.jme3.scene.Spatial child : plants.getChildren()) {
            if (child instanceof InstancedGeometry) {
                count += ((InstancedGeometry) child).getNumVisibleInstances();
            }
        }
        return count;
    }

    private int cpuVisible(Camera camera) {
        int count = 0;
        int state = camera.getPlaneState();
        for (com.jme3.scene.Spatial child : plants.getChildren()) {
            if (child instanceof Geometry && !(child instanceof InstancedGeometry)) {
                camera.setPlaneState(0);
                if (camera.contains(child.getWorldBound()) != Camera.FrustumIntersect.Outside) {
                    count++;
                }
            }
        }
        camera.setPlaneState(state);
        return count;
    }

    private ByteBuffer capture() {
        ByteBuffer bytes = BufferUtils.createByteBuffer(cam.getWidth() * cam.getHeight() * 4);
        renderer.readFrameBufferWithFormat(null, bytes, Image.Format.RGBA8);
        return bytes;
    }

    private void compare() {
        ByteBuffer actual = capture();
        int changed = 0;
        int worst = 0;
        for (int i = 0; i < actual.capacity(); i += 4) {
            boolean different = false;
            for (int channel = 0; channel < 3; channel++) {
                int error = Math.abs((actual.get(i + channel) & 255) - (reference.get(i + channel) & 255));
                worst = Math.max(worst, error);
                different |= error > 2;
            }
            if (different) {
                changed++;
            }
        }
        BufferUtils.destroyDirectBuffer(actual);
        if (changed > 8) {
            throw new AssertionError("GPU/legacy image mismatch frame=" + frame + " pixels=" + changed + " worst=" + worst);
        }
        System.out.println("GPU_INSTANCED_NODE_IMAGE frame=" + frame + " changed=" + changed + " worst=" + worst);
    }

    @Override
    public void handleError(String message, Throwable error) {
        InstancedGeometry.setInstanceCullingFunction(predicate);
        error.printStackTrace();
        System.exit(1);
    }
}
