package com.jme3.scene.world;

import com.jme3.export.*;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.util.SafeArrayList;
import com.jme3.util.clone.Cloner;
import java.io.IOException;
import java.util.*;

/**
 * A J3O world entry. Authored children persist; descriptors never eagerly load assets.
 * All changes belong to the scene thread. The streaming state's runtime child
 * inherits ordinary world lights and transforms but is excluded from clone/export.
 * Streamed edits are committed separately with WorldFileStore, not by entry export.
 * <pre>{@code
 * // 第一步：创建世界入口；普通场景无需使用此类型。
 * WorldNode world = new WorldNode("World", 256);
 * // 第二步：登记唯一对象及其全局包围范围；同一对象可以跨过多个区域。
 * world.addObject(new WorldObject("house-1", "Worlds/Test/Objects/house-1.j3o", 240, 0, 280, 40));
 * // 第三步：保存入口只写索引和常驻内容，不加载房屋。
 * BinaryExporter.getInstance().save(world, outputFile);
 * // 第四步：挂载入口后，通过 WorldStreamingState 管理运行时内容。
 * rootNode.attachChild(world);
 * stateManager.attach(new WorldStreamingState(world));
 * // 默认加载相机周围 3x3，额外一圈为卸载滞回；detach state 可停止并回收。
 * }</pre>
 */
public final class WorldNode extends Node {
    /**
     * Loads a fresh strict world entry without resolving indexed content. A nested
     * Savable read failure rejects the complete entry, preserving authored settings.
     * Does not use the model clone cache; invoke on a worker and attach on the scene thread.
     * <pre>{@code
     * // 第一步：工作线程严格读取入口，内部区域仍未加载。
     * WorldNode world = WorldNode.load(assetManager, "Worlds/Main.j3o");
     * // 第二步：场景线程挂载并启动流送；离开时先 detach 流送状态。
     * rootNode.attachChild(world);
     * stateManager.attach(new WorldStreamingState(world));
     * }</pre>
     * @param assets project asset manager
     * @param key project-relative world entry key
     * @return detached world entry
     * @throws IOException if the entry or any of its serialized components fails to load
     */
    public static WorldNode load(com.jme3.asset.AssetManager assets, String key) throws IOException {
        com.jme3.asset.AssetInfo info = assets.locateAsset(new com.jme3.asset.AssetKey<>(key));
        if (info == null) {
            throw new IOException("Missing world entry: " + key);
        }
        com.jme3.export.binary.BinaryImporter importer = new com.jme3.export.binary.BinaryImporter();
        importer.setAssetManager(assets);
        importer.setFailOnReadError(true);
        try (java.io.InputStream input = info.openStream()) {
            Object value = importer.load(input);
            if (!(value instanceof WorldNode)) {
                throw new IOException("Expected a world entry: " + key);
            }
            return (WorldNode) value;
        }
    }

    private String worldId = UUID.randomUUID().toString();
    private double cellSize = 256;
    private ArrayList<WorldObject> objects = new ArrayList<>();
    private transient Set<String> objectIds = new HashSet<>();
    private long storageVersion;
    private long revision;

    public WorldNode() {
    }

    public WorldNode(String name, double cellSize) {
        super(name);
        if (!Double.isFinite(cellSize) || cellSize <= 0) {
            throw new IllegalArgumentException("Cell size must be positive and finite");
        }
        this.cellSize = cellSize;
    }

    // Metadata-only view used by distant streaming; it must never be persisted as an entry.
    WorldNode streamingView() {
        WorldNode view = new WorldNode(getName(), cellSize);
        view.worldId = worldId;
        return view;
    }

    public String getWorldId() {
        return worldId;
    }
    public double getCellSize() {
        return cellSize;
    }
    public long getRevision() {
        return revision;
    }
    public long getStorageVersion() {
        return storageVersion;
    }
    public List<WorldObject> getObjects() {
        return Collections.unmodifiableList(objects);
    }

    /**
     * Identifies a direct runtime-only child managed by WorldStreamingState.
     * Editors may protect/hide this container while editing its authored payloads.
     * It is filtered from entry clone/export; do not save or reparent it separately.
     * @param child candidate direct child
     * @return whether this world owns the transient runtime container
     */
    public boolean isRuntimeChild(Spatial child) {
        return child instanceof WorldRuntimeNode && child.getParent() == this;
    }

    public void addObject(WorldObject object) {
        Objects.requireNonNull(object, "object");
        if (!objectIds.add(object.getId())) {
            throw new IllegalArgumentException("Duplicate world object ID: " + object.getId());
        }
        objects.add(object);
        revision++;
    }

    public boolean removeObject(String id) {
        boolean changed = objects.removeIf(object -> object.getId().equals(id));
        if (changed) {
            objectIds.remove(id);
            revision++;
        }
        return changed;
    }

    /**
     * Replaces existing descriptors in one index revision, preserving their order
     * and stable IDs. Use for a batch of bounds/asset updates rather than repeated
     * remove/add scans. All IDs must already exist; validation is atomic and all
     * calls belong to the scene thread (or a detached snapshot's owning worker).
     * <pre>{@code
     * // 第一步：收集一次编辑事务影响的对象新范围，保持原 ID 和资产引用。
     * List<WorldObject> changed = List.of(new WorldObject(id, key, minX, minZ, maxX, maxZ));
     * // 第二步：统一提交，下一次流送更新只重建一次空间索引。
     * world.updateObjects(changed);
     * }</pre>
     * @param replacements unique existing IDs with their new descriptors
     */
    public void updateObjects(Collection<WorldObject> replacements) {
        Map<String, WorldObject> changes = new HashMap<>();
        for (WorldObject object : replacements) {
            if (object == null || !objectIds.contains(object.getId()) || changes.put(object.getId(), object) != null) {
                throw new IllegalArgumentException("Descriptor update requires unique existing world IDs");
            }
        }
        if (!changes.isEmpty()) {
            replaceStorageReferences(changes);
        }
    }

