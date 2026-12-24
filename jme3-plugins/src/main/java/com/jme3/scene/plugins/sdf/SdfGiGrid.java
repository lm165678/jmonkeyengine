package com.jme3.scene.plugins.sdf;

import com.jme3.bounding.BoundingBox;
import com.jme3.bounding.BoundingVolume;
import com.jme3.math.Plane;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.BitSet;

/** Logical cells scroll over a fixed atlas. Each physical tile has one writer per dispatch. */
final class SdfGiGrid {
    static final int SIDE = 16;
    static final int COUNT = SIDE * SIDE * SIDE;
    // Bits 0..14 address 8 * 4096 probes. Fresh and clear are mutually
    // exclusive, so their combination encodes the debug moment fill job.
    static final int FRESH = 1 << 15;
    static final int CLEAR = 1 << 16;
    static final int FILL = FRESH | CLEAR;
    // Extra bits are kept below 2^24 so all combinations survive the float queue.
    static final int SEED = 1 << 17;
    static final int SECOND = 1 << 18;
    private static final int PARENT_BITS = 19;
    // Same occupant, but its provisional geometry samples must be replaced.
    static final int PROVISIONAL = 1 << 22;
    // A page upload invalidates ray history without reassigning this world cell.
    static final int SAME_CELL = 1 << 23;

    private static final int[] PRIORITY = {0, 1, 0, 2, 0, 1, 0, 3, 0, 1, 0, 2, 0, 1, 0};
    private static final int STRIDE = 1583;
    private static final Integer[] CENTER_FIRST = new Integer[COUNT];

    static {
        for (int i = 0; i < COUNT; i++) {
            CENTER_FIRST[i] = i;
        }
        Arrays.sort(CENTER_FIRST, java.util.Comparator.comparingInt(SdfGiGrid::radius));
    }

    private static int radius(int cell) {
        int x = (cell & 15) - 8;
        int y = ((cell >> 4) & 15) - 8;
        int z = (cell >> 8) - 8;
        return x * x + y * y + z * z;
    }

    final Vector3f[] origins;
    private final int[][] minimum;
    private final int[][] initialMinimum;
    private final int[] cursor;
    private final int[] initial;
    private final int[] relightCursor;
    private final int[] relightRemaining;
    private final Vector3f probe = new Vector3f();
    private int relightPriority;
    private int nearCursor;
    private int nearVisits;
    private final BitSet live = new BitSet();
    private final BitSet staleHistory = new BitSet();
    private final BitSet written = new BitSet();
    private final BitSet invalidate = new BitSet();
    private final BitSet entering = new BitSet();
    private final BitSet visibleEntering = new BitSet();
    private final BitSet visibleSecond = new BitSet();
    private final BitSet incomplete = new BitSet();
    private boolean checkParents;
    private final BitSet missingMoments = new BitSet();
    private boolean voxelUpdates;
    private final float spacing;
    private int priority;
    private int warming;
    private boolean started;
    private boolean loadingPages;

    private final float yScale;
    private final boolean uniformCycle;
    private int nextSlot;

    SdfGiGrid(int levels, float spacing) {
        this(levels, spacing, 1f, false);
    }

    SdfGiGrid(int levels, float spacing, float yScale, boolean uniformCycle) {
        this.yScale = yScale;
        this.uniformCycle = uniformCycle;
        this.spacing = spacing;
        minimum = new int[levels][3];
        initialMinimum = new int[levels][3];
        origins = new Vector3f[levels];
        cursor = new int[levels];
        initial = new int[levels];
        relightCursor = new int[levels];
        relightRemaining = new int[levels];
        for (int level = 0; level < levels; level++) {
            origins[level] = new Vector3f();
        }
    }

    void reset() {
        // A frozen view still displays the old grid. Defer invalidation
        // until move() replaces the slots on the next live update.
        started = false;
        visibleEntering.clear();
        visibleSecond.clear();
        loadingPages = false;
        Arrays.fill(relightRemaining, 0);
        nearVisits = 0;
    }

