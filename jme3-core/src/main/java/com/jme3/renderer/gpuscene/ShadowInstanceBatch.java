package com.jme3.renderer.gpuscene;

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.framegraph.PackedBufferData;
import com.jme3.renderer.queue.GeometryList;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.instancing.InstancedGeometry;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Managed shadows have their own visibility output. Each light/cascade consumes
 * its commands before the next dispatch reuses the scratch buffers. Use the
 * group's shadow LOD and original PreShadow technique, including wind and VT.
 */
final class ShadowInstanceBatch {
    private final Map<Geometry, Integer> slots = new IdentityHashMap<>();
    private final Map<Geometry, GpuSceneGeometry> draws = new IdentityHashMap<>();
    private final BitSet dirty = new BitSet();
    private final Vector3f extent = new Vector3f();
    private final BufferObject data = PackedBufferData.create(0);
    private final BufferObject visible = PackedBufferData.create(1);
    private final BufferObject commands = PackedBufferData.create(2);
    private final BufferObject updates = PackedBufferData.create(3);
    private final BufferObject metadata = PackedBufferData.create(4);
    private final BufferObject ranges = PackedBufferData.create(5);
    private final List<InstancedGeometry> groups = new ArrayList<>();
    private final List<VertexBuffer> indices = new ArrayList<>();
    private Geometry[] sources;
    private Material cull;
    private Material update;

    private static boolean eligible(InstancedGeometry group) {
        return GpuScenePipeline.supportsInstanceGroup(group)
                && Boolean.TRUE.equals(group.getMaterial().getParamValue("UseInstancing"))
                && group.getMaterial().getMaterialDef().getTechniqueDefs("PreShadow") != null;
    }

    private static VertexBuffer index(InstancedGeometry group) {
        var mesh = group.getMesh();
        return mesh.getNumLodLevels() == 0
                ? mesh.getBuffer(VertexBuffer.Type.Index) : mesh.getLodLevel(group.getLodLevel());
    }

    ShadowInstanceBatch(AssetManager assets, List<Geometry> catalog) {
        int count = 0;
        for (Geometry geometry : catalog) {
            if (geometry instanceof InstancedGeometry && !draws.containsKey(geometry)) {
                InstancedGeometry group = (InstancedGeometry) geometry;
                if (eligible(group)) {
                    count = Math.addExact(count, group.getNumInstances());
                    draws.put(group, new GpuSceneGeometry(group, commands, visible, group.getLodLevel(), groups.size()));
                    groups.add(group);
                }
            }
        }
        int drawCount = groups.size();
        if (count == 0 || count > 16777216) {
            draws.clear();
            return;
        }
        sources = new Geometry[count];
        float[] records = new float[count * 20];
        int[] drawData = new int[drawCount * 4];
        int[] instanceData = new int[count * 2];
        int slot = 0;
        int draw = 0;
        for (InstancedGeometry group : groups) {
            GpuSceneGeometry proxy = draws.get(group);
            proxy.setMaterial(group.getMaterial());
            proxy.refresh(Collections.singletonList(group));
            VertexBuffer index = index(group);
            indices.add(index);
            drawData[draw * 4] = index.getData().limit();
            drawData[draw * 4 + 3] = slot;
            for (Geometry source : group.getGeometries()) {
                if (source != null) {
                    instanceData[slot * 2] = draw;
                    instanceData[slot * 2 + 1] = 1;
                    slots.put(source, slot);
                    sources[slot] = source;
                    GpuScenePipeline.packRecord(source, records, slot * 20, extent);
                    slot++;
                }
            }
            draw++;
        }
        PackedBufferData.set(data, records);
        PackedBufferData.set(visible, new int[count * 16]);
        PackedBufferData.set(commands, new int[drawCount * 5]);
        PackedBufferData.set(metadata, drawData);
        PackedBufferData.set(ranges, instanceData);
        cull = new Material(assets, "Common/MatDefs/GpuScene/Cull.j3md");
        cull.setShaderStorageBufferObject("Instances", data);
        cull.setShaderStorageBufferObject("Visible", visible);
        cull.setShaderStorageBufferObject("Commands", commands);
        cull.setShaderStorageBufferObject("DrawMetadata", metadata);
        cull.setShaderStorageBufferObject("InstanceDraws", ranges);
        cull.setInt("DrawCount", drawCount);
        cull.setInt("Count", count);
        cull.setBoolean("Frustum", true);
        cull.setBoolean("Occlusion", false);
        cull.setFloat("MaxDistance", 0);
        cull.setFloat("MinPixels", 0);
        cull.setParam("LodThresholds", VarType.FloatArray, new float[8]);
        update = new Material(assets, "Common/MatDefs/GpuScene/Update.j3md");
        update.setShaderStorageBufferObject("Instances", data);
        update.setShaderStorageBufferObject("Updates", updates);
    }

