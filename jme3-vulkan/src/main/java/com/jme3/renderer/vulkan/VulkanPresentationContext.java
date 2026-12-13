/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.app.SceneServicesState;
import com.jme3.app.SimpleApplication;
import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.post.WorldSettings.DisplayOutput;
import com.jme3.post.WorldSettings.SdrOutput;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIPresent;
import com.jme3.renderer.rgi.RGIPresentController;
import com.jme3.renderer.rgi.RGIPresentDriver;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeSystem;
import com.jme3.system.SystemListener;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image.Format;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.ui.Picture;

/** Shared Vulkan WSI path for a native window and an embedded AWT peer. */
abstract class VulkanPresentationContext extends VulkanOffscreenContext {
    private volatile boolean autoFlush = true;
    private volatile RGIPresentController presentation;

    VulkanPresentationContext() {
        super(true);
    }

    @Override
    public RGIPresent getRGIPresent() {
        return presentation;
    }

    @Override
    public void setAutoFlushFrames(boolean enabled) {
        autoFlush = enabled;
    }

    @Override
    protected Format defaultColorFormat() {
        return Format.RGBA16F;
    }

    @Override
    protected void validate(AppSettings value) {
        boolean currentDisplay = getType() == Type.Display && value.isFullscreen()
                && value.getWidth() == -1 && value.getHeight() == -1;
        if (!currentDisplay && (value.getWidth() <= 0 || value.getHeight() <= 0)) {
            throw new IllegalArgumentException("Presentation dimensions must be positive");
        }
        if (!value.isRgiBypass()) {
            throw new UnsupportedOperationException("Vulkan presentation currently requires RGIBypass=true");
        }
    }

    class PresentationBackend implements Backend, RGIPresentDriver, RGIVulkanPresentAccess {
        final VulkanDrv driver;
        private final Renderer renderer;
        private final VulkanSwapchain chain;
        private final VulkanPresentImage image = new VulkanPresentImage();
        final AppSettings applied;
        private FrameBuffer output;
        private FrameBuffer resolved;
        private FrameBuffer encoded;
        private Texture2D linearColor;
        private AssetManager assets;
        private Material sdrMaterial;
        private Material hdrMaterial;
        private boolean displayHdr;
        private float sdrWhite = 1f;
        private float headroom = 1f;
        private boolean dither;
        private SdrOutput sdrOutput = SdrOutput.APPLICATION;
        private boolean hardwareSrgb;
        private boolean scRgb;
        private Picture blitQuad;
        private Camera blitCamera;
        private RenderManager blitManager;
        private final VulkanPresentImage nativeOutput = new VulkanPresentImage();
        private long generation;
        private boolean released;
        private boolean surfaceChanging;
        private boolean customOwnsSwapchain;
        private boolean ownershipChanged;

        PresentationBackend(VulkanDrv driver, AppSettings applied, boolean canvas) {
            this.driver = driver;
            this.applied = applied;
            renderer = driver.RGICreateRenderer();
            chain = new VulkanSwapchain(driver, canvas);
        }

        final void setDisplayHdr(VulkanDisplayHdr display) {
            if (displayHdr == display.enabled && sdrWhite == display.sdrWhite && headroom == display.headroom) {
                return;
            }
            displayHdr = display.enabled;
            sdrWhite = display.sdrWhite;
            headroom = display.headroom;
            if (scRgb && displayHdr && hdrMaterial != null) {
                configureHdr();
            }
        }

        final void displayChanged() {
            // Even two HDR monitors can offer different WSI format pairs.
            chain.invalidate();
        }

        final boolean prepareWindowInput() {
            // Providers decide whether to present during the application callback.
            return !autoFlush || surfaceChanging || customOwnsSwapchain
                    || presentation.getCustomPresent() != null || chain.acquireBeforeInput();
        }