    // Keep advancing the cursors under a rotating sun. After it stops, give
    // every visible probe two visits for its complementary ray batches.
    void lightChanged() {
        if (started) {
            Arrays.fill(relightRemaining, 2 * COUNT);
        }
    }

    // Reserve a bounded part of the existing relight budget for nearby
    // receivers. Keep cycling after motion so both phases and the short
    // settling tail can finish without waiting for an entire cascade sweep.
    void trackMovingLight() {
        nearVisits = 8;
    }

    // Keep the last complete image visible. Each slot replaces a provisional
    // result once, on its next scheduled trace, without a full atlas clear.
    void discardProvisionalHistory() {
        staleHistory.or(live);
        loadingPages = true;
    }

    /** Returns true when the grid has moved. Invalidated tiles cannot contribute even for one frame. */
    boolean move(Vector3f camera) {
        boolean moved = false;
        if (!started) {
            missingMoments.clear();
            voxelUpdates = false;
        }
        for (int level = 0; level < origins.length; level++) {
            float step = spacing * (1 << level);
            int[] min = minimum[level];
            int x = (int) Math.floor(camera.x / step) - 8;
            int y = (int) Math.floor(camera.y / (step * yScale)) - 8;
            int z = (int) Math.floor(camera.z / step) - 8;
            if (started && x == min[0] && y == min[1] && z == min[2]) {
                continue;
            }
            moved = true;
            int first = level * COUNT;
            if (!started || Math.abs((long) x - min[0]) >= SIDE
                    || Math.abs((long) y - min[1]) >= SIDE || Math.abs((long) z - min[2]) >= SIDE) {
                live.clear(first, first + COUNT);
                staleHistory.clear(first, first + COUNT);
                entering.clear(first, first + COUNT);
                visibleEntering.clear(first, first + COUNT);
                visibleSecond.clear(first, first + COUNT);
                incomplete.clear(first, first + COUNT);
                invalidate.set(first, first + COUNT);
                initial[level] = 0;
                relightRemaining[level] = 0;
                warming = 2 * COUNT * origins.length;
                initialMinimum[level][0] = x;
                initialMinimum[level][1] = y;
                initialMinimum[level][2] = z;
            } else {
                // The near field can snap even for overlapping world cells.
                // Revisit visible slots without restarting their traversal.
                if (level == 0) {
                    if (origins.length > 4 && !uniformCycle) {
                        // A retained probe can now see finer geometry. Refresh
                        // visible overlap during travel, not a sweep later.
                        Arrays.fill(relightRemaining, 2 * COUNT);
                    } else {
                        relightRemaining[level] = 2 * COUNT;
                    }
                }
                for (int i = 0; i < COUNT; i++) {
                    int gx = x + (i & 15);
                    int gy = y + ((i >> 4) & 15);
                    int gz = z + (i >> 8);
                    if (gx < min[0] || gy < min[1] || gz < min[2]
                            || gx >= min[0] + SIDE || gy >= min[1] + SIDE || gz >= min[2] + SIDE) {
                        int slot = first + slot(gx, gy, gz);
                        live.clear(slot);
                        staleHistory.clear(slot);
                        incomplete.clear(slot);
                        entering.set(slot);
                        visibleSecond.clear(slot);
                        invalidate.set(slot);
                    }
                }
            }
            min[0] = x;
            min[1] = y;
            min[2] = z;
            origins[level].set(x * step, y * step * yScale, z * step);
        }
        started = true;
        return moved;
    }

    static int slot(int x, int y, int z) {
        return (x & 15) | ((y & 15) << 4) | ((z & 15) << 8);
    }

    boolean needsMoments() {
        return voxelUpdates || !missingMoments.isEmpty();
    }

    // Snapshot once when leaving voxel updates, not on every probe write. A
    // scrolling grid retains physical slots, but drops those leaving the view.
    private void beginMomentSweep() {
        if (voxelUpdates) {
            missingMoments.clear();
            missingMoments.or(live);
            voxelUpdates = false;
        }
    }

