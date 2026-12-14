package com.jme3.vt;

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.renderer.BufferReadback;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Render bordered pages of an independent surface scene into a linear color
 * target and encode opaque BC1 blocks on the GPU. Requires compute and BC1.
 * Compressed blocks travel through asynchronous staging before atlas upload.
 * Optionally use matching precomputed BC1 mip levels from a worker source.
 * <pre>{@code
 * // 第一步：创建独立的地表写入场景，禁止采样正在生成的页池。
 * RuntimePages pages = RuntimePages.terrain(8192, surfaceRoot, 1024, 500);
 * // 第二步：以普通材质作为回退，在主视口启动前绑定。
 * vt.bind(ground, "ColorMap", pages, ColorSpace.Linear);
 * viewPort.addProcessor(vt);
 * // 第三步：地表变化时，在帧边界使对应 UV 范围失效，保留离线粗层。
 * vt.invalidate(pages, .1f, .1f, .2f, .2f);
 * // 第四步：关闭会一并释放临时目标、压缩缓冲和离线页包。
 * viewPort.removeProcessor(vt);
 * }</pre>
 */
public final class RuntimePages implements PageSource {
    /** Draw the supplied normalized interval, including gutters, into the current target. */
    @FunctionalInterface
    public interface Painter {
        void paint(RenderManager manager, float u, float v, float width, float height);
    }

    private static final int SIZE = PageLayout.STRIDE;
    private final PageLayout layout;
    private final Painter painter;
    private final PageSource coarse;
    private final int split;
    private FrameBuffer target;
    private Texture2D color;
    private BufferObject blocks;
    private Material encode;
    private Renderer renderer;

    public RuntimePages(int width, int height, Painter painter) {
        this(new PageLayout(width, height, Image.Format.DXT1), painter, null, Integer.MAX_VALUE);
    }

    /** Use immutable disk pages from firstDiskMip through the coarsest level. */
    public RuntimePages(PageSource disk, int firstDiskMip, Painter painter) {
        this(disk.layout(), painter, disk, firstDiskMip);
    }

    private RuntimePages(PageLayout layout, Painter painter, PageSource disk, int firstDiskMip) {
        if (layout.format != Image.Format.DXT1 || firstDiskMip < 1
                || disk != null && firstDiskMip >= layout.levels) {
            throw new IllegalArgumentException("Expected opaque BC1 and a valid coarse mip boundary");
        }
        this.layout = layout;
        this.painter = java.util.Objects.requireNonNull(painter);
        this.coarse = disk;
        this.split = firstDiskMip;
    }

    /** Top-down projection of an origin-centered XZ square. +U is +X and +V is -Z. */
    public static RuntimePages terrain(int resolution, Spatial scene, float size, float altitude) {
        return new RuntimePages(resolution, resolution, topDown(scene, size, altitude));
    }

    /** Use this painter with the disk constructor for a hybrid landscape. */
    public static Painter topDown(Spatial scene, float size, float altitude) {
        if (!(size > 0) || !(altitude > 0)) {
            throw new IllegalArgumentException("Expected a positive terrain size and altitude");
        }
        Camera camera = new Camera(SIZE, SIZE);
        camera.setParallelProjection(true);
        camera.lookAtDirection(new Vector3f(0, -1, 0), new Vector3f(0, 0, -1));
        return (manager, u, v, w, h) -> {
            float x = (u + .5f * w - .5f) * size;
            float z = (.5f - v - .5f * h) * size;
            camera.setLocation(new Vector3f(x, altitude, z));
            camera.setFrustum(.01f, 2 * altitude, -w * size / 2, w * size / 2, h * size / 2, -h * size / 2);
            camera.onViewPortChange();
            manager.setCamera(camera, false);
            scene.depthFirstTraversal(spatial -> {
                if (spatial instanceof Geometry) {
                    camera.setPlaneState(0);
                    if (camera.contains(spatial.getWorldBound()) != Camera.FrustumIntersect.Outside) {
                        manager.renderGeometry((Geometry) spatial);
                    }
                }
            });
        };
    }

    @Override
    public PageLayout layout() {
        return layout;
    }

    boolean dynamic(int index) {
        return layout.level(index) < split;
    }

    @Override
    public void read(int index, ByteBuffer destination) throws IOException {
        if (dynamic(index)) {
            throw new IOException("Dynamic pages require a render context");
        }
        coarse.read(index, destination);
    }

    BufferReadback render(RenderManager manager, AssetManager assets, int index) {
        if (target == null) {
            renderer = manager.getRenderer();
            target = new FrameBuffer(SIZE, SIZE, 1);
            color = new Texture2D(SIZE, SIZE, Image.Format.RGBA8);
            color.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
            target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(color));
            target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
            blocks = new BufferObject();
            blocks.initializeEmpty(layout.bytes);
            renderer.updateShaderStorageBufferObjectData(blocks);
            encode = new Material(assets, "VirtualTexture/Encode.j3md");
            encode.setTexture("Page", color);
            encode.setShaderStorageBufferObject("Blocks", blocks);
        }
        FrameBuffer old = renderer.getCurrentFrameBuffer();
        Camera previous = manager.getCurrentCamera();
        int level = layout.level(index);
        float w = Math.max(1, layout.width >> level);
        float h = Math.max(1, layout.height >> level);
        try {
            renderer.setFrameBuffer(target);
            renderer.setViewPort(0, 0, SIZE, SIZE);
            renderer.clearClipRect();
            renderer.clearBuffers(true, true, false);
            painter.paint(manager, (layout.x(index) * PageLayout.TILE - PageLayout.BORDER) / w,
                    (layout.y(index) * PageLayout.TILE - PageLayout.BORDER) / h, SIZE / w, SIZE / h);
        } finally {
            renderer.setFrameBuffer(old);
            if (previous != null) {
                previous.onViewPortChange();
                manager.setCamera(previous, false);
            }
        }
        renderer.memoryBarrier(0x0408);
        encode.dispatchCompute(manager, 5, 5, 1);
        renderer.memoryBarrier(0x2200);
        return renderer.requestBufferReadback(blocks, 0, layout.bytes);
    }

    @Override
    public void close() throws IOException {
        if (target != null) {
            target.dispose();
            color.getImage().dispose();
            renderer.deleteBuffer(blocks);
            target = null;
        }
        if (coarse != null) {
            coarse.close();
        }
    }
}
