/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.post;

import com.jme3.app.SimpleApplication;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.ActionListener;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Vector3f;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.filters.ToneMapFilter;
import com.jme3.post.filters.UpscalingPass;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.rgi.RGIPresent;
import com.jme3.renderer.vulkan.Fsr3FrameGeneration;
import com.jme3.renderer.vulkan.RGIVulkanPresentAccess;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import com.jme3.scene.shape.Quad;
import com.jme3.scene.shape.Sphere;
import com.jme3.scene.shape.Torus;
import com.jme3.system.AppSettings;
import com.jme3.system.NanoTimer;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.CRC32;

/**
 * Vulkan window example for FSR3 temporal upscaling and frame generation. Run
 * main with the optional Vulkan examples, jme3-vulkan, jme3-frame-gen, the
 * bundled native runtime, Vulkan 1.3+ and extended storage image formats.
 * Validated on Windows x64. Linux and macOS x64/ARM64 are experimental.
 * Uses a single-sample SDR display. Unsupported activation fails explicitly.
 * Keys 1/2/3 select native, upscaling alone or upscaling plus frame generation.
 * Escape quits. The interactive example starts in mode 3.
 *
 * <p>The automated test renders a moving object and camera, reads the velocity
 * texture during warmup, and checks custom and native presents across mode
 * changes. Success prints FSR3_FG_PASS. Use --no-resize to keep one resolution,
 * --separate-velocity to render a separate velocity pass or --no-hud-capture
 * for a scene without a GUI. Use --no-reticle to omit the same geometry while
 * keeping HUD capture for a timing comparison. Use --suspend to skip presentation
 * for three warmup frames and check the restart. Use --vulkan14, --async-compute and --vsync to
 * override the Vulkan 1.3, single-queue, uncapped defaults.
 * Set -Dfg.warmup=60 and -Dfg.samples=180 for a longer direct run.
 * Loop time includes the window. Scene GPU timestamps end
 * before custom interpolation and presentation. The host gap spans application
 * frames and includes presentation, event processing and any CPU waits.
 * Present counts measure accepted submissions and do not measure monitor
 * refreshes.</p>
 *
 * <p>Optional -Dfg.captureRoot=build/fg-source with --verify fixes the
 * simulation step, aligns jitter and writes the last warmup frame of each
 * stage as linear RGBA8. Compare stages 1 and 2 for the real source with
 * and without interpolation. The source includes the GUI. Captures exclude
 * generated images and the display transfer. Measure performance separately
 * with capture disabled.</p>
 *
 * <pre>{@code
 * gradlew :jme3-examples:fsr3FrameGenerationSmoke
 * java --enable-native-access=ALL-UNNAMED -cp <vulkan-example-classpath> jme3test.post.TestFsr3FrameGeneration --verify
 *
 * // 第一步：创建 Vulkan 1.3 的原生窗口，使用单采样 SDR 输出。
 * settings.setRenderer(AppSettings.VULKAN_13);
 * settings.setRgiBypass(true);
 * settings.setHdrDisplayOutput(false);
 * // 第二步：在窗口所属线程创建 FPP，将 FSR3 放在色调映射前。默认不会插帧。
 * FilterPostProcessor fpp = new FilterPostProcessor(assetManager);
 * fpp.setFrameBufferFormat(Image.Format.RGBA16F);
 * UpscalingPass upscale = new UpscalingPass();
 * upscale.setAlgorithm(UpscalingPass.Algorithm.FSR3);
 * upscale.setRenderScale(2f / 3f);
 * fpp.addFilter(upscale);
 * fpp.addFilter(new ToneMapFilter());
 * viewPort.addProcessor(fpp);
 * // 第三步：在主视口最后一个后处理器之后接入帧生成，界面留在 guiViewPort。
 * Fsr3FrameGeneration fg = Fsr3FrameGeneration.enable(getContext(), upscale, viewPort);
 * // 第四步：在同一线程的帧边界关闭，恢复原生呈现。仅关闭插帧时保留超分。
 * fg.close();
 * // 第五步：按需关闭超分，恢复原生分辨率。
 * upscale.setEnabled(false);
 * }</pre>
 */