    int prepareFrozen(FloatBuffer queue, int budget) {
        beginMomentSweep();
        return scheduleSlots(queue, missingMoments, budget, true);
    }

    private int scheduleSlots(FloatBuffer queue, BitSet slots, int budget, boolean frozen) {
        return scheduleSlots(queue, slots, budget, frozen, null, null);
    }

    // Test a new strip once, before it joins the backlog. Starting every
    // visibility scan at physical slot zero starves later cascades in flight.
    private int scheduleVisibleStrip(FloatBuffer queue, int budget, Camera camera, BoundingVolume bounds) {
        // Keep a visible slot through its complementary ray batch. A first
        // partial estimate can leave a bright or dark patch after stopping.
        for (int index = invalidate.nextSetBit(0); index >= 0; index = invalidate.nextSetBit(index + 1)) {
            if (!entering.get(index)) {
                continue;
            }
            int level = index / COUNT;
            int[] min = minimum[level];
            float step = spacing * (1 << level);
            probe.set((min[0] + ((index - min[0]) & 15)) * step,
                    (min[1] + (((index >> 4) - min[1]) & 15)) * step * yScale,
                    (min[2] + (((index >> 8) - min[2]) & 15)) * step);
            visibleEntering.set(index, mayContribute(camera, bounds, step * 0.5f));
        }
        int scheduled = scheduleSlots(queue, visibleEntering, budget, false);
        return scheduled + scheduleSlots(queue, visibleSecond, budget - scheduled, false);
    }

    private int scheduleSlots(FloatBuffer queue, BitSet slots, int budget, boolean frozen,
            Camera camera, BoundingVolume bounds) {
        int scheduled = 0;
        // Limit frustum tests when looking away from a long strip.
        int checks = camera == null ? Integer.MAX_VALUE : budget * 8;
        // Old physical indices map to the new logical window even after repeated shifts.
        for (int index = slots.nextSetBit(0); index >= 0 && scheduled < budget && checks > 0;
                index = slots.nextSetBit(index + 1)) {
            checks--;
            if (!frozen && written.get(index)) {
                continue;
            }
            int level = index / COUNT;
            int[] min = minimum[level];
            int x = min[0] + ((index - min[0]) & 15);
            int y = min[1] + (((index >> 4) - min[1]) & 15);
            int z = min[2] + (((index >> 8) - min[2]) & 15);
            if (camera != null) {
                float step = spacing * (1 << level);
                probe.set(x * step, y * step * yScale, z * step);
                if (!mayContribute(camera, bounds, step)) {
                    continue;
                }
            }
            if (frozen) {
                // Bit 16 only fills absent distance tiles. Do not consume
                // provisional radiance or change the live update order.
                float step = spacing * (1 << level);
                queue.put(x * step).put(y * step * yScale).put(z * step).put(FILL + index);
                slots.clear(index);
            } else {
                write(queue, index, level, x, y, z);
            }
            scheduled++;
        }
        return scheduled;
    }

    int prepare(FloatBuffer queue, int budget) {
        return prepare(queue, budget, false);
    }

    int prepare(FloatBuffer queue, int budget, boolean voxel) {
        return prepare(queue, budget, voxel, null, null);
    }

