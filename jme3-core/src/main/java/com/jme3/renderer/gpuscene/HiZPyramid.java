package com.jme3.renderer.gpuscene;

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.Caps;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.shader.VarType;
import com.jme3.texture.*;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Quad;
import java.util.*;

/**
 * Render-thread reduction for GPU Scene (maximum device depth) and SSR
 * (minimum linear depth). Compute writes up to four levels per dispatch.
 * Without compute, or with -Djme.hiz.fragment=true, use fragment reduction.
 * <pre>{@code
 * // 第一步：传入 SSGI 的历史纹理，alpha 存储线性深度。原纹理由调用者持有。
 * HiZPyramid pyramid = new HiZPyramid(assetManager, historyTexture);
 * // 第二步：在历史颜色写完后执行，调用者负责恢复帧缓冲和视口。
 * pyramid.reduce(renderManager);
 * Texture2D depth = pyramid.level(2);
 * // 第三步：切换分辨率或关闭效果时释放派生纹理。
 * pyramid.close();
 * }</pre>
 */
public final class HiZPyramid implements AutoCloseable {
    final List<Texture2D> levels = new ArrayList<>();
    final List<FrameBuffer> targets = new ArrayList<>();
    private final Material reduce;
    private final AssetManager assets;
    private final boolean history;
    private final List<TextureImage> images = new ArrayList<>();
    private Material[] compute;
    final Geometry quad = new Geometry("HiZ reduction", new Quad(1, 1));
    final int width;
    final int height;

    HiZPyramid(AssetManager assets, int width, int height) {
        this(assets, width, height, null);
    }

    /** Borrows the SSGI capture and derives levels up to 16x16 cells. */
    public HiZPyramid(AssetManager assets, Texture2D source) {
        this(assets, source.getImage().getWidth(), source.getImage().getHeight(), source);
    }

    private HiZPyramid(AssetManager assets, int width, int height, Texture2D source) {
        this.assets = assets;
        history = source != null;
        this.width = width;
        this.height = height;
        reduce = new Material(assets, "Common/MatDefs/GpuScene/Reduce.j3md");
        quad.setMaterial(reduce);
        if (!history) {
            source = new Texture2D(width, height, Image.Format.Depth24);
            configure(source);
            FrameBuffer base = new FrameBuffer(width, height, 1);
            base.setDepthTexture(source);
            targets.add(base);
        }
        levels.add(source);
        reduce.setBoolean("Minimum", history);
        while ((width > 1 || height > 1) && levels.size() < (history ? 5 : 12)) {
            width = Math.max(1, (width + 1) / 2);
            height = Math.max(1, (height + 1) / 2);
            Texture2D texture = new Texture2D(width, height, Image.Format.R32F);
            configure(texture);
            FrameBuffer target = new FrameBuffer(width, height, 1);
            target.setColorTexture(texture);
            levels.add(texture);
            images.add(new TextureImage(texture, TextureImage.Access.WriteOnly));
            targets.add(target);
        }
    }

    private void configure(Texture2D texture) {
        texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        texture.setMagFilter(Texture.MagFilter.Nearest);
        texture.setWrap(Texture.WrapMode.EdgeClamp);
    }

    /** Returns a borrowed texture. Level zero is the original input. */
    public Texture2D level(int index) {
        return levels.get(index);
    }

    /** Rebuild after the source draw and before sampling any derived levels. */
    public void reduce(RenderManager manager) {
        Renderer renderer = manager.getRenderer();
        var caps = renderer.getCaps();
        if (!Boolean.getBoolean("jme.hiz.fragment") && caps.contains(Caps.GLSL430)
                && (caps.contains(Caps.ComputeShader) || caps.contains(Caps.OpenGL43))) {
            if (compute == null) {
                compute = new Material[(images.size() + 3) / 4];
                for (int group = 0; group < compute.length; group++) {
                    int first = group * 4;
                    int count = Math.min(4, images.size() - first);
                    Material pass = new Material(assets, "Common/MatDefs/GpuScene/ReduceCompute.j3md");
                    pass.setBoolean("Minimum", history);
                    pass.setInt("Outputs", count);
                    pass.setBoolean("History", history && first == 0);
                    pass.setTexture("Previous", levels.get(first));
                    for (int slot = 0; slot < count; slot++) {
                        pass.setParam("Level" + (slot + 1), VarType.Image2D, images.get(first + slot));
                    }
                    compute[group] = pass;
                }
            }
            for (int group = 0; group < compute.length; group++) {
                int first = group * 4;
                for (int slot = first; slot < Math.min(first + 4, images.size()); slot++) {
                    images.get(slot).setUpdateNeeded();
                }
                Image dest = images.get(first).getImage();
                compute[group].dispatchCompute(manager, (dest.getWidth() + 7) / 8, (dest.getHeight() + 7) / 8, 1);
                renderer.resourceBarrier(RGIBarrier.STORAGE_IMAGE | RGIBarrier.SAMPLED_TEXTURE);
            }
            return;
        }
        for (int i = 1; i < levels.size(); i++) {
            FrameBuffer target = targets.get(history ? i - 1 : i);
            reduce.setBoolean("History", history && i == 1);
            renderer.setFrameBuffer(target);
            renderer.setViewPort(0, 0, target.getWidth(), target.getHeight());
            reduce.setTexture("Previous", levels.get(i - 1));
            reduce.render(quad, manager);
        }
    }

    void bind(Material material) {
        material.setInt("HiZLevels", levels.size());
        for (int i = 0; i < 12; i++) {
            material.setTexture("HiZ" + i, levels.get(Math.min(i, levels.size() - 1)));
        }
    }

    @Override
    public void close() {
        for (FrameBuffer target : targets) {
            target.dispose();
        }
        for (int i = history ? 1 : 0; i < levels.size(); i++) {
            levels.get(i).getImage().dispose();
        }
    }
}