public final class TestFsr3FrameGeneration extends SimpleApplication {
    private enum Mode { NATIVE, FSR3, INTERPOLATE }

    private final UpscalingPass upscale = new UpscalingPass();
    private final Node rotor = new Node("Rotor");
    private final Node reticle = new Node("Reticle");
    private final int warmup = Integer.getInteger("fg.warmup", 32);
    private final int samples = Integer.getInteger("fg.samples", 64);
    private Path captureRoot;
    private Fsr3FrameGeneration fg;
    private RGIPresent endpoint;
    private RGIVulkanPresentAccess access;
    private boolean verify;
    private boolean resize;
    private boolean hud;
    private boolean drawReticle;
    private boolean suspend;
    private long generatedAtSuspend;
    private long presentedAtSuspend;
    private boolean separateVelocity;
    private float time;
    private int stage;
    private int frame;
    private int[] queries;
    private long[] loop;
    private long[] cpu;
    private long[] gap;
    private long begin;
    private long end;
    private long generatedBefore;
    private long renderedBefore;
    private long presentedBefore;
    private Mode[] modes;
    private Mode mode;

    public static void main(String[] args) {
        List<String> options = Arrays.asList(args);
        TestFsr3FrameGeneration app = new TestFsr3FrameGeneration();
        app.verify = options.contains("--verify");
        app.resize = !options.contains("--no-resize");
        app.hud = !options.contains("--no-hud-capture");
        app.drawReticle = app.hud && !options.contains("--no-reticle");
        app.suspend = options.contains("--suspend");
        app.separateVelocity = options.contains("--separate-velocity");
        String capture = System.getProperty("fg.captureRoot");
        if (app.verify && capture != null) {
            app.captureRoot = Path.of(capture);
            app.setTimer(new NanoTimer() {
                @Override
                public float getTimePerFrame() {
                    return 1f / 60f;
                }
            });
        }
        AppSettings config = new AppSettings(true);
        config.setRenderer(options.contains("--vulkan14") ? AppSettings.VULKAN_14 : AppSettings.VULKAN_13);
        config.setVulkanAsyncComputeEnabled(options.contains("--async-compute"));
        config.setRgiBypass(true);
        config.setGammaCorrection(true);
        config.setHdrDisplayOutput(false);
        config.setResolution(1280, 720);
        config.setFrameRate(-1);
        config.setResizable(true);
        config.setSamples(0);
        config.setVSync(options.contains("--vsync"));
        config.setAudioRenderer(null);
        config.setTitle("FSR3 Frame Generation");
        app.setSettings(config);
        app.setPauseOnLostFocus(false);
        app.setShowSettings(false);
        app.start();
    }

    @Override
    public void simpleInitApp() {
        getSceneServices().setEnabled(false);
        setDisplayFps(false);
        setDisplayStatView(false);
        flyCam.setEnabled(false);
        endpoint = getContext().getRGIPresent();
        access = endpoint.getNativeAccess(RGIVulkanPresentAccess.class);
        createScene();

        FilterPostProcessor fpp = new FilterPostProcessor(assetManager);
        fpp.setFrameBufferFormat(Image.Format.RGBA16F);
        fpp.setNumSamples(1);
        upscale.setAlgorithm(UpscalingPass.Algorithm.FSR3);
        upscale.setRenderScale(2f / 3f);
        upscale.setBasePassOutputsVelocity(!separateVelocity);
        fpp.addFilter(upscale);
        fpp.addFilter(new ToneMapFilter());
        viewPort.addProcessor(fpp);

        if (verify) {
            if (samples < 4 || samples > 4096 || warmup < 6) {
                throw new IllegalArgumentException("Use 4 to 4096 samples and at least 6 warmup frames");
            }
            if (suspend && warmup < 12) {
                throw new IllegalArgumentException("Use at least 12 warmup frames with --suspend");
            }
            queries = renderer.generateProfilingTasks(samples);
            cpu = new long[samples];
            gap = new long[samples];
            loop = new long[samples];
            modes = resize
                    ? new Mode[]{Mode.NATIVE, Mode.FSR3, Mode.INTERPOLATE, Mode.INTERPOLATE,
                        Mode.INTERPOLATE, Mode.FSR3, Mode.NATIVE}
                    : new Mode[]{Mode.NATIVE, Mode.FSR3, Mode.INTERPOLATE, Mode.FSR3, Mode.NATIVE};
            select(modes[0]);
        } else {
            for (Mode option : Mode.values()) {
                inputManager.addMapping(option.name(), new KeyTrigger(KeyInput.KEY_1 + option.ordinal()));
                inputManager.addListener((ActionListener) (name, down, tpf) -> {
                    if (down) {
                        select(Mode.valueOf(name));
                    }
                }, option.name());
            }
            select(Mode.INTERPOLATE);
        }
    }

