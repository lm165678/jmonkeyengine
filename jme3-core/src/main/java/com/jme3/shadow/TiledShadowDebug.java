package com.jme3.shadow;

import com.jme3.asset.AssetManager;
import com.jme3.font.BitmapText;
import com.jme3.material.Material;
import com.jme3.post.SceneProcessor;
import com.jme3.profile.AppProfiler;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.framegraph.FrameGraph;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.texture.FrameBuffer;

/**
 * Optional GUI preview of the current local shadow depth atlas. Cyan borders
 * denote point faces and orange borders denote spots. Brighter depth is nearer.
 * Attach on the render thread to a GUI viewport drawn after the source view.
 * Removing the processor does not change the shadow policy. No readback, staging
 * texture or extra shadow render is required.
 * <pre>{@code
 * // 第一步：在渲染线程打开主视口的分块阴影，并让点光或聚光投射阴影。
 * ShadowManager shadows = renderManager.getShadowManager(viewPort);
 * pointLight.setCastShadow(true);
 * shadows.setTileBasedShadowsEnabled(true);
 * // 第二步：给后绘制的 GUI 视口挂上调试图。默认没有此处理器。
 * TiledShadowDebug debug = new TiledShadowDebug(assetManager, viewPort);
 * guiViewPort.addProcessor(debug);
 * // 第三步：检查完毕后移除调试图，阴影开关不受影响。
 * guiViewPort.removeProcessor(debug);
 * shadows.setTileBasedShadowsEnabled(false);
 * }</pre>
 */
public final class TiledShadowDebug implements SceneProcessor {
    private static final int[] CORNERS = {0, 1, 3, 0, 3, 2};
    private final ViewPort source;
    private final Geometry preview = new Geometry("TileBasedShadowMap");
    private final BitmapText label;
    private RenderManager manager;
    private ViewPort gui;
    private int width;
    private int height;
    private long layout = -1;
    private String status;

    /**
     * Creates a detached preview, without changing the view's shadow settings.
     * @param assets assets for the material and font
     * @param source viewport whose managed shadows are displayed
     */
    public TiledShadowDebug(AssetManager assets, ViewPort source) {
        this.source = source;
        preview.setMaterial(new Material(assets, "Common/MatDefs/Shadow/Tiled/Debug.j3md"));
        label = new BitmapText(assets.loadFont("Interface/Fonts/Default.fnt"));
        label.setSize(14);
    }

    @Override
    public void initialize(RenderManager rm, ViewPort viewport) {
        manager = rm;
        gui = viewport;
        reshape(gui, gui.getRenderTargetWidth(), gui.getRenderTargetHeight());
    }

    @Override
    public void reshape(ViewPort viewport, int w, int h) {
        width = w;
        height = h;
        layout = -1;
        label.setLocalTranslation(12, h - 10, 0);
    }

    @Override
    public void appendPostFramePasses(FrameGraph graph, ViewPort viewport) {
        graph.addScenePass("TileBasedShadowMap", context -> {
            postFrame(viewport.getOutputFrameBuffer());
        }).sideEffect();
    }

