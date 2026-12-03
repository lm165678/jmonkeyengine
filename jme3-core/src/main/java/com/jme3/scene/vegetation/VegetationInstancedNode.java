package com.jme3.scene.vegetation;

import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.scene.instancing.ClusteredInstancedNode;
import com.jme3.scene.instancing.InstancedGeometry;
import com.jme3.util.clone.Cloner;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * One local type collection, independent of terrain ownership and world cell size.
 * A type can occupy many such collections. Placement roots retain stable IDs for
 * picking, undo, reprojection and interactive conversion. Derived lookup/hierarchy
 * state is rebuilt after cloning/loading. All edits require scene-thread ownership.
 * <pre>{@code
 * // 第一步：按类型和局部网格建立集合；128 是植被集合边长，不是世界分区边长。
 * VegetationInstancedNode trees = new VegetationInstancedNode(treeType,
 *         "Vegetation/Tree.j3v", 0, 0, 128);
 * rootNode.attachChild(trees);
 * // 第二步：模型共享网格与已开启 UseInstancing 的材质，变换使用集合局部坐标。
 * Spatial placed = preparedTree.clone(false);
 * placed.setLocalTranslation(10, 0, 20);
 * String id = trees.addInstance(placed);
 * // 第三步：拾取后按稳定 ID 找到源对象，删除可保留原对象用于撤销。
 * Spatial original = trees.removeInstance(id);
 * trees.addInstance(original, id);
 * // 第四步：按普通 J3O 保存父场景，或交给 WorldContent 的世界保存流程。
 * }</pre>
 * Cloning is a snapshot operation and preserves IDs; a duplicated independent
 * collection must call regenerateIdentity before insertion into the same scene.
 * Collision-only branches are independent of render sources. Physics-space
 * registration uses the existing scene-physics service or an explicitly owned
 * Bullet space. GPU rendering itself has no physics side effects. See VegetationCollisionNode.
 */
public final class VegetationInstancedNode extends ClusteredInstancedNode {
    public static final String INSTANCE_ID = "jme.vegetation.instanceId";
    private VegetationType type;
    private String typeAsset;
    private String collectionId;
    private long cellX;
    private long cellZ;
    private float cellSize;
    private transient Map<String, Spatial> placements;

    protected VegetationInstancedNode() {
        super();
    }

    public VegetationInstancedNode(VegetationType type, String typeAsset, long cellX, long cellZ, float cellSize) {
        super(java.util.Objects.requireNonNull(type).getName());
        this.type = type;
        this.typeAsset = java.util.Objects.requireNonNull(typeAsset);
        collectionId = UUID.randomUUID().toString();
        this.cellX = cellX;
        this.cellZ = cellZ;
        this.cellSize = cellSize;
        validate();
    }

    public VegetationType getType() {
        return type;
    }

    public String getTypeAsset() {
        return typeAsset;
    }

    public String getCollectionId() {
        return collectionId;
    }

    public long getCellX() {
        return cellX;
    }

    public long getCellZ() {
        return cellZ;
    }

    public float getCellSize() {
        return cellSize;
    }

    /** Updates the saved configuration snapshot without moving existing placements. */
    public void setType(VegetationType replacement) {
        if (replacement == null || !replacement.getId().equals(type.getId()) || !replacement.getModel().equals(type.getModel())) {
            throw new IllegalArgumentException("A collection cannot change its type identity or source model");
        }
        type = replacement;
    }

    public int getPlacementCount() {
        index();
        return placements.size();
    }

    public Spatial findInstance(String id) {
        index();
        return placements.get(id);
    }

    @Override
    public int attachChildAt(Spatial child, int index) {
        if (child instanceof InstancedGeometry) {
            return super.attachChildAt(child, index);
        }
        index();
        String id = child == null ? null : child.getUserData(INSTANCE_ID);
        if (id == null || id.isBlank() || id.length() > 128
                || placements.containsKey(id) && placements.get(id) != child) {
            throw new IllegalArgumentException("Use addInstance with a unique placement ID");
        }
        validateSource(child);
        int result = super.attachChildAt(child, index);
        placements.put(id, child);
        return result;
    }

    public String addInstance(Spatial placement) {
        String id = UUID.randomUUID().toString();
        addInstance(placement, id);
        return id;
    }

    /** Installs a detached authored root, preserving an existing ID for undo. */
    public void addInstance(Spatial placement, String id) {
        index();
        if (placement == null || placement.getParent() != null || id == null || id.isBlank() || id.length() > 128
                || placements.containsKey(id)) {
            throw new IllegalArgumentException("Invalid or duplicated vegetation placement");
        }
        validateSource(placement);
        String previous = placement.getUserData(INSTANCE_ID);
        placement.setUserData(INSTANCE_ID, id);
        try {
            attachChild(placement);
            instance(placement);
        } catch (RuntimeException failure) {
            placement.removeFromParent();
            placement.setUserData(INSTANCE_ID, previous);
            throw failure;
        }
    }

