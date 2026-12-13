/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.input.JoyInput;
import com.jme3.input.KeyInput;
import com.jme3.input.MouseInput;
import com.jme3.input.TouchInput;
import com.jme3.input.dummy.DummyKeyInput;
import com.jme3.input.dummy.DummyMouseInput;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.system.AppSettings;
import com.jme3.system.Displays;
import com.jme3.system.JmeContext;
import com.jme3.system.NanoTimer;
import com.jme3.system.SystemListener;
import com.jme3.system.Timer;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.FrameBuffer.FrameBufferTarget;
import com.jme3.texture.Image.Format;
import com.jme3.util.BufferAllocatorFactory;
import com.jme3.util.LWJGLBufferAllocator;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

/**
 * A native Vulkan offscreen application context, without an OpenGL context.
 * Application callbacks and backend execution share one context-owned thread.
 * RGIBypass=false and HDR display output are currently rejected explicitly;
 * this context does not create a window or silently fall back to OpenGL.
 *
 * <p>The default target is linear RGBA8 with the requested depth, stencil and
 * sample count. Gamma correction controls texture linearization as on other
 * offscreen contexts. On the context thread, setMainFrameBufferSrgb(true)
 * selects an sRGB attachment view of the same storage. Only subsequent writes
 * are encoded. Restore the previous setting before returning to a shader that
 * encodes its own output. Single RGB8/RGBA8 renderbuffers use FrameBuffer.setSrgb
 * independently. The FP16 window composition target has its own output path.
 * There is no display transfer function or swap operation.
 * Positive frame rates limit the application loop; zero/negative means uncapped.
 * Input devices are inert, and there are no displays or focus events.</p>
 *
 * <pre>{@code
 * // 第一步：添加 jme3-vulkan 和桌面资源加载模块，选择离屏 Vulkan 上下文。
 * AppSettings settings = new AppSettings(true);
 * settings.setCustomRenderer(VulkanOffscreenContext.class);
 * settings.setResolution(640, 480);
 * settings.setRgiBypass(true);
 * settings.setAudioRenderer(null);
 * app.setSettings(settings);
 * app.setShowSettings(false);
 * app.start(JmeContext.Type.OffscreenSurface);
 *
 * // 可选：在线性颜色写入默认目标时启用硬件编码，再恢复原设置。
 * app.enqueue(() -> {
 *     Renderer renderer = app.getRenderer();
 *     boolean previous = renderer.isMainFrameBufferSrgb();
 *     renderer.setFrameBuffer(null);
 *     renderer.setMainFrameBufferSrgb(true);
 *     try {
 *         renderer.setBackgroundColor(new ColorRGBA(0.18f, 0.18f, 0.18f, 1));
 *         renderer.clearBuffers(true, false, false);
 *     } finally {
 *         renderer.setMainFrameBufferSrgb(previous);
 *     }
 *     return null;
 * });
 *
 * // 第二步：在应用线程读取本帧结果；多重采样目标应先 resolve 到单采样目标。
 * app.enqueue(() -> {
 *     app.getRenderer().readFrameBuffer(null, pixels);
 *     return null;
 * });
 *
 * // 第三步：在应用线程更新设置并重启，先回调四参 reshape，再兼容旧版两参回调。
 * app.enqueue(() -> {
 *     app.getSettings().setResolution(800, 600);
 *     app.restart();
 *     return null;
 * });
 * // 第四步：退出会等待在途资源释放。切换后端需要停止并重新创建应用。
 * app.stop(true);
 * }</pre>
 *
 * <p>Changes to settings take effect on restart. Restart retains the device and
 * renderer; do not retain the old default framebuffer across restart. Renderer
 * access and resource operations belong to the callback thread. Blocking create
 * reports initialization failure instead of leaving callers waiting indefinitely.
 * Blocking destroy from a callback only requests shutdown, avoiding self-join.</p>
 */
public class VulkanOffscreenContext implements JmeContext {
    protected interface Backend {
        Renderer renderer();
        void setDefaultTarget(FrameBuffer target);
        default boolean beforeFrame(SystemListener callbacks) {
            return true;
        }
        default void afterFrame() {
        }
        default void restart(AppSettings settings) {
        }
        default void close() {
        }
    }