    int prepare(FloatBuffer queue, int budget, boolean voxel, Camera camera, BoundingVolume bounds) {
        written.clear();
        int first = queue.position();
        checkParents = false;
        // Fill exposed strips first. Once page uploads settle, use remaining
        // priority slots for provisional hits, including the slow outer level.
        int incomingBudget = uniformCycle ? 0 : budget / 2;
        int scheduled = 0;
        if (camera != null && incomingBudget > 0) {
            if (origins.length > 4 && (!entering.isEmpty() || !visibleSecond.isEmpty())) {
                scheduled = scheduleVisibleStrip(queue, budget / 2, camera, bounds);
            }
            scheduled += scheduleSlots(queue, incomplete, Math.min(incomingBudget / 2, incomingBudget - scheduled),
                    false, camera, bounds);
            scheduled += scheduleSlots(queue, entering, incomingBudget - scheduled, false, camera, bounds);
        }
        scheduled += scheduleSlots(queue, entering, incomingBudget - scheduled, false);
        if (!loadingPages && scheduled < incomingBudget && !staleHistory.isEmpty()) {
            scheduled += scheduleSlots(queue, staleHistory, incomingBudget - scheduled, false);
        }
        loadingPages = false;
        if (voxel) {
            voxelUpdates = true;
        } else if (needsMoments()) {
            beginMomentSweep();
            missingMoments.and(live);
            missingMoments.andNot(written);
            scheduled += scheduleSlots(queue, missingMoments, budget - scheduled, false);
            missingMoments.andNot(written);
        }
        // Relighting can use three quarters of the budget. Entering
        // strips and missing moments still win.
        if (!uniformCycle && camera != null) {
            if (nearVisits > 0) {
                int covered = relightFootprint(queue, budget * 3 / 4 - scheduled, camera, bounds);
                if (covered == 0) {
                    covered = relightNear(queue, budget / 4 - scheduled, camera, bounds);
                }
                scheduled += covered;
            }
            int limit = origins.length > 4 ? budget * 7 / 8 : budget * 3 / 4;
            scheduled += relight(queue, limit - scheduled, camera, bounds);
        }
        while (scheduled < budget) {
            int level;
            if (uniformCycle) {
                // Walk physical slots so camera movement cannot restart the sweep.
                int index = nextSlot;
                nextSlot = (nextSlot + STRIDE) % (COUNT * origins.length);
                if (!written.get(index)) {
                    level = index / COUNT;
                    int[] lower = minimum[level];
                    int x = lower[0] + ((index - lower[0]) & 15);
                    int y = lower[1] + (((index >> 4) - lower[1]) & 15);
                    int z = lower[2] + (((index >> 8) - lower[2]) & 15);
                    write(queue, index, level, x, y, z);
                    scheduled++;
                }
                continue;
            }
            if (warming > 0) {
                // Give every cascade two visits before regular circulation.
                // The two interleaved ray sets then form a complete sphere.
                level = --warming % origins.length;
            } else {
                level = nextLevel(priority++);
            }
            if (level >= origins.length) {
                continue;
            }
            int cell;
            int[] min = minimum[level];
            int[] anchor = min;
            if (initial[level] < 2 * COUNT) {
                // Keep the cold traversal tied to physical slots. Moving its logical
                // center mid-sweep would skip part of the old, still-empty interior.
                anchor = initialMinimum[level];
                cell = CENTER_FIRST[initial[level]++ % COUNT];
            } else {
                // Odd stride distributes consecutive updates over distinct parts of the volume.
                cell = cursor[level];
                cursor[level] = (cell + STRIDE) & (COUNT - 1);
            }
            int x = min[0] + ((anchor[0] - min[0] + cell) & 15);
            int y = min[1] + ((anchor[1] - min[1] + (cell >> 4)) & 15);
            int z = min[2] + ((anchor[2] - min[2] + (cell >> 8)) & 15);
            int index = level * COUNT + slot(x, y, z);
            if (written.get(index)) {
                continue;
            }
            write(queue, index, level, x, y, z);
            scheduled++;
        }
        if (nearVisits > 0) {
            nearVisits--;
        }
        if (checkParents) {
            validateParents(queue, first, scheduled);
        }
        int records = scheduled;
        for (int i = invalidate.nextSetBit(0); i >= 0; i = invalidate.nextSetBit(i + 1)) {
            queue.put(0f).put(0f).put(0f).put(CLEAR + i);
            records++;
        }
        invalidate.clear();
        return records;
    }

