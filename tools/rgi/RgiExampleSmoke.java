/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3tools.rgi;

import com.jme3.app.SimpleApplication;
import com.jme3.app.state.AbstractAppState;
import com.jme3.math.FastMath;
import com.jme3.profile.AppProfiler;
import com.jme3.profile.AppStep;
import com.jme3.profile.SpStep;
import com.jme3.profile.VpStep;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.queue.RenderQueue.Bucket;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.system.JmeSystem;
import com.jme3.system.Timer;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Finite offscreen smoke/capture runner for existing no-argument SimpleApplication
 * examples. This invokes the example constructor and normal application lifecycle,
 * not its main method. Main-only settings, user input, audio, window presentation,
 * and network/external-file workflows require separate adapters and acceptance.
 * A successful exit is not an image-parity or performance verdict. Do not include
 * readback timings in FPS measurements. Both backends use the same fixed timer,
 * random seed and explicit linear RGBA8/Depth24 target; this is a scoped output
 * comparison, not default-window acceptance. An example replacing this profiler,
 * stopping early or failing initialization must not be reported as passed.
 * Optional {@code -Drgi.example.morphSweep=true} sets nonzero morph weights on
 * scene geometries before spatial updates, varying them between captures. It
 * defaults to false to preserve each example's normal behavior. This validates
 * runtime morph updates, not keyboard input; require changing captured images
 * as well as backend parity when using this option.
 * {@code -Drgi.example.tessellationSweep=true} changes the existing tessTest
 * material at the two capture boundaries. It requires three distinct nonblank
 * wireframe densities. Leave it off for the unmodified example run.
 * {@code -Drgi.example.awaitReadyProbes=true} waits for existing LightProbes to
 * become ready, then warms60frames before capture. Defaultfalse preserves fixed
 * frame capture. The image labels remain60/120/180; actual frames are logged.
 * Use only for static fixtures with asynchronous probe generation.
 * {@code -Drgi.example.awaitTerrainGrid=true} instead aligns the capture clock
 * to the four serialized visible tiles and active colliders in
 * TerrainGridSerializationTest. The default leaves the original capture clock
 * active. Compile this tool with jme3-terrain and jme3-jbullet on the examples
 * classpath. Use only one gate per run. Override
 * {@code rgi.example.timeoutSeconds} (default60) for slow loading diagnostics.
 * {@code -Drgi.example.captureWithAppState=true} uses render/postRender hooks
 * for examples that install their own profiler. It captures before later
 * postRender callbacks and does not support spatial-update sweeps. The
 * default profiler hook captures after all application states.
 * {@code -Drgi.example.hideGui=true} hides the GUI root in a separate scene-only
 * diagnostic. Defaultfalse keeps the original capture, including live timing HUDs.
 * A scene-only match does not certify GUI rendering or the original whole image.
 *
 * <pre>{@code
 * // 第一步：使用包含 examples 和 Vulkan 依赖的 classpath 编译本工具。
 * // javac --release 17 -cp <classpath> -d build/example-smoke tools/rgi/RgiExampleSmoke.java
 * // 第二步：分别运行同一个既有案例；每个进程只能运行一个后端。
 * // java -cp build/example-smoke;<classpath> jme3tools.rgi.RgiExampleSmoke
 * //      opengl jme3test.model.shape.TestCustomMesh build/example-smoke/gl
 * // java -cp build/example-smoke;<classpath> jme3tools.rgi.RgiExampleSmoke
 * //      vulkan jme3test.model.shape.TestCustomMesh build/example-smoke/vk
 * // 第三步：比较两个目录中的 frame-60/120/180.rgba；差异必须保留并定位。
 * // 对序列化网格案例，两端均添加 -Drgi.example.awaitTerrainGrid=true，
 * // 以四个可见地块和碰撞体全部就绪为起点，比较相同模拟帧。
 * // 第四步：案例自行安装性能分析器时，两端均添加 -Drgi.example.captureWithAppState=true。
 * // 第五步：另行验证交互、默认输出和预热后的性能，本工具不代替这些验收。
 * }</pre>
 * No keyboard controls. Renderer calls/readbacks occur on the application thread;
 * the launcher waits at most60seconds and then requests shutdown. Requires the
 * same assets/native dependencies as the selected example. No SDK is launched.
 */
