/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.rgi;

import com.jme3.texture.FrameBuffer;
import java.util.Objects;

/**
 * Context-owned presentation endpoint, independent of scene render paths.
 * A renderer finishes a real frame before the host calls {@link #present()}.
 * OpenGL, Vulkan and embedded hosts retain their native implementation behind
 * this interface. Offscreen/headless contexts need not expose an endpoint.
 * All operations belong to the owning native-context thread, including provider
 * installation, resize notifications and cleanup. Enqueue changes on the owning
 * application; changing a render path does not change the presentation backend.
 *
 * <p>No custom provider is installed by default. The endpoint then calls the
 * native presenter exactly once without allocating a per-frame request. A
 * provider can request normal presentation or handle it itself, for example
 * through a future frame-generation swapchain integration. Installing a provider
 * does not itself implement frame generation or imply support for an SDK.</p>
 *
 * <pre>{@code
 * // 第一步：在应用初始化后取得窗口对应的呈现端点；离屏上下文可能返回 null。
 * RGIPresent output = app.getContext().getRGIPresent();
 * // 第二步：在拥有该窗口的应用线程安装提供者；保持普通渲染流程不变。
 * app.enqueue(() -> {
 *     if (output != null) {
 *         output.setCustomPresent(new RGICustomPresent() {
 *             public Action present(RGIPresent.Frame frame) {
 *                 // 查询借用的后端句柄或准备外部 SDK；默认继续原生呈现。
 *                 return Action.NATIVE;
 *             }
 *         });
 *     }
 *     return null;
 * });
 * // 第三步：返回 HANDLED 的提供者必须实际完成并负责自己的同步/资源寿命。
 * // 第四步：在同一线程恢复默认；切换和销毁会先等待原生资源使用结束。
 * app.enqueue(() -> { output.setCustomPresent(null); return null; });
 * }</pre>
 */
public interface RGIPresent extends AutoCloseable {
    enum Backend {
        OPENGL, VULKAN, HOST
    }

    enum ColorEncoding {
        LINEAR, SRGB, SCRGB, HDR10
    }

    enum Outcome {
        NATIVE_PRESENTED, CUSTOM_HANDLED, SKIPPED
    }

    /** Immutable surface description; generation changes invalidate borrowed backbuffers. */
    final class Surface {
        public final Backend backend;
        public final int width;
        public final int height;
        public final ColorEncoding encoding;
        public final long generation;

        public Surface(Backend backend, int width, int height, ColorEncoding encoding, long generation) {
            if (width < 0 || height < 0 || generation < 0) {
                throw new IllegalArgumentException("Invalid presentation surface");
            }
            this.backend = Objects.requireNonNull(backend);
            this.width = width;
            this.height = height;
            this.encoding = Objects.requireNonNull(encoding);
            this.generation = generation;
        }
    }

    /**
     * Borrowed callback view, reused on subsequent frames. Do not retain it or
     * its native resources beyond the callback without independent ownership.
     * Rendered frame numbers do not count interpolated/displayed frames.
     */
    interface Frame {
        long getRenderedFrameNumber();

        Surface getSurface();

        FrameBuffer getSourceFrameBuffer();

        int getSyncInterval();

        /** Changes this request only; zero disables synchronization if supported by the driver. */
        void setSyncInterval(int interval);

        /** Borrow a backend-specific extension, or null when unavailable. */
        <T> T getNativeAccess(Class<T> type);
    }

    Surface getSurface();

    RGICustomPresent getCustomPresent();

    /** Borrow a backend extension for provider setup on this endpoint's owner thread. */
    <T> T getNativeAccess(Class<T> type);

    /** Install or replace on the owning thread; null restores ordinary presentation. */
    void setCustomPresent(RGICustomPresent provider);

    /** Host entry after rendering. Application code normally lets its context call this. */
    Outcome present();

    /** Releases provider/presentation ownership; the host still owns its native context. */
    @Override
    void close();
}