    private Geometry lit(String name, Mesh mesh, ColorRGBA color, Node parent) {
        Geometry item = new Geometry(name, mesh);
        Material material = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        material.setBoolean("UseMaterialColors", true);
        material.setColor("Diffuse", color);
        material.setColor("Ambient", color);
        material.setColor("Specular", ColorRGBA.White.mult(.45f));
        material.setFloat("Shininess", 32f);
        item.setMaterial(material);
        parent.attachChild(item);
        return item;
    }

    private void createScene() {
        viewPort.setBackgroundColor(new ColorRGBA(.017f, .038f, .087f, 1f));
        rootNode.addLight(new AmbientLight(new ColorRGBA(.38f, .48f, .68f, 1f)));
        rootNode.addLight(new DirectionalLight(new Vector3f(.5f, -.7f, -.65f).normalizeLocal(),
                new ColorRGBA(2f, 1.8f, 1.5f, 1f)));
        ColorRGBA dark = new ColorRGBA(.055f, .14f, .22f, 1f);
        ColorRGBA steel = new ColorRGBA(.12f, .36f, .45f, 1f);
        ColorRGBA copper = new ColorRGBA(.98f, .25f, .045f, 1f);
        lit("Floor", new Box(8f, .1f, 4f), dark, rootNode).setLocalTranslation(0, -1.6f, 0);
        Mesh pillar = new Box(.18f, 2.7f, .18f);
        for (int i = -9; i <= 9; i++) {
            lit("Pillar", pillar, (i & 1) == 0 ? dark : steel, rootNode)
                    .setLocalTranslation(i * .72f, -.4f, -2.2f);
        }
        rootNode.attachChild(rotor);
        lit("Outer ring", new Torus(72, 16, .077f, .89f), copper, rotor);
        lit("Inner ring", new Torus(60, 16, .058f, .61f), ColorRGBA.White, rotor)
                .rotate(0, FastMath.HALF_PI, 0);
        lit("Core", new Sphere(24, 36, .37f), steel, rotor);
        lit("Marker", new Sphere(16, 20, .14f), ColorRGBA.White, rotor).setLocalTranslation(.89f, 0, 0);
        if (drawReticle) {
            Material white = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
            white.setColor("Color", ColorRGBA.White);
            for (int i = 0; i < 4; i++) {
                Geometry tick = new Geometry("Tick", new Quad(9, 2));
                tick.setMaterial(white);
                tick.rotate(0, 0, i * FastMath.HALF_PI);
                tick.setLocalTranslation(tick.getLocalRotation().mult(new Vector3f(7, -1, 0)));
                reticle.attachChild(tick);
            }
            guiNode.attachChild(reticle);
        }
    }

