/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

/**
 * Borrowed Vulkan interop for an RGICustomPresent provider. All handles belong
 * to the context and are valid only on its owner thread and current surface
 * generation. Do not destroy them. Queue operations issued synchronously from
 * a present callback are serialized after the host's CPU submissions. Native
 * plugins must separately track GPU completion for their own resources.
 *
 * <pre>{@code
 * // 第一步：在 RGICustomPresent.attached 中取得本后端的借用句柄。
 * RGIVulkanPresentAccess access = endpoint.getNativeAccess(RGIVulkanPresentAccess.class);
 * // 第二步：在 present 回调中读取已转为 TRANSFER_SRC 的单采样图像。
 * long renderedImage = access.getRenderedImage();
 * // 第三步：自定义插件提交自己的 GPU 工作和呈现后返回 HANDLED。
 * // 普通转交返回 NATIVE；resize 后重新获取图像，detached 时释放插件自有资源。
 * }</pre>
 * For native output set the options on AppSettings before starting Display.
 * Live changes belong on the context thread and apply at the next frame boundary.
 * The app can restore the default transfer without replacing the Vulkan device.
 * <pre>{@code
 * // 第一步：请求硬件 sRGB。缺少兼容格式时保留 Shader 编码。
 * settings.setGammaCorrection(true);
 * settings.setShaderSrgbOutput(false);
 * // 第二步：在支持 HDR 的显示器上优先使用 scRGB，否则按上面的 SDR 设置输出。
 * settings.setHdrDisplayOutput(true);
 * // 第三步：运行时在渲染线程检查实际输出，恢复默认 SDR。
 * app.enqueue(() -> {
 *     RGIPresent present = app.getContext().getRGIPresent();
 *     boolean hdr = present.getSurface().encoding == RGIPresent.ColorEncoding.SCRGB;
 *     AppSettings live = app.getContext().getSettings();
 *     live.setHdrDisplayOutput(false);
 *     live.setShaderSrgbOutput(true);
 *     return null;
 * });
 * }</pre>
 * The source is always linear RGBA16F. A custom provider that takes ownership
 * negotiates its own output, releases the host chain via releaseNativeSwapchain
 * and restores native output by detaching. Handles are unavailable during attachment.
 */
public interface RGIVulkanPresentAccess {
    long getInstance();
    long getPhysicalDevice();
    long getDevice();
    long getQueue();
    int getQueueFamily();
    long getSurface();
    long getSwapchain();
    long getRenderedImage();
    int getRenderedImageFormat();
    /**
     * Last host blit source. Shader SDR is encoded RGBA8, hardware sRGB uses
     * linear RGBA16F before conversion, and HDR uses display-scaled scRGB.
     * Borrow only until the next frame or surface change. Returns null before
     * the first native blit or during custom swapchain ownership.
     */
    com.jme3.texture.FrameBuffer getNativeOutputFrameBuffer();
    /** True when native presentation performs sRGB encoding in the final transfer. */
    default boolean isHardwareSrgbOutputActive() {
        return false;
    }

    /** Monitor SDR white in linear scRGB units for native HDR, otherwise one. */
    default float getSdrWhiteLevel() {
        return 1f;
    }

    /** Native HDR maximum luminance relative to SDR white, otherwise one. */
    default float getHdrHeadroom() {
        return 1f;
    }

    /** Successful native host presents; excludes HANDLED provider/generated frames. */
    long getNativePresentCount();

    /**
     * Release the host swapchain before a provider creates its own on this
     * surface. Call once from attached, on the owner thread. Subsequent callbacks
     * must return HANDLED; the provider owns acquire/submit/present and must drain
     * and destroy its own chain in detached/beforeSurfaceChange. Removing the
     * provider automatically recreates native presentation at the next boundary.
     * Borrowed host swapchain handles become invalid immediately. This explicit
     * transition waits for prior GPU use; it is never part of ordinary frames.
     */
    void releaseNativeSwapchain();
}
