package com.jme3.scene.instancing;

import com.jme3.environment.gi.LightmapImage;
import com.jme3.environment.gi.ProbeLightmapAsset;
import com.jme3.material.Material;
import com.jme3.scene.*;
import com.jme3.scene.instancing.InstanceLightmaps.Page;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.*;

/**
 * Stages static, square, linear HDR receivers without touching the live scene.
 * Use the same UV2 mesh for instances of a prototype. The maximum texture side
 * includes both bands when a sky band is present. Atlas packing is deterministic.
 * <pre>{@code
 * // 第一步：在场景线程采集 Fast 实例的稳定 ID，逐实例用世界变换烘焙。
 * InstanceLightmapBuilder builder = new InstanceLightmapBuilder(layer, 2048);
 * builder.add(id, uvMesh, irradiance, null);
 * // 第二步：所有实例成功后提交，失败或取消时保留原布局。
 * InstanceLightmaps.install(layer, builder.build());
 * // 第三步：清除烘焙，恢复原始实例批。
 * InstanceLightmaps.install(layer, null);
 * }</pre>
 */
public final class InstanceLightmapBuilder {
    private final Node owner;
    private final int limit;
    private final Set<Object> seen = new HashSet<>();
    private final List<Page> pages = new ArrayList<>();
    private final Map<Key, List<Tile>> pending = new LinkedHashMap<>();

    private record Key(Mesh source, Mesh uv, Material material, int size, boolean sky, boolean direction) {
    }

    private record Tile(Geometry geometry, int id, Texture2D energy, Texture2D direction) {
    }

    /** Use a maximum side supported by the device. See class example. */
    public InstanceLightmapBuilder(Node owner, int maximumSide) {
        if (owner == null || (owner.getClass() != InstancedNode.class && !(owner instanceof FastInstancedNode))
                || maximumSide < 2 || maximumSide > 16384) {
            throw new IllegalArgumentException("Invalid atlas owner or size");
        }
        this.owner = owner;
        limit = maximumSide;
    }

    /** Stages one static source of a regular instanced node, with optional direction. */
    public void add(Geometry source, Mesh uv, ProbeLightmapAsset energy, Texture2D direction) {
        if (!(owner instanceof InstancedNode node) || node.getInstanceBatch(source) == null
                || source.getMobility() != Mobility.Static || !seen.add(source)) {
            throw new IllegalArgumentException("Expected a unique grouped static receiver");
        }
        Page old = node.lightmaps == null ? null : node.lightmaps.find(source);
        append(old == null ? source.getMesh() : old.source, old == null ? source.getMaterial() : old.original,
                uv, energy, new Tile(source, -1, energy.getTexture(), direction));
    }

    /** Stages one live, stable ID from the fast layer. The tile order is independent of GPU culling. */
    public void add(int id, Mesh uv, ProbeLightmapAsset energy, Texture2D direction) {
        if (!(owner instanceof FastInstancedNode node) || !node.hasInstance(id)
                || node.getMobility() != Mobility.Static || !seen.add(id)) {
            throw new IllegalArgumentException("Expected a unique static fast instance");
        }
        append(node.sourceBatch().getMesh(), node.sourceBatch().getMaterial(), uv, energy,
                new Tile(null, id, energy.getTexture(), direction));
    }

    private void append(Mesh source, Material material, Mesh mesh, ProbeLightmapAsset asset, Tile tile) {
        Image image = tile.energy.getImage();
        int size = image.getWidth();
        int bands = asset.hasSkyBand() ? 2 : 1;
        if (material.getMaterialDef().getMaterialParam("UseInstanceLightmap") == null
                || mesh.getBuffer(VertexBuffer.Type.TexCoord2) == null || size * bands > limit
                || (long) size * size * bands * 8 > Integer.MAX_VALUE
                || image.getHeight() != size * bands || asset.getDirectTexture() != null) {
            throw new IllegalArgumentException("Expected a supported UV2 mesh and square indirect lightmap");
        }
        if (tile.direction != null) {
            Image direction = tile.direction.getImage();
            if (direction.getFormat() != Image.Format.RGBA16F || direction.getWidth() != size
                    || direction.getHeight() != size || direction.getColorSpace() != ColorSpace.Linear) {
                throw new IllegalArgumentException("Invalid directional companion");
            }
        }
        Key key = new Key(source, mesh, material, size, asset.hasSkyBand(), tile.direction != null);
        List<Tile> tiles = pending.computeIfAbsent(key, ignored -> new ArrayList<>());
        tiles.add(tile);
        if (tiles.size() == (limit / size) * (limit / (size * bands))) {
            flush(key, tiles);
        }
    }

    private void flush(Key key, List<Tile> tiles) {
        if (tiles.isEmpty()) {
            return;
        }
        Page page = new Page();
        page.original = key.material;
        page.source = key.source;
        page.mesh = key.uv;
        page.sky = key.sky;
        page.tile = key.size;
        page.columns = Math.min(limit / key.size, tiles.size());
        page.rows = (tiles.size() + page.columns - 1) / page.columns;
        if (owner instanceof FastInstancedNode) {
            page.ids = tiles.stream().mapToInt(Tile::id).toArray();
        } else {
            page.sources = tiles.stream().map(Tile::geometry).toArray(Geometry[]::new);
        }
        page.atlas = pack(page, tiles, false);
        if (key.direction) {
            page.directional = pack(page, tiles, true);
        }
        pages.add(page);
        tiles.clear();
    }

    private static Texture2D pack(Page page, List<Tile> tiles, boolean direction) {
        int bands = page.sky && !direction ? 2 : 1;
        int size = page.tile;
        int width = size * page.columns;
        int height = size * page.rows * bands;
        ByteBuffer dst = BufferUtils.createByteBuffer(Math.multiplyExact(width * height, 8));
        for (int i = 0; i < tiles.size(); i++) {
            Tile tile = tiles.get(i);
            ByteBuffer src = (direction ? tile.direction : tile.energy).getImage().getData(0);
            for (int b = 0; b < bands; b++) {
                int x = i % page.columns * size;
                int y = (i / page.columns + b * page.rows) * size;
                for (int row = 0; row < size; row++) {
                    dst.put(((y + row) * width + x) * 8, src, (b * size + row) * size * 8, size * 8);
                }
            }
        }
        Texture2D result = new Texture2D(new Image(Image.Format.RGBA16F, width, height, dst, ColorSpace.Linear));
        result.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        result.setMagFilter(Texture.MagFilter.Bilinear);
        result.setWrap(Texture.WrapMode.EdgeClamp);
        return LightmapImage.forStorage(result);
    }

    /** Returns the finished layout for atomic publication. No live scene objects are modified. */
    public InstanceLightmaps build() {
        pending.forEach(this::flush);
        if (pages.isEmpty()) {
            throw new IllegalStateException("No static instance lightmaps");
        }
        return new InstanceLightmaps(pages.toArray(Page[]::new));
    }
}