    private void select(Mode next) {
        if (mode == next) {
            return;
        }
        if (fg != null) {
            fg.close();
            fg = null;
        }
        upscale.setEnabled(next != Mode.NATIVE);
        if (next == Mode.INTERPOLATE) {
            fg = hud ? Fsr3FrameGeneration.enable(getContext(), upscale, viewPort)
                    : Fsr3FrameGeneration.enable(getContext(), upscale);
        }
        mode = next;
        getContext().setTitle("FSR3 | " + mode + " | 1 Native   2 Upscale   3 Frame generation");
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (verify) {
            long now = System.nanoTime();
            int sample = frame - warmup;
            if (sample > 0) {
                loop[sample - 1] = now - begin;
                gap[sample - 1] = now - end;
            }
            if (sample == samples) {
                report();
                if (++stage == modes.length) {
                    renderer.deleteProfilingTasks(queries);
                    System.out.println("FSR3_FG_PASS");
                    stop();
                    return;
                }
                select(modes[stage]);
                if (resize && (stage == 3 || stage == 4)) {
                    settings.setResolution(stage == 3 ? 960 : 1280, stage == 3 ? 540 : 720);
                    getContext().setSettings(settings);
                    getContext().restart();
                }
                frame = 0;
                sample = -warmup;
            }
            if (suspend && stage == 2) {
                checkSuspendedPresentation();
            }
            if (sample == 0) {
                generatedBefore = fg == null ? 0 : fg.getGeneratedFrameCount();
                renderedBefore = fg == null ? 0 : fg.getRenderedFrameCount();
                presentedBefore = presentCount();
            }
            if (captureRoot != null && frame == 1) {
                // Wait until the requested surface size and FPP scale have applied.
                upscale.resetHistory();
            }
            if (sample >= 0) {
                begin = System.nanoTime();
                renderer.startProfiling(queries[sample]);
            }
        }

        time = verify ? frame / 60f : time + Math.min(tpf, .05f);
        rotor.setLocalTranslation(1.75f * FastMath.sin(time * 1.5f), .23f * FastMath.sin(3f * time), 0);
        rotor.setLocalRotation(rotor.getLocalRotation().fromAngles(.38f, time * 1.2f, time * 1.75f));
        cam.setLocation(new Vector3f(.8f * FastMath.sin(.87f * time), .48f, 6.2f));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        reticle.setLocalTranslation(cam.getWidth() * .5f, cam.getHeight() * .5f, 0);
    }

    private void checkSuspendedPresentation() {
        if (frame == 5) {
            generatedAtSuspend = fg.getGeneratedFrameCount();
            presentedAtSuspend = presentCount();
            getContext().setAutoFlushFrames(false);
        } else if (frame == 8) {
            getContext().setAutoFlushFrames(true);
            if (presentCount() != presentedAtSuspend) {
                throw new AssertionError("Unexpected presentation while suspended");
            }
        } else if (frame == 11) {
            if (fg.getGeneratedFrameCount() - generatedAtSuspend != 1
                    || presentCount() - presentedAtSuspend != 4) {
                throw new AssertionError("Expected two real frames followed by a fresh pair");
            }
            System.out.println("FSR3_FG_RESUMED");
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (!verify || stage == modes.length) {
            return;
        }
        int sample = frame - warmup;
        if (sample >= 0) {
            renderer.stopProfiling();
            end = System.nanoTime();
            cpu[sample] = end - begin;
        }
        if (frame == 4 && mode == Mode.INTERPOLATE) {
            verifyInputs();
        }
        if (captureRoot != null && sample == -1) {
            captureSource();
        }
        frame++;
    }

    private void captureSource() {
        RGIPresent.Surface surface = endpoint.getSurface();
        String name = "stage-" + stage + "-" + mode + "-" + surface.width + "x" + surface.height + ".rgba";
        ByteBuffer pixels = BufferUtils.createByteBuffer(surface.width * surface.height * 4);
        FrameBuffer previous = renderer.getCurrentFrameBuffer();
        try {
            renderer.readFrameBufferWithFormat(null, pixels, Image.Format.RGBA8);
            byte[] rgba = new byte[pixels.capacity()];
            pixels.clear();
            pixels.get(rgba);
            Files.createDirectories(captureRoot);
            Files.write(captureRoot.resolve(name), rgba);
            CRC32 digest = new CRC32();
            digest.update(rgba);
            System.out.printf(Locale.ROOT, "FSR3_FG_SOURCE file=%s crc32=%08x%n", name, digest.getValue());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } finally {
            renderer.setFrameBuffer(previous);
            BufferUtils.destroyDirectBuffer(pixels);
        }
    }

    private void verifyInputs() {
        var temporal = viewPort.getTemporalScene();
        if (upscale.getEffectiveAlgorithm() != UpscalingPass.Algorithm.FSR3 || temporal == null
                || temporal.getVelocityDepth() == null || temporal.getVelocity() == null) {
            throw new AssertionError("Missing active FSR3 depth or motion input");
        }
        Texture2D velocity = temporal.getVelocity();
        int w = velocity.getImage().getWidth();
        int h = velocity.getImage().getHeight();
        if (w != Math.round(endpoint.getSurface().width * upscale.getRenderScale())
                || h != Math.round(endpoint.getSurface().height * upscale.getRenderScale())) {
            throw new AssertionError("Unexpected velocity size " + w + "x" + h);
        }
        FrameBuffer fb = new FrameBuffer(w, h, 1);
        fb.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(velocity));
        ByteBuffer pixels = BufferUtils.createByteBuffer(w * h * 16);
        FrameBuffer previous = renderer.getCurrentFrameBuffer();
        try {
            renderer.readFrameBufferWithFormat(fb, pixels, Image.Format.RGBA32F);
            float peak = 0;
            for (int i = 0; i < w * h; ++i) {
                peak = Math.max(peak, Math.abs(pixels.getFloat(i * 16)));
            }
            if (!Float.isFinite(peak) || peak < .00001f) {
                throw new AssertionError("No valid horizontal motion detected");
            }
            System.out.println("FSR3_FG_INPUTS velocity=" + w + "x" + h + " peakX=" + peak
                    + " depth=" + temporal.getVelocityDepth().getImage().getFormat());
        } finally {
            renderer.setFrameBuffer(previous);
            fb.dispose();
            BufferUtils.destroyDirectBuffer(pixels);
        }
    }

