package com.jme3.scene.world;

import java.util.*;

/**
 * Conservative XZ index. A descriptor has one identity even when indexed in many cells.
 * Build on the scene thread after editing, then query without loading any content.
 * Oversized objects are kept in a separate list rather than allocating unbounded cell entries.
 */
public final class WorldSpatialIndex {
    private static final int MAX_OBJECT_CELLS = 4096;
    private final double cellSize;
    private final Map<WorldCell, List<WorldObject>> cells = new HashMap<>();
    private final List<WorldObject> large = new ArrayList<>();

    public WorldSpatialIndex(WorldNode world) {
        cellSize = world.getCellSize();
        for (WorldObject object : world.getObjects()) {
            long x0 = cell(object.getMinX());
            long z0 = cell(object.getMinZ());
            long x1 = cell(object.getMaxX());
            long z1 = cell(object.getMaxZ());
            double count = ((double) x1 - x0 + 1) * ((double) z1 - z0 + 1);
            if (count > MAX_OBJECT_CELLS) {
                large.add(object);
                continue;
            }
            for (long z = z0; z <= z1; z++) {
                for (long x = x0; x <= x1; x++) {
                    cells.computeIfAbsent(new WorldCell(x, z), ignored -> new ArrayList<>()).add(object);
                }
            }
        }
    }

    /** Maps negative positions with floor, not truncation. Coordinates beyond exact cell precision are rejected. */
    public long cell(double coordinate) {
        double value = Math.floor(coordinate / cellSize);
        if (!Double.isFinite(value) || Math.abs(value) > (1L << 50)) {
            throw new IllegalArgumentException("World coordinate exceeds supported cell precision");
        }
        return (long) value;
    }

    /**
     * Metadata-only occupancy count for an editor map, without copying a cell's
     * object set or reading assets. The completed index is immutable; publish its
     * reference before querying from another thread and rebuild after edits.
     * <pre>{@code
     * // 第一步：在场景线程构建索引；无需加载任何区域内容。
     * WorldSpatialIndex snapshot = new WorldSpatialIndex(world);
     * // 第二步：发布这个只读快照后，地图界面按可见单元查询占用情况。
     * int objects = snapshot.countCell(0, 0);
     * }</pre>
     * @param x cell X coordinate
     * @param z cell Z coordinate
     * @return unique objects indexed in the cell
     */
    public int countCell(long x, long z) {
        if (Math.abs((double) x) > (1L << 50) || Math.abs((double) z) > (1L << 50)) {
            throw new IllegalArgumentException("World coordinate exceeds supported cell precision");
        }
        List<WorldObject> values = cells.get(new WorldCell(x, z));
        int count = values == null ? 0 : values.size();
        for (WorldObject object : large) {
            if (object.getMaxX() >= x * cellSize && object.getMinX() <= (x + 1) * cellSize
                    && object.getMaxZ() >= z * cellSize && object.getMinZ() <= (z + 1) * cellSize) {
                count++;
            }
        }
        return count;
    }

    /** Returns unique objects intersecting the square, closest cells first. Radius is bounded to avoid accidental floods. */
    public Set<WorldObject> around(long x, long z, int radius) {
        if (radius < 0 || radius > 64) {
            throw new IllegalArgumentException("Cell radius must be 0..64");
        }
        LinkedHashSet<WorldObject> result = new LinkedHashSet<>();
        for (int ring = 0; ring <= radius; ring++) {
            for (long dz = -ring; dz <= ring; dz++) {
                for (long dx = -ring; dx <= ring; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) == ring) {
                        List<WorldObject> values = cells.get(new WorldCell(Math.addExact(x, dx), Math.addExact(z, dz)));
                        if (values != null) {
                            result.addAll(values);
                        }
                    }
                }
            }
        }
        double minX = (x - radius) * cellSize;
        double minZ = (z - radius) * cellSize;
        double maxX = (x + radius + 1) * cellSize;
        double maxZ = (z + radius + 1) * cellSize;
        for (WorldObject object : large) {
            if (object.getMaxX() >= minX && object.getMinX() <= maxX
                    && object.getMaxZ() >= minZ && object.getMinZ() <= maxZ) {
                result.add(object);
            }
        }
        return result;
    }

    /** Editor selection, bounded to 128 cells per axis. Does not allocate or load content. */
    public Set<WorldObject> rectangle(long x0, long z0, long x1, long z1) {
        if (x1 < x0 || z1 < z0 || (double) x1 - x0 > 127 || (double) z1 - z0 > 127
                || Math.abs((double) x0) > (1L << 50) || Math.abs((double) x1) > (1L << 50)
                || Math.abs((double) z0) > (1L << 50) || Math.abs((double) z1) > (1L << 50)) {
            throw new IllegalArgumentException("Invalid world region selection");
        }
        LinkedHashSet<WorldObject> result = new LinkedHashSet<>();
        for (long z = z0; z <= z1; z++) {
            for (long x = x0; x <= x1; x++) {
                List<WorldObject> values = cells.get(new WorldCell(x, z));
                if (values != null) {
                    result.addAll(values);
                }
            }
        }
        for (WorldObject object : large) {
            if (object.getMaxX() >= x0 * cellSize && object.getMinX() <= (x1 + 1) * cellSize
                    && object.getMaxZ() >= z0 * cellSize && object.getMinZ() <= (z1 + 1) * cellSize) {
                result.add(object);
            }
        }
        return result;
    }

}