    // Reapplying preview settings can fire structural events even when the
    // effective caster catalog is unchanged. Keep command buffers in that case.
    boolean matches(List<Geometry> catalog) {
        int found = 0;
        int slot = 0;
        for (Geometry caster : catalog) {
            if (!(caster instanceof InstancedGeometry)) {
                continue;
            }
            InstancedGeometry group = (InstancedGeometry) caster;
            if (!eligible(group)) {
                continue;
            }
            GpuSceneGeometry proxy = draws.get(group);
            if (proxy == null || found >= groups.size() || group != groups.get(found)
                    || proxy.getMesh() != group.getMesh() || proxy.getMaterial() != group.getMaterial()
                    || index(group) != indices.get(found)) {
                return false;
            }
            found++;
            for (Geometry source : group.getGeometries()) {
                if (source != null && (slot >= sources.length || source != sources[slot++])) {
                    return false;
                }
            }
        }
        return found == groups.size() && (sources == null || slot == sources.length);
    }

    boolean isEmpty() {
        return draws.isEmpty();
    }

    void markDirty(Spatial spatial) {
        if (spatial instanceof Node) {
            for (Spatial child : ((Node) spatial).getChildren()) {
                markDirty(child);
            }
        } else {
            Integer slot = slots.get(spatial);
            if (slot != null) {
                dirty.set(slot);
            }
        }
    }

    boolean prepare(RenderManager manager, GeometryList casters) {
        var predicate = InstancedGeometry.getInstanceCullingFunction();
        if (isEmpty() || (predicate != null && predicate.getClass() != InstancedGeometry.DefaultInstanceCullingFunction.class)) {
            return false;
        }
        for (int i = 0; i < casters.size(); i++) {
            if (draws.containsKey(casters.get(i))) {
                dispatch(manager, manager.getCurrentCamera());
                return true;
            }
        }
        return false;
    }

    private void dispatch(RenderManager manager, Camera camera) {
        if (!dirty.isEmpty()) {
            int count = dirty.cardinality();
            float[] changes = new float[count * 21];
            int offset = 0;
            for (int i = dirty.nextSetBit(0); i >= 0; i = dirty.nextSetBit(i + 1)) {
                changes[offset] = i;
                GpuScenePipeline.packRecord(sources[i], changes, offset + 1, extent);
                offset += 21;
            }
            PackedBufferData.set(updates, changes);
            update.setInt("UpdateCount", count);
            update.dispatchCompute(manager, (count + 63) / 64, 1, 1);
            dirty.clear();
        }
        cull.setMatrix4("ViewProjection", camera.getViewProjectionMatrix());
        cull.setMatrix4("OcclusionViewProjection", camera.getViewProjectionMatrix());
        cull.setMatrix4("View", camera.getViewMatrix());
        cull.setVector3("CameraPosition", camera.getLocation());
        cull.setBoolean("Orthographic", camera.isParallelProjection());
        cull.setFloat("ProjectionScale", camera.getHeight() * Math.abs(camera.getProjectionMatrix().m11) * .5f);
        cull.setBoolean("Reset", true);
        cull.dispatchCompute(manager, (draws.size() + 63) / 64, 1, 1);
        cull.setBoolean("Reset", false);
        cull.dispatchCompute(manager, (sources.length + 63) / 64, 1, 1);
        manager.getRenderer().resourceBarrier(RGIBarrier.STORAGE_BUFFER | RGIBarrier.INDIRECT_COMMAND | RGIBarrier.VERTEX_BUFFER);
    }

    boolean draw(RenderManager manager, Geometry geometry) {
        GpuSceneGeometry proxy = draws.get(geometry);
        if (proxy == null) {
            return false;
        }
        manager.renderGeometry(proxy);
        geometry.queueDistance = Float.NEGATIVE_INFINITY;
        return true;
    }

    void release(Renderer renderer) {
        if (isEmpty()) {
            return;
        }
        MeshDrawPlan.releaseBuffer(renderer, data);
        MeshDrawPlan.releaseBuffer(renderer, visible);
        MeshDrawPlan.releaseBuffer(renderer, commands);
        MeshDrawPlan.releaseBuffer(renderer, updates);
        MeshDrawPlan.releaseBuffer(renderer, metadata);
        MeshDrawPlan.releaseBuffer(renderer, ranges);
    }
}