    public Spatial removeInstance(String id) {
        index();
        Spatial placement = placements.get(id);
        if (placement != null) {
            detachChild(placement);
        }
        return placement;
    }

    @Override
    public Spatial detachChildAt(int index) {
        Spatial child = getChild(index);
        Spatial detached = super.detachChildAt(index);
        if (!(child instanceof InstancedGeometry) && placements != null) {
            placements.remove(child.<String>getUserData(INSTANCE_ID));
        }
        return detached;
    }

    /** Gives a deliberate scene duplicate a new collection namespace and placement IDs. */
    public void regenerateIdentity() {
        collectionId = UUID.randomUUID().toString();
        for (Spatial child : getChildren()) {
            if (!(child instanceof InstancedGeometry)) {
                child.setUserData(INSTANCE_ID, UUID.randomUUID().toString());
            }
        }
        placements = null;
    }

    private void index() {
        if (placements == null) {
            placements = new HashMap<>();
            for (Spatial child : getChildren()) {
                if (child instanceof InstancedGeometry) {
                    continue;
                }
                String id = child.getUserData(INSTANCE_ID);
                if (id == null || id.isBlank() || id.length() > 128 || placements.putIfAbsent(id, child) != null) {
                    placements = null;
                    throw new IllegalStateException("Invalid vegetation placement IDs");
                }
            }
        }
    }

    private static void validateSource(Spatial source) {
        if (source instanceof VegetationCollisionNode) {
            ((VegetationCollisionNode) source).validateCollisionTree();
            return;
        }
        if (source.getNumControls() != 0 || source.getLocalLightList().size() != 0 || !source.getLocalMatParamOverrides().isEmpty()) {
            throw new IllegalArgumentException("Vegetation sources must be static, without local lights or overrides");
        }
        if (source.getClass() == Geometry.class) {
            Geometry geometry = (Geometry) source;
            var material = geometry.getMaterial();
            var mesh = geometry.getMesh();
            if (geometry.isGrouped() || material == null || !Boolean.TRUE.equals(material.getParamValue("UseInstancing"))
                    || mesh == null || mesh.isAnimated() || mesh.getMorphTargets().length != 0
                    || mesh.getMode() != com.jme3.scene.Mesh.Mode.Triangles
                    || material.getAdditionalRenderState().getBlendMode() != com.jme3.material.RenderState.BlendMode.Off
                    || material.isTransparent() || geometry.getQueueBucket() != com.jme3.renderer.queue.RenderQueue.Bucket.Opaque
                    || geometry.getBatchHint() == BatchHint.Never || geometry.getCullHint() == CullHint.Always) {
                throw new IllegalArgumentException("Unsupported vegetation geometry");
            }
            for (com.jme3.scene.VertexBuffer buffer : mesh.getBufferList()) {
                if (buffer.isInstanced()) {
                    throw new IllegalArgumentException("Vegetation prototypes cannot contain authored instance buffers");
                }
            }
        } else if (source.getClass() == Node.class) {
            if (((Node) source).getQuantity() == 0) {
                throw new IllegalArgumentException("Vegetation prototypes must contain geometry");
            }
            for (Spatial child : ((Node) source).getChildren()) {
                validateSource(child);
            }
        } else {
            throw new IllegalArgumentException("Vegetation sources must contain ordinary nodes and geometry");
        }
    }

    private void validate() {
        if (type == null || collectionId == null || collectionId.isBlank() || typeAsset == null
                || !Float.isFinite(cellSize) || cellSize <= 0 || typeAsset.startsWith("/")
                || typeAsset.contains(":") || typeAsset.contains("..") || typeAsset.contains("\\")) {
            throw new IllegalArgumentException("Invalid local vegetation collection");
        }
    }

    @Override
    public void cloneFields(Cloner cloner, Object original) {
        super.cloneFields(cloner, original);
        placements = null;
        // VegetationType has an immutable public API; snapshots can share it safely.
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        validate();
        index();
        super.write(exporter);
        var capsule = exporter.getCapsule(this);
        capsule.write(type, "vegetationType", null);
        capsule.write(typeAsset, "vegetationTypeAsset", "");
        capsule.write(collectionId, "collectionId", null);
        capsule.write(cellX, "vegetationCellX", 0);
        capsule.write(cellZ, "vegetationCellZ", 0);
        capsule.write(cellSize, "vegetationCellSize", 128);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        super.read(importer);
        var capsule = importer.getCapsule(this);
        type = (VegetationType) capsule.readSavable("vegetationType", null);
        typeAsset = capsule.readString("vegetationTypeAsset", "");
        collectionId = capsule.readString("collectionId", null);
        cellX = capsule.readLong("vegetationCellX", 0);
        cellZ = capsule.readLong("vegetationCellZ", 0);
        cellSize = capsule.readFloat("vegetationCellSize", 128);
        placements = null;
        try {
            validate();
            index();
        } catch (IllegalArgumentException | IllegalStateException failure) {
            throw new IOException("Invalid vegetation collection", failure);
        }
    }
}
