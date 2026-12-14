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
import java.util.BitSet;

/**
 * Render bordered pages of an independent surface scene into a linear color
 * target and encode BC1, BC3 or unsigned BC5 blocks on the GPU. Desktop
 * backends can transfer encoded blocks directly into a physical atlas.
 * Other backends use an asynchronous snapshot. Disk pages must match the format.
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

    private final PageLayout layout;
    private final Painter painter;
    private final PageSource coarse;
    private final int split;
    private BitSet edited;
    private FrameBuffer target;
    private Texture2D color;
    private BufferObject blocks;
    private Material encode;
    private Renderer renderer;

    public RuntimePages(int width, int height, Painter painter) {
        this(width, height, Image.Format.DXT1, painter);
    }

    /**
     * Choose DXT1 for opaque color, DXT5 for RGBA, or RGTC2 for two linear channels.
     * <pre>{@code
     * // 第一步：在加载时指定需要的通道，默认构造器使用 BC1。
     * RuntimePages rg = new RuntimePages(4096, 4096, Image.Format.RGTC2, painter);
     * // 第二步：用线性数据槽绑定，在渲染线程的帧边界挂接。
     * vt.bind(surface, "NormalMap", rg, ColorSpace.Linear);
     * vt.attach(viewPort);
     * // 第三步：退出时关闭会话，回收页面和临时目标。
     * vt.close();
     * }</pre>
     */
    public RuntimePages(int width, int height, Image.Format format, Painter painter) {
        this(new PageLayout(width, height, format), painter, null, Integer.MAX_VALUE);
    }

    /** Use immutable disk pages from firstDiskMip through the coarsest level. */
    public RuntimePages(PageSource disk, int firstDiskMip, Painter painter) {
        this(disk.layout(), painter, disk, firstDiskMip);
    }

    /**
     * Let edits override disk tiles including their coarse ancestors for the
     * current session. Clean regions still stream from disk. The 128-pixel
     * root replaces the optional packed sub-tile tail so the same painter can
     * refresh all levels without synchronous readback or modifying the asset.
     * The ordinary disk constructor keeps its original immutable coarse mips.
     * <pre>{@code
     * // 第一步：在加载时绑定离线页包和同一地表的绘制器。
     * var pages = RuntimePages.editable(PagePack.open(dds), 2,
     *         RuntimePages.topDown(source, 128, 32));
     * vt.bindTerrain(terrain, "Tex1", pages, ColorSpace.Linear);
     * vt.attach(viewPort);
     * // 第二步：修改地表后在渲染线程通知一次，粗细层按需重新绘制。
     * vt.invalidate(pages, .1f, .1f, .2f, .2f);
     * // 第三步：退出会话时释放覆盖记录，原始磁盘包仍可复用。
     * vt.close();
     * }</pre>
     */
    public static RuntimePages editable(PageSource disk, int firstDiskMip, Painter painter) {
        PageLayout stored = disk.layout();
        PageLayout tiles = new PageLayout(stored.width, stored.height, stored.format, 0, stored.pageSize);
        RuntimePages pages = new RuntimePages(tiles, painter, disk, firstDiskMip);
        pages.edited = new BitSet(tiles.count - tiles.index(firstDiskMip, 0, 0));
        return pages;
    }

    private RuntimePages(PageLayout layout, Painter painter, PageSource disk, int firstDiskMip) {
        if ((layout.format != Image.Format.DXT1 && layout.format != Image.Format.DXT5
                && layout.format != Image.Format.RGTC2) || firstDiskMip < 1
                || disk != null && firstDiskMip >= layout.levels
                || disk instanceof PagePack && ((PagePack) disk).storedLevels < layout.levels) {
            throw new IllegalArgumentException("Expected BC1, BC3 or BC5 and a valid coarse mip boundary");
        }
        this.layout = layout;
        this.painter = java.util.Objects.requireNonNull(painter);
        this.coarse = disk;
        this.split = firstDiskMip;
    }

    /** Top-down projection of an origin-centered XZ square. +U is +X and +V is -Z. */
    public static RuntimePages terrain(int resolution, Spatial scene, float size, float altitude) {
        return terrain(resolution, scene, size, altitude, PageLayout.TILE);
    }

    /**
     * Use the same physical page layout as the project.
     * <pre>{@code
     * // 第一步：按项目页尺寸创建实时页。
     * var pages = RuntimePages.terrain(16384, writer, 1024, 256, state.getPageSize());
     * // 第二步：在挂接前绑定独立的接收者。
     * vt.bindTerrain(terrain, "Tex1", pages, ColorSpace.Linear);
     * }</pre>
     */
    public static RuntimePages terrain(int resolution, Spatial scene, float size, float altitude, int pageSize) {
        PageLayout layout = new PageLayout(resolution, resolution, Image.Format.DXT1, 0, pageSize);
        return new RuntimePages(layout, topDown(scene, size, altitude, pageSize), null, Integer.MAX_VALUE);
    }

    /** Use this painter with the disk constructor for a hybrid landscape. */
    public static Painter topDown(Spatial scene, float size, float altitude) {
        return topDown(scene, size, altitude, PageLayout.TILE);
    }

    static Painter topDown(Spatial scene, float size, float altitude, int pageSize) {
        int edge = PageLayout.checkSize(pageSize) + 2 * PageLayout.BORDER;
        if (!(size > 0) || !(altitude > 0)) {
            throw new IllegalArgumentException("Expected a positive terrain size and altitude");
        }
        Camera camera = new Camera(edge, edge);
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
        return layout.level(index) < split || edited != null && edited.get(index - layout.index(split, 0, 0));
    }

    // Keep edits across eviction, including pages that have never been requested.
    // Only the render thread consults this mask. In-flight disk jobs are cancelled
    // by PageCache and can safely finish reading their original immutable source.
    void markEdits(float u0, float v0, float u1, float v1) {
        if (edited == null) {
            return;
        }
        int base = layout.index(split, 0, 0);
        for (int level = split; level < layout.levels; level++) {
            int width = Math.max(1, layout.width >> level);
            int height = Math.max(1, layout.height >> level);
            int x0 = Math.max(0, (int) (u0 * width - PageLayout.BORDER) / layout.pageSize);
            int y0 = Math.max(0, (int) (v0 * height - PageLayout.BORDER) / layout.pageSize);
            int x1 = Math.min(layout.columns(level), (int) Math.ceil((u1 * width + PageLayout.BORDER) / layout.pageSize));
            int y1 = Math.min(layout.rows(level), (int) Math.ceil((v1 * height + PageLayout.BORDER) / layout.pageSize));
            for (int row = y0; row < y1; row++) {
                int first = layout.index(level, x0, row) - base;
                edited.set(first, first + x1 - x0);
            }
        }
    }

    @Override
    public void read(int index, ByteBuffer destination) throws IOException {
        if (layout.level(index) < split) {
            throw new IOException("Dynamic pages require a render context");
        }
        coarse.read(index, destination);
    }

    BufferReadback render(RenderManager manager, AssetManager assets, int index,
            Texture2D destination, int x, int y) {
        if (target == null) {
            renderer = manager.getRenderer();
            target = new FrameBuffer(layout.stride, layout.stride, 1);
            color = new Texture2D(layout.stride, layout.stride, Image.Format.RGBA8);
            color.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
            target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(color));
            target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
            blocks = new BufferObject();
            blocks.initializeEmpty(layout.bytes);
            renderer.updateShaderStorageBufferObjectData(blocks);
            encode = new Material(assets, "VirtualTexture/Encode.j3md");
            encode.setTexture("Page", color);
            encode.setInt("Codec", layout.format == Image.Format.DXT1 ? 1 : layout.format == Image.Format.DXT5 ? 3 : 5);
            encode.setShaderStorageBufferObject("Blocks", blocks);
        }
        FrameBuffer old = renderer.getCurrentFrameBuffer();
        Camera previous = manager.getCurrentCamera();
        int level = layout.level(index);
        float w = Math.max(1, layout.width >> level);
        float h = Math.max(1, layout.height >> level);
        try {
            renderer.setFrameBuffer(target);
            renderer.setViewPort(0, 0, layout.stride, layout.stride);
            renderer.clearClipRect();
            renderer.clearBuffers(true, true, false);
            painter.paint(manager, (layout.x(index) * layout.pageSize - PageLayout.BORDER) / w,
                    (layout.y(index) * layout.pageSize - PageLayout.BORDER) / h, layout.stride / w, layout.stride / h);
        } finally {
            renderer.setFrameBuffer(old);
            if (previous != null) {
                previous.onViewPortChange();
                manager.setCamera(previous, false);
            }
        }
        renderer.memoryBarrier(0x0408);
        int groups = (layout.stride / 4 + 7) / 8;
        encode.dispatchCompute(manager, groups, groups, 1);
        if (destination != null && renderer.copyCompressedBlocks(blocks, destination, x, y, layout.stride, layout.stride)) {
            return null;
        }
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