public final class RgiExampleSmoke implements AppProfiler {
    private final SimpleApplication app;
    private final Path output;
    private final CompletableFuture<Void> finished = new CompletableFuture<>();
    private FrameBuffer target;
    private Timer configuredTimer;
    private int frame;
    private int previousWirePixels;
    private int probeCaptureStart = -1;
    private final boolean awaitTerrainGrid = Boolean.getBoolean("rgi.example.awaitTerrainGrid");
    private int terrainReadyFrame = -1;

    private RgiExampleSmoke(SimpleApplication app, Path output) {
        this.app = app;
        this.output = output;
        if (awaitTerrainGrid && Boolean.getBoolean("rgi.example.awaitReadyProbes")) {
            throw new IllegalArgumentException("Select only one asynchronous capture gate");
        }
    }

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 3 || !(arguments[0].equals("opengl") || arguments[0].equals("vulkan"))) {
            throw new IllegalArgumentException("Expected: opengl|vulkan exampleClass outputDirectory");
        }
        FastMath.rand.setSeed(12345);
        SimpleApplication app = Class.forName(arguments[1]).asSubclass(SimpleApplication.class)
                .getConstructor().newInstance();
        Path output = Path.of(arguments[2]);
        Files.createDirectories(output);
        RgiExampleSmoke runner = new RgiExampleSmoke(app, output);
        JmeSystem.setErrorMessageHandler(message -> {
            System.err.println("EXAMPLE_SMOKE_ERROR " + message);
            runner.finished.completeExceptionally(new IllegalStateException(message));
        });
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL45);
        if (arguments[0].equals("vulkan")) {
            settings.setCustomRenderer(Class.forName("com.jme3.renderer.vulkan.VulkanOffscreenContext")
                    .asSubclass(JmeContext.class));
        }
        settings.setAudioRenderer(null);
        settings.setResolution(320, 240);
        settings.setVSync(false);
        settings.setFrameRate(-1);
        settings.setGammaCorrection(true);
        settings.setSamples(0);
        settings.setDepthBits(24);
        settings.setStencilBits(0);
        settings.setRgiBypass(true);
        settings.setGpuSceneEnabled(true);
        settings.setGpuSceneBindlessEnabled(false);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setPauseOnLostFocus(false);
        app.setDisplayFps(false);
        app.setDisplayStatView(false);
        app.setTimer(new Timer() {
            private long ticks;

            @Override
            public long getTime() {
                return ticks;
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
                ticks++;
            }

            @Override
            public void reset() {
                ticks = 0;
            }
        });
        if (Boolean.getBoolean("rgi.example.captureWithAppState")) {
            if (Boolean.getBoolean("rgi.example.morphSweep")
                    || Boolean.getBoolean("rgi.example.tessellationSweep")) {
                throw new IllegalArgumentException("Spatial sweeps require the default profiler hook");
            }
            // Leave profiler ownership with the example, including when it toggles the HUD.
            app.getStateManager().attach(new AbstractAppState() {
                @Override
                public void render(RenderManager manager) {
                    runner.appStep(AppStep.RenderFrame);
                }

                @Override
                public void postRender() {
                    runner.appStep(AppStep.EndFrame);
                }
            });
        } else {
            app.setAppProfiler(runner);
        }
        runner.configuredTimer = app.getTimer();
        try {
            app.start(JmeContext.Type.OffscreenSurface);
            runner.finished.get(Long.getLong("rgi.example.timeoutSeconds", 60), TimeUnit.SECONDS);
        } finally {
            app.stop(true);
        }
        if (app.getContext().isCreated()) {
            throw new AssertionError("Application context did not close");
        }
        System.out.println("EXAMPLE_SMOKE_OK backend=" + arguments[0] + " example=" + arguments[1]
                + " captures=3 frames=" + runner.frame + " imageParity=unchecked performance=unchecked mainMethod=notInvoked");
    }

    @Override
    public void appStep(AppStep step) {
        if (finished.isDone()) {
            return;
        }
        try {
            if (step == AppStep.SpatialUpdate && Boolean.getBoolean("rgi.example.tessellationSweep")
                    && (frame == 60 || frame == 120)) {
                com.jme3.scene.Geometry patch = (com.jme3.scene.Geometry) app.getRootNode().getChild("tessTest");
                patch.getMaterial().setInt("TessellationFactor", frame == 60 ? 9 : 3);
            }
            if (step == AppStep.SpatialUpdate && Boolean.getBoolean("rgi.example.morphSweep")) {
                app.getRootNode().depthFirstTraversal(spatial -> {
                    if (spatial instanceof com.jme3.scene.Geometry) {
                        com.jme3.scene.Geometry geometry = (com.jme3.scene.Geometry) spatial;
                        int count = geometry.getMesh().getMorphTargets().length;
                        if (count > 0) {
                            float[] weights = new float[count];
                            weights[frame / 60 % count] = frame < 60 ? 0.2f : frame < 120 ? 0.5f : 0.8f;
                            geometry.setMorphState(weights);
                        }
                    }
                });
            }
            if (step == AppStep.RenderFrame && target == null) {
                if (Boolean.getBoolean("rgi.example.hideGui")) {
                    app.getGuiNode().setCullHint(com.jme3.scene.Spatial.CullHint.Always);
                    System.out.println("EXAMPLE_SMOKE_GUI hidden=true");
                }
                System.out.println("EXAMPLE_SMOKE_BACKEND context=" + app.getContext().getClass().getName()
                        + " renderer=" + app.getRenderer().getClass().getName());
                System.out.println("EXAMPLE_SMOKE_TIMER class=" + app.getTimer().getClass().getName()
                        + " configuredFixedTimer=" + (app.getTimer() == configuredTimer));
                target = new FrameBuffer(320, 240, 1);
                target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
                target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth24));
                target.setSrgb(false);
                app.getRenderer().setMainFrameBufferOverride(target);
                app.getContext().setAutoFlushFrames(false);
            }
            if (step == AppStep.EndFrame) {
                frame++;
                int captureFrame = frame;
                if (awaitTerrainGrid) {
                    if (terrainReadyFrame < 0) {
                        if (terrainGridReady()) {
                            if (app.getCamera().getLocation().y != 256f) {
                                throw new AssertionError("Player moved before terrain collision was ready");
                            }
                            terrainReadyFrame = frame;
                            System.out.println("EXAMPLE_SMOKE_TERRAIN_READY frame=" + frame
                                    + " camera=" + app.getCamera().getLocation());
                        }
                        return;
                    }
                    captureFrame = frame - terrainReadyFrame;
                } else if (Boolean.getBoolean("rgi.example.awaitReadyProbes")) {
                    if (probeCaptureStart < 0 && frame % 30 == 0) {
                        long[] status = probeStatus();
                        if (status[0] > 0 && status[0] == status[1]) {
                            probeCaptureStart = frame + 60;
                            System.out.println("EXAMPLE_SMOKE_PROBES_READY frame=" + frame);
                        }
                    }
                    if (probeCaptureStart < 0 || frame < probeCaptureStart) {
                        return;
                    }
                    captureFrame = frame - probeCaptureStart + 60;
                }
                if (captureFrame % 60 == 0) {
                    if (app instanceof SimpleApplication) {
                        java.util.Set<com.jme3.light.LightProbe> probes = java.util.Collections.newSetFromMap(
                                new java.util.IdentityHashMap<>());
                        ((SimpleApplication) app).getRootNode().depthFirstTraversal(spatial -> {
                            for (com.jme3.light.Light light : spatial.getLocalLightList()) {
                                if (light instanceof com.jme3.light.LightProbe) {
                                    probes.add((com.jme3.light.LightProbe) light);
                                }
                            }
                        });
                        System.out.println("EXAMPLE_SMOKE_PROBES frame=" + frame + " total=" + probes.size()
                                + " ready=" + probes.stream().filter(com.jme3.light.LightProbe::isReady).count());
                    }
                    ByteBuffer pixels = BufferUtils.createByteBuffer(320 * 240 * 4);
                    app.getRenderer().readFrameBufferWithFormat(target, pixels, Image.Format.RGBA8);
                    byte[] data = new byte[pixels.capacity()];
                    pixels.clear();
                    pixels.get(data);
                    Files.write(output.resolve("frame-" + captureFrame + ".rgba"), data);
                    if (awaitTerrainGrid) {
                        if (!terrainGridReady()) {
                            throw new AssertionError("Lost a visible terrain collider during the capture");
                        }
                        if (app.getCamera().getLocation().y >= 256f) {
                            throw new AssertionError("Player did not start falling after the tiles attached");
                        }
                        System.out.println("EXAMPLE_SMOKE_TERRAIN_CAPTURE camera=" + app.getCamera().getLocation());
                    }
                    if (Boolean.getBoolean("rgi.example.tessellationSweep")) {
                        int wirePixels = 0;
                        for (int i = 0; i < data.length; i += 4) {
                            if ((data[i] & 255) > 200 && (data[i + 1] & 255) < 32 && (data[i + 2] & 255) > 200) {
                                wirePixels++;
                            }
                        }
                        System.out.println("TESSELLATION_CAPTURE frame=" + frame + " wirePixels=" + wirePixels);
                        if (wirePixels == 0 || (frame == 120 && wirePixels <= previousWirePixels)
                                || (frame == 180 && wirePixels >= previousWirePixels)) {
                            throw new AssertionError("Patch wireframe did not respond to tessellation factor");
                        }
                        previousWirePixels = wirePixels;
                    }
                    System.out.println("EXAMPLE_SMOKE_CAPTURE label=" + captureFrame + " actualFrame=" + frame);
                }
                if (captureFrame == 180) {
                    finished.complete(null);
                    app.stop();
                }
            }
        } catch (Exception | AssertionError failure) {
            finished.completeExceptionally(failure);
            app.stop();
        }
    }

    private boolean terrainGridReady() {
        if (app.getRootNode().getQuantity() != 1
                || !(app.getRootNode().getChild(0) instanceof com.jme3.terrain.geomipmap.TerrainGrid grid)) {
            throw new AssertionError("Expected the TerrainGridSerializationTest scene");
        }
        if (grid.getQuantity() != 4) {
            return false;
        }
        int quadrants = 0;
        for (com.jme3.scene.Spatial tile : grid.getChildren()) {
            if (!(tile instanceof com.jme3.terrain.geomipmap.TerrainQuad quad) || tile.getKey() == null) {
                throw new AssertionError("Expected serialized visible terrain tiles, not empty fallback tiles");
            }
            com.jme3.bullet.control.RigidBodyControl body = tile.getControl(com.jme3.bullet.control.RigidBodyControl.class);
            if (body == null || body.getPhysicsSpace() == null) {
                throw new AssertionError("Missing terrain collider on " + tile.getKey());
            }
            quadrants |= 1 << quad.getQuadrant();
        }
        return quadrants == 0b11110;
    }

    private long[] probeStatus() {
        java.util.Set<com.jme3.light.LightProbe> probes = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<>());
        app.getRootNode().depthFirstTraversal(spatial -> {
            for (com.jme3.light.Light light : spatial.getLocalLightList()) {
                if (light instanceof com.jme3.light.LightProbe) {
                    probes.add((com.jme3.light.LightProbe) light);
                }
            }
        });
        return new long[]{probes.size(), probes.stream().filter(com.jme3.light.LightProbe::isReady).count()};
    }

    @Override
    public void appSubStep(String... additionalInfo) {
    }

    @Override
    public void vpStep(VpStep step, ViewPort viewport, Bucket bucket) {
    }

    @Override
    public void spStep(SpStep step, String... additionalInfo) {
    }
}
