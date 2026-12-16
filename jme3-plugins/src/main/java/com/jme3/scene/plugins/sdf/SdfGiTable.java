package com.jme3.scene.plugins.sdf;

import com.jme3.bounding.BoundingBox;
import com.jme3.math.Matrix4f;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.scene.Spatial;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Map;

/**
 * Float texel indices are exact for this table. The first 8192 texels store
 * eight candidate offsets per 4^3-voxel brick in the outer 64^3 clipmap.
 * A negative first offset points to eight finer children, up to three
 * subdivisions, or to a 24-entry leaf at texel 65536 and above.
 * Each record uses 7 model texels, 3 inverse geometry rows, then six
 * (atlas rect + three clip rows) groups and a two-texel geometry AABB.
 * The low 16 bits of each positive entry identify the record. The upper
 * six bits select overlapping faces (zero means test all resident faces).
 * See SdfGiTrace.glsllib.
 */
final class SdfGiTable {
    private static final int WIDTH = 256;
    private static final int HEIGHT = 272;
    private static final int BINS = 16;
    private static final int BUCKET = 8;
    private static final int BIN_FLOATS = BINS * BINS * BINS * BUCKET;
    private static final int STRIDE = 36;
    private static final int MAX_RECORDS = 1024;
    private static final int CHILD_START = BIN_FLOATS / 4 + MAX_RECORDS * STRIDE;
    private static final int DENSE_START = 65536;
    private static final int DENSE_BUCKET = 24;
    private static final int MAX_DEPTH = 3;
    private static final int SCROLL_CELLS = 2;
    private final SurfaceAttributeData[] sources = new SurfaceAttributeData[MAX_RECORDS];
    private final int[] firstCards = new int[MAX_RECORDS];
    private final int[] addresses = new int[MAX_RECORDS];
    private final int[] faceMasks = new int[MAX_RECORDS];
    private final SurfaceAttributeAtlas.Region[] tokens = new SurfaceAttributeAtlas.Region[MAX_RECORDS * 6];
    private final Transform transform = new Transform();
    private final Vector3f origin = new Vector3f();
    final Vector3f offset = new Vector3f();
    private Spatial cachedModel;
    private SurfaceAttributeAtlas cachedAtlas;
    private SurfaceBakeData cachedBake;
    private SdfVolume cachedField;
    private int cachedPage;
    private int cachedCount;
    private boolean contained;
    private boolean fineGrid;
    private float cellSize;
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 16);
    private final FloatBuffer data = pixels.asFloatBuffer();
    final Texture2D texture = new Texture2D(new Image(Image.Format.RGBA32F,
            WIDTH, HEIGHT, pixels, ColorSpace.Linear));
    private int end;
    private int children;
    private int dense;
    int overflow;

    SdfGiTable() {
        texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        texture.setMagFilter(Texture.MagFilter.Nearest);
        texture.setWrap(Texture.WrapMode.EdgeClamp);
    }

    boolean usesFineGrid() {
        return fineGrid;
    }

    long rebuild(List<Spatial> ordered, SurfaceAttributeAtlas cards, SdfGiLocalPool local,
            Vector3f anchor, float cell) {
        return rebuild(ordered, cards, local, anchor, cell, false);
    }

    long rebuild(List<Spatial> ordered, SurfaceAttributeAtlas cards, SdfGiLocalPool local,
            Vector3f anchor, float cell, boolean fine) {
        // A single large asset may stream hundreds of faces in groups of
        // four. Re-register only geometries that gained a face. Any change
        // to placement, pages or an existing residency token starts afresh.
        boolean append = fineGrid == fine && canAppend(ordered, cards, local, anchor, cell);
        fineGrid = fine;
        if (append && cachedCount == cards.getResidentCardCount()) {
            return 0;
        }
        if (!append) {
            for (int i = 0; i < BIN_FLOATS; i++) {
                data.put(i, 0);
            }
            end = BIN_FLOATS / 4;
            cellSize = cell;
            children = CHILD_START;
            dense = DENSE_START;
            overflow = 0;
            Arrays.fill(sources, null);
            Arrays.fill(addresses, 0);
            Arrays.fill(faceMasks, 0);
            Arrays.fill(tokens, null);
            cachedModel = null;
            cachedBake = null;
            cachedField = null;
            cachedAtlas = null;
            origin.set(anchor);
            offset.zero();
            contained = true;
        }
        Map<SurfaceBakeData, BitSet> resident = cards.residentGeometries();
        int modelId = 0;
        for (Spatial model : ordered) {
            modelId++;
            SdfVolume volume = model.getUserData(SdfVolume.USER_DATA_KEY);
            SurfaceBakeData surfaces = model.getUserData(SurfaceBakeData.USER_DATA_KEY);
            BitSet selected = surfaces != null && surfaces.isCompatibleWith(volume)
                    ? resident.get(surfaces) : null;
            // A large building must not consume the record pool on unloaded
            // faces. Keep one coarse occluder when no card is available.
            SurfaceCacheLayout layout = selected == null ? null : surfaces.getLayout();
            boolean cache = ordered.size() == 1 && layout != null && selected.length() <= MAX_RECORDS;
            if (cache) {
                cachedModel = model;
                cachedField = volume;
                cachedBake = surfaces;
                cachedAtlas = cards;
                cachedPage = local.slot(volume);
                cachedCount = cards.getResidentCardCount();
                transform.set(model.getWorldTransform());
            }
            Matrix4f root = model.getWorldTransform().toTransformMatrix();
            root.setTranslation(model.getWorldTranslation().subtract(origin));
            Matrix4f inverse = root.invert();
            Vector3f scale = model.getWorldScale();
            float unit = Math.min(Math.abs(scale.x), Math.min(Math.abs(scale.y), Math.abs(scale.z)));
            int slot = local.slot(volume);
            float margin = SdfGiLocalPool.margin(volume) * unit;
            for (int g = selected == null ? 0 : selected.nextSetBit(0); g >= 0;
                    g = selected == null ? -1 : selected.nextSetBit(g + 1)) {
                int address = cache && addresses[g] != 0 ? addresses[g] : end;
                if (address + STRIDE > CHILD_START) {
                    overflow++;
                    break;
                }
                if (cache) {
                    int oldMask = faceMasks[g];
                    if (oldMask == 63) {
                        continue;
                    }
                    for (int face = 0; face < 6; face++) {
                        int card = g * 6 + face;
                        if (tokens[card] == null) {
                            tokens[card] = cards.getRegion(model, card);
                            if (tokens[card] != null) {
                                faceMasks[g] |= 1 << face;
                            }
                        }
                    }
                    if (oldMask == faceMasks[g]) {
                        continue;
                    }
                }
                Matrix4f geometry = layout == null ? root : root.mult(layout.getGeometryToRoot(g));
                BoundingBox bounds = layout == null ? new BoundingBox(volume.getMin(), volume.getMax())
                        : layout.captureBounds(g);
                bounds.transform(geometry, bounds);
                rows(address, inverse);
                put(address + 3, volume.getMin(), unit);
                put(address + 4, volume.getMax(), margin);
                int page = SdfGiLocalPool.SLOT;
                put(address + 5, slot < 0 ? -1 : (slot & 1) * page,
                        ((slot >> 1) & 1) * page, (slot >> 2) * page, modelId);
                put(address + 6, SdfGiLocalPool.intervals(volume.getSizeX()),
                        SdfGiLocalPool.intervals(volume.getSizeY()), SdfGiLocalPool.intervals(volume.getSizeZ()), 0);
                Matrix4f worldToLocal = geometry.invert();
                rows(address + 7, worldToLocal);
                for (int face = 0; face < 6; face++) {
                    int block = address + 10 + 4 * face;
                    int card = g * 6 + face;
                    SurfaceAttributeAtlas.Region region = cache ? tokens[card]
                            : layout == null ? null : cards.getRegion(model, card);
                    if (region == null) {
                        put(block, 0, 0, 0, 0);
                    } else {
                        Vector4f rect = region.getUvTransform();
                        put(block, rect.x, rect.y, rect.z, rect.w);
                        rows(block + 1, region.projection().mult(worldToLocal));
                    }
                }
                int record = recordIndex(address);
                // The fine grid needs face masks even on small models to
                // offset wider candidate bounds at the middle transition.
                boolean large = Math.max(bounds.getXExtent(), Math.max(bounds.getYExtent(),
                        bounds.getZExtent())) > cell * 0.25f;
                sources[record] = layout != null && (large || fineGrid) ? surfaces.getAttributes() : null;
                firstCards[record] = g * 6;
                if (!register(bounds, cell, address)) {
                    continue;
                }
                if (cache) {
                    addresses[g] = address;
                }
                if (address == end) {
                    end += STRIDE;
                }
            }
        }
        if (cachedModel == null) {
            Arrays.fill(sources, null);
        }
        texture.getImage().setUpdateNeeded();
        return pixels.capacity();
    }

    private boolean canAppend(List<Spatial> ordered, SurfaceAttributeAtlas cards, SdfGiLocalPool local,
            Vector3f anchor, float cell) {
        if (cachedModel == null || ordered.size() != 1 || ordered.get(0) != cachedModel
                || cachedAtlas != cards || cellSize != cell || cachedPage != local.slot(cachedField)
                || cachedModel.getUserData(SdfVolume.USER_DATA_KEY) != cachedField
                || cachedModel.getUserData(SurfaceBakeData.USER_DATA_KEY) != cachedBake
                || !cachedBake.isCompatibleWith(cachedField) || !transform.equals(cachedModel.getWorldTransform())
                || cachedBake.getLayout().getCardCount() > MAX_RECORDS * 6) {
            return false;
        }
        offset.set(anchor).subtractLocal(origin);
        float shift = Math.max(Math.abs(offset.x), Math.max(Math.abs(offset.y), Math.abs(offset.z)));
        if (shift > scrollCells() * cell || (!contained && shift != 0)) {
            return false;
        }
        for (int i = 0; i < cachedBake.getLayout().getCardCount(); i++) {
            if (tokens[i] != null && !tokens[i].isResident()) {
                return false;
            }
        }
        return true;
    }

    // Independent fields can reduce the outer pitch by up to 4x. Allow
    // the same world-space travel before rebuilding a contained model.
    private int scrollCells() {
        return fineGrid ? 4 * SCROLL_CELLS : SCROLL_CELLS;
    }

    // Clip geometry independently, even when a single model spans many rooms.
    // Bounds are in outer voxels. Reduce border padding inside the finer grids.
    private boolean register(BoundingBox bounds, float cell, int address) {
        Vector3f min = bounds.getMin(null).divideLocal(cell);
        Vector3f max = bounds.getMax(null).divideLocal(cell);
        contained &= min.x >= 1 && min.y >= 1 && min.z >= 1 && max.x <= 63 && max.y <= 63 && max.z <= 63;
        put(address + 34, min, 0);
        put(address + 35, max, 0);
        int x0 = Math.max(0, bin(min.x - 1));
        int y0 = Math.max(0, bin(min.y - 1));
        int z0 = Math.max(0, bin(min.z - 1));
        int x1 = Math.min(BINS - 1, bin(max.x + 1));
        int y1 = Math.min(BINS - 1, bin(max.y + 1));
        int z1 = Math.min(BINS - 1, bin(max.z + 1));
        boolean added = false;
        for (int z = z0; z <= z1; z++) {
            for (int y = y0; y <= y1; y++) {
                for (int x = x0; x <= x1; x++) {
                    int base = (x + BINS * (y + BINS * z)) * BUCKET;
                    added |= insert(base, address, x * 4f, y * 4f, z * 4f, 4f, 0);
                }
            }
        }
        return added;
    }

    private static int bin(float position) {
        return (int) Math.floor(position * 0.25f);
    }

    private static int recordIndex(int address) {
        return (address - BIN_FLOATS / 4) / STRIDE;
    }

    // Project the padded brick onto each resident orthographic card instead
    // of back-projecting the entire atlas on every scroll. The min/max depth
    // test retains the whole texel footprint, including sub-voxel geometry.
    private int overlappingFaces(int address, int mask, float x, float y, float z, float size, float pad) {
        int record = recordIndex(address);
        SurfaceAttributeData source = sources[record];
        if (source == null) {
            return address;
        }
        float cx = (x + size * .5f) * cellSize;
        float cy = (y + size * .5f) * cellSize;
        float cz = (z + size * .5f) * cellSize;
        // The shader samples UV at the actual ray point. Its tolerance
        // applies only along the card's depth axis, never in the image plane.
        float radius = size * .5f * cellSize;
        int resolution = source.getResolution();
        int depthPlane = resolution * resolution * 12;
        int faces = 0;
        for (int face = 0; face < 6; face++) {
            int base = (address + 10 + 4 * face) * 4;
            if ((mask != 0 && (mask & (1 << face)) == 0) || data.get(base + 2) == 0) {
                continue;
            }
            float w = project(base + 12, cx, cy, cz);
            float dw = extent(base + 12, radius) + extent(base + 12, .78f * pad * cellSize);
            if (w - dw >= 1f || w + dw < 0f) {
                continue;
            }
            float u = project(base + 4, cx, cy, cz);
            float du = extent(base + 4, radius);
            float v = project(base + 8, cx, cy, cz);
            float dv = extent(base + 8, radius);
            int x0 = Math.max(0, (int) Math.floor((u - du) * resolution));
            int x1 = Math.min(resolution - 1, (int) Math.floor((u + du) * resolution));
            int y0 = Math.max(0, (int) Math.floor((v - dv) * resolution));
            int y1 = Math.min(resolution - 1, (int) Math.floor((v + dv) * resolution));
            int card = firstCards[record] + face;
            boolean covered = false;
            for (int row = y0; row <= y1 && !covered; row++) {
                int last = row * resolution + x1;
                for (int pixel = row * resolution + x0; pixel <= last; pixel++) {
                    float depth = source.component(card, depthPlane + pixel);
                    if (depth < 1f && Math.abs(depth - w) <= dw && source.component(card, pixel * 4 + 3) > 0f) {
                        covered = true;
                        faces |= 1 << face;
                        break;
                    }
                }
            }
        }
        return faces == 0 ? 0 : address | (faces << 16);
    }

    private float project(int row, float x, float y, float z) {
        return .5f + .5f * (data.get(row) * x + data.get(row + 1) * y
                + data.get(row + 2) * z + data.get(row + 3));
    }

    private float extent(int row, float radius) {
        return .5f * radius * (Math.abs(data.get(row)) + Math.abs(data.get(row + 1))
                + Math.abs(data.get(row + 2))) + 1e-5f;
    }

    private boolean insert(int base, int entry, float x, float y, float z, float size, int depth) {
        float low = Math.min(x, Math.min(y, z));
        float high = Math.max(x, Math.max(y, z)) + size;
        int scroll = cachedModel != null ? scrollCells() : 0;
        // The middle GPU grid can shift by half an alignment slab plus
        // one containment slab (six outer cells). Only reduce padding
        // where that grid is guaranteed to remain available.
        int inset = (fineGrid ? 23 : 17) + scroll;
        float pad = !fineGrid && low >= 25 + scroll && high <= 39 - scroll ? .25f
                : low >= inset && high <= 64 - inset ? .5f : 1f;
        int address = entry & 65535;
        int b = (address + 34) * 4;
        if (data.get(b) > x + size + pad || data.get(b + 4) < x - pad
                || data.get(b + 1) > y + size + pad || data.get(b + 5) < y - pad
                || data.get(b + 2) > z + size + pad || data.get(b + 6) < z - pad) {
            return false;
        }
        int child = -(int) data.get(base);
        if (child <= 0 || child >= DENSE_START) {
            entry = overlappingFaces(address, entry >>> 16, x, y, z, size, pad);
            if (entry == 0) {
                return false;
            }
            int capacity = BUCKET;
            if (child >= DENSE_START) {
                base = child * 4;
                capacity = DENSE_BUCKET;
            }
            for (int i = 0; i < capacity; i++) {
                int previous = (int) data.get(base + i);
                if (previous == 0 || (previous & 65535) == address) {
                    data.put(base + i, entry);
                    return true;
                }
            }
            if (capacity == DENSE_BUCKET) {
                overflow++;
                return false;
            }
            if (depth == MAX_DEPTH || children + 16 > DENSE_START || saturated(base, x, y, z, size)) {
                if (dense + DENSE_BUCKET / 4 > WIDTH * HEIGHT) {
                    overflow++;
                    return false;
                }
                // A leaf owns one contiguous block, never an overflow chain.
                // Keep record order and clear old contents after a full rebuild.
                for (int i = 0; i < BUCKET; i++) {
                    data.put(dense * 4 + i, data.get(base + i));
                }
                data.put(dense * 4 + BUCKET, entry);
                for (int i = BUCKET + 1; i < DENSE_BUCKET; i++) {
                    data.put(dense * 4 + i, 0);
                }
                data.put(base, -dense);
                dense += DENSE_BUCKET / 4;
                return true;
            }
            child = children;
            children += 16;
            for (int i = child * 4; i < children * 4; i++) {
                data.put(i, 0);
            }
            for (int i = 0; i < BUCKET; i++) {
                distribute(child, (int) data.get(base + i), x, y, z, size, depth);
            }
            data.put(base, -child);
        }
        return distribute(child, entry, x, y, z, size, depth);
    }

    // Splitting cannot free a child when all eight existing geometry bounds
    // enclose the entire parent. Preserve the split budget for other rooms.
    private boolean saturated(int base, float x, float y, float z, float size) {
        for (int i = 0; i < BUCKET; i++) {
            int entry = (int) data.get(base + i);
            if (entry > 65535) {
                return false;
            }
            int b = (entry + 34) * 4;
            if (data.get(b) > x || data.get(b + 4) < x + size
                    || data.get(b + 1) > y || data.get(b + 5) < y + size
                    || data.get(b + 2) > z || data.get(b + 6) < z + size) {
                return false;
            }
        }
        return true;
    }

    private boolean distribute(int child, int address, float x, float y, float z, float size, int depth) {
        boolean added = false;
        float half = size * .5f;
        for (int i = 0; i < 8; i++) {
            added |= insert(child * 4 + i * BUCKET, address, x + (i & 1) * half,
                    y + ((i >> 1) & 1) * half, z + (i >> 2) * half, half, depth + 1);
        }
        return added;
    }

    private void rows(int index, Matrix4f m) {
        put(index, m.m00, m.m01, m.m02, m.m03);
        put(index + 1, m.m10, m.m11, m.m12, m.m13);
        put(index + 2, m.m20, m.m21, m.m22, m.m23);
    }

    private void put(int index, Vector3f v, float w) {
        put(index, v.x, v.y, v.z, w);
    }

    private void put(int index, float x, float y, float z, float w) {
        int base = index * 4;
        data.put(base, x);
        data.put(base + 1, y);
        data.put(base + 2, z);
        data.put(base + 3, w);
    }
}
