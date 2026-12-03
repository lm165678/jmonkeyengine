package com.jme3.scene.world;

/**
 * Immutable logical XZ cell address. It describes spatial demand, not a scene
 * asset, terrain patch or VT page. Values can be shared between threads after
 * publication; WorldSpatialIndex maps world positions with floor for negatives.
 * <pre>{@code
 * // 第一步：按世界的单元跨度把全局坐标映射到逻辑地址。
 * WorldCell cell = new WorldCell(index.cell(globalX), index.cell(globalZ));
 * // 第二步：同一地址可供区域地图与流送查询使用，不独占其中的对象。
 * int count = index.countCell(cell.getX(), cell.getZ());
 * }</pre>
 */
public final class WorldCell {
    private final long x;
    private final long z;

    public WorldCell(long x, long z) {
        this.x = x;
        this.z = z;
    }

    public long getX() {
        return x;
    }

    public long getZ() {
        return z;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof WorldCell && ((WorldCell) other).x == x && ((WorldCell) other).z == z;
    }

    @Override
    public int hashCode() {
        return 31 * Long.hashCode(x) + Long.hashCode(z);
    }
}
