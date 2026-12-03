package com.jme3.scene.world;

import com.jme3.export.*;
import java.io.IOException;

/** Immutable placement descriptor. Bounds are global XZ coordinates, not camera-relative coordinates. */
public final class WorldObject implements Savable {
    private String id;
    private String asset;
    private double minX;
    private double minZ;
    private double maxX;
    private double maxZ;
    private long estimatedResidentBytes;
    private String distantAsset;
    private long distantResidentBytes;

    /** Serialization constructor. */
    public WorldObject() {
    }

    public WorldObject(String id, String asset, double minX, double minZ, double maxX, double maxZ) {
        this(id, asset, minX, minZ, maxX, maxZ, 0);
    }

    /**
     * Placement with a conservative cooked CPU/GPU/native residency estimate.
     * Zero means unknown; streaming reserves its configured unknown-content size.
     * Estimates do not include unrelated application caches or transient save snapshots.
     * 第一步：烘焙内容时估算网格/纹理/碰撞占用；第二步：用此构造器写入索引；
     * 第三步：加载前通过 WorldStreamingState.setResidencyBudget 配置预算。
     */
    public WorldObject(String id, String asset, double minX, double minZ, double maxX, double maxZ, long estimatedResidentBytes) {
        this.id = id;
        this.asset = asset;
        this.minX = minX;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxZ = maxZ;
        this.estimatedResidentBytes = estimatedResidentBytes;
        validate();
    }

    private void validate() {
        if (id == null || id.isEmpty() || asset == null || !asset.toLowerCase(java.util.Locale.ROOT).endsWith(".j3o")
                || asset.startsWith("/") || asset.contains("..") || asset.contains(":")
                || asset.contains("\\") || !Double.isFinite(minX) || !Double.isFinite(minZ)
                || !Double.isFinite(maxX) || !Double.isFinite(maxZ) || maxX < minX || maxZ < minZ || estimatedResidentBytes < 0) {
            throw new IllegalArgumentException("Invalid world object descriptor");
        }
    }

    public String getId() {
        return id;
    }
    public String getAsset() {
        return asset;
    }
    public double getMinX() {
        return minX;
    }
    public double getMinZ() {
        return minZ;
    }
    public double getMaxX() {
        return maxX;
    }
    public double getMaxZ() {
        return maxZ;
    }

    /** @return cooked residency estimate, or zero for an unknown-size legacy descriptor */
    public long getEstimatedResidentBytes() {
        return estimatedResidentBytes;
    }


    /**
     * Returns a descriptor with an optional static distant proxy. The proxy is a private
     * WorldContent with the same world/object IDs, authored transforms and material scope.
     * It must contain no controls or lights. Null disables the tier; old worlds default
     * to no proxy. Configure and publish descriptors on the update thread.
     * <pre>{@code
     * // 第一步：离线生成静态低精度内容，保持原对象 ID 和世界坐标。
     * WorldObject detailed = object.withDistantAsset("Worlds/Main.j3o.world-data/far/rock.j3o", 1048576);
     * // 第二步：场景线程更新索引，先挂载近景流送器，再挂载远景状态。
     * world.updateObjects(java.util.List.of(detailed));
     * stateManager.attach(near);
     * stateManager.attach(new WorldDistantState(world, near));
     * // 第三步：内容编辑保存会清除过期远景引用，重新烘焙后再配置。
     * }</pre>
     * @param key project-relative private J3O proxy, or null to disable
     * @param bytes conservative proxy residency estimate; zero uses the unknown reservation
     * @return immutable descriptor retaining its near asset and coverage
     */
    public WorldObject withDistantAsset(String key, long bytes) {
        if (bytes < 0 || (key == null && bytes != 0)) {
            throw new IllegalArgumentException("Invalid distant residency estimate");
        }
        if (key != null) {
            new WorldObject(id, key, minX, minZ, maxX, maxZ, bytes);
        }
        WorldObject result = new WorldObject(id, asset, minX, minZ, maxX, maxZ, estimatedResidentBytes);
        result.distantAsset = key;
        result.distantResidentBytes = bytes;
        return result;
    }

    public String getDistantAsset() {
        return distantAsset;
    }

    public long getDistantResidentBytes() {
        return distantResidentBytes;
    }

    /** Returns new coverage without dropping the optional proxy; callers invalidate stale proxies after content edits. */
    public WorldObject withBounds(double x0, double z0, double x1, double z1) {
        return new WorldObject(id, asset, x0, z0, x1, z1, estimatedResidentBytes)
                .withDistantAsset(distantAsset, distantResidentBytes);
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        OutputCapsule out = exporter.getCapsule(this);
        out.write(id, "id", null);
        out.write(asset, "asset", null);
        out.write(minX, "minX", 0);
        out.write(minZ, "minZ", 0);
        out.write(maxX, "maxX", 0);
        out.write(maxZ, "maxZ", 0);
        out.write(estimatedResidentBytes, "residentBytes", 0);
        out.write(distantAsset, "distantAsset", null);
        out.write(distantResidentBytes, "distantBytes", 0);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        InputCapsule in = importer.getCapsule(this);
        id = in.readString("id", null);
        asset = in.readString("asset", null);
        minX = in.readDouble("minX", 0);
        minZ = in.readDouble("minZ", 0);
        maxX = in.readDouble("maxX", 0);
        maxZ = in.readDouble("maxZ", 0);
        estimatedResidentBytes = in.readLong("residentBytes", 0);
        distantAsset = in.readString("distantAsset", null);
        distantResidentBytes = in.readLong("distantBytes", 0);
        try {
            validate();
            withDistantAsset(distantAsset, distantResidentBytes);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Invalid world object", failure);
        }
    }
}
