/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.RenderManager;
import com.jme3.renderer.SrgbPresentation;
import com.jme3.renderer.rgi.RGILegacyBackend;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.system.AppSettings;
import com.jme3.system.awt.AwtPanel.FrameResult;
import com.jme3.texture.FrameBuffer;
import java.awt.AWTException;
import java.awt.Canvas;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.awt.AWTVK;

/**
 * Opt-in host for one reusable editor canvas. The normal offscreen device
 * serves tools before a peer exists. The visible viewer uses its own device
 * and swapchain. The editor retains the same renderer and render manager.
 * All operations below run on the context thread, outside recording scopes.
 * <pre>{@code
 * // 第一步：仅为编辑器的内部 AWT 上下文选用此类，保留 Vulkan API 版本。
 * settings.putInteger("VulkanApiVersion", settings.getVulkanApiVersion());
 * settings.setCustomRenderer(VulkanPanelContext.class);
 * // 第二步：面板可见后，在绘制前切换设备，重建编辑器自己的渲染状态。
 * if (host.openViewer(manager, panel, revision)) {
 *     refreshEditorViews();
 * }
 * // 第三步：在面板的 presentNativeFrame 中原样返回呈现结果，AWT 表示恢复读回。
 * FrameResult result = host.present(panel, revision, manager, target, output);
 * // 第四步：隐藏时只分离窗口。确认最后一个场景关闭后释放整个预览设备。
 * host.detachPanel();
 * if (host.closeViewer(manager)) {
 *     refreshEditorViews();
 * }
 * }</pre>
 * This is an editor integration hook. Ordinary windows, canvases and offscreen
 * applications do not select this host.
 */
public final class VulkanPanelContext extends VulkanOffscreenContext {
    private static final Logger LOG = Logger.getLogger(VulkanPanelContext.class.getName());
    private final VulkanPresentImage image = new VulkanPresentImage();
    private VulkanDrv device;
    private PanelRenderer facade;
    private FrameBuffer defaultTarget;
    private PanelSurface surface;
    private VulkanSwapchain chain;
    private boolean viewerOpen;
    private boolean fallback;
    private int peerRevision;

    private static final class PanelSurface implements VulkanSurfaceProvider {
        private final Canvas panel;
        private final int version;

        PanelSurface(Canvas panel, int version) {
            this.panel = panel;
            this.version = version;
        }

        @Override
        public int apiVersion() {
            return version;
        }

        @Override
        public String[] extensions() {
            return new String[]{KHRSurface.VK_KHR_SURFACE_EXTENSION_NAME, AWTVK.getSurfaceExtensionName()};
        }

        @Override
        public long createSurface(VkInstance instance) {
            try {
                return AWTVK.create(panel, instance);
            } catch (AWTException failure) {
                throw new IllegalStateException("Cannot create the viewer surface", failure);
            }
        }
    }

    private static RGILegacyBackend adapter(VulkanDrv driver) {
        return (RGILegacyBackend) ((RGIRenderer) driver.RGICreateRenderer()).getRGI();
    }

    private static final class PanelRenderer extends RGIRenderer {
        private FrameBuffer override;
        private boolean viewing;

        PanelRenderer(VulkanDrv driver) {
            super(adapter(driver));
        }

        @Override
        public void setMainFrameBufferOverride(FrameBuffer target) {
            override = target;
            if (viewing) {
                super.setMainFrameBufferOverride(target);
            }
        }

        void bindViewer() {
            viewing = true;
            super.setMainFrameBufferOverride(override);
        }

        void replace(RenderManager manager, VulkanDrv next, FrameBuffer target, boolean forViewer) {
            RGILegacyBackend backend = adapter(next);
            int filter = getDefaultAnisotropicFilter();
            boolean coverage = getAlphaToCoverage();
            boolean linearize = isLinearizeSrgbImages();
            boolean srgb = isMainFrameBufferSrgb();
            manager.cleanupRenderPaths();
            cleanup();
            initializeReplacement(backend);
            next.setDefaultFrameBuffer(target);
            setMainFrameBufferSrgb(srgb);
            setLinearizeSrgbImages(linearize);
            setDefaultAnisotropicFilter(filter);
            setAlphaToCoverage(coverage);
            viewing = false;
            if (forViewer) {
                bindViewer();
            }
        }
    }

    @Override
    protected Backend createPlatformBackend(AppSettings applied) {
        device = new VulkanDrv(applied);
        try {
            facade = new PanelRenderer(device);
        } catch (RuntimeException | Error failure) {
            device.RGICloseResourceCommands();
            throw failure;
        }
        return new Backend() {
            @Override
            public RGIRenderer renderer() {
                return facade;
            }

            @Override
            public void setDefaultTarget(FrameBuffer target) {
                defaultTarget = target;
                device.setDefaultFrameBuffer(target);
            }

            @Override
            public void close() {
                detachPanel();
                surface = null;
                viewerOpen = false;
                fallback = false;
            }
        };
    }

