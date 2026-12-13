/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.rgi.RGICustomPresent;
import com.jme3.renderer.rgi.RGIPresent;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.texture.FrameBuffer;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Native-window presentation contract, capture and finite frame-loop diagnostic.
 * Entry: main. No input controls. Requires desktop OpenGL4.3 or the optional
 * Vulkan window backend selected with --vulkan; never substitutes GL for Vulkan.
 * Default run exercises provider installation, native forwarding, one deliberately
 * skipped presentation, restoration and cleanup. --default-only compares the
 * ordinary no-provider path. --baseline also avoids querying the new endpoint,
 * allowing the same compiled fixture to run with a frozen pre-present classpath.
 * --performance omits readbacks and provider changes; incidental measurements
 * require matched old/new P0 trials before any performance acceptance claim.
 * Output directory: -Drgi.present.output=build/present-run. Optional warm/sample
 * counts: rgi.present.warmFrames (default600), rgi.present.measureFrames (default2400).
 * Optional rgi.present.captureWindow=true reads this OpenGL window's actual front
 * buffer after native swaps. It never captures the desktop and is disabled for
 * performance trials. This low-level diagnostic restores native read bindings;
 * it is not a recommended application rendering API or a Vulkan window check.
 * rgi.present.lifecycle=true exercises two resize/restart cycles and a temporary
 * auto-flush disable. rgi.present.samples=4 exercises MSAA resolve before WSI.
 * rgi.present.customOwnsSwapchain=true (Vulkan only) releases the native chain,
 * deliberately handles frames without swapping, and verifies native restoration;
 * it does not simulate an actual frame-generation plugin.
 * rgi.present.captureNativeClient=true pauses at a stable frame for the Windows
 * diagnostic helper to capture only this process's native window client DC.
 * --canvas embeds a native OpenGL Canvas in an isolated AWT frame. Combine
 * --vulkan --canvas for a native Vulkan swapchain on the AWT peer.
 * rgi.present.hdr=true requests native HDR on capable GL or Vulkan displays.
 * rgi.present.hardwareSrgb=true prefers hardware encoding for SDR output.
 * The default is shader sRGB. Omit both flags to restore that path.
 * --sdk-panels is an isolated SDK AWT-host diagnostic requiring its compiled
 * PreviewPanelsContext classes on the classpath; it never starts the SDK product.
 * Automated invocation: java -ea -cp <runtime> jme3test.renderer.TestRGIPresent
 * --default-only. Actual window/resize, HDR and frame-generation SDK acceptance
 * require separate tests; captured scene bytes alone do not prove OS presentation.
 *
 * <pre>{@code
 * // 第一步：普通应用使用窗口上下文，渲染路径设置保持原样。
 * AppSettings settings = new AppSettings(true);
 * settings.setRenderer(AppSettings.LWJGL_OPENGL43);
 * application.setSettings(settings);
 * // 第二步：在应用线程获取当前窗口的呈现端点。
 * RGIPresent output = application.getContext().getRGIPresent();
 * // 第三步：提供者选择 NATIVE 时由原生驱动继续呈现；HANDLED 由提供者负责。
 * output.setCustomPresent(frame -> RGICustomPresent.Action.NATIVE);
 * // 第四步：恢复默认，不修改任何材质或 shader；上下文重建后重新查询端点。
 * output.setCustomPresent(null);
 * }</pre>
 */
public final class TestRGIPresent extends SimpleApplication {
    private boolean baseline;
    private boolean defaultOnly;
    private boolean performance;
    private Path output;
    private RGIPresent presenter;
    private int frame;
    private int callbacks;
    private int detached;
    private int attached;
    private long previousTime;
    private double[] times;
    private javax.swing.JFrame canvasFrame;
    private boolean panelsMode;
    private volatile boolean panelsReady;

