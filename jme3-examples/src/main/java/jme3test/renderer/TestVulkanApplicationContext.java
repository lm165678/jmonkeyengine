/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.scene.Geometry;
import com.jme3.scene.instancing.InstancedNode;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image.Format;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Runs a normal SimpleApplication using either the native Vulkan offscreen
 * context or OpenGL4.3. Vulkan does not create an auxiliary OpenGL context.
 * Requires the optional Vulkan module/driver/compiler at runtime; there is no
 * fallback. No controls. Automatic scene services remain installed and enabled.
 * This finite correctness diagnostic is not an FPS benchmark or an acceptance
 * of display presentation, HDR output or RGIThread mode.
 *
 * <pre>{@code
 * // 第一步：用相同 examples runtimeClasspath 分别启动两个后端，不启动 SDK。
 * java -cp <runtime-classpath> jme3test.renderer.TestVulkanApplicationContext --opengl
 * java -cp <runtime-classpath> jme3test.renderer.TestVulkanApplicationContext --vulkan
 * // 第二步：比较 build/rgi-application-context 下两个目录同名的 .rgba 文件。
 * //         所有文件必须逐字节相同；不能只比较最后一帧。
 * python tools/rgi/compare-application-context.py build/rgi-application-context
 * // 第三步：测试自动经历三个 resize，并验证主目标覆盖/恢复和动态实例矩阵。
 * //         实际应用用 settings.setCustomRenderer(VulkanOffscreenContext.class)。
 * // 第四步：app.stop(true) 等待资源退出；切换后端需要重新创建应用。
 * }</pre>
 * Each of four sizes produces three RGBA8 frames with fixed time input, in renderer
 * readback row order. GPU Scene defaults on with an active-path assertion; set
 * rgi.context.gpuScene=false to also verify ordinary InstancedNode submission.
 * rgi.context.output changes the output root. rgi.context.dumpInputs records CPU
 * transforms and GPU buffers for diagnostics, outside timing measurements.
 * diagnosticNoShadows/diagnosticOrdinary under the same prefix isolate features;
 * those configurations do not replace the default acceptance. All mutations/readbacks happen on
 * the application callback thread; the calling thread only waits for completion.
 */
public final class TestVulkanApplicationContext extends SimpleApplication {
    private static final int[][] SIZES = {{160, 112}, {192, 128}, {128, 96}, {160, 112}};
    private final CompletableFuture<Void> finished = new CompletableFuture<>();
    private final boolean vulkan;
    private final Path output;
    private final Geometry[] moving = new Geometry[8];
    private volatile Throwable reportedFailure;
    private int frame;
    private int phase;
    private int pendingWidth = SIZES[0][0];
    private int pendingHeight = SIZES[0][1];

    private TestVulkanApplicationContext(boolean vulkan) {
        this.vulkan = vulkan;
        output = Path.of(System.getProperty("rgi.context.output", "build/rgi-application-context"), vulkan ? "vulkan" : "opengl");
        setTimer(new com.jme3.system.Timer() {
            @Override
            public long getTime() {
                return frame;
            }

            @Override
            public long getResolution() {
                return 60;
            }

            @Override
            public float getFrameRate() {
                return 60;
            }

            @Override
            public float getTimePerFrame() {
                return 1f / 60;
            }

            @Override
            public void update() {
            }

            @Override
            public void reset() {
            }
        });
    }