    // Only borrow from the settled overlap. A parent written by any group
    // in this dispatch must not be read, even when the child is queued first.
    private void validateParents(FloatBuffer queue, int first, int count) {
        for (int job = first; job < first + count * 4; job += 4) {
            int flags = (int) queue.get(job + 3);
            if ((flags & SEED) == 0) {
                continue;
            }
            int parent = ((flags & (FRESH - 1)) / COUNT + 1) * COUNT;
            int upper = flags >> PARENT_BITS;
            int x = ((flags >> 1) & 7) | ((upper & 1) << 3);
            int y = ((flags >> 5) & 7) | ((upper & 2) << 2);
            int z = ((flags >> 9) & 7) | ((upper & 4) << 1);
            for (int i = 0; i <= (flags & 1); i++) {
                for (int j = 0; j <= ((flags >> 4) & 1); j++) {
                    for (int k = 0; k <= ((flags >> 8) & 1); k++) {
                        int index = parent + slot(x + i, y + j, z + k);
                        if (written.get(index) || !live.get(index) || staleHistory.get(index)) {
                            queue.put(job + 3, flags & (SEED - 1));
                        }
                    }
                }
            }
        }
    }

    // A camera outside a small scene can put the back wall beyond the
    // camera-centered priority region. If the entire fine-level footprint
    // fits, refresh its interpolation corners together instead of publishing
    // neighboring probes from different points in the sun's rotation.
    private int relightFootprint(FloatBuffer queue, int budget, Camera camera, BoundingVolume bounds) {
        if (budget <= 0 || !(bounds instanceof BoundingBox)) {
            return 0;
        }
        BoundingBox box = (BoundingBox) bounds;
        Vector3f center = box.getCenter();
        // Receiver normal bias is at most half a horizontal probe spacing.
        float margin = 0.5f * spacing;
        float pitchY = spacing * yScale;
        int x0 = (int) Math.floor((center.x - box.getXExtent() - margin) / spacing);
        int y0 = (int) Math.floor((center.y - box.getYExtent() - margin) / pitchY);
        int z0 = (int) Math.floor((center.z - box.getZExtent() - margin) / spacing);
        int x1 = (int) Math.ceil((center.x + box.getXExtent() + margin) / spacing);
        int y1 = (int) Math.ceil((center.y + box.getYExtent() + margin) / pitchY);
        int z1 = (int) Math.ceil((center.z + box.getZExtent() + margin) / spacing);
        int[] min = minimum[0];
        if (x0 < min[0] || y0 < min[1] || z0 < min[2]
                || x1 >= min[0] + SIDE || y1 >= min[1] + SIDE || z1 >= min[2] + SIDE
                || (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > budget) {
            return 0;
        }
        int scheduled = 0;
        for (int z = z0; z <= z1; z++) {
            for (int y = y0; y <= y1; y++) {
                for (int x = x0; x <= x1; x++) {
                    int index = slot(x, y, z);
                    if (!live.get(index) || written.get(index)) {
                        continue;
                    }
                    probe.set(x * spacing, y * pitchY, z * spacing);
                    if (mayContribute(camera, bounds, spacing)) {
                        write(queue, index, 0, x, y, z);
                        scheduled++;
                    }
                }
            }
        }
        return scheduled;
    }

    private int relightNear(FloatBuffer queue, int budget, Camera camera, BoundingVolume bounds) {
        // The fitted grid center is in cell 8. Include both interpolation corners
        // and two more cells in each direction. Stride 79 permutes all 216.
        int[] min = minimum[0];
        int scheduled = 0;
        for (int checked = 0; checked < 216 && scheduled < budget; checked++) {
            int cell = nearCursor;
            nearCursor = (cell + 79) % 216;
            int x = min[0] + 6 + cell % 6;
            int y = min[1] + 6 + cell / 6 % 6;
            int z = min[2] + 6 + cell / 36;
            int index = slot(x, y, z);
            if (!live.get(index) || written.get(index)) {
                continue;
            }
            probe.set(x * spacing, y * spacing * yScale, z * spacing);
            if (mayContribute(camera, bounds, spacing)) {
                write(queue, index, 0, x, y, z);
                scheduled++;
            }
        }
        return scheduled;
    }

    // Preserve the original short-grid sequence. Longer grids share the
    // regular budget evenly, with scroll priority handled separately.
    private int nextLevel(int position) {
        return origins.length > 4 ? Integer.remainderUnsigned(position, origins.length)
                : PRIORITY[Integer.remainderUnsigned(position, PRIORITY.length)];
    }

    private int relight(FloatBuffer queue, int budget, Camera camera, BoundingVolume bounds) {
        int checks = 0;
        for (int remaining : relightRemaining) {
            checks += remaining;
        }
        // Bound CPU work even with an empty frustum. Never wrap a cascade
        // twice in the same dispatch, even if the ray budget is very high.
        checks = Math.min(checks, Math.min(COUNT, budget * 24));
        int scheduled = 0;
        while (checks > 0 && scheduled < budget) {
            int level = nextLevel(relightPriority++);
            if (level >= origins.length || relightRemaining[level] == 0) {
                continue;
            }
            checks--;
            relightRemaining[level]--;
            int cell = relightCursor[level];
            relightCursor[level] = (cell + STRIDE) & (COUNT - 1);
            int[] min = minimum[level];
            int x = min[0] + (cell & 15);
            int y = min[1] + ((cell >> 4) & 15);
            int z = min[2] + (cell >> 8);
            int index = level * COUNT + slot(x, y, z);
            if (written.get(index) || !live.get(index)) {
                continue;
            }
            float step = spacing * (1 << level);
            probe.set(x * step, y * step * yScale, z * step);
            if (mayContribute(camera, bounds, origins.length > 4 ? step * 0.5f : step)) {
                write(queue, index, level, x, y, z);
                scheduled++;
            }
        }
        return scheduled;
    }

    private boolean mayContribute(Camera camera, BoundingVolume bounds, float step) {
        // One trilinear cell in each direction plus up to half a cell of
        // receiver bias. Do not mutate the camera's culling plane state.
        if (bounds != null && bounds.distanceToEdge(probe) > (Math.sqrt(2 + yScale * yScale) + 0.5) * step) {
            return false;
        }
        for (int i = 0; i < 6; i++) {
            Plane plane = camera.getWorldPlane(i);
            Vector3f n = plane.getNormal();
            float extent = Math.abs(n.x) + yScale * Math.abs(n.y) + Math.abs(n.z) + 0.5f;
            if (plane.pseudoDistance(probe) < -extent * step) {
                return false;
            }
        }
        return true;
    }

    private void write(FloatBuffer queue, int index, int level, int x, int y, int z) {
        float step = spacing * (1 << level);
        boolean fresh = !live.get(index) || staleHistory.get(index);
        int flags = index | (fresh ? FRESH : 0);
        if (fresh && live.get(index)) {
            flags |= SAME_CELL;
            if (nearVisits > 0) {
                flags |= PROVISIONAL;
            }
        }
        boolean firstVisit = entering.get(index);
        boolean secondVisit = incomplete.get(index) && !fresh;
        if ((firstVisit || secondVisit) && level + 1 < origins.length) {
            // Each parent coordinate is floor(child / 2). Its low three
            // bits are in the child slot. Preserve bit 3 across ring wraps.
            int upper = ((x >> 4) & 1) | ((y >> 3) & 2) | ((z >> 2) & 4);
            flags |= SEED | (upper << PARENT_BITS);
            if (secondVisit) {
                flags |= SECOND;
            }
            checkParents = true;
        }
        incomplete.set(index, firstVisit);
        if (origins.length > 4) {
            visibleSecond.set(index, firstVisit && visibleEntering.get(index));
            visibleEntering.clear(index);
        }
        queue.put(x * step).put(y * step * yScale).put(z * step).put(flags);
        staleHistory.clear(index);
        written.set(index);
        live.set(index);
        entering.clear(index);
        invalidate.clear(index);
    }

    int size() {
        return live.cardinality();
    }
}