    public static void main(String[] args) throws Exception {
        TestRGIPresent app = new TestRGIPresent();
        var options = Arrays.asList(args);
        app.baseline = options.contains("--baseline");
        app.defaultOnly = app.baseline || options.contains("--default-only");
        app.performance = options.contains("--performance");
        app.panelsMode = options.contains("--sdk-panels");
        if (app.panelsMode) {
            app.defaultOnly = true;
        }
        app.output = Path.of(System.getProperty("rgi.present.output", "build/present-run"));
        Files.createDirectories(app.output);
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        if (options.contains("--vulkan")) {
            settings.setRenderer(System.getProperty("rgi.present.vulkanRenderer", AppSettings.VULKAN_10));
        }
        if (app.panelsMode) {
            settings.setBitsPerPixel(32);
            settings.setCustomRenderer(Class.forName("com.jme3.gde.core.scene.PreviewPanelsContext")
                    .asSubclass(JmeContext.class));
        }
        settings.setResolution(640, 480);
        settings.setSamples(Integer.getInteger("rgi.present.samples", 0));
        settings.setVSync(false);
        settings.setGammaCorrection(true);
        settings.setShaderSrgbOutput(!Boolean.getBoolean("rgi.present.hardwareSrgb"));
        settings.setHdrDisplayOutput(Boolean.getBoolean("rgi.present.hdr"));
        settings.setFrameRate(-1);
        settings.setAudioRenderer(null);
        settings.setRgiBypass(true);
        settings.setTitle("RGI presentation verification");
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setPauseOnLostFocus(false);
        if (options.contains("--canvas")) {
            app.createCanvas();
            com.jme3.system.JmeCanvasContext context = (com.jme3.system.JmeCanvasContext) app.getContext();
            java.awt.EventQueue.invokeAndWait(() -> {
                javax.swing.JFrame frame = new javax.swing.JFrame("RGI presentation verification");
                frame.setDefaultCloseOperation(javax.swing.WindowConstants.DISPOSE_ON_CLOSE);
                context.getCanvas().setPreferredSize(new java.awt.Dimension(640, 480));
                frame.add(context.getCanvas());
                frame.pack();
                frame.setLocationRelativeTo(null);
                frame.addWindowListener(new java.awt.event.WindowAdapter() {
                    @Override
                    public void windowClosing(java.awt.event.WindowEvent event) {
                        app.stop();
                    }
                });
                app.canvasFrame = frame;
                frame.setVisible(true);
            });
            app.startCanvas();
        } else {
            app.start();
            if (app.panelsMode) {
                com.jme3.system.awt.AwtPanelsContext context =
                        (com.jme3.system.awt.AwtPanelsContext) app.getContext();
                com.jme3.system.awt.AwtPanel[] panel = new com.jme3.system.awt.AwtPanel[1];
                java.awt.EventQueue.invokeAndWait(() -> {
                    panel[0] = context.createPanel(com.jme3.system.awt.PaintMode.Accelerated, true);
                    context.setInputSource(panel[0]);
                    javax.swing.JFrame frame = new javax.swing.JFrame("RGI presentation verification");
                    frame.setDefaultCloseOperation(javax.swing.WindowConstants.DISPOSE_ON_CLOSE);
                    panel[0].setPreferredSize(new java.awt.Dimension(640, 480));
                    frame.add(panel[0]);
                    frame.pack();
                    frame.setLocationRelativeTo(null);
                    app.canvasFrame = frame;
                    frame.setVisible(true);
                });
                app.enqueue(() -> {
                    panel[0].attachTo(true, app.getViewPort(), app.getGuiViewPort());
                    app.panelsReady = true;
                    return null;
                });
            }
        }
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        flyCam.setEnabled(false);
        if (panelsMode) {
            System.out.println("SDK_PANELS_CONTEXT selected=" + getContext().getSettings().getRenderer()
                    + " renderer=" + renderer.getClass().getName());
        }
        cam.setLocation(new Vector3f(0, 1.5f, 6));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        viewPort.setBackgroundColor(new ColorRGBA(.125f, .25f, .375f, 1));
        Geometry box = new Geometry("Box", new Box(.8f, .8f, .8f));
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", new ColorRGBA(.8f, .25f, .125f, 1));
        box.setMaterial(material);
        box.rotate(.2f, .35f, 0);
        rootNode.attachChild(box);
        if (!baseline && !panelsMode) {
            presenter = getContext().getRGIPresent();
            if (presenter == null) {
                throw new AssertionError("Window has no RGIPresent endpoint");
            }
        }
        int sampleCount = Integer.getInteger("rgi.present.measureFrames", 2400);
        if (sampleCount < 1) {
            throw new IllegalArgumentException("Positive sample count required");
        }
        times = new double[sampleCount];
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (panelsMode && !panelsReady) {
            return;
        }
        frame++;
        if (Boolean.getBoolean("rgi.present.lifecycle")) {
            if (!baseline && !panelsMode) {
                presenter = getContext().getRGIPresent();
            }
            if (frame == 60 || frame == 100) {
                settings.setResolution(frame == 60 ? 800 : 640, frame == 60 ? 600 : 480);
                getContext().setSettings(settings);
                getContext().restart();
            }
            if (frame == 120 || frame == 130) {
                getContext().setAutoFlushFrames(frame == 130);
            }
        }
        long now = System.nanoTime();
        if (performance) {
            int warm = Integer.getInteger("rgi.present.warmFrames", 600);
            if (frame > warm && frame <= warm + times.length) {
                times[frame - warm - 1] = (now - previousTime) / 1_000_000.0;
            }
            previousTime = now;
            if (frame == warm + times.length) {
                double mean = Arrays.stream(times).average().orElseThrow();
                double[] sorted = times.clone();
                Arrays.sort(sorted);
                System.out.println("PRESENT_FRAME_LOOP meanMs=" + mean + " fps=" + (1000 / mean)
                        + " p95Ms=" + sorted[(int) ((sorted.length - 1) * .95)]
                        + " samples=" + times.length + " baseline=" + baseline);
                stop();
            }
            return;
        }
        if (!defaultOnly && frame == 45) {
            presenter.setCustomPresent(new RGICustomPresent() {
                @Override
                public void attached(RGIPresent endpoint) {
                    attached++;
                    if (Boolean.getBoolean("rgi.present.customOwnsSwapchain")) {
                        try {
                            Class<?> type = Class.forName("com.jme3.renderer.vulkan.RGIVulkanPresentAccess");
                            Object access = endpoint.getNativeAccess(type);
                            if (access == null) {
                                throw new AssertionError("Vulkan native ownership is unavailable");
                            }
                            type.getMethod("releaseNativeSwapchain").invoke(access);
                        } catch (ReflectiveOperationException failure) {
                            throw new IllegalStateException("Cannot transfer native swapchain ownership", failure);
                        }
                    }
                }

                @Override
                public Action present(RGIPresent.Frame request) {
                    callbacks++;
                    return callbacks == 10 || Boolean.getBoolean("rgi.present.customOwnsSwapchain")
                            ? Action.HANDLED : Action.NATIVE;
                }

                @Override
                public void detached() {
                    detached++;
                }
            });
        }
        if (!defaultOnly && frame == 115) {
            presenter.setCustomPresent(null);
            int expected = Boolean.getBoolean("rgi.present.lifecycle")
                    && presenter.getSurface().backend == RGIPresent.Backend.OPENGL ? 3 : 1;
            if (callbacks != 70 || detached != expected || attached != expected) {
                throw new AssertionError("Custom provider lifecycle mismatch " + callbacks + "/" + detached + "/" + attached);
            }
        }
        if (frame == 30 || frame == 90 || frame == 150) {
            ByteBuffer image = BufferUtils.createByteBuffer(cam.getWidth() * cam.getHeight() * 4);
            if (settings.getSamples() > 1) {
                FrameBuffer resolved = new FrameBuffer(cam.getWidth(), cam.getHeight(), 1);
                resolved.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA16F));
                try {
                    renderer.copyFrameBuffer(null, resolved, true, false);
                    renderer.readFrameBufferWithFormat(resolved, image, Image.Format.RGBA8);
                } finally {
                    renderer.deleteFrameBuffer(resolved);
                }
            } else {
                renderer.readFrameBufferWithFormat(null, image, Image.Format.RGBA8);
            }
            byte[] bytes = new byte[image.capacity()];
            image.get(bytes);
            try {
                Files.write(output.resolve("frame-" + frame + ".rgba"), bytes);
            } catch (java.io.IOException failure) {
                throw new IllegalStateException("Cannot save presentation capture", failure);
            }
        }
        if (frame == 155 && Boolean.getBoolean("rgi.present.captureWindow")) {
            captureNativeFrontBuffer();
        }
        if (frame == 155 && Boolean.getBoolean("rgi.present.captureNativeClient")) {
            try {
                Files.writeString(output.resolve("capture-ready"), Long.toString(ProcessHandle.current().pid()));
                long deadline = System.nanoTime() + 20_000_000_000L;
                while (!Files.exists(output.resolve("capture-done"))) {
                    if (System.nanoTime() > deadline) {
                        throw new AssertionError("Native client capture helper timed out");
                    }
                    java.util.concurrent.locks.LockSupport.parkNanos(10_000_000L);
                }
            } catch (java.io.IOException failure) {
                throw new IllegalStateException("Cannot synchronize native window diagnostic", failure);
            }
        }
        if (frame == 160) {
            if (!baseline && presenter != null && presenter.getSurface().backend == RGIPresent.Backend.VULKAN) {
                try {
                    Class<?> accessType = Class.forName("com.jme3.renderer.vulkan.RGIVulkanPresentAccess");
                    Object access = presenter.getNativeAccess(accessType);
                    long presents = (long) accessType.getMethod("getNativePresentCount").invoke(access);
                    if (presents < (Boolean.getBoolean("rgi.present.customOwnsSwapchain") ? 60 : 100)) {
                        throw new AssertionError("Native WSI was not exercised: " + presents);
                    }
                    System.out.println("PRESENT_VULKAN_WSI count=" + presents
                            + " generation=" + presenter.getSurface().generation);
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException("Cannot verify native Vulkan presentation", failure);
                }
            }
            System.out.println("RGI_PRESENT_WINDOW_PASS baseline=" + baseline + " callbacks=" + callbacks
                    + " detached=" + detached + " scenePixelParity=unchecked osPresentation=unchecked");
            stop();
        }
    }

    private void captureNativeFrontBuffer() {
        if (panelsMode) {
            throw new IllegalStateException("Use captureNativeClient for the AWT panels host");
        }
        if (!baseline && presenter.getSurface().backend == RGIPresent.Backend.VULKAN) {
            try {
                Class<?> accessType = Class.forName("com.jme3.renderer.vulkan.RGIVulkanPresentAccess");
                Object access = presenter.getNativeAccess(accessType);
                FrameBuffer target = (FrameBuffer) accessType.getMethod("getNativeOutputFrameBuffer").invoke(access);
                if (target == null) {
                    throw new AssertionError("No encoded native Vulkan output is available");
                }
                ByteBuffer pixels = BufferUtils.createByteBuffer(target.getWidth() * target.getHeight() * 4);
                FrameBuffer previous = renderer.getCurrentFrameBuffer();
                try {
                    renderer.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA8);
                } finally {
                    renderer.setFrameBuffer(previous);
                }
                byte[] bytes = new byte[pixels.capacity()];
                pixels.get(bytes);
                Files.write(output.resolve("window-output.rgba"), bytes);
                System.out.println("PRESENT_NATIVE_OUTPUT_CAPTURE " + target.getWidth() + "x" + target.getHeight());
                return;
            } catch (ReflectiveOperationException | java.io.IOException failure) {
                throw new IllegalStateException("Native Vulkan output diagnostic failed", failure);
            }
        }
        try {
            Class<?> gl11 = Class.forName("org.lwjgl.opengl.GL11");
            Class<?> gl30 = Class.forName("org.lwjgl.opengl.GL30");
            var integer = gl11.getMethod("glGetInteger", int.class);
            var bind = gl30.getMethod("glBindFramebuffer", int.class, int.class);
            var readBuffer = gl11.getMethod("glReadBuffer", int.class);
            int oldFramebuffer = (int) integer.invoke(null, 0x8caa);
            int oldReadBuffer = (int) integer.invoke(null, 0x0c02);
            int width = getContext().getFramebufferWidth();
            int height = getContext().getFramebufferHeight();
            ByteBuffer pixels = BufferUtils.createByteBuffer(width * height * 4);
            try {
                bind.invoke(null, 0x8ca8, 0);
                readBuffer.invoke(null, 0x0404);
                gl11.getMethod("glReadPixels", int.class, int.class, int.class, int.class,
                        int.class, int.class, ByteBuffer.class)
                        .invoke(null, 0, 0, width, height, 0x1908, 0x1401, pixels);
            } finally {
                bind.invoke(null, 0x8ca8, oldFramebuffer);
                readBuffer.invoke(null, oldReadBuffer);
            }
            byte[] bytes = new byte[pixels.capacity()];
            pixels.get(bytes);
            boolean nonuniform = false;
            for (int i = 4; i < bytes.length; i += 4) {
                nonuniform |= bytes[i] != bytes[0] || bytes[i + 1] != bytes[1] || bytes[i + 2] != bytes[2];
            }
            if (!nonuniform) {
                throw new AssertionError("Native front buffer contains no visible scene");
            }
            Files.write(output.resolve("window-front.rgba"), bytes);
            System.out.println("PRESENT_NATIVE_FRONT_CAPTURE " + width + "x" + height);
        } catch (ReflectiveOperationException | java.io.IOException failure) {
            throw new IllegalStateException("Native GL front-buffer diagnostic failed", failure);
        }
    }

    @Override
    public void handleError(String message, Throwable failure) {
        failure.printStackTrace();
        System.exit(1);
    }

    @Override
    public void destroy() {
        try {
            super.destroy();
        } finally {
            if (canvasFrame != null) {
                java.awt.EventQueue.invokeLater(canvasFrame::dispose);
            }
        }
    }
}
