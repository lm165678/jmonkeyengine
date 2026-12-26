package com.jme3.scene.instancing;

import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;

/** Stable external IDs and independent 64-lane storage pages within each XZ cell. */
final class InstancePages {
    static final int WIDTH = 64;
    static final int STRIDE = 10;
    static final int HEADER = 4;
    static final int WORDS = HEADER + WIDTH * STRIDE;

    static final class Cell {
        final long key;
        int count;
        Page available;
        FastCellDraws.Chunk draw;

        Cell(long key) {
            this.key = key;
        }
    }

    static final class Page {
        final int index;
        final float[] data = new float[WORDS];
        Cell owner;
        Page next;
        Page previous;
        long mask;
        long version;

        Page(int index) {
            this.index = index;
        }

        void push(Cell cell) {
            owner = cell;
            next = cell.available;
            if (next != null) {
                next.previous = this;
            }
            cell.available = this;
        }

        void unlink() {
            if (previous == null) {
                owner.available = next;
            } else {
                previous.next = next;
            }
            if (next != null) {
                next.previous = previous;
            }
            previous = null;
            next = null;
        }
    }

    final ArrayList<Page> pages = new ArrayList<>();
    final HashMap<Long, Cell> cells = new HashMap<>();
    final float size;
    private Page spare;
    // Negative values encode the next unused ID. -1 terminates the free list.
    private int[] slots = new int[16];
    // Only editors querying a region need the reverse mapping. A freed lane's
    // stale entry is ignored by the page mask and overwritten on reuse.
    private int[] laneIds;
    private int free = -1;
    int count;
    int limit;
    long revision;
    int maxPopulation;
    float maxScale;

    InstancePages(float size) {
        if (!Float.isFinite(size) || size <= 0f) {
            throw new IllegalArgumentException("Cell size must be finite and positive");
        }
        this.size = size;
    }

    private long key(Vector3f position) {
        int x = (int) Math.floor(position.x / (double) size);
        int z = (int) Math.floor(position.z / (double) size);
        return key(x, z);
    }

    static long key(int x, int z) {
        // Avoid the x ^ z hash collisions of aligned grids in HashMap<Long, ...>.
        return ((long) (x * 0x9e3779b9) << 32) | (z & 0xffffffffL);
    }

    private int allocate(long key) {
        Cell cell = cells.computeIfAbsent(key, Cell::new);
        Page page = cell.available;
        if (page == null) {
            if (spare == null) {
                page = new Page(pages.size());
                pages.add(page);
            } else {
                page = spare;
                spare = page.next;
                page.next = null;
            }
            page.push(cell);
        }
        int lane = Long.numberOfTrailingZeros(~page.mask);
        page.mask |= 1L << lane;
        if (page.mask == -1L) {
            page.unlink();
        }
        maxPopulation = Math.max(maxPopulation, ++cell.count);
        return page.index * WIDTH + lane;
    }

    private void release(int address) {
        Page page = pages.get(address / WIDTH);
        int lane = address % WIDTH;
        Cell cell = page.owner;
        cell.draw = null;
        if (page.mask == -1L) {
            page.push(cell);
        }
        page.mask &= ~(1L << lane);
        int offset = HEADER + lane * STRIDE;
        Arrays.fill(page.data, offset, offset + STRIDE, 0f);
        page.version = ++revision;
        if (--cell.count == 0) {
            cells.remove(cell.key);
        }
        if (page.mask == 0L) {
            page.unlink();
            page.owner = null;
            page.next = spare;
            spare = page;
        }
    }

    boolean contains(int id) {
        return id >= 0 && id < limit && slots[id] >= 0;
    }

    private int address(int id) {
        if (!contains(id)) {
            throw new IllegalArgumentException("No live instance at slot " + id);
        }
        return slots[id];
    }

    private static void validate(Transform transform) {
        float norm = transform.getRotation().norm();
        if (!Vector3f.isValidVector(transform.getTranslation())
                || !Vector3f.isValidVector(transform.getScale())
                || !Float.isFinite(norm) || norm < 1e-12f) {
            throw new IllegalArgumentException("Invalid instance transform");
        }
    }

    int add(Transform transform) {
        validate(transform);
        int id = free;
        if (id < 0) {
            if (limit == slots.length) {
                slots = Arrays.copyOf(slots, Math.max(16, limit + (limit >> 1)));
            }
            id = limit++;
        } else {
            free = -slots[id] - 2;
        }
        slots[id] = allocate(key(transform.getTranslation()));
        if (laneIds != null) {
            indexLane(id);
        }
        store(slots[id], transform);
        count++;
        return id;
    }

    void remove(int id) {
        release(address(id));
        slots[id] = -free - 2;
        free = id;
        count--;
    }

    void change(int id, Transform transform) {
        validate(transform);
        int address = address(id);
        long key = key(transform.getTranslation());
        if (pages.get(address / WIDTH).owner.key != key) {
            release(address);
            slots[id] = allocate(key);
            if (laneIds != null) {
                indexLane(id);
            }
        }
        store(slots[id], transform);
    }

