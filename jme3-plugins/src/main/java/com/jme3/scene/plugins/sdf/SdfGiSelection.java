package com.jme3.scene.plugins.sdf;

import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Spatial;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.instancing.InstancedGeometry;
import java.nio.FloatBuffer;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;

/** Ordered membership for a fixed query window. Only a full snapshot needs indexed access. */
final class SdfGiSelection extends AbstractList<Spatial> {
    private final LinkedHashSet<Geometry> members = new LinkedHashSet<>();
    private Geometry[] ordered;
    private final IdentityHashMap<Mesh, Integer> references = new IdentityHashMap<>();
    private final IdentityHashMap<Geometry, Mesh> sources = new IdentityHashMap<>();
    private final IdentityHashMap<Geometry, Integer> sizes = new IdentityHashMap<>();
    final List<Geometry> added = new ArrayList<>();
    final List<Geometry> removed = new ArrayList<>();
    private final boolean catalog;
    private final int bias;
    long revision;
    private long triangles;
    private long vertices;

    SdfGiSelection(List<Spatial> selected, boolean catalog, Vector3f eye, int bias) {
        this.catalog = catalog;
        this.bias = bias;
        for (Spatial spatial : selected) {
            if (!(spatial instanceof InstancedGeometry)) {
                insert((Geometry) spatial, eye);
            }
        }
    }

    @Override
    public Spatial get(int index) {
        if (ordered == null) {
            ordered = members.toArray(new Geometry[0]);
        }
        return ordered[index];
    }

    @Override
    public int size() {
        return members.size();
    }

    private void insert(Geometry geometry, Vector3f eye) {
        ordered = null;
        members.add(geometry);
        if (catalog) {
            Mesh mesh = geometry.getMesh();
            if (references.merge(mesh, 1, Integer::sum) == 1) {
                vertices += mesh.getVertexCount();
            }
            SdfGiMeshBudget.Entry entry = new SdfGiMeshBudget.Entry(geometry, eye);
            entry.addBias(bias);
            sources.put(geometry, mesh);
            sizes.put(geometry, entry.triangles);
            triangles += entry.triangles;
        }
    }

    private void erase(Geometry geometry) {
        ordered = null;
        members.remove(geometry);
        if (catalog) {
            Mesh mesh = sources.remove(geometry);
            if (references.merge(mesh, -1, Integer::sum) == 0) {
                references.remove(mesh);
                vertices -= mesh.getVertexCount();
            }
            triangles -= sizes.remove(geometry);
        }
    }

    // Publish a single delta. A consumer which missed a revision must resnapshot.
    boolean update(SurfaceSceneIndex index, Vector3f center, float radius) {
        if (catalog && index.getInstanceCount() > 65536) {
            return false;
        }
        boolean changed = false;
        for (Spatial spatial : index.meshChanges()) {
            if (spatial instanceof InstancedGeometry) {
                continue;
            }
            Geometry geometry = (Geometry) spatial;
            boolean before = members.contains(geometry);
            boolean after = index.selectChanged(geometry, center, radius);
            if (before == after) {
                if (before && catalog && sources.get(geometry) != geometry.getMesh()) {
                    return false;
                }
                continue;
            }
            if (!changed) {
                added.clear();
                removed.clear();
                revision++;
                changed = true;
            }
            if (after) {
                if (catalog) {
                    Mesh mesh = geometry.getMesh();
                    VertexBuffer position = mesh.getBuffer(VertexBuffer.Type.Position);
                    if (mesh.getMode() != Mesh.Mode.Triangles || position == null
                            || !(position.getData() instanceof FloatBuffer) || position.getNumComponents() < 3
                            || mesh.getBuffer(VertexBuffer.Type.BoneIndex) != null) {
                        return false;
                    }
                }
                insert(geometry, center);
                added.add(geometry);
            } else {
                erase(geometry);
                removed.add(geometry);
            }
        }
        return !catalog || (vertices <= 4L * SdfGiVoxels.LIMIT && triangles <= 32L * SdfGiVoxels.LIMIT);
    }
}