    private void replaceDevice(RenderManager manager, VulkanDrv next, boolean forViewer) {
        try {
            facade.replace(manager, next, defaultTarget, forViewer);
            device = next;
        } catch (RuntimeException | Error failure) {
            next.RGICloseResourceCommands();
            throw failure;
        }
    }

    /** @return whether the render thread has opened a native or fallback viewer */
    public boolean isViewerOpen() {
        return viewerOpen;
    }

    /** @return true when the editor must restore its per-device state before drawing */
    public boolean openViewer(RenderManager manager, Canvas panel, int revision) {
        if (viewerOpen || !panel.isShowing() || panel.getWidth() <= 0 || panel.getHeight() <= 0) {
            return false;
        }
        AppSettings settings = getSettings();
        PanelSurface candidate = new PanelSurface(panel, settings.getVulkanApiVersion());
        VulkanDrv next;
        try {
            next = new VulkanDrv(candidate, settings);
        } catch (RuntimeException | LinkageError unavailable) {
            if (panel.isShowing()) {
                facade.bindViewer();
                viewerOpen = true;
                fallback = true;
                LOG.log(Level.WARNING, "Using AWT readback for this viewer session", unavailable);
            }
            return false;
        }
        replaceDevice(manager, next, true);
        surface = candidate;
        peerRevision = revision;
        viewerOpen = true;
        return true;
    }

    /** Retires the old peer without dropping the scene when a tab is hidden. */
    public void detachPanel() {
        image.invalidate();
        if (chain != null) {
            chain.close();
            chain = null;
        }
        if (surface != null && device.nativePresentationSurface() != 0) {
            device.releasePresentationSurface();
        }
    }

    /**
     * Called at the confirmed last close, after detaching scene processors.
     * The fresh offscreen device has no viewer assets or window surface.
     * @return true if the renderer changed devices
     */
    public boolean closeViewer(RenderManager manager) {
        if (!viewerOpen) {
            return false;
        }
        detachPanel();
        replaceDevice(manager, new VulkanDrv(getSettings()), false);
        surface = null;
        viewerOpen = false;
        fallback = false;
        return true;
    }

    /**
     * Present the completed panel target on the context thread. A lost peer
     * is retried on the next frame. Unsupported window systems retain AWT.
     * @return whether to acknowledge the frame, retry, or use AWT
     */
    public FrameResult present(Canvas panel, int revision, RenderManager manager,
            FrameBuffer target, SrgbPresentation output) {
        if (fallback || surface == null || surface.panel != panel) {
            return FrameResult.AWT;
        }
        if (!panel.isShowing()) {
            return FrameResult.RETRY;
        }
        int width = target.getWidth();
        int height = target.getHeight();
        try {
            if (revision != peerRevision) {
                detachPanel();
            }
            if (device.nativePresentationSurface() == 0) {
                try {
                    device.attachPresentationSurface();
                } catch (IllegalStateException unavailable) {
                    if (!panel.isShowing()) {
                        return FrameResult.RETRY;
                    }
                    throw new UnsupportedOperationException("Cannot reattach the AWT peer", unavailable);
                }
                peerRevision = revision;
            }
            if (chain == null) {
                chain = new VulkanSwapchain(device, true);
            }
            VulkanSurfaceFormat.Request request = VulkanSurfaceFormat.Request.SHADER;
            if (chain.requiresReplacement(width, height, false, request)) {
                try {
                    if (!chain.replace(width, height, false, request)) {
                        return FrameResult.RETRY;
                    }
                } catch (VulkanSwapchain.SurfaceLost lost) {
                    throw lost;
                } catch (IllegalStateException failure) {
                    // A different native presenter may already own this peer.
                    if (chain.handle() != 0) {
                        throw failure;
                    }
                    throw new UnsupportedOperationException("Cannot create the viewer swapchain", failure);
                }
            }
            boolean hardware = chain.surfaceFormat().hardwareSrgb;
            if (output == null && hardware) {
                throw new UnsupportedOperationException("Raw AWT output requires a UNORM surface");
            }
            FrameBuffer source = output == null || hardware ? target : output.encode(manager);
            device.preparePresentationImage(source, image);
            return chain.present(image) ? FrameResult.PRESENTED : FrameResult.RETRY;
        } catch (VulkanSwapchain.SurfaceLost lost) {
            detachPanel();
            return FrameResult.RETRY;
        } catch (UnsupportedOperationException | LinkageError unavailable) {
            detachPanel();
            fallback = true;
            LOG.log(Level.WARNING, "Falling back to AWT readback", unavailable);
            return FrameResult.AWT;
        }
    }
}