    private void indexLane(int id) {
        if (slots[id] >= laneIds.length) {
            laneIds = Arrays.copyOf(laneIds, Math.max(pages.size() * WIDTH, laneIds.length * 2));
        }
        laneIds[slots[id]] = id;
    }

    int idAt(int address) {
        if (laneIds == null) {
            laneIds = new int[pages.size() * WIDTH];
            for (int id = 0; id < limit; id++) {
                if (slots[id] >= 0) {
                    laneIds[slots[id]] = id;
                }
            }
        }
        return laneIds[address];
    }

    InstancePages repartition(float cellSize) {
        InstancePages result = new InstancePages(cellSize);
        result.slots = slots.clone();
        result.limit = limit;
        result.free = free;
        result.count = count;
        result.revision = revision + 1;
        Vector3f position = new Vector3f();
        for (int id = 0; id < limit; id++) {
            int old = slots[id];
            if (old < 0) {
                continue;
            }
            float[] data = pages.get(old / WIDTH).data;
            int start = HEADER + (old % WIDTH) * STRIDE;
            position.set(data[start], data[start + 1], data[start + 2]);
            int address = result.allocate(result.key(position));
            result.slots[id] = address;
            Page page = result.pages.get(address / WIDTH);
            System.arraycopy(data, start, page.data, HEADER + (address % WIDTH) * STRIDE, STRIDE);
            // Every view must see every page as new, even if the page count shrinks.
            page.version = result.revision;
        }
        result.maxScale = maxScale;
        return result;
    }

    private void store(int address, Transform value) {
        Page page = pages.get(address / WIDTH);
        page.owner.draw = null;
        float[] data = page.data;
        int offset = HEADER + (address % WIDTH) * STRIDE;
        Vector3f t = value.getTranslation();
        Quaternion q = value.getRotation();
        Vector3f s = value.getScale();
        float factor = 1f / (float) Math.sqrt(q.norm());
        data[offset] = t.x;
        data[offset + 1] = t.y;
        data[offset + 2] = t.z;
        data[offset + 3] = q.getX() * factor;
        data[offset + 4] = q.getY() * factor;
        data[offset + 5] = q.getZ() * factor;
        data[offset + 6] = q.getW() * factor;
        data[offset + 7] = s.x;
        data[offset + 8] = s.y;
        data[offset + 9] = s.z;
        maxScale = Math.max(maxScale, largest(s));
        page.version = ++revision;
    }

    static float largest(Vector3f scale) {
        return Math.max(Math.abs(scale.x), Math.max(Math.abs(scale.y), Math.abs(scale.z)));
    }

    Transform get(int id, Transform result) {
        int address = address(id);
        return decode(pages.get(address / WIDTH).data, HEADER + (address % WIDTH) * STRIDE, result);
    }

    static Transform decode(float[] data, int offset, Transform result) {
        result.setTranslation(data[offset], data[offset + 1], data[offset + 2]);
        result.getRotation().set(data[offset + 3], data[offset + 4], data[offset + 5], data[offset + 6]);
        result.setScale(data[offset + 7], data[offset + 8], data[offset + 9]);
        return result;
    }

    // The serialized form is independent of spatial page placement. Preserve the
    // exact free-list order as well as all active IDs across an editor save.
    float[] snapshot() {
        float[] records = new float[Math.multiplyExact(limit, STRIDE)];
        for (int id = 0; id < limit; id++) {
            int address = slots[id];
            if (address >= 0) {
                System.arraycopy(pages.get(address / WIDTH).data, HEADER + (address % WIDTH) * STRIDE,
                        records, id * STRIDE, STRIDE);
            }
        }
        return records;
    }

    int[] holes() {
        int[] holes = new int[limit - count];
        int i = 0;
        for (int id = free; id >= 0; id = -slots[id] - 2) {
            holes[i++] = id;
        }
        return holes;
    }

    static InstancePages restore(float size, float[] records, int[] holes) throws IOException {
        if (records.length % STRIDE != 0) {
            throw new IOException("Invalid transform table");
        }
        InstancePages result = new InstancePages(size);
        result.limit = records.length / STRIDE;
        result.slots = new int[Math.max(16, result.limit)];
        for (int i = holes.length - 1; i >= 0; i--) {
            int id = holes[i];
            if (id < 0 || id >= result.limit || result.slots[id] < 0) {
                throw new IOException("Invalid free slot " + id);
            }
            result.slots[id] = -result.free - 2;
            result.free = id;
        }
        Transform value = new Transform();
        for (int id = 0; id < result.limit; id++) {
            if (result.slots[id] >= 0) {
                decode(records, id * STRIDE, value);
                validate(value);
                int address = result.allocate(result.key(value.getTranslation()));
                result.slots[id] = address;
                Page page = result.pages.get(address / WIDTH);
                System.arraycopy(records, id * STRIDE, page.data, HEADER + (address % WIDTH) * STRIDE, STRIDE);
                result.maxScale = Math.max(result.maxScale, largest(value.getScale()));
                page.version = ++result.revision;
                result.count++;
            }
        }
        return result;
    }
}
