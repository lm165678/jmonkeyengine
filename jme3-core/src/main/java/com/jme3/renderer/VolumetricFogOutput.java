package com.jme3.renderer;

import com.jme3.asset.AssetManager;
import com.jme3.renderer.fog.VolumetricFogRenderer;
import com.jme3.renderer.framegraph.RenderTarget;
import com.jme3.renderer.framegraph.RenderTargetDefinition;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;

/**
 * Owns the temporary attachments used to sample viewport depth while blending fog.
 * Ordinary texture-backed scene outputs need no color or depth copy.
 */
final class VolumetricFogOutput implements AutoCloseable {
    private final VolumetricFogRenderer fogRenderer;
    private RenderTargetDefinition windowDefinition;
    private RenderTarget windowScene;
    private boolean redirected;
    private boolean resizeWithWindow;

    private FrameBuffer alias;
    private Texture2D aliasColor;
    private FrameBuffer depthCopy;
    private Texture2D copiedDepth;

    private FrameBuffer source;
    private FrameBuffer target;
    private Texture2D depth;

    VolumetricFogOutput(AssetManager assets) {
        fogRenderer = new VolumetricFogRenderer(assets);
    }

    VolumetricFogRenderer renderer() {
        return fogRenderer;
    }

    boolean isReady() {
        return target != null;
    }

    Texture2D sceneDepth() {
        return depth;
    }

    FrameBuffer compositeTarget() {
        return target;
    }

    void begin(RenderManager manager, ViewPort viewport) {
        Renderer renderer = manager.getRenderer();
        source = viewport.getOutputFrameBuffer();
        if (source == null) {
            FrameBuffer active = renderer.getCurrentFrameBuffer();
            if (active != null) {
                // Some presentation backends install a framebuffer override.
                source = active;
            } else {
                redirectWindow(manager, viewport);
            }
        }
        if (source == null || source.getDepthTarget() == null || source.getColorTarget() == null) {
            return;
        }
        FrameBuffer.RenderBuffer sceneDepth = source.getDepthTarget();
        FrameBuffer.RenderBuffer sceneColor = source.getColorTarget();
        if (source.getSamples() == 1 && sceneDepth.getTexture() instanceof Texture2D
                && sceneDepth.getLevel() == 0 && sceneColor.getTexture() instanceof Texture2D
                && sceneColor.getLevel() == 0) {
            Texture2D color = (Texture2D) sceneColor.getTexture();
            if (aliasColor != color || alias.getWidth() != source.getWidth()
                    || alias.getHeight() != source.getHeight() || alias.isSrgb() != source.isSrgb()) {
                disposeAlias();
                aliasColor = color;
                alias = new FrameBuffer(source.getWidth(), source.getHeight(), 1);
                alias.setName("Fog.ColorOnly");
                alias.setSrgb(source.isSrgb());
                alias.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(color));
            }
            disposeDepthCopy();
            depth = (Texture2D) sceneDepth.getTexture();
            target = alias;
            return;
        }
        if (!renderer.getCaps().contains(Caps.FrameBufferBlit)) {
            return;
        }
        disposeAlias();
        prepareDepthCopy(source, sceneDepth.getFormat());
        depth = copiedDepth;
        target = source;
    }

    private void redirectWindow(RenderManager manager, ViewPort viewport) {
        Renderer renderer = manager.getRenderer();
        Camera camera = viewport.getCamera();
        // A layered default-output view can depend on color/depth from earlier views.
        // Direct window MSAA also cannot resolve back to this target by a color blit.
        if (!viewport.isClearDepth() || !viewport.isClearColor()
                || camera.getViewPortLeft() != 0 || camera.getViewPortRight() != 1
                || camera.getViewPortBottom() != 0 || camera.getViewPortTop() != 1
                || renderer.getCurrentFrameBufferSamples() != 1
                || !renderer.getCaps().contains(Caps.FrameBufferBlit)) {
            return;
        }
        int width = viewport.getRenderTargetWidth();
        int height = viewport.getRenderTargetHeight();
        if (windowScene != null && (windowScene.getFrameBuffer().getWidth() != width
                || windowScene.getFrameBuffer().getHeight() != height)) {
            disposeAlias();
            disposeWindow();
        }
        if (windowScene == null) {
            Image.Format color = renderer.getBestColorTargetFormat(true, false, true, false);
            Image.Format depthFormat = renderer.getBestDepthTargetFormat(false, true, viewport.isClearStencil());
            windowDefinition = new RenderTargetDefinition(1f, 1, depthFormat, color);
            windowScene = windowDefinition.create(renderer, width, height);
            windowScene.getFrameBuffer().setName("Fog.WindowScene");
        }
        resizeWithWindow = viewport.isResizeWithDefaultFramebuffer();
        redirected = true;
        source = windowScene.getFrameBuffer();
        viewport.setOutputFrameBuffer(source);
        manager.applyViewPort(viewport);
    }

    private void prepareDepthCopy(FrameBuffer scene, Image.Format format) {
        if (depthCopy != null && (depthCopy.getWidth() != scene.getWidth()
                || depthCopy.getHeight() != scene.getHeight()
                || copiedDepth.getImage().getFormat() != format)) {
            disposeDepthCopy();
        }
        if (depthCopy == null) {
            copiedDepth = new Texture2D(scene.getWidth(), scene.getHeight(), format);
            copiedDepth.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
            copiedDepth.setMagFilter(Texture.MagFilter.Nearest);
            depthCopy = new FrameBuffer(scene.getWidth(), scene.getHeight(), 1);
            depthCopy.setName("Fog.SceneDepthCopy");
            depthCopy.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(copiedDepth));
        }
    }

    boolean needsDepthResolve() {
        return depthCopy != null;
    }

    void resolveDepth(ViewPort viewport, Renderer renderer) {
        renderer.clearClipRect();
        try {
            renderer.copyFrameBuffer(source, depthCopy, false, true);
        } finally {
            Camera camera = viewport.getCamera();
            int width = viewport.getRenderTargetWidth();
            int height = viewport.getRenderTargetHeight();
            int x = (int) (camera.getViewPortLeft() * width);
            int y = (int) (camera.getViewPortBottom() * height);
            int w = (int) (camera.getViewPortRight() * width) - x;
            int h = (int) (camera.getViewPortTop() * height) - y;
            renderer.setClipRect(x, y, w, h);
        }
    }

    void finish(ViewPort viewport, Renderer renderer, boolean present) {
        try {
            if (redirected && present) {
                renderer.copyFrameBuffer(source, null, true, false);
            }
        } finally {
            if (redirected) {
                viewport.setOutputFrameBuffer(null);
                viewport.setResizeWithDefaultFramebuffer(resizeWithWindow);
                renderer.setFrameBuffer(null);
                redirected = false;
            }
            source = null;
            target = null;
            depth = null;
        }
    }

    private void disposeWindow() {
        if (windowScene != null) {
            windowDefinition.destroy(windowScene);
            windowScene = null;
        }
    }

    private void disposeAlias() {
        if (alias != null) {
            alias.dispose();
            alias = null;
            aliasColor = null;
        }
    }

    private void disposeDepthCopy() {
        if (depthCopy != null) {
            depthCopy.dispose();
            copiedDepth.getImage().dispose();
            depthCopy = null;
            copiedDepth = null;
        }
    }

    @Override
    public void close() {
        fogRenderer.close();
        disposeAlias();
        disposeDepthCopy();
        disposeWindow();
    }
}
