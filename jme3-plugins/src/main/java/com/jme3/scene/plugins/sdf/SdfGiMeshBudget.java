package com.jme3.scene.plugins.sdf;

import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.instancing.InstancedGeometry;
import com.jme3.scene.mesh.IndexBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Snapshot-local index choices. Never write through to render geometry or mesh buffers. */
final class SdfGiMeshBudget {
    static final class Entry {
        final Geometry geometry;
        final float priority;
        private final IndexBuffer strip;
        int level;
        int triangles;

        Entry(Geometry geometry, Vector3f eye) {
            this.geometry = geometry;
            var bound = geometry.getWorldBound();
            float distance = bound == null ? geometry.getWorldTranslation().distance(eye) : bound.distanceToEdge(eye);
            // Favor broad nearby occluders over tiny details at equal distance.
            float radius = bound == null ? 0 : bound.getCenter().distance(eye) - distance;
            priority = Math.max(0f, distance) / (float) Math.sqrt(1f + Math.max(0f, radius));
            Mesh mesh = geometry.getMesh();
            strip = mesh.getMode() == Mesh.Mode.TriangleStrip ? SdfGiTerrainIndices.forStrip(geometry) : null;
            triangles = strip == null ? mesh.getTriangleCount() : strip.size() / 3;
        }

        void addBias(int bias) {
            Mesh mesh = geometry.getMesh();
            int target = level + Math.min(bias, mesh.getNumLodLevels() - 1 - level);
            for (int lod = target; lod > level; lod--) {
                if (select(lod)) {
                    break;
                }
            }
        }

        private boolean select(int lod) {
            if (strip != null) {
                return false;
            }
            VertexBuffer index = geometry.getMesh().getLodLevel(lod);
            if (index == null || index.getData() == null || index.getData().limit() % 3 != 0) {
                return false;
            }
            int count = index.getData().limit() / 3;
            if (count == 0 || count >= triangles) {
                return false;
            }
            triangles = count;
            level = lod;
            return true;
        }

        IndexBuffer indices() {
            if (strip != null) {
                return strip;
            }
            Mesh mesh = geometry.getMesh();
            return level == 0 ? mesh.getIndicesAsList()
                    : IndexBuffer.wrapIndexBuffer(mesh.getLodLevel(level).getData());
        }
    }

    final List<Entry> accepted = new ArrayList<>();
    int omitted;
    int reduced;
    long triangles;

    SdfGiMeshBudget(List<Geometry> candidates, Vector3f eye, int limit,
            SDFGISettings.NearBudgetPolicy policy, int bias) {
        this(candidates, eye, limit, policy, bias, true);
    }

    SdfGiMeshBudget(List<Geometry> candidates, Vector3f eye, int limit,
            SDFGISettings.NearBudgetPolicy policy, int bias, boolean automatic) {
        for (Geometry geometry : candidates) {
            // InstancedNode retains the actual sources as children. Its synthetic
            // draw packet has no individual placement and must not consume budget.
            if (geometry instanceof InstancedGeometry) {
                continue;
            }
            Entry entry = new Entry(geometry, eye);
            accepted.add(entry);
            triangles += entry.triangles;
        }
        if (automatic && triangles > limit && policy != SDFGISettings.NearBudgetPolicy.Reject) {
            accepted.sort(Comparator.comparingDouble(entry -> entry.priority));
            for (int i = accepted.size() - 1; i >= 0 && triangles > limit; i--) {
                Entry entry = accepted.get(i);
                int levels = entry.geometry.getMesh().getNumLodLevels();
                for (int lod = entry.level + 1; lod < levels && triangles > limit; lod++) {
                    int previous = entry.triangles;
                    if (entry.select(lod)) {
                        triangles -= previous - entry.triangles;
                    }
                }
            }
        }
        if (bias > 0) {
            for (Entry entry : accepted) {
                int before = entry.triangles;
                entry.addBias(bias);
                triangles -= before - entry.triangles;
            }
        }
        if (automatic && triangles > limit && policy == SDFGISettings.NearBudgetPolicy.Prioritize) {
            triangles = 0;
            int kept = 0;
            for (Entry entry : accepted) {
                if (entry.triangles <= limit - triangles) {
                    accepted.set(kept++, entry);
                    triangles += entry.triangles;
                }
            }
            omitted = accepted.size() - kept;
            accepted.subList(kept, accepted.size()).clear();
        }
        for (Entry entry : accepted) {
            if (entry.level != 0) {
                reduced++;
            }
        }
    }
}