    public static void main(String[] args) throws Exception {
        boolean vulkan = args.length == 1 && args[0].equals("--vulkan");
        if (!vulkan && !(args.length == 1 && args[0].equals("--opengl"))) {
            throw new IllegalArgumentException("Specify --vulkan or --opengl");
        }
        TestVulkanApplicationContext app = new TestVulkanApplicationContext(vulkan);
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        if (vulkan) {
            settings.setCustomRenderer(Class.forName("com.jme3.renderer.vulkan.VulkanOffscreenContext").asSubclass(JmeContext.class));
        }
        settings.setAudioRenderer(null);
        settings.setResolution(SIZES[0][0], SIZES[0][1]);
        settings.setRgiBypass(true);
        settings.setVSync(false);
        settings.setFrameRate(-1);
        settings.setSamples(0);
        settings.setDepthBits(24);
        settings.setStencilBits(0);
        settings.setGammaCorrection(true);
        settings.setGpuSceneEnabled(Boolean.parseBoolean(System.getProperty("rgi.context.gpuScene", "true")));
        settings.setGpuSceneBindlessEnabled(false);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setPauseOnLostFocus(false);
        try {
            app.start(JmeContext.Type.OffscreenSurface);
            app.finished.get(30, TimeUnit.SECONDS);
        } finally {
            app.stop(true);
        }
        if (app.getContext().isCreated()) {
            throw new AssertionError("Context remained created after stop");
        }
        if (app.reportedFailure != null) {
            throw new AssertionError("Application or cleanup failed", app.reportedFailure);
        }
        System.out.println("RGI_APPLICATION_CONTEXT_OK backend=" + (vulkan ? "vulkan" : "opengl")
                + " frames=12 resizes=3 sceneServices=true destroyed=true");
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        flyCam.setEnabled(false);
        context.setAutoFlushFrames(false);
        cam.setFrustumPerspective(50, (float) pendingWidth / pendingHeight, .1f, 100);
        cam.setLocation(new Vector3f(0, 1, 7));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        viewPort.setBackgroundColor(new ColorRGBA(.02f, .03f, .04f, 1));
        rootNode.addLight(new AmbientLight(new ColorRGBA(.12f, .12f, .12f, 1)));
        DirectionalLight sun = new DirectionalLight(new Vector3f(-1, -2, -1).normalizeLocal(), ColorRGBA.White);
        if (Boolean.getBoolean("rgi.context.diagnosticNoShadows")) {
            sun.setCastShadow(false);
            System.out.println("RGI_CONTEXT_DIAGNOSTIC_NO_SHADOWS acceptance=false");
        }
        rootNode.addLight(sun);
        Box mesh = new Box(.3f, .35f, .3f);
        for (int model = 0; model < 2; model++) {
            boolean pbr = model == 0;
            Material material = new Material(assetManager, pbr
                    ? "Common/MatDefs/Light/PBRLighting.j3md" : "Common/MatDefs/Light/Lighting.j3md");
            ColorRGBA color = pbr ? new ColorRGBA(.6f, .2f, .15f, 1) : new ColorRGBA(.15f, .6f, .25f, 1);
            if (pbr) {
                material.setColor("BaseColor", color);
                material.setFloat("Metallic", .1f);
                material.setFloat("Roughness", .65f);
            } else {
                material.setBoolean("UseMaterialColors", true);
                material.setColor("Diffuse", color);
                material.setColor("Ambient", color);
                material.setColor("Specular", ColorRGBA.White);
                material.setFloat("Shininess", 16);
            }
            Geometry ordinary = new Geometry("Ordinary " + model, mesh);
            ordinary.setMaterial(material);
            ordinary.setLocalTranslation(model * 1.5f - .75f, .9f, -.3f);
            rootNode.attachChild(ordinary);
            Material instanced = material.clone();
            boolean ordinaryDiagnostic = Boolean.getBoolean("rgi.context.diagnosticOrdinary");
            instanced.setBoolean("UseInstancing", !ordinaryDiagnostic);
            InstancedNode group = new InstancedNode("Instances " + model);
            for (int i = 0; i < 4; i++) {
                Geometry item = new Geometry("Instance " + i, mesh);
                item.setMaterial(instanced);
                moving[model * 4 + i] = item;
                group.attachChild(item);
            }
            if (!ordinaryDiagnostic) {
                group.instance();
            }
            rootNode.attachChild(group);
        }
        try {
            Files.createDirectories(output);
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
        System.out.println("RGI_APPLICATION_CONTEXT backend=" + renderer.getClass().getName()
                + " context=" + context.getClass().getName() + " thread=" + Thread.currentThread().getName());
    }

    @Override
    public void simpleUpdate(float tpf) {
        for (int i = 0; i < moving.length; i++) {
            moving[i].setLocalTranslation((i % 4 - 1.5f) * .85f + frame * .025f,
                    i / 4 * -.8f, (i % 3) * -.35f);
            moving[i].setLocalRotation(new Quaternion().fromAngles(0, frame * .15f, 0));
            moving[i].setLocalScale(1 + .03f * frame);
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (cam.getWidth() != pendingWidth || cam.getHeight() != pendingHeight || finished.isDone()) {
            return;
        }
        try {
            if (Boolean.getBoolean("rgi.context.dumpInputs")) {
                StringBuilder inputs = new StringBuilder(cam.getViewProjectionMatrix().toString());
                rootNode.depthFirstTraversal(spatial -> {
                    if (spatial instanceof Geometry) {
                        inputs.append('\n').append(spatial.getName()).append('\n').append(((Geometry) spatial).getWorldMatrix());
                        if (spatial instanceof com.jme3.scene.instancing.InstancedGeometry) {
                            for (com.jme3.scene.VertexBuffer buffer : ((com.jme3.scene.instancing.InstancedGeometry) spatial).getAllInstanceData()) {
                                java.nio.FloatBuffer data = (java.nio.FloatBuffer) buffer.getData();
                                for (int i = 0; i < data.limit(); i++) {
                                    inputs.append(' ').append(Float.floatToIntBits(data.get(i)));
                                }
                            }
                        }
                    }
                });
                Files.writeString(output.resolve("inputs-" + frame + ".txt"), inputs.toString());
            }
            if (settings.isGpuSceneEnabled()) {
                com.jme3.renderer.pipeline.OpaquePipeline pipeline = manager.getPipeline(viewPort);
                if (!(pipeline instanceof com.jme3.renderer.gpuscene.GpuScenePipeline)
                        || !((com.jme3.renderer.gpuscene.GpuScenePipeline) pipeline).isActive()) {
                    throw new AssertionError("Requested GPU Scene is not active");
                }
                if (Boolean.getBoolean("rgi.context.dumpInputs")) {
                    dumpGpuScene(pipeline);
                }
            }
            if (frame % 3 == 1) {
                checkMainOverride();
            }
            ByteBuffer pixels = BufferUtils.createByteBuffer(pendingWidth * pendingHeight * 4);
            renderer.readFrameBufferWithFormat(null, pixels, Format.RGBA8);
            byte[] data = new byte[pixels.capacity()];
            pixels.clear();
            pixels.get(data);
            int coverage = 0;
            for (int i = 0; i < data.length; i += 4) {
                if ((data[i] & 255) > 40 || (data[i + 1] & 255) > 40 || (data[i + 2] & 255) > 40) {
                    coverage++;
                }
            }
            if (coverage < 300) {
                throw new AssertionError("Default target has insufficient scene coverage: " + coverage);
            }
            Files.write(output.resolve("frame-" + frame + "-" + pendingWidth + "x" + pendingHeight + ".rgba"), data);
            System.out.println("RGI_APPLICATION_FRAME backend=" + (vulkan ? "vulkan" : "opengl") + " frame=" + frame + " coverage=" + coverage);
            frame++;
            if (frame % 3 == 0) {
                phase++;
                if (phase == SIZES.length) {
                    finished.complete(null);
                    stop();
                } else {
                    pendingWidth = SIZES[phase][0];
                    pendingHeight = SIZES[phase][1];
                    settings.setResolution(pendingWidth, pendingHeight);
                    restart();
                }
            }
        } catch (Exception failure) {
            throw new IllegalStateException("Application capture failed", failure);
        }
    }

    private void checkMainOverride() {
        FrameBuffer target = new FrameBuffer(8, 8, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Format.RGBA8));
        renderer.setMainFrameBufferOverride(target);
        renderer.setFrameBuffer(null);
        renderer.setViewPort(0, 0, 8, 8);
        renderer.setBackgroundColor(ColorRGBA.Magenta);
        renderer.clearBuffers(true, false, false);
        ByteBuffer sample = BufferUtils.createByteBuffer(8 * 8 * 4);
        renderer.readFrameBufferWithFormat(null, sample, Format.RGBA8);
        for (int i = 0; i < sample.capacity(); i += 4) {
            if ((sample.get(i) & 255) != 255 || sample.get(i + 1) != 0 || (sample.get(i + 2) & 255) != 255) {
                throw new AssertionError("Main framebuffer override not applied");
            }
        }
        renderer.setMainFrameBufferOverride(null);
        renderer.setFrameBuffer(null);
        renderer.setViewPort(0, 0, pendingWidth, pendingHeight);
        renderer.deleteFrameBuffer(target);
    }

    private void dumpGpuScene(Object pipeline) throws ReflectiveOperationException, java.io.IOException {
        // Diagnostic inspection only; production applications must use public pipeline APIs.
        java.lang.reflect.Field batchesField = pipeline.getClass().getDeclaredField("batches");
        batchesField.setAccessible(true);
        int index = 0;
        for (Object batch : (java.util.List<?>) batchesField.get(pipeline)) {
            for (String name : new String[]{"data", "visible", "updates", "commands", "compacted"}) {
                java.lang.reflect.Field field = batch.getClass().getDeclaredField(name);
                field.setAccessible(true);
                com.jme3.shader.bufferobject.BufferObject buffer = (com.jme3.shader.bufferobject.BufferObject) field.get(batch);
                if (buffer.getDataSize() == 0) {
                    continue;
                }
                ByteBuffer data = BufferUtils.createByteBuffer(buffer.getDataSize());
                renderer.readBufferData(buffer, 0, data);
                byte[] bytes = new byte[data.capacity()];
                data.clear();
                data.get(bytes);
                Files.write(output.resolve("gpu-" + frame + "-" + index + "-" + name + ".bin"), bytes);
            }
            index++;
        }
    }

    @Override
    public void handleError(String message, Throwable failure) {
        reportedFailure = failure;
        failure.printStackTrace();
        finished.completeExceptionally(failure);
        stop();
    }
}
