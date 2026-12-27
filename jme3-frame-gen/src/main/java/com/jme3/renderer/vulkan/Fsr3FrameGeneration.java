/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.app.Application;
import com.jme3.app.StatsAppState;
import com.jme3.font.BitmapText;
import com.jme3.math.Vector2f;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.SceneProcessor;
import com.jme3.post.filters.UpscalingPass;
import com.jme3.profile.AppProfiler;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.renderer.rgi.RGICustomPresent;
import com.jme3.renderer.rgi.RGIPresent;
import com.jme3.scene.Spatial;
import com.jme3.scene.control.AbstractControl;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import java.util.Objects;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Opt-in AMD FSR3 frame interpolation for one full-window viewport on a native
 * Vulkan 1.3+ SDR display. Use a direct renderer and a single-sample FPP.
 * Windows x64 uses AMD's signed binary. The Linux and macOS x64/ARM64 builds
 * are experimental and still require a compatible Vulkan device and loader.
 * Frame generation is independent of reconstruction and disabled by default.
 * Installation requires an enabled FSR3 pass and an unclaimed native display.
 * Unsupported configurations fail explicitly, without selecting another algorithm.
 *
 * <p>Install and close on the context thread between frames. The three-argument
 * overload captures the final scene before later GUI viewports draw. AMD uses
 * that image and the final color to detect the HUD. Translucent UI can show
 * artifacts. Use the two-argument overload only without UI. The first
 * frame after a reset only seeds history. Resize rebuilds the presentation chain.
 * Render a single full-screen view per display frame. When automatic presentation
 * is suspended, interpolation resumes only after a fresh pair of real frames.
 * A disabled or switched upscaler produces real frames only while attached.
 * Close to release ownership and restore host presentation on its next boundary.
 * No per-frame motion resources or swapchain handles belong to application code.
 *
 * <p>If a standard StatsAppState FPS label exists at installation, it shows
 * successful real and generated presents per second (FG) after a half-second
 * sample. This measures accepted presents, not monitor refreshes. While warming
 * up, on real-only frames and after close, the original render FPS text applies.
 * The application timer, simulation step and visibility settings are unchanged.
 *
 * <pre>{@code
 * // 第一步：启动应用前设置 Vulkan 1.3、直接渲染和 SDR。
 * settings.setRenderer(AppSettings.VULKAN_13);
 * settings.setRgiBypass(true);
 * settings.setGammaCorrection(true);
 * settings.setHdrDisplayOutput(false);
 * // 第二步：在 simpleInitApp 中添加超分及其他后处理。
 * FilterPostProcessor fpp = new FilterPostProcessor(assetManager);
 * fpp.setFrameBufferFormat(Image.Format.RGBA16F);
 * fpp.setNumSamples(1);
 * UpscalingPass upscale = new UpscalingPass();
 * upscale.setAlgorithm(UpscalingPass.Algorithm.FSR3);
 * fpp.addFilter(upscale);
 * viewPort.addProcessor(fpp);
 * // 第三步：所有场景后处理器就位后接管呈现。GUI 在后续视口绘制。
 * Fsr3FrameGeneration fg = Fsr3FrameGeneration.enable(getContext(), upscale, viewPort);
 * // 已显示的 Stats 帧率在插帧生效后自动标记 (FG)，关闭时恢复原文字。
 * // 第四步：切镜时重置历史。关闭插帧后可继续使用 FSR3 超分。
 * upscale.resetHistory();
 * fg.close();
 * }</pre>
 *
 * @see UpscalingPass
 */
public final class Fsr3FrameGeneration implements AutoCloseable {
    private final RGIPresent endpoint;
    private final Renderer renderer;
    private final VulkanDrv driver;
    private final ViewPort scene;
    private final Provider provider = new Provider();
    private final SceneCapture capture;
    private final Runnable unbind;
    private StatsText statsText;
    private Fsr3FrameDisplay display;
    private Fsr3FrameInputs inputs;
    private RGIPresent.Surface surface;
    private boolean vsync;
    private boolean closed;
    private boolean prepared;
    private boolean missedPresent;
    private boolean reset = true;
    private long frameId;
    private long rendered;
    private long previousGenerated;
    private long previousPresents;