    private final Object lifecycle = new Object();
    private final Supplier<Backend> factory;
    private final KeyInput keyInput = new DummyKeyInput();
    private final MouseInput mouseInput = new DummyMouseInput();
    private volatile AppSettings settings = new AppSettings(true);
    private volatile SystemListener listener;
    private volatile Renderer renderer;
    private volatile Timer timer;
    private volatile FrameBuffer output;
    private volatile Thread worker;
    private volatile boolean created;
    private volatile boolean closeRequested;
    private volatile boolean restartRequested;
    private CompletableFuture<Void> started = CompletableFuture.completedFuture(null);
    private CompletableFuture<Void> stopped = CompletableFuture.completedFuture(null);

    /** Creates an inactive context. Configure settings and a listener before create. */
    public VulkanOffscreenContext() {
        this(false);
    }

    VulkanOffscreenContext(Supplier<Backend> factory) {
        this.factory = Objects.requireNonNull(factory);
    }

    /** Internal window-host extension; ordinary offscreen callers use the public constructor. */
    protected VulkanOffscreenContext(boolean platformHost) {
        factory = null;
    }

    /**
     * Lets a host opt into the LWJGL direct-buffer allocator unless an allocator
     * was already specified. Creating a Vulkan context leaves the application's
     * default unchanged. Call before the first use of BufferUtils, which keeps
     * its allocator for the lifetime of the class loader.
     * <pre>{@code
     * // 第一步：编辑器需要 LWJGL 分配器时，在加载网格或纹理之前显式调用。
     * VulkanOffscreenContext.configureBufferAllocator();
     * // 第二步：正常创建上下文。恢复默认行为时，移除此调用并重启进程。
     * }</pre>
     */
    public static void configureBufferAllocator() {
        System.getProperties().putIfAbsent(BufferAllocatorFactory.PROPERTY_BUFFER_ALLOCATOR_IMPLEMENTATION,
                LWJGLBufferAllocator.class.getName());
    }

    /**
     * Ends any pending legacy pass and waits for submissions at an explicit
     * capture boundary. Call only on the owning thread outside recording scopes.
     * The borrowed VkInstance address is valid until context destruction.
     * This blocks the GPU queue and must not run on ordinary frames.
     * <pre>{@code
     * // 第一步：仅在收到抓帧请求时排空之前的命令，交给外部工具开始捕获。
     * long instance = VulkanOffscreenContext.synchronizeForCapture(renderer);
     * // 第二步：绘制预览，然后在工具结束捕获前提交本帧剩余的命令。
     * VulkanOffscreenContext.synchronizeForCapture(renderer);
     * // 第三步：结束捕获，后续正常帧不调用此方法。
     * }</pre>
     * @param renderer active Vulkan renderer
     * @return borrowed native instance address, never a VkDevice
     */
    public static long synchronizeForCapture(Renderer renderer) {
        if (renderer instanceof RGIRenderer) {
            Object backend = ((RGIRenderer) renderer).getRGI();
            if (backend instanceof VulkanLegacyAdapter) {
                return ((VulkanLegacyAdapter) backend).synchronizeForCapture();
            }
        }
        throw new IllegalStateException("Capture requires the active Vulkan renderer outside recording scopes");
    }

    protected Backend createPlatformBackend(AppSettings applied) {
        VulkanDrv device = new VulkanDrv(applied);
        try {
            Renderer facade = device.RGICreateRenderer();
            return new Backend() {
                @Override
                public Renderer renderer() {
                    return facade;
                }

                @Override
                public void setDefaultTarget(FrameBuffer target) {
                    device.setDefaultFrameBuffer(target);
                }
            };
        } catch (RuntimeException | Error failure) {
            device.RGICloseResourceCommands();
            throw failure;
        }
    }

    /** A platform host may be waiting for its first displayable native peer. */
    final boolean isCloseRequested() {
        return closeRequested;
    }

