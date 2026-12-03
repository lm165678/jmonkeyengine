package com.jme3.scene.world;

import com.jme3.export.InputCapsule;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.export.OutputCapsule;
import com.jme3.export.Savable;
import com.jme3.util.clone.Cloner;
import com.jme3.util.clone.JmeCloneable;
import java.io.IOException;

/**
 * Serializable weak actor reference. Stores identity, never a second scene graph.
 * Resolution is scene-thread-only and returns null until the matching world actor
 * is active. It neither loads nor pins content; borrow the result for the current
 * operation and resolve again after streaming changes.
 * <pre>{@code
 * // 第一步：跨对象配置保存稳定 ID，不把另一个区域的 Spatial 直接写入 Control。
 * WorldObjectRef target = new WorldObjectRef(world.getWorldId(), "house-1");
 * capsule.write(target, "target", null);
 * // 第二步：运行时在场景线程解析；目标尚未加载/已卸载时为 null。
 * WorldContent active = target.resolve(streaming);
 * if (active != null) {
 *     useTarget(active);
 * }
 * // 第三步：不要长期缓存返回的 Spatial，避免绕过流送生命周期。
 * }</pre>
 */
public final class WorldObjectRef implements Savable, JmeCloneable {
    private String worldId;
    private String objectId;

    public WorldObjectRef() {
    }

    public WorldObjectRef(String worldId, String objectId) {
        if (worldId == null || worldId.isEmpty() || objectId == null || objectId.isEmpty()) {
            throw new IllegalArgumentException("A world object reference requires both IDs");
        }
        this.worldId = worldId;
        this.objectId = objectId;
    }

    public String getWorldId() {
        return worldId;
    }

    public String getObjectId() {
        return objectId;
    }

    public WorldContent resolve(WorldStreamingState streaming) {
        return worldId != null && worldId.equals(streaming.getWorldId()) ? streaming.findActiveContent(objectId) : null;
    }

    @Override
    public Object jmeClone() {
        return new WorldObjectRef(worldId, objectId);
    }

    @Override
    public void cloneFields(Cloner cloner, Object original) {
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        OutputCapsule out = exporter.getCapsule(this);
        out.write(worldId, "world", null);
        out.write(objectId, "object", null);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        InputCapsule in = importer.getCapsule(this);
        worldId = in.readString("world", null);
        objectId = in.readString("object", null);
        if (worldId == null || worldId.isEmpty() || objectId == null || objectId.isEmpty()) {
            throw new IOException("Invalid world object reference");
        }
    }
}