    private long presentCount() {
        return fg == null ? access.getNativePresentCount() : fg.getPresentCount();
    }

    private void report() {
        long rendered = fg == null ? samples : fg.getRenderedFrameCount() - renderedBefore;
        long generated = fg == null ? 0 : fg.getGeneratedFrameCount() - generatedBefore;
        long presented = presentCount() - presentedBefore;
        if (rendered != samples || presented != rendered + generated
                || (fg != null && generated != samples)
                || (endpoint.getCustomPresent() != null) != (fg != null)
                || (fg == null && access.getSwapchain() == 0)) {
            throw new AssertionError(mode + " rendered=" + rendered + " generated=" + generated
                    + " presented=" + presented + " samples=" + samples);
        }
        RGIPresent.Surface surface = endpoint.getSurface();
        boolean smaller = resize && stage == 3;
        if (surface.width != (smaller ? 960 : 1280) || surface.height != (smaller ? 540 : 720)) {
            throw new AssertionError("Resize failed " + surface.width + "x" + surface.height);
        }
        UpscalingPass.Algorithm expected = mode == Mode.NATIVE ? null : UpscalingPass.Algorithm.FSR3;
        if (upscale.getEffectiveAlgorithm() != expected) {
            throw new AssertionError("Unexpected upscaler in " + mode);
        }
        long[] gpu = new long[samples];
        for (int i = 0; i < samples; ++i) {
            gpu[i] = renderer.getProfilingTime(queries[i]);
        }
        double seconds = Arrays.stream(loop).sum() * 1.e-9;
        System.out.printf(Locale.ROOT, "FSR3_FG_STAGE stage=%d mode=%s window=%dx%d rendered=%d generated=%d "
                        + "presented=%d renderFPS=%.2f presentsPerSecond=%.2f cpuSceneMs=%.3f gpuSceneMs=%.3f "
                        + "hostGapMs=%.3f loopMs=%.3f loopP95Ms=%.3f%n",
                stage, mode, surface.width, surface.height, rendered, generated, presented,
                rendered / seconds, presented / seconds, percentile(cpu, .5), percentile(gpu, .5),
                percentile(gap, .5), percentile(loop, .5), percentile(loop, .95));
    }

    private static double percentile(long[] values, double fraction) {
        Arrays.sort(values);
        return values[(int) ((values.length - 1) * fraction)] * 1.e-6;
    }

    @Override
    public void handleError(String message, Throwable failure) {
        if (verify) {
            failure.printStackTrace();
            System.exit(1);
        } else {
            super.handleError(message, failure);
        }
    }
}