    /**
     * Install without a HUD copy. Use only when the final color has no UI.
     * @see #enable(JmeContext, UpscalingPass, ViewPort)
     */
    public static Fsr3FrameGeneration enable(JmeContext context, UpscalingPass upscaler) {
        return enable(context, upscaler, null);
    }

    /**
     * Attach after the main viewport's post processors. The full-window viewport
     * must render to the default framebuffer. Pass null only for an unadorned scene.
     * This is a runtime binding and is never saved into the scene.
     *
     * @param context active desktop display
     * @param upscaler enabled FSR3 pass for this viewport
     * @param scene main scene before the separate GUI viewport, or null
     * @return the owner of the presentation callback
     */
    public static Fsr3FrameGeneration enable(JmeContext context, UpscalingPass upscaler, ViewPort scene) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(upscaler, "upscaler");
        RGIPresent endpoint = context.getRGIPresent();
        if (context.getType() != JmeContext.Type.Display || endpoint == null
                || endpoint.getSurface().backend != RGIPresent.Backend.VULKAN) {
            throw new UnsupportedOperationException("FSR3 frame generation needs a native Vulkan display");
        }
        if (endpoint.getCustomPresent() != null) {
            throw new IllegalStateException("The display already has a custom present provider");
        }
        if (upscaler.getAlgorithm() != UpscalingPass.Algorithm.FSR3 || !upscaler.isEnabled()) {
            throw new IllegalArgumentException("Enable FSR3 upscaling before installing frame generation");
        }
        AppSettings settings = context.getSettings();
        if (!settings.isGammaCorrection() || settings.isHdrDisplayOutput()
                || endpoint.getSurface().encoding != RGIPresent.ColorEncoding.SRGB) {
            throw new UnsupportedOperationException("FSR3 frame generation needs an sRGB SDR display");
        }
        Renderer renderer = context.getRenderer();
        VulkanLegacyAdapter adapter = VulkanNativeCompute.adapter(renderer);
        if (!adapter.supportsTemporalReconstruction()) {
            throw new UnsupportedOperationException("FSR3 requires extended storage image formats");
        }
        VulkanDrv[] owner = new VulkanDrv[1];
        adapter.resolveTexture(false, (driver, resolve) -> {
            Fsr3FrameApi.requireSupported(driver.nativeDevice());
            owner[0] = driver;
        });
        Fsr3FrameGeneration fg = new Fsr3FrameGeneration(endpoint, renderer, owner[0], upscaler, scene, settings.isVSync());
        if (context.getSystemListener() instanceof Application) {
            Application app = (Application) context.getSystemListener();
            StatsAppState stats = app.getStateManager().getState(StatsAppState.class);
            if (stats != null && stats.getFpsText() != null) {
                fg.statsText = fg.new StatsText();
                stats.getFpsText().addControl(fg.statsText);
            }
        }
        return fg;
    }

    private Fsr3FrameGeneration(RGIPresent endpoint, Renderer renderer, VulkanDrv driver,
            UpscalingPass upscaler, ViewPort scene, boolean vsync) {
        this.endpoint = endpoint;
        this.renderer = renderer;
        this.driver = driver;
        this.scene = scene;
        this.vsync = vsync;
        capture = scene == null ? null : new SceneCapture(upscaler);
        unbind = upscaler.attachFramePreparation(this::prepare);
        try {
            if (scene != null) {
                scene.addProcessor(capture);
            }
            endpoint.setCustomPresent(provider);
        } catch (RuntimeException | Error failure) {
            if (!closed) {
                provider.detached();
            }
            throw failure;
        }
    }

    /** Number of real frames handed to this provider, including history resets. */
    public long getRenderedFrameCount() {
        return rendered;
    }

    /** Successfully presented intermediate frames, accumulated across resizes. */
    public long getGeneratedFrameCount() {
        return previousGenerated + (display == null ? 0 : display.generatedCount());
    }

    /** Successful presents of both real and generated frames during ownership. */
    public long getPresentCount() {
        return previousPresents + (display == null ? 0 : display.presentCount());
    }

    /** The GUI updates after StatsAppState has written the normal render FPS. */
    private final class StatsText extends AbstractControl {
        private final Fsr3PresentRate sample = new Fsr3PresentRate();
        private String renderText;
        private String presentedText;
        private long displayed;

        @Override
        protected void controlUpdate(float tpf) {
            BitmapText label = (BitmapText) spatial;
            if (display == null || label.getCullHint() == Spatial.CullHint.Always) {
                sample.reset();
                restore();
                return;
            }
            long now = System.nanoTime();
            sample.sample(now, getPresentCount(), getGeneratedFrameCount());
            long fps = Math.round(sample.fps(now));
            if (fps <= 0) {
                restore();
                return;
            }
            if (!label.getText().equals(presentedText)) {
                renderText = label.getText();
            }
            if (fps != displayed) {
                displayed = fps;
                presentedText = "Frames per second: " + fps + " (FG)";
            }
            if (!presentedText.equals(label.getText())) {
                label.setText(presentedText);
            }
        }

        private void restore() {
            BitmapText label = (BitmapText) spatial;
            if (presentedText != null && presentedText.equals(label.getText())) {
                label.setText(renderText);
            }
        }

        @Override
        protected void controlRender(RenderManager manager, ViewPort viewport) {
        }
    }

    private void ensureDisplay() {
        if (display == null) {
            display = new Fsr3FrameDisplay(driver, surface.width, surface.height, vsync);
        }
    }

    private void prepare(RenderManager manager, ViewPort viewport, Texture2D depth, Texture2D motion,
            Vector2f jitter, float seconds, int outWidth, int outHeight, boolean cut) {
        if (manager.getRenderer() != renderer || (scene != null && viewport != scene)) {
            throw new IllegalArgumentException("Frame generation and FSR3 must share one viewport and device");
        }
        if (viewport.getCamera().isParallelProjection()) {
            throw new UnsupportedOperationException("FSR3 frame generation needs a perspective camera");
        }
        if (outWidth != surface.width || outHeight != surface.height) {
            throw new IllegalArgumentException("The upscaler output must cover the whole display");
        }
        if (prepared) {
            // Throttled windows can keep rendering without calling present().
            // Keep the outstanding descriptors alive and skip new preparation.
            missedPresent = true;
            return;
        }
        int width = depth.getImage().getWidth();
        int height = depth.getImage().getHeight();
        if (motion.getImage().getWidth() != width || motion.getImage().getHeight() != height) {
            throw new IllegalArgumentException("Motion and depth dimensions must match");
        }
        ensureDisplay();
        if (inputs == null || inputs.width != width || inputs.height != height) {
            if (inputs != null) {
                drain();
                inputs.close();
                inputs = null;
            }
            inputs = new Fsr3FrameInputs(renderer, driver, width, height, outWidth, outHeight);
            reset = true;
        }
        reset |= cut;
        frameId++;
        prepared = true;
        inputs.record(depth, motion, viewport.getCamera(), jitter, seconds, reset, frameId,
                capture == null ? 0 : display.sceneColor());
    }

    private void drain() {
        int result = vkQueueWaitIdle(driver.nativePresentationQueue());
        if (result != VK_SUCCESS) {
            throw new IllegalStateException("Failed to drain FSR3 presentation queue: " + result);
        }
    }

    private void abandonPreparation() {
        // A skipped or failed display frame can still have unsubmitted commands
        // referencing the SDK's resources. Never flush in steady-state playback.
        VulkanNativeCompute.adapter(renderer).resolveTexture(true,
                (owner, resolve) -> owner.RGIWaitResourceCommands());
        prepared = false;
        missedPresent = false;
        reset = true;
    }

    // The host drains submitted work on detach and surface changes.
    private void releaseSurface() {
        reset = true;
        if (prepared) {
            abandonPreparation();
        }
        try {
            if (inputs != null) {
                inputs.close();
                inputs = null;
            }
        } finally {
            if (display != null) {
                previousGenerated += display.generatedCount();
                previousPresents += display.presentCount();
                display.close();
                display = null;
            }
        }
    }

    /** Restore native presentation at the next display boundary. Safe to repeat. */
    @Override
    public void close() {
        if (!closed && endpoint.getCustomPresent() == provider) {
            endpoint.setCustomPresent(null);
        }
    }

    private final class Provider implements RGICustomPresent {
        @Override
        public void attached(RGIPresent output) {
            RGIVulkanPresentAccess access = output.getNativeAccess(RGIVulkanPresentAccess.class);
            if (access == null || access.getDevice() != driver.nativeDevice().address()
                    || access.getQueue() != driver.nativePresentationQueue().address()) {
                throw new UnsupportedOperationException("Cannot access the owning Vulkan presentation queue");
            }
            access.releaseNativeSwapchain();
        }

        @Override
        public void beforeSurfaceChange(RGIPresent.Surface previous) {
            releaseSurface();
            if (capture != null) {
                capture.release();
            }
        }

        @Override
        public void surfaceChanged(RGIPresent.Surface current) {
            surface = current;
        }

        @Override
        public Action present(RGIPresent.Frame frame) {
            if (missedPresent) {
                abandonPreparation();
            }
            RGIVulkanPresentAccess access = frame.getNativeAccess(RGIVulkanPresentAccess.class);
            if (access.getRenderedImageFormat() != VK_FORMAT_R16G16B16A16_SFLOAT) {
                throw new UnsupportedOperationException("FSR3 requires a linear RGBA16F display source");
            }
            ensureDisplay();
            long color = access.getRenderedImage();
            long hudless = color;
            if (prepared && capture != null) {
                hudless = capture.source();
            }
            rendered++;
            boolean ok = display.present(color, hudless, prepared ? inputs.api : null, reset, frameId);
            reset = !prepared;
            prepared = false;
            boolean sync = frame.getSyncInterval() != 0;
            if (!ok || vsync != sync) {
                drain();
                releaseSurface();
                vsync = sync;
            }
            return Action.HANDLED;
        }

        @Override
        public void detached() {
            closed = true;
            if (statsText != null && statsText.getSpatial() != null) {
                statsText.restore();
                statsText.getSpatial().removeControl(statsText);
                statsText = null;
            }
            unbind.run();
            try {
                releaseSurface();
            } finally {
                if (scene != null) {
                    scene.removeProcessor(capture);
                }
            }
        }
    }

    /** Runs after the scene's FPP and before the GUI viewport touches the main image. */
    private final class SceneCapture implements SceneProcessor {
        private final UpscalingPass upscaler;
        private final VulkanPresentImage image = new VulkanPresentImage();
        private FrameBuffer buffer;
        private long capturedId;
        private boolean initialized;

        SceneCapture(UpscalingPass upscaler) {
            this.upscaler = upscaler;
        }

        @Override
        public void initialize(RenderManager manager, ViewPort viewport) {
            for (SceneProcessor processor : viewport.getProcessors().getArray()) {
                if (processor == this) {
                    break;
                }
                if (processor instanceof FilterPostProcessor
                        && ((FilterPostProcessor) processor).getFilterList().contains(upscaler)) {
                    initialized = true;
                    return;
                }
            }
            throw new IllegalStateException("Attach frame generation after the viewport's FSR3 filter chain");
        }

        @Override
        public boolean isInitialized() {
            return initialized;
        }

        @Override
        public void postFrame(FrameBuffer out) {
            if (!prepared || missedPresent) {
                return;
            }
            if (buffer == null) {
                buffer = new FrameBuffer(surface.width, surface.height, 1);
                buffer.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA16F));
            }
            renderer.copyFrameBuffer(null, buffer, true, false);
            capturedId = frameId;
        }

        long source() {
            if (buffer == null || capturedId != frameId) {
                throw new IllegalStateException("Missing pre-UI color for frame " + frameId);
            }
            driver.preparePresentationImage(buffer, image);
            return image.image;
        }

        void release() {
            if (buffer != null) {
                renderer.deleteFrameBuffer(buffer);
                buffer = null;
                image.invalidate();
            }
        }

        @Override
        public void cleanup() {
            release();
            initialized = false;
        }

        @Override
        public void preFrame(float seconds) {
        }

        @Override
        public void postQueue(RenderQueue queue) {
        }

        @Override
        public void reshape(ViewPort viewport, int width, int height) {
            release();
        }

        @Override
        public void setProfiler(AppProfiler profiler) {
        }
    }
}