        private VulkanSurfaceFormat.Request requestedOutput() {
            AppSettings settings = getSettings();
            // Snapshot both scene preferences at the same boundary as WSI negotiation.
            SystemListener listener = getSystemListener();
            SceneServicesState services = listener instanceof SimpleApplication
                    ? ((SimpleApplication) listener).getSceneServices() : null;
            sdrOutput = services == null ? SdrOutput.APPLICATION : services.getSdrOutput();
            DisplayOutput scene = services == null ? DisplayOutput.Application : services.getDisplayOutput();
            boolean hdr = displayHdr && (scene == DisplayOutput.Application
                    ? settings.isHdrDisplayOutput() : scene == DisplayOutput.Hdr);
            return VulkanSurfaceFormat.Request.forDisplay(applied.isGammaCorrection(),
                    sdrOutput.isShaderSrgbOutput(settings), hdr);
        }

        final void initializePresentation() {
            try {
                chain.replace(applied.getWidth(), applied.getHeight(), applied.isVSync(), requestedOutput());
                presentation = new RGIPresentController(this, descriptor());
            } catch (RuntimeException | Error failure) {
                try {
                    chain.close();
                } catch (RuntimeException | Error cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        private RGIPresent.Surface descriptor() {
            return new RGIPresent.Surface(RGIPresent.Backend.VULKAN, applied.getWidth(), applied.getHeight(),
                    chain.surfaceFormat() == null ? RGIPresent.ColorEncoding.LINEAR : chain.surfaceFormat().encoding,
                    generation);
        }

        @Override
        public Renderer renderer() {
            return renderer;
        }

        @Override
        public void setDefaultTarget(FrameBuffer target) {
            if (resolved != null) {
                renderer.deleteFrameBuffer(resolved);
                resolved = null;
            }
            if (encoded != null) {
                renderer.deleteFrameBuffer(encoded);
                encoded = null;
            }
            if (linearColor != null) {
                renderer.deleteImage(linearColor.getImage());
            }
            linearColor = new Texture2D(target.getWidth(), target.getHeight(), Format.RGBA16F);
            linearColor.setMagFilter(Texture.MagFilter.Bilinear);
            linearColor.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
            if (target.getSamples() > 1) {
                resolved = new FrameBuffer(target.getWidth(), target.getHeight(), 1);
                resolved.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(linearColor));
            } else {
                target.clearColorTargets();
                target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(linearColor));
            }
            driver.setDefaultFrameBuffer(target);
            output = target;
            if (sdrMaterial != null) {
                sdrMaterial.setTexture("Texture", linearColor);
                sdrMaterial.setBoolean("Srgb", applied.isGammaCorrection());
            }
            if (hdrMaterial != null) {
                hdrMaterial.setTexture("Texture", linearColor);
            }
            configureOutput();
        }

        // Only called on target or surface replacement, after the WSI copy has drained.
        private void configureOutput() {
            image.invalidate();
            nativeOutput.invalidate();
            VulkanSurfaceFormat selected = chain.surfaceFormat();
            hardwareSrgb = selected != null && selected.hardwareSrgb;
            scRgb = selected != null && selected.encoding == RGIPresent.ColorEncoding.SCRGB;
            Format format = scRgb ? Format.RGBA16F : Format.RGBA8;
            if (encoded != null && (hardwareSrgb || encoded.getColorTarget(0).getFormat() != format)) {
                renderer.deleteFrameBuffer(encoded);
                encoded = null;
            }
            if (!hardwareSrgb && encoded == null) {
                encoded = new FrameBuffer(output.getWidth(), output.getHeight(), 1);
                encoded.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(format));
            }
            if (scRgb && hdrMaterial != null) {
                configureHdr();
            }
        }

        private void updateSdrDithering() {
            boolean enabled = !hardwareSrgb && !scRgb && applied.isGammaCorrection()
                    && sdrOutput.isSrgbOutputDithering(getSettings());
            if (dither != enabled) {
                dither = enabled;
                if (sdrMaterial != null) {
                    sdrMaterial.setBoolean("OutputDithering", enabled);
                }
            }
        }

        private void beginSurfaceChange() {
            if (!surfaceChanging) {
                presentation.surfaceChanging();
                surfaceChanging = true;
            }
        }