    private SafeArrayList<Spatial> authoredChildren() {
        SafeArrayList<Spatial> authored = new SafeArrayList<>(Spatial.class);
        for (Spatial child : children.getArray()) {
            if (!(child instanceof WorldRuntimeNode)) {
                authored.add(child);
            }
        }
        return authored;
    }

    @Override
    public WorldNode jmeClone() {
        WorldNode clone = (WorldNode) super.jmeClone();
        // Filter before Cloner walks children, avoiding copies of all loaded tiles.
        clone.children = authoredChildren();
        return clone;
    }

    @Override
    public void cloneFields(Cloner cloner, Object original) {
        super.cloneFields(cloner, original);
        objects = new ArrayList<>(objects);
        objectIds = new HashSet<>(objectIds);
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        SafeArrayList<Spatial> original = children;
        try {
            // No attach/detach callbacks: this is an owning-thread serialization view.
            children = authoredChildren();
            super.write(exporter);
        } finally {
            children = original;
        }
        OutputCapsule out = exporter.getCapsule(this);
        out.write(1, "worldVersion", 0);
        out.write(worldId, "worldId", null);
        out.write(cellSize, "cellSize", 256);
        out.write(storageVersion, "storageVersion", 0);
        out.writeSavableArrayList(objects, "worldObjects", null);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void read(JmeImporter importer) throws IOException {
        WorldContent.rejectNestedEntry();
        super.read(importer);
        InputCapsule in = importer.getCapsule(this);
        if (in.readInt("worldVersion", 0) != 1) {
            throw new IOException("Unsupported world entry version");
        }
        worldId = in.readString("worldId", null);
        cellSize = in.readDouble("cellSize", 256);
        storageVersion = in.readLong("storageVersion", 0);
        objects = in.readSavableArrayList("worldObjects", new ArrayList<>());
        if (worldId == null || worldId.isEmpty() || !Double.isFinite(cellSize) || cellSize <= 0) {
            throw new IOException("Invalid world entry");
        }
        Set<String> ids = new HashSet<>();
        for (WorldObject object : objects) {
            if (object == null || !ids.add(object.getId())) {
                throw new IOException("Duplicate or missing world object");
            }
        }
        objectIds = ids;
        revision++;
    }

    void advanceStorageVersion() {
        storageVersion = Math.addExact(storageVersion, 1);
    }

    void replaceStorageReferences(Map<String, WorldObject> replacements) {
        for (int i = 0; i < objects.size(); i++) {
            WorldObject replacement = replacements.get(objects.get(i).getId());
            if (replacement != null) {
                objects.set(i, replacement);
            }
        }
        revision++;
    }

    /**
     * Publishes completed storage references without overwriting edits made while
     * the worker was saving. Current additions, deletions and bounds win; an asset
     * reference advances only if it still matches the submitted snapshot. Scene
     * children remain live and are never replaced. The editor must independently
     * retain its dirty flag and pin/undo history if new edits occurred.
     * <pre>{@code
     * // 第一步：在场景线程取得 snapshot，工作线程用它提交 WorldFileStore。
     * WorldNode snapshot = (WorldNode) world.clone();
     * // 第二步：保存成功后回到场景线程，提交 snapshot 及返回的 saved。
     * world.acceptSaved(snapshot, saved);
     * // 第三步：保存期间若继续编辑，保留 dirty 状态，下次保存包含新修改。
     * }</pre>
     * @param snapshot detached entry submitted to WorldFileStore
     * @param saved successfully committed next generation
     */
    public void acceptSaved(WorldNode snapshot, WorldNode saved) {
        if (!worldId.equals(snapshot.worldId) || !worldId.equals(saved.worldId)
                || snapshot.storageVersion != storageVersion || saved.storageVersion != storageVersion + 1) {
            throw new IllegalArgumentException("Saved world identity or generation mismatch");
        }
        Map<String, WorldObject> submitted = new HashMap<>();
        Map<String, WorldObject> committed = new HashMap<>();
        for (WorldObject object : snapshot.objects) {
            submitted.put(object.getId(), object);
        }
        for (WorldObject object : saved.objects) {
            committed.put(object.getId(), object);
        }
        ArrayList<WorldObject> current = new ArrayList<>();
        for (WorldObject object : objects) {
            WorldObject before = submitted.get(object.getId());
            WorldObject after = committed.get(object.getId());
            if (before != null && after != null && object.getAsset().equals(before.getAsset())
                    && !object.getAsset().equals(after.getAsset())) {
                current.add(new WorldObject(object.getId(), after.getAsset(), object.getMinX(),
                        object.getMinZ(), object.getMaxX(), object.getMaxZ(), object.getEstimatedResidentBytes()));
            } else {
                current.add(object);
            }
        }
        objects = current;
        storageVersion = saved.storageVersion;
        revision++;
    }
}