    @Override
    public void create(boolean waitFor) {
        CompletableFuture<Void> completion;
        synchronized (lifecycle) {
            if (worker == null) {
                Objects.requireNonNull(listener, "Set a SystemListener before create");
                closeRequested = false;
                restartRequested = false;
                started = new CompletableFuture<>();
                stopped = new CompletableFuture<>();
                worker = new Thread(this::run, "jME3 Vulkan Main");
                worker.start();
            }
            completion = started;
        }
        if (waitFor && Thread.currentThread() != worker) {
            try {
                completion.join();
            } catch (CompletionException failure) {
                throw new IllegalStateException("Vulkan context initialization failed", failure.getCause());
            }
        }
    }

    private void run() {
        Throwable failure = null;
        boolean applicationStarted = false;
        SystemListener callbacks = listener;
        Backend backend = null;
        try {
            AppSettings applied = snapshotSettings();
            validate(applied);
            backend = factory == null ? createPlatformBackend(applied) : factory.get();
            if (backend == null && closeRequested) {
                return;
            }
            renderer = backend.renderer();
            timer = new NanoTimer();
            renderer.initialize();
            replaceTarget(backend, applied);
            created = true;
            applicationStarted = true;
            callbacks.initialize();
            notifyReshape(callbacks);
            started.complete(null);
            while (!closeRequested) {
                if (restartRequested) {
                    restartRequested = false;
                    applied = snapshotSettings();
                    validate(applied);
                    backend.restart(applied);
                    replaceTarget(backend, applied);
                    notifyReshape(callbacks);
                }
                long frameStart = System.nanoTime();
                if (!backend.beforeFrame(callbacks)) {
                    LockSupport.parkNanos(this, 10_000_000L);
                    continue;
                }
                callbacks.update();
                backend.afterFrame();
                renderer.postFrame();
                limitFrameRate(frameStart, applied.getFrameRate());
            }
        } catch (Throwable problem) {
            failure = problem;
        } finally {
            if (backend != null) {
                try {
                    backend.close();
                } catch (Throwable problem) {
                    failure = combine(failure, problem);
                }
            }
            if (applicationStarted) {
                try {
                    callbacks.destroy();
                } catch (Throwable problem) {
                    failure = combine(failure, problem);
                }
            }
            if (renderer != null) {
                try {
                    renderer.cleanup();
                } catch (Throwable problem) {
                    failure = combine(failure, problem);
                }
            }
            created = false;
            output = null;
            renderer = null;
            timer = null;
            try {
                platformDestroyed();
            } catch (Throwable problem) {
                failure = combine(failure, problem);
            }
            if (failure != null) {
                try {
                    callbacks.handleError("Vulkan offscreen context failed", failure);
                } catch (Throwable handlerFailure) {
                    failure = combine(failure, handlerFailure);
                }
            }
            synchronized (lifecycle) {
                if (failure == null) {
                    started.complete(null);
                } else {
                    started.completeExceptionally(failure);
                }
                worker = null;
                stopped.complete(null);
            }
        }
    }

    private static Throwable combine(Throwable first, Throwable next) {
        if (first == null) {
            return next;
        }
        if (first != next) {
            first.addSuppressed(next);
        }
        return first;
    }

    private AppSettings snapshotSettings() {
        synchronized (lifecycle) {
            AppSettings copy = new AppSettings(false);
            copy.copyFrom(settings);
            return copy;
        }
    }

    protected void validate(AppSettings value) {
        if (value.getWidth() <= 0 || value.getHeight() <= 0) {
            throw new IllegalArgumentException("Offscreen dimensions must be positive");
        }
        if (!value.isRgiBypass()) {
            throw new UnsupportedOperationException("VulkanOffscreenContext currently requires RGIBypass=true");
        }
        if (value.isHdrDisplayOutput()) {
            throw new UnsupportedOperationException("Offscreen context has no HDR display output");
        }
    }