        /** Keep the device, callbacks and renderer when AWT replaces a native peer. */
        final void detachSurface() {
            beginSurfaceChange();
            chain.releaseSwapchain();
            driver.releasePresentationSurface();
            image.invalidate();
            nativeOutput.invalidate();
        }

        @Override
        public boolean beforeFrame(SystemListener callbacks) {
            if (customOwnsSwapchain && presentation.getCustomPresent() == null) {
                customOwnsSwapchain = false;
                ownershipChanged = true;
            }
            boolean targetChanged = output.getWidth() != applied.getWidth() || output.getHeight() != applied.getHeight();
            VulkanSurfaceFormat.Request request = requestedOutput();
            boolean replace = !customOwnsSwapchain
                    && chain.requiresReplacement(applied.getWidth(), applied.getHeight(), applied.isVSync(), request);
            if (surfaceChanging || ownershipChanged || targetChanged || replace) {
                beginSurfaceChange();
                if (replace && !chain.replace(applied.getWidth(), applied.getHeight(), applied.isVSync(), request)) {
                    return false;
                }
                generation++;
                if (targetChanged) {
                    replaceTarget(this, applied);
                    notifyReshape(callbacks);
                } else if (!customOwnsSwapchain) {
                    configureOutput();
                }
                presentation.surfaceChanged(descriptor());
                surfaceChanging = false;
                ownershipChanged = false;
            }
            updateSdrDithering();
            return true;
        }

        @Override
        public void afterFrame() {
            // A provider can release ownership in callbacks.update(), after
            // beforeFrame. Reacquire at the next boundary, with a fresh generation.
            if (!autoFlush || (!customOwnsSwapchain && chain.handle() == 0)) {
                return;
            }
            FrameBuffer source = output;
            if (resolved != null) {
                renderer.copyFrameBuffer(output, resolved, true, false);
                source = resolved;
            }
            if (presentation.getCustomPresent() != null) {
                driver.preparePresentationImage(source, image);
            }
            presentation.present();
        }

        private void configureHdr() {
            hdrMaterial.setFloat("HdrHeadroom", headroom);
            hdrMaterial.setFloat("SdrWhite", sdrWhite);
        }

        private Material createBlit(String definition) {
            Material material = new Material(assets, definition);
            material.getAdditionalRenderState().setDepthTest(false);
            material.getAdditionalRenderState().setDepthWrite(false);
            material.setTexture("Texture", linearColor);
            return material;
        }

        private void composeNativeOutput() {
            if (hardwareSrgb) {
                // Blitting linear FP16 directly into an sRGB image encodes exactly once.
                driver.preparePresentationImage(getSourceFrameBuffer(), nativeOutput);
                return;
            }
            if (blitQuad == null) {
                assets = JmeSystem.newAssetManager(JmeSystem.getPlatformAssetConfigURL());
                blitQuad = new Picture("Vulkan native output");
                blitCamera = new Camera(output.getWidth(), output.getHeight());
                blitManager = new RenderManager(renderer);
            }
            if (scRgb && hdrMaterial == null) {
                hdrMaterial = createBlit("Common/MatDefs/Vulkan/ScRgb.j3md");
                configureHdr();
            } else if (!scRgb && sdrMaterial == null) {
                sdrMaterial = createBlit("Common/MatDefs/Blit/Blit.j3md");
                sdrMaterial.setBoolean("Srgb", applied.isGammaCorrection());
                sdrMaterial.setBoolean("OutputDithering", dither);
            }
            Material active = scRgb ? hdrMaterial : sdrMaterial;
            if (blitQuad.getMaterial() != active) {
                blitQuad.setMaterial(active);
            }
            FrameBuffer previous = renderer.getCurrentFrameBuffer();
            try {
                renderer.setFrameBuffer(encoded);
                if (blitCamera.getWidth() != output.getWidth() || blitCamera.getHeight() != output.getHeight()) {
                    blitCamera.resize(output.getWidth(), output.getHeight(), true);
                }
                blitManager.setCamera(blitCamera, true);
                blitQuad.updateGeometricState();
                blitManager.renderGeometry(blitQuad);
            } finally {
                renderer.setFrameBuffer(previous);
            }
            driver.preparePresentationImage(encoded, nativeOutput);
        }

