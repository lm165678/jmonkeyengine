package com.jme3.scene.instancing;

import com.jme3.bounding.BoundingBox;
import com.jme3.bounding.BoundingSphere;
import com.jme3.bounding.BoundingVolume;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.scene.Geometry;
import com.jme3.util.clone.Cloner;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Instanced sources with a conservative CPU bounding hierarchy for legacy views.
 * Authored children, picking and material grouping remain those of InstancedNode.
 * The hierarchy is derived, never serialized, and rebuilt lazily after membership
 * changes. Moving a source refits its leaf and ancestors. A camera hit
 * submits the resident packet without copying or reordering its matrices.
 * GPU Scene adoption bypasses the hierarchy for its packets; fallback and shadow
 * views continue to prepare their own visible data. All mutations, cloning and
 * persistence require exclusive scene-thread ownership. No lighting changes.
 * <pre>{@code
 * // 第一步：创建集合，在共享材质上开启已有实例化声明。
 * material.setBoolean("UseInstancing", true);
 * ClusteredInstancedNode rocks = new ClusteredInstancedNode("Rocks");
 * rootNode.attachChild(rocks);
 * rocks.attachChild(firstRock);
 * rocks.attachChild(secondRock);
 * rocks.instance();
 * // 第二步：默认每叶32个源几何体，可按实际场景调整后测量。
 * rocks.setLeafCapacity(32);
 * // 第三步：GPU Scene 接管兼容组时跳过CPU聚类，关闭后自动恢复。
 * renderManager.setGpuSceneEnabled(true);
 * renderManager.setGpuSceneEnabled(false);
 * // 第四步：临时关闭聚类以比较原路径，随后恢复。
 * rocks.setCpuClusterCullingEnabled(false);
 * rocks.setCpuClusterCullingEnabled(true);
 * }</pre>
 * Custom instance attributes/predicates retain ordinary preparation because
 * their ordering or visibility may not obey spatial-frustum assumptions.
 */
public class ClusteredInstancedNode extends InstancedNode {
    private int leafCapacity = 32;
    private boolean cpuClusterCullingEnabled = true;
    private transient boolean hierarchyDirty = true;
    private transient Map<InstancedGeometry, Branch> hierarchies = new IdentityHashMap<>();
    private transient Map<Geometry, Branch> leaves = new IdentityHashMap<>();
    private transient int lastClusterTestCount;
    private transient int lastCandidateCount;
    private transient long rebuildCount;

    protected ClusteredInstancedNode() {
        super();
    }

    public ClusteredInstancedNode(String name) {
        super(name);
    }

    /** @return maximum geometries per leaf, default32 */
    public int getLeafCapacity() {
        return leafCapacity;
    }

    /** Sets capacity in [4,1024]; rebuilding waits until a legacy view needs it. */
    public void setLeafCapacity(int capacity) {
        if (capacity < 4 || capacity > 1024) {
            throw new IllegalArgumentException("Leaf capacity must be between 4 and 1024");
        }
        leafCapacity = capacity;
        invalidateHierarchy();
    }

    public boolean isCpuClusterCullingEnabled() {
        return cpuClusterCullingEnabled;
    }

    /** Enables legacy-view acceleration; the source instance predicate is retained. */
    public void setCpuClusterCullingEnabled(boolean enabled) {
        cpuClusterCullingEnabled = enabled;
    }

    /** @return boxes tested for the last legacy packet; zero on ordinary fallback */
    public int getLastClusterTestCount() {
        return lastClusterTestCount;
    }

    /** @return source count in the first intersecting leaf, zero if none */
    public int getLastCandidateCount() {
        return lastCandidateCount;
    }

    /** @return derived tree rebuilds since creation/read/clone; diagnostic only */
    public long getHierarchyRebuildCount() {
        return rebuildCount;
    }

    boolean intersects(InstancedGeometry group, Camera camera) {
        lastClusterTestCount = 0;
        lastCandidateCount = 0;
        if (!cpuClusterCullingEnabled) {
            return true;
        }
        if (hierarchyDirty) {
            rebuild();
        }
        Branch tree = hierarchies.get(group);
        if (tree == null) {
            return true;
        }
        int savedPlaneState = camera.getPlaneState();
        try {
            return intersects(tree, camera);
        } finally {
            camera.setPlaneState(savedPlaneState);
        }
    }

    private void rebuild() {
        hierarchies.clear();
        leaves.clear();
        Map<InstancedGeometry, List<Geometry>> sources = new IdentityHashMap<>();
        for (var entry : igByGeom.entrySet()) {
            sources.computeIfAbsent(entry.getValue(), key -> new ArrayList<>()).add(entry.getKey());
        }
        for (var entry : sources.entrySet()) {
            if (entry.getValue().stream().allMatch(geometry -> geometry.getWorldBound() != null)) {
                hierarchies.put(entry.getKey(), build(entry.getValue(), 0, entry.getValue().size()));
            }
        }
        rebuildCount++;
        hierarchyDirty = false;
    }

