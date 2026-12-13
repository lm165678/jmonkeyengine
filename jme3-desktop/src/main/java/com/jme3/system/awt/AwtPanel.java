/*
 * Copyright (c) 2009-2021 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.system.awt;

import com.jme3.post.SceneProcessor;
import com.jme3.profile.AppProfiler;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.texture.FrameBuffer;
import com.jme3.util.BufferUtils;
import com.jme3.util.Screenshots;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferStrategy;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

public class AwtPanel extends Canvas implements SceneProcessor {

    private static final Logger logger = Logger.getLogger(AwtPanel.class.getName());

    private boolean attachAsMain = false;

    private BufferedImage img;
    private FrameBuffer fb;
    private final com.jme3.texture.Image.Format colorFormat;
    private boolean srgb = false;
    private com.jme3.asset.AssetManager presentationAssets;
    private java.util.function.Supplier<com.jme3.asset.AssetManager> defaultPresentationAssets;
    private boolean presentationConfigured;
    private boolean srgbOutputDithering;

    void inheritShaderSrgbOutput(java.util.function.Supplier<com.jme3.asset.AssetManager> assets) {
        defaultPresentationAssets = assets;
    }
    private com.jme3.renderer.SrgbPresentation presentation;

    /**
     * Selects an owned float composition target and shader sRGB encoding before
     * AWT readback. Direct construction defaults to disabled; application-owned
     * AwtPanelsContext panels inherit AppSettings at initialization unless overridden.
     * Null explicitly restores constructor sRGB behavior.
     * Call on the render thread. Attached processors are reshaped on a switch.
     * Tonemapping must be supplied by the application. Unsupported GPUs throw.
     * <pre>{@code
     * // 第一步：保持颜色纹理的 GammaCorrection 解码，绑定面板视口。
     * panel.attachTo(false, app.getViewPort());
     * // 第二步：渲染线程开启；先在线性浮点缓冲完成后处理和 UI 合成。
     * app.enqueue(() -> panel.setShaderSrgbOutput(app.getAssetManager()));
     * // 第三步：读回前自动编码一次；传 null 恢复原来的硬件 sRGB 路径。
     * app.enqueue(() -> panel.setShaderSrgbOutput(null));
     * }</pre>
     * @param assets asset manager to enable, or null to disable
     */
    public void setShaderSrgbOutput(com.jme3.asset.AssetManager assets) {
        presentationConfigured = true;
        if (presentationAssets == assets) {
            return;
        }
        if (assets != null && rm != null
                && !rm.getRenderer().getCaps().contains(com.jme3.renderer.Caps.HalfFloatColorBufferRGBA)
                && !rm.getRenderer().getCaps().contains(com.jme3.renderer.Caps.FloatColorBufferRGBA)) {
            throw new UnsupportedOperationException("Float color targets are required");
        }
        presentationAssets = assets;
        if (isInitialized()) {
            reshapeInThread(renderedWidth, renderedHeight);
        }
    }

    /**
     * Applies SDR output dithering when shader sRGB is enabled. Call on the
     * render thread; false restores the original output without resizing.
     */
    public void setSrgbOutputDithering(boolean enabled) {
        if (srgbOutputDithering != enabled) {
            srgbOutputDithering = enabled;
            if (presentation != null) {
                presentation.setOutputDithering(enabled);
            }
        }
    }

    /** Whether shader encoding is configured; inherited defaults apply at initialization. */
    public boolean isShaderSrgbOutput() {
        return presentationAssets != null;
    }

    private FrameBuffer readbackTarget() {
        return presentation == null ? fb : presentation.encode(rm);
    }
    private ByteBuffer byteBuf;
    private IntBuffer intBuf;
    private RenderManager rm;
    private PaintMode paintMode;
    private final java.util.List<ViewPort> viewPorts = new ArrayList<>();

    // Visibility/drawing vars
    private BufferStrategy strategy;
    private final AtomicBoolean hasNativePeer = new AtomicBoolean(false);
    private volatile int nativePeerRevision;
    private final AtomicBoolean showing = new AtomicBoolean(false);
    private final AtomicBoolean repaintRequest = new AtomicBoolean(false);

    // Reshape vars
    private volatile int renderedWidth = 1;
    private volatile int renderedHeight = 1;
    private int newWidth = 1;
    private int newHeight = 1;
    private final AtomicBoolean reshapeNeeded = new AtomicBoolean(false);
    private final Object lock = new Object();
    private final List<CompletableFuture<Void>> presentationRequests = new ArrayList<>();
    private final List<CompletableFuture<Void>> imagePresentationRequests = new ArrayList<>();

    /**
     * Waits for presentation of the next frame captured by this panel. Call on
     * the render thread AFTER successfully rendering the desired scene. This
     * does not render, wait for asset streaming, or inspect pixel brightness.
     * Hidden panels wait until visible; callers must cancel abandoned requests.
     * Completion runs on the presenting thread (EDT for repaint mode), so UI
     * consumers should dispatch to EDT. Cleanup cancels outstanding requests.
     * No GPU fence or polling is added when nobody requests notification.
     * <pre>{@code
     * // 第一步：在渲染线程完成新场景的一帧渲染。
     * renderManager.render(tpf, true);
     * // 第二步：等待面板呈现该帧后，在 EDT 关闭加载提示。
     * CompletableFuture<Void> shown = panel.awaitFramePresentation();
     * shown.thenRun(() -> EventQueue.invokeLater(loadingDialog::dispose));
     * // 第三步：切换场景或关闭编辑器时取消旧请求，不影响正常绘制。
     * // shown.cancel(false);
     * }</pre>
     *
     * @return a cancellable notification, not a guarantee of monitor scanout
     */
    public CompletableFuture<Void> awaitFramePresentation() {
        CompletableFuture<Void> request = new CompletableFuture<>();
        synchronized (lock) {
            presentationRequests.add(request);
        }
        request.whenComplete((ignored, failure) -> {
            synchronized (lock) {
                presentationRequests.remove(request);
                imagePresentationRequests.remove(request);
            }
        });
        repaintRequest.set(true);
        return request;
    }

    private List<CompletableFuture<Void>> takePresentationRequests(boolean capturedImage) {
        synchronized (lock) {
            List<CompletableFuture<Void>> source = capturedImage
                    ? imagePresentationRequests : presentationRequests;
            if (source.isEmpty()) {
                return java.util.Collections.emptyList();
            }
            List<CompletableFuture<Void>> requests = new ArrayList<>(source);
            source.clear();
            return requests;
        }
    }

    private void completePresentation(List<CompletableFuture<Void>> requests) {
        for (CompletableFuture<Void> request : requests) {
            request.complete(null);
        }
    }

    public AwtPanel(PaintMode paintMode) {
        this(paintMode, false);
    }

    public AwtPanel(PaintMode paintMode, boolean srgb) {
        this(paintMode, srgb, 24);
    }

    /**
     * Creates a panel for context-specific subclasses. Construct on the EDT;
     * attach viewports on the owning render thread through the context.
     * The public constructors use 24-bit RGB by default.
     *
     * @param paintMode AWT painting mode
     * @param srgb whether to request an sRGB framebuffer
     * @param bitsPerPixel 32 for RGBA8; other values use RGB8
     */
    protected AwtPanel(PaintMode paintMode, boolean srgb, int bitsPerPixel) {
        this.colorFormat = bitsPerPixel == 32 ? com.jme3.texture.Image.Format.RGBA8
                : com.jme3.texture.Image.Format.RGB8;
        this.paintMode = paintMode;
        this.srgb = srgb;
        if (paintMode == PaintMode.Accelerated) {
            setIgnoreRepaint(true);
        }

        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                updateRenderSize();
            }
            @Override
            public void componentMoved(ComponentEvent event) {
                updateRenderSize();
            }
        });
        addPropertyChangeListener("graphicsConfiguration", event -> updateRenderSize());
    }

    /**
     * Converts logical AWT X units to the current framebuffer's device pixels.
     * AwtMouseInput uses this automatically; manual picking must scale exactly once.
     * At 100% the ratio is one. A panel without a display uses logical pixels.
     * <pre>{@code
     * // 第一步：AWT 面板按显示器缩放创建物理像素帧缓冲，无需禁用系统 DPI。
     * // 第二步：手工处理 AWT 点击时转换为与 Camera 相同的像素坐标。
     * float x = (float) (event.getX() * panel.getFramebufferScaleX());
     * float y = (float) ((panel.getHeight() - event.getY()) * panel.getFramebufferScaleY());
     * // 第三步：跨屏移动或调整窗口会自动重建；不要再次缩放引擎鼠标事件。
     * }</pre>
     * @return framebuffer pixels per logical X unit
     */
    public double getFramebufferScaleX() {
        return renderedWidth / (double) Math.max(1, getWidth());
    }

    /**
     * Y counterpart of getFramebufferScaleX(), for manual AWT picking.
     * @return framebuffer pixels per logical Y unit
     */
    public double getFramebufferScaleY() {
        return renderedHeight / (double) Math.max(1, getHeight());
    }

    private void updateRenderSize() {
        GraphicsConfiguration configuration = getGraphicsConfiguration();
        AffineTransform scale = configuration == null ? new AffineTransform() : configuration.getDefaultTransform();
        int width = Math.max(1, (int) Math.round(getWidth() * scale.getScaleX()));
        int height = Math.max(1, (int) Math.round(getHeight() * scale.getScaleY()));
        synchronized (lock) {
            if (width != newWidth || height != newHeight) {
                newWidth = width;
                newHeight = height;
                reshapeNeeded.set(true);
            }
        }
    }

    @Override
    public void addNotify() {
        super.addNotify();
        updateRenderSize();

        synchronized (lock) {
            nativePeerRevision++;
            hasNativePeer.set(true);
        }

        requestFocusInWindow();
    }

    @Override
    public void removeNotify() {
        synchronized (lock) {
            hasNativePeer.set(false);
            nativePeerRevision++;
        }

        super.removeNotify();
    }

    @Override
    public void paint(Graphics g) {
        Graphics2D g2d = (Graphics2D) g;
        List<CompletableFuture<Void>> presented = java.util.Collections.emptyList();
        synchronized (lock) {
            if (img != null) {
                g2d.drawImage(img, 0, getHeight(), getWidth(), 0,
                        0, 0, img.getWidth(), img.getHeight(), null);
                if (isShowing() && getWidth() > 0 && getHeight() > 0) {
                    presented = takePresentationRequests(true);
                }
            }
        }
        completePresentation(presented);
    }

    public boolean checkVisibilityState() {
        if (!hasNativePeer.get()) {
            if (strategy != null) {
//                strategy.dispose();
                strategy = null;
            }
            return false;
        }

        boolean currentShowing = isShowing();
        showing.set(currentShowing);
        return currentShowing;
    }

    public void repaintInThread() {
        if (!isInitialized()) {
            return;
        }
        // Convert screenshot.
        byteBuf.clear();
        rm.getRenderer().readFrameBuffer(readbackTarget(), byteBuf);

        synchronized (lock) {
            // All operations on img must be synchronized
            // as it is accessed from EDT.
            Screenshots.convertScreenShot2(intBuf, img);
            // An older EDT paint must not acknowledge a newly requested frame.
            imagePresentationRequests.addAll(presentationRequests);
            presentationRequests.clear();
            repaint();
        }
    }

    public void drawFrameInThread() {
        if (!isInitialized()) {
            return;
        }
        // Convert screenshot.
        byteBuf.clear();
        rm.getRenderer().readFrameBuffer(readbackTarget(), byteBuf);
        Screenshots.convertScreenShot2(intBuf, img);

        synchronized (lock) {
            // All operations on strategy should be synchronized (?)
            if (strategy == null) {
                try {
                    createBufferStrategy(1,
                            new BufferCapabilities(
                                    new ImageCapabilities(true),
                                    new ImageCapabilities(true),
                                    BufferCapabilities.FlipContents.UNDEFINED)
                    );
                } catch (AWTException ex) {
                    logger.log(Level.WARNING, "Failed to create buffer strategy!", ex);
                }
                strategy = getBufferStrategy();
            }

            // Draw screenshot.
            do {
                do {
                    Graphics2D g2d = (Graphics2D) strategy.getDrawGraphics();
                    if (g2d == null) {
                        logger.log(Level.WARNING, "OGL: DrawGraphics was null.");
                        return;
                    }

                    g2d.setRenderingHint(RenderingHints.KEY_RENDERING,
                            RenderingHints.VALUE_RENDER_SPEED);

                    if (img != null) {
                g2d.drawImage(img, 0, getHeight(), getWidth(), 0,
                        0, 0, img.getWidth(), img.getHeight(), null);
            }
                    g2d.dispose();
                    strategy.show();
                } while (strategy.contentsRestored());
            } while (strategy.contentsLost());
        }
        completePresentation(takePresentationRequests(false));
        completePresentation(takePresentationRequests(true));
    }

    public boolean isActiveDrawing() {
        return paintMode != PaintMode.OnRequest && showing.get();
    }

    /**
     * Attach on the render thread. A panel may become visible on EDT before the
     * first viewport render calls initialize; those early frames are skipped and
     * pending size changes retained. Visibility alone never initializes a panel.
     * <pre>{@code
     * // 第一步：EDT 创建并加入 AWT 面板；尚未绑定视口时不会读取帧缓冲。
     * // 第二步：在渲染线程绑定视口，第一次渲染自动完成初始化。
     * application.enqueue(() -> panel.attachTo(true, application.getViewPort()));
     * // 第三步：EDT 调整面板大小；初始化前的尺寸变化也会在就绪后生效。
     * }</pre>
     * @param overrideMainFramebuffer whether to replace the default framebuffer
     * @param vps viewports to display, ending with the viewport receiving this processor
     */
    public void attachTo(boolean overrideMainFramebuffer, ViewPort... vps) {
        if (!viewPorts.isEmpty()) {
            for (ViewPort vp : viewPorts) {
                vp.setOutputFrameBuffer(null);
            }
            viewPorts.get(viewPorts.size() - 1).removeProcessor(this);
        }

        viewPorts.addAll(Arrays.asList(vps));
        viewPorts.get(viewPorts.size() - 1).addProcessor(this);

        this.attachAsMain = overrideMainFramebuffer;
    }

    @Override
    public void initialize(RenderManager rm, ViewPort vp) {
        if (this.rm == null) {
            // First time called in OGL thread
            this.rm = rm;
            if (!presentationConfigured && defaultPresentationAssets != null) {
                com.jme3.asset.AssetManager assets = defaultPresentationAssets.get();
                if (assets != null) {
                    if (rm.getRenderer().getCaps().contains(com.jme3.renderer.Caps.HalfFloatColorBufferRGBA)
                            || rm.getRenderer().getCaps().contains(com.jme3.renderer.Caps.FloatColorBufferRGBA)) {
                        presentationAssets = assets;
                    } else {
                        logger.warning("Float presentation unsupported; retaining the AWT target");
                    }
                }
            }
            defaultPresentationAssets = null;
            reshapeInThread(1, 1);
        }
    }

    private void reshapeInThread(int width, int height) {
        byteBuf = BufferUtils.ensureLargeEnough(byteBuf, width * height * 4);
        intBuf = byteBuf.asIntBuffer();

        if (presentation != null) {
            presentation.close();
            presentation = null;
            fb = null;
        } else if (fb != null) {
            fb.dispose();
            fb = null;
        }

        if (presentationAssets != null) {
            presentation = new com.jme3.renderer.SrgbPresentation(
                    presentationAssets, rm.getRenderer(), width, height);
            presentation.setOutputDithering(srgbOutputDithering);
            fb = presentation.getCompositionTarget();
        } else {
            fb = new FrameBuffer(width, height, 1);
            fb.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(com.jme3.texture.Image.Format.Depth));
            fb.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(colorFormat));
            fb.setSrgb(srgb);
        }

        if (attachAsMain) {
            rm.getRenderer().setMainFrameBufferOverride(fb);
        }

        synchronized (lock) {
            img = new BufferedImage(width, height, BufferedImage.TYPE_INT_BGR);
        }

        renderedWidth = width;
        renderedHeight = height;

        for (ViewPort vp : viewPorts) {
            if (!attachAsMain) {
                vp.setOutputFrameBuffer(fb);
            }
            vp.getCamera().resize(width, height, true);

            // NOTE: Hack alert. This is done ONLY for custom framebuffers.
            // Main framebuffer should use RenderManager.notifyReshape().
            for (SceneProcessor sp : vp.getProcessors()) {
                if (!attachAsMain && sp instanceof com.jme3.post.FilterPostProcessor
                        && sp.isInitialized()) {
                    ((com.jme3.post.FilterPostProcessor) sp).setFinalOutputFrameBuffer(fb);
                }
                sp.reshape(vp, width, height);
            }
        }
    }

    @Override
    public boolean isInitialized() {
        return rm != null && fb != null;
    }

    @Override
    public void preFrame(float tpf) {
    }

    @Override
    public void postQueue(RenderQueue rq) {
    }

    @Override
    public void invalidate() {
        // For "PaintMode.OnDemand" only.
        repaintRequest.set(true);
    }

    void onFrameEnd() {
        // createPanel publishes to the context before the enqueued attachTo runs.
        // Never allocate fb early: doing so previously made isInitialized() true
        // and prevented the viewport from ever supplying the RenderManager.
        if (!isInitialized()) {
            return;
        }
        // A monitor-scale change may happen without a logical component resize.
        updateRenderSize();
        if (reshapeNeeded.getAndSet(false)) {
            int width;
            int height;
            synchronized (lock) {
                width = newWidth;
                height = newHeight;
            }
            reshapeInThread(width, height);
        } else {
            if (!checkVisibilityState()) {
                releaseNativePresentation();
                return;
            }
            FrameResult result = presentNativeFrame(rm, fb, presentation);
            if (result == FrameResult.RETRY) {
                return;
            }
            if (result == FrameResult.PRESENTED) {
                completePresentation(takePresentationRequests(false));
                completePresentation(takePresentationRequests(true));
                return;
            }

            switch (paintMode) {
                case Accelerated:
                    drawFrameInThread();
                    break;
                case Repaint:
                    repaintInThread();
                    break;
                case OnRequest:
                    if (repaintRequest.getAndSet(false)) {
                        repaintInThread();
                    }
                    break;
            }
        }
    }

    /** RETRY keeps presentation requests pending without creating an AWT buffer strategy. */
    public enum FrameResult {
        AWT, RETRY, PRESENTED
    }

    /**
     * Render-thread presentation hook for hosts supporting both ordinary and
     * shader-encoded panels. A temporary native outage must not start a second
     * presenter on the same peer.
     * <pre>{@code
     * // 第一步：在渲染线程选择面板当前的输出，output 为空时直接使用 target。
     * FrameBuffer source = output == null ? target : output.encode(manager);
     * // 第二步：不支持原生呈现时返回 AWT，临时无法呈现时等待下一帧。
     * if (!host.supported()) {
     *     return FrameResult.AWT;
     * }
     * return host.present(source) ? FrameResult.PRESENTED : FrameResult.RETRY;
     * }</pre>
     * @param manager panel render manager
     * @param target current panel framebuffer
     * @param output optional shader presentation
     * @return presentation status, defaulting to AWT for ordinary panels
     */
    protected FrameResult presentNativeFrame(RenderManager manager, FrameBuffer target,
            com.jme3.renderer.SrgbPresentation output) {
        return output != null && presentNative(manager, output) ? FrameResult.PRESENTED : FrameResult.AWT;
    }

    /**
     * Presents the panel's completed linear composition on the render thread.
     * The default returns false and uses the normal AWT paint mode.
     */
    protected boolean presentNative(RenderManager manager, com.jme3.renderer.SrgbPresentation output) {
        return false;
    }

    /** Releases platform-owned output on the render thread. */
    protected void releaseNativePresentation() {
    }

    /** Identifies the current AWT peer across docking, removal and recreation. */
    protected final int getNativePeerRevision() {
        return nativePeerRevision;
    }

    @Override
    public void postFrame(FrameBuffer out) {
        if (!attachAsMain && out != fb) {
            for (ViewPort viewport : viewPorts) {
                for (SceneProcessor processor : viewport.getProcessors()) {
                    if (processor instanceof com.jme3.post.FilterPostProcessor
                            && ((com.jme3.post.FilterPostProcessor) processor).getFinalOutputFrameBuffer() == fb) {
                        return;
                    }
                }
            }
            throw new IllegalStateException("Why did you change the output framebuffer?");
        }

        // onFrameEnd();
    }

    @Override
    public void reshape(ViewPort vp, int w, int h) {
    }

    @Override
    public void cleanup() {
        List<CompletableFuture<Void>> requests = takePresentationRequests(false);
        List<CompletableFuture<Void>> captured = takePresentationRequests(true);
        for (CompletableFuture<Void> request : requests) {
            request.cancel(false);
        }
        for (CompletableFuture<Void> request : captured) {
            request.cancel(false);
        }
        releaseNativePresentation();
    }

    @Override
    public void setProfiler(AppProfiler profiler) {
        // not implemented
    }
}