        @Override
        public void restart(AppSettings value) {
            if (value.getVulkanApiVersion() != applied.getVulkanApiVersion()) {
                throw new UnsupportedOperationException("Changing Vulkan API version requires a new context");
            }
            // A same-size restart also replaces composition images. Their last
            // WSI copy is later than the scene fence tracked by VulkanDrv.
            beginSurfaceChange();
            chain.awaitIdle();
            applied.copyFrom(value);
        }

        @Override
        public int getSyncInterval() {
            return applied.isVSync() ? 1 : 0;
        }

        @Override
        public FrameBuffer getSourceFrameBuffer() {
            return resolved == null ? output : resolved;
        }

        @Override
        public <T> T getNativeAccess(Class<T> type) {
            return type == RGIVulkanPresentAccess.class ? type.cast(this) : null;
        }

        @Override
        public boolean present(int interval) {
            if (customOwnsSwapchain) {
                throw new IllegalStateException("A provider owning the swapchain must present and return HANDLED");
            }
            if (interval > 1) {
                throw new UnsupportedOperationException("Vulkan WSI supports sync intervals0/1 on this host");
            }
            if ((interval != 0) != applied.isVSync()) {
                throw new UnsupportedOperationException("Vulkan sync mode changes require settings/restart on this host");
            }
            composeNativeOutput();
            return chain.present(nativeOutput);
        }

        @Override
        public void awaitIdle() {
            chain.awaitIdle();
        }

        @Override
        public void customPresentDetached() {
            if (customOwnsSwapchain) {
                customOwnsSwapchain = false;
                ownershipChanged = true;
            }
        }

        @Override
        public void close() {
            if (!released) {
                released = true;
                try {
                    RGIPresentController previous = presentation;
                    presentation = null;
                    if (previous != null) {
                        previous.close();
                    }
                } finally {
                    chain.close();
                }
            }
        }

        @Override
        public long getInstance() {
            return driver.nativeInstance().address();
        }

        @Override
        public long getPhysicalDevice() {
            return driver.nativePhysicalDevice().address();
        }

        @Override
        public long getDevice() {
            return driver.nativeDevice().address();
        }

        @Override
        public long getQueue() {
            return driver.nativePresentationQueue().address();
        }

        @Override
        public int getQueueFamily() {
            return driver.nativePresentationFamily();
        }

        @Override
        public long getSurface() {
            return driver.nativePresentationSurface();
        }

        @Override
        public long getSwapchain() {
            driver.nativeDevice();
            return chain.handle();
        }

        @Override
        public long getRenderedImage() {
            driver.nativeDevice();
            return image.image;
        }

        @Override
        public int getRenderedImageFormat() {
            driver.nativeDevice();
            return image.format;
        }

        @Override
        public FrameBuffer getNativeOutputFrameBuffer() {
            driver.nativeDevice();
            if (nativeOutput.image == 0 || customOwnsSwapchain) {
                return null;
            }
            return hardwareSrgb ? getSourceFrameBuffer() : encoded;
        }

        @Override
        public boolean isHardwareSrgbOutputActive() {
            return hardwareSrgb && !customOwnsSwapchain && chain.handle() != 0;
        }

        @Override
        public float getSdrWhiteLevel() {
            return scRgb && !customOwnsSwapchain ? sdrWhite : 1f;
        }

        @Override
        public float getHdrHeadroom() {
            return scRgb && !customOwnsSwapchain ? headroom : 1f;
        }

        @Override
        public long getNativePresentCount() {
            driver.nativeDevice();
            return chain.presentedFrames();
        }

        @Override
        public void releaseNativeSwapchain() {
            driver.nativeDevice();
            if (!customOwnsSwapchain) {
                chain.releaseSwapchain();
                customOwnsSwapchain = true;
                ownershipChanged = true;
            }
        }
    }
}
