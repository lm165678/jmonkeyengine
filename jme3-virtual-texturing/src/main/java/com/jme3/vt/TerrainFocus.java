package com.jme3.vt;

import com.jme3.math.Vector3f;
import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.function.IntConsumer;

/**
 * Coarse-first quadtree for an origin-centered XZ surface. Subdivide the
 * most undersampled node first, retain its parent for fallback, and leave
 * the rest of the physical pool available for fragment feedback.
 */
final class TerrainFocus {
    private final PageLayout layout;
    private final float size;
    private final int[] pages;
    private int count;
    private int finest;
    private final Vector3f last = new Vector3f(Float.NaN, 0, 0);
    private final PriorityQueue<Cell> candidates = new PriorityQueue<>(
            Comparator.comparingDouble((Cell cell) -> -cell.error).thenComparingInt(cell -> cell.page));

    private static final class Cell {
        final int page;
        final float error;

        Cell(int page, float error) {
            this.page = page;
            this.error = error;
        }
    }

    TerrainFocus(PageLayout layout, float size, int budget) {
        if (layout.width != layout.height || !Float.isFinite(size) || size <= 0f || budget < 1) {
            throw new IllegalArgumentException("Expected a square terrain, positive extent and page budget");
        }
        this.layout = layout;
        this.size = size;
        pages = new int[Math.min(layout.count, budget)];
    }

    private void consider(int page) {
        int level = layout.level(page);
        pages[count++] = page;
        if (level == finest) {
            return;
        }
        float edge = size / layout.columns(level);
        float x = (layout.x(page) + .5f) * edge - .5f * size;
        float z = .5f * size - (layout.y(page) + .5f) * edge;
        float dx = Math.max(0, Math.abs(last.x - x) - edge * .5f);
        float dz = Math.max(0, Math.abs(last.z - z) - edge * .5f);
        float distance2 = dx * dx + dz * dz + last.y * last.y;
        float error = edge * edge / Math.max(distance2, .000001f);
        if (error > .25f) {
            candidates.add(new Cell(page, error));
        }
    }

    int finest() {
        return finest;
    }

    // Select a subrange of the mip directory. Hysteresis prevents repeated
    // material updates near a boundary. Coarser IDs never change owners.
    int resolutionFor(Vector3f eye, int maximum) {
        float dx = Math.max(0f, Math.abs(eye.x) - size * .5f);
        float dz = Math.max(0f, Math.abs(eye.z) - size * .5f);
        float distance = (float) Math.sqrt(dx * dx + dz * dz + eye.y * eye.y);
        float desired = Math.min(maximum, 1024f * size / Math.max(distance, .001f));
        int resolution = Math.min(layout.width >> finest, maximum);
        while (resolution > layout.pageSize && resolution > 2.25f * desired) {
            resolution >>= 1;
        }
        while (resolution < maximum && desired > 1.15f * resolution) {
            resolution <<= 1;
        }
        return Math.max(layout.pageSize, resolution);
    }

    void setResolution(int resolution) {
        if (resolution < layout.pageSize || resolution > layout.width || Integer.bitCount(resolution) != 1) {
            throw new IllegalArgumentException("Expected a terrain power of two between " + layout.pageSize + " and " + layout.width);
        }
        int next = Integer.numberOfTrailingZeros(layout.width / resolution);
        if (finest != next) {
            finest = next;
            last.x = Float.NaN;
        }
    }

    void select(Vector3f eye) {
        float step = Math.max(size / layout.columns(finest), Math.abs(eye.y)) * .125f;
        if (last.distanceSquared(eye) <= step * step) {
            return;
        }
        last.set(eye);
        count = 0;
        // The extra packed mip tail is pinned and has no quadtree children.
        consider(layout.count - (layout.tailMips > 0 ? 2 : 1));
        while (!candidates.isEmpty() && count + 4 <= pages.length) {
            int parent = candidates.remove().page;
            int childLevel = layout.level(parent) - 1;
            int x = 2 * layout.x(parent);
            int y = 2 * layout.y(parent);
            for (int child = 0; child < 4; child++) {
                consider(layout.index(childLevel, x + (child & 1), y + (child >> 1)));
            }
        }
        candidates.clear();
    }

    void request(int base, IntConsumer consumer) {
        for (int i = 0; i < count; i++) {
            consumer.accept(base + pages[i]);
        }
    }
}