    private Branch build(List<Geometry> sources, int start, int end) {
        BoundingBox box = new BoundingBox();
        BoundingVolume initial = sources.get(start).getWorldBound();
        Vector3f extent = initial.getType() == BoundingVolume.Type.AABB
                ? ((BoundingBox) initial).getExtent(null) : new Vector3f(1, 1, 1).multLocal(((BoundingSphere) initial).getRadius());
        box.setCenter(initial.getCenter());
        box.setXExtent(extent.x);
        box.setYExtent(extent.y);
        box.setZExtent(extent.z);
        for (int i = start + 1; i < end; i++) {
            box.mergeLocal(sources.get(i).getWorldBound());
        }
        if (end - start <= leafCapacity) {
            Branch leaf = new Branch(box, new ArrayList<>(sources.subList(start, end)), null, null);
            for (Geometry source : leaf.sources) {
                leaves.put(source, leaf);
            }
            return leaf;
        }
        int axis = box.getXExtent() >= box.getYExtent() && box.getXExtent() >= box.getZExtent() ? 0
                : box.getYExtent() >= box.getZExtent() ? 1 : 2;
        sources.subList(start, end).sort(Comparator.comparingDouble(geometry -> geometry.getWorldBound().getCenter().get(axis)));
        int middle = (start + end) >>> 1;
        return new Branch(box, null, build(sources, start, middle), build(sources, middle, end));
    }

    private boolean intersects(Branch branch, Camera camera) {
        branch.refit();
        lastClusterTestCount++;
        camera.setPlaneState(0);
        if (camera.contains(branch.bounds) == Camera.FrustumIntersect.Outside) {
            return false;
        }
        if (branch.sources != null) {
            lastCandidateCount = branch.sources.size();
            return true;
        }
        return intersects(branch.left, camera) || intersects(branch.right, camera);
    }

    @Override
    public void instance() {
        super.instance();
        invalidateHierarchy();
    }

    @Override
    public void instance(com.jme3.scene.Spatial subtree) {
        super.instance(subtree);
        invalidateHierarchy();
    }

    @Override
    public void onTransformChange(Geometry geometry) {
        super.onTransformChange(geometry);
        markBoundsDirty(geometry);
    }

    @Override
    public void onBoundChange(Geometry geometry) {
        super.onBoundChange(geometry);
        markBoundsDirty(geometry);
    }

    private void markBoundsDirty(Geometry geometry) {
        if (!hierarchyDirty) {
            for (Branch branch = leaves.get(geometry); branch != null && !branch.dirty; branch = branch.parent) {
                branch.dirty = true;
            }
        }
    }

    @Override
    public void onMaterialChange(Geometry geometry) {
        super.onMaterialChange(geometry);
        invalidateHierarchy();
    }

    @Override
    public void onMeshChange(Geometry geometry) {
        super.onMeshChange(geometry);
        invalidateHierarchy();
    }

    @Override
    public void onGeometryUnassociated(Geometry geometry) {
        super.onGeometryUnassociated(geometry);
        invalidateHierarchy();
    }

    private void invalidateHierarchy() {
        // GPU-only operation may never rebuild: release removed source references now.
        if (hierarchies != null) {
            hierarchies.clear();
            leaves.clear();
        }
        hierarchyDirty = true;
    }

    @Override
    public void cloneFields(Cloner cloner, Object original) {
        super.cloneFields(cloner, original);
        resetHierarchy();
    }

    private void resetHierarchy() {
        hierarchies = new IdentityHashMap<>();
        leaves = new IdentityHashMap<>();
        hierarchyDirty = true;
        lastClusterTestCount = 0;
        lastCandidateCount = 0;
        rebuildCount = 0;
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        super.write(exporter);
        var capsule = exporter.getCapsule(this);
        capsule.write(leafCapacity, "clusterLeafCapacity", 32);
        capsule.write(cpuClusterCullingEnabled, "cpuClusterCulling", true);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        super.read(importer);
        var capsule = importer.getCapsule(this);
        int capacity = capsule.readInt("clusterLeafCapacity", 32);
        if (capacity < 4 || capacity > 1024) {
            throw new IOException("Invalid cluster leaf capacity");
        }
        leafCapacity = capacity;
        cpuClusterCullingEnabled = capsule.readBoolean("cpuClusterCulling", true);
        resetHierarchy();
    }

    private static final class Branch {
        final BoundingBox bounds;
        final List<Geometry> sources;
        final Branch left;
        final Branch right;
        Branch parent;
        boolean dirty;

        Branch(BoundingBox bounds, List<Geometry> sources, Branch left, Branch right) {
            this.bounds = bounds;
            this.sources = sources;
            this.left = left;
            this.right = right;
            if (left != null) {
                left.parent = this;
                right.parent = this;
            }
        }

        void refit() {
            if (!dirty) {
                return;
            }
            if (sources != null) {
                BoundingVolume first = sources.get(0).getWorldBound();
                bounds.setCenter(first.getCenter());
                bounds.setXExtent(0);
                bounds.setYExtent(0);
                bounds.setZExtent(0);
                for (Geometry source : sources) {
                    bounds.mergeLocal(source.getWorldBound());
                }
            } else {
                left.refit();
                right.refit();
                left.bounds.clone(bounds);
                bounds.mergeLocal(right.bounds);
            }
            dirty = false;
        }
    }
}