    protected void replaceTarget(Backend backend, AppSettings value) {
        FrameBuffer next = new FrameBuffer(value.getWidth(), value.getHeight(), Math.max(1, value.getSamples()));
        next.addColorTarget(FrameBufferTarget.newTarget(defaultColorFormat()));
        if (value.getStencilBits() > 0) {
            next.setDepthTarget(FrameBufferTarget.newTarget(Format.Depth24Stencil8));
        } else if (value.getDepthBits() > 0) {
            Format depth = value.getDepthBits() <= 16 ? Format.Depth16
                    : value.getDepthBits() <= 24 ? Format.Depth24 : Format.Depth32F;
            next.setDepthTarget(FrameBufferTarget.newTarget(depth));
        }
        FrameBuffer previous = output;
        renderer.setMainFrameBufferSrgb(false);
        renderer.setLinearizeSrgbImages(value.isGammaCorrection());
        backend.setDefaultTarget(next);
        output = next;
        if (previous != null) {
            renderer.deleteFrameBuffer(previous);
        }
    }

    protected Format defaultColorFormat() {
        return Format.RGBA8;
    }

    /**
     * Match desktop OpenGL's callback order. The two SystemListener overloads
     * have independent defaults. New listeners should handle only the four-argument
     * callback, even if they also support older contexts.
     */
    @SuppressWarnings("deprecation")
    protected void notifyReshape(SystemListener callbacks) {
        int width = output.getWidth();
        int height = output.getHeight();
        callbacks.reshape(width, height, width, height);
        callbacks.reshape(width, height);
    }

    protected void platformDestroyed() {
    }

    private void limitFrameRate(long start, int fps) {
        if (fps > 0) {
            long remaining;
            while (!closeRequested && !restartRequested
                    && (remaining = 1_000_000_000L / fps - (System.nanoTime() - start)) > 0) {
                LockSupport.parkNanos(this, remaining);
            }
        }
    }

    @Override
    public void destroy(boolean waitFor) {
        CompletableFuture<Void> completion;
        Thread owner;
        synchronized (lifecycle) {
            closeRequested = true;
            completion = stopped;
            owner = worker;
        }
        LockSupport.unpark(owner);
        if (waitFor && Thread.currentThread() != owner) {
            completion.join();
        }
    }

    @Override
    public void restart() {
        restartRequested = true;
        LockSupport.unpark(worker);
    }

    @Override
    public void setSettings(AppSettings value) {
        synchronized (lifecycle) {
            AppSettings copy = new AppSettings(false);
            copy.copyFrom(Objects.requireNonNull(value));
            settings = copy;
        }
    }

    @Override
    public AppSettings getSettings() {
        return settings;
    }

    @Override
    public void setSystemListener(SystemListener value) {
        synchronized (lifecycle) {
            if (worker != null) {
                throw new IllegalStateException("Cannot replace listener while the context is running");
            }
            listener = Objects.requireNonNull(value);
        }
    }

    @Override
    public SystemListener getSystemListener() {
        return listener;
    }

    @Override
    public Type getType() {
        return Type.OffscreenSurface;
    }

    @Override
    public Renderer getRenderer() {
        return renderer;
    }

    @Override
    public Timer getTimer() {
        return timer;
    }

    @Override
    public boolean isCreated() {
        return created;
    }

    @Override
    public boolean isRenderable() {
        return created;
    }

    @Override
    public int getFramebufferWidth() {
        FrameBuffer current = output;
        return current == null ? 0 : current.getWidth();
    }

    @Override
    public int getFramebufferHeight() {
        FrameBuffer current = output;
        return current == null ? 0 : current.getHeight();
    }

    @Override
    public int getWindowXPosition() {
        return 0;
    }

    @Override
    public int getWindowYPosition() {
        return 0;
    }

    @Override
    public void setTitle(String title) {
        settings.setTitle(title);
    }

    @Override
    public void setAutoFlushFrames(boolean enabled) {
        // There is no swapchain. Resource submissions still finish each frame.
    }

    @Override
    public MouseInput getMouseInput() {
        return mouseInput;
    }

    @Override
    public KeyInput getKeyInput() {
        return keyInput;
    }

    @Override
    public JoyInput getJoyInput() {
        return null;
    }

    @Override
    public TouchInput getTouchInput() {
        return null;
    }

    @Override
    public Displays getDisplays() {
        return new Displays();
    }

    @Override
    public int getPrimaryDisplay() {
        return -1;
    }
}