    @Override
    public void postFrame(FrameBuffer output) {
        if (width != gui.getRenderTargetWidth() || height != gui.getRenderTargetHeight()) {
            reshape(gui, gui.getRenderTargetWidth(), gui.getRenderTargetHeight());
        }
        if (width < 48 || height < 64) {
            return;
        }
        ShadowManager shadows = manager.getShadowManager(source);
        TiledShadowAtlas atlas = source.isEnabled() ? shadows.debugAtlas() : null;
        Material material = preview.getMaterial();
        var bound = material.getTextureParam("Atlas");
        if (atlas != null) {
            if (bound == null || bound.getTextureValue() != atlas.depth) {
                material.setTexture("Atlas", atlas.depth);
            }
            updateMesh(atlas, shadows.usedCrossLightDraw());
        } else {
            if (bound != null) {
                material.clearParam("Atlas");
            }
            layout = -1;
            String reason = shadows.getFallbackReason();
            if (!shadows.isTileBasedShadowsEnabled()) {
                reason = "TileBasedShadows off";
            } else if (!shadows.isEnabled()) {
                reason = "Shadows off";
            } else if (reason == null) {
                reason = "No visible shadow-casting point or spot lights";
            }
            if (!reason.equals(status)) {
                status = reason;
                label.setText("TileBasedShadowMap  |  " + reason);
            }
        }
        var renderer = manager.getRenderer();
        FrameBuffer previous = renderer.getCurrentFrameBuffer();
        try {
            renderer.setFrameBuffer(output);
            manager.setCamera(gui.getCamera(), true, width, height);
            if (atlas != null) {
                manager.renderGeometry(preview);
            }
            label.updateLogicalState(0);
            label.updateGeometricState();
            for (int i = 0; i < label.getQuantity(); i++) {
                manager.renderGeometry((Geometry) label.getChild(i));
            }
        } finally {
            manager.setCamera(gui.getCamera(), false, width, height);
            renderer.setFrameBuffer(previous);
        }
    }

    // The atlas stays on the GPU. Only tile metadata changes the overlay mesh.
    private void updateMesh(TiledShadowAtlas atlas, boolean batch) {
        int faces = 0;
        long key = batch ? 1 : 0;
        for (ShadowManager.Slot slot : atlas.lights) {
            faces += slot.maps;
            key = key * 31 + slot.tileSize;
            key = key * 31 + slot.maps;
            for (int i = 0; i < slot.maps; i++) {
                key = key * 31 + slot.x[i];
                key = key * 31 + slot.y[i];
            }
        }
        if (layout == key && status == null) {
            return;
        }
        layout = key;
        status = null;
        int w = (int) atlas.size.x;
        int h = (int) atlas.size.y;
        label.setText("TileBasedShadowMap  " + w + " x " + h + "  |  " + faces
                + " faces  |  " + (batch ? "MDI" : "per face"));
        float scale = Math.min(Math.min(384f, width * .42f) / w, (height - 48f) * .55f / h);
        float[] positions = new float[faces * 18];
        float[] uv = new float[faces * 12];
        float[] edges = new float[faces * 18];
        int v = 0;
        for (ShadowManager.Slot slot : atlas.lights) {
            for (int i = 0; i < slot.maps; i++) {
                for (int corner : CORNERS) {
                    float dx = (corner & 1) * slot.tileSize;
                    float dy = (corner >> 1) * slot.tileSize;
                    float x = slot.x[i] + dx;
                    float y = slot.y[i] + dy;
                    positions[v * 3] = 12 + x * scale;
                    positions[v * 3 + 1] = height - 32 + (y - h) * scale;
                    uv[v * 2] = x / w;
                    uv[v * 2 + 1] = y / h;
                    edges[v * 3] = dx * scale;
                    edges[v * 3 + 1] = dy * scale;
                    edges[v * 3 + 2] = (slot.maps == 6 ? -1 : 1) * slot.tileSize * scale;
                    v++;
                }
            }
        }
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, positions);
        mesh.setBuffer(VertexBuffer.Type.TexCoord, 2, uv);
        mesh.setBuffer(VertexBuffer.Type.TexCoord2, 3, edges);
        mesh.updateBound();
        preview.setMesh(mesh);
        preview.updateGeometricState();
    }

    @Override
    public void cleanup() {
        preview.getMaterial().clearParam("Atlas");
        manager = null;
        gui = null;
        layout = -1;
    }

    @Override
    public boolean isInitialized() {
        return manager != null;
    }

    @Override
    public void preFrame(float tpf) {
    }

    @Override
    public void postQueue(RenderQueue queue) {
    }

    @Override
    public void setProfiler(AppProfiler profiler) {
    }
}
