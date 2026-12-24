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
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.instancing.InstancedGeometry;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Managed shadows have their own visibility output. Each light/cascade consumes
 * its commands before the next dispatch reuses the scratch buffers. Use the
 * light camera's projection and original PreShadow technique, including wind and VT.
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
    private final List<Float> distanceLimits = new ArrayList<>();
    private static final float[] THRESHOLDS = GpuScenePipeline.getDefaultWorldLodThresholds();
    private final Map<Mesh, Levels> layouts = new IdentityHashMap<>();
    private int drawCount;
    private Geometry[] sources;

    // Share one packed index buffer across clusters and materials using the same
    // mesh. Each cluster still gets its own command and output ranges per LOD.
    private static final class Levels {
        final MeshDrawPlan plan;
        final VertexBuffer[] buffers;
        final long[] revisions;

        Levels(InstancedGeometry group) {
            Mesh mesh = group.getMesh();
            plan = new MeshDrawPlan(Collections.singletonList(group), THRESHOLDS.length + 1, true);
            buffers = new VertexBuffer[plan.sources.size()];
            revisions = new long[buffers.length];
            for (int i = 0; i < buffers.length; i++) {
                buffers[i] = mesh.getLodLevel(i);
                revisions[i] = buffers[i].getDataRevision();
            }
        }

        boolean matches(Mesh mesh) {
            if (Math.min(mesh.getNumLodLevels(), THRESHOLDS.length + 1) != buffers.length) {
                return false;
            }
            for (int i = 0; i < buffers.length; i++) {
                if (mesh.getLodLevel(i) != buffers[i] || buffers[i].getDataRevision() != revisions[i]) {
                    return false;
                }
            }
            for (VertexBuffer buffer : plan.packed.getBufferList()) {
                if (buffer.getBufferType() != VertexBuffer.Type.Index
                        && mesh.getBuffer(buffer.getBufferType()) != buffer) {
                    return false;
                }
            }
            return mesh.getBufferList().size() == plan.packed.getBufferList().size();
        }
    }

    boolean isStale() {
        for (Map.Entry<Mesh, Levels> entry : layouts.entrySet()) {
            if (!entry.getValue().matches(entry.getKey())) {
                return true;
            }
        }
        return false;
    }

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
        int capacity = 0;
        for (Geometry geometry : catalog) {
            if (geometry instanceof InstancedGeometry && !draws.containsKey(geometry)) {
                InstancedGeometry group = (InstancedGeometry) geometry;
                if (eligible(group)) {
                    count = Math.addExact(count, group.getNumInstances());
                    GpuSceneGeometry packet = new GpuSceneGeometry(group, commands, visible, group.getLodLevel(), drawCount);
                    int levels = 1;
                    if (group.getLodLevel() == 0 && group.getMesh().getNumLodLevels() > 1) {
                        Levels layout = layouts.computeIfAbsent(group.getMesh(), key -> new Levels(group));
                        levels = layout.buffers.length;
                        packet.enableMultiDraw(layout.plan.packed, levels, layout.plan.vertexCounts);
                    }
                    drawCount = Math.addExact(drawCount, levels);
                    capacity = Math.addExact(capacity, Math.multiplyExact(group.getNumInstances(), levels));
                    draws.put(group, packet);
                    groups.add(group);
                }
            }
        }
        if (count == 0 || count > 16777216 || capacity > Integer.MAX_VALUE / 64) {
            releaseLayouts(null);
            draws.clear();
            return;
        }
        sources = new Geometry[count];
        float[] records = new float[count * 20];
        int[] drawData = new int[drawCount * 4];
        int[] instanceData = new int[count * 2];
        int slot = 0;
        int draw = 0;
        int firstVisible = 0;
        for (InstancedGeometry group : groups) {
            GpuSceneGeometry proxy = draws.get(group);
            proxy.setMaterial(group.getMaterial());
            proxy.refresh(Collections.singletonList(group));
            VertexBuffer index = index(group);
            indices.add(index);
            distanceLimits.add(group.getDistanceCull());
            Levels layout = group.getLodLevel() == 0 ? layouts.get(group.getMesh()) : null;
            int levels = layout == null ? 1 : layout.buffers.length;
            for (int i = 0; i < levels; i++) {
                int offset = (draw + i) * 4;
                if (layout == null) {
                    drawData[offset] = index.getData().limit();
                } else {
                    System.arraycopy(layout.plan.drawData, i * 4, drawData, offset, 3);
                }
                drawData[offset + 3] = firstVisible;
                firstVisible += group.getNumInstances();
            }
            for (Geometry source : group.getGeometries()) {
                if (source != null) {
                    instanceData[slot * 2] = draw;
                    instanceData[slot * 2 + 1] = levels;
                    slots.put(source, slot);
                    sources[slot] = source;
                    GpuScenePipeline.packRecord(source, records, slot * 20, extent);
                    slot++;
                }
            }
            draw += levels;
        }
        PackedBufferData.set(data, records);
        PackedBufferData.set(visible, new int[capacity * 16]);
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
        cull.setParam("LodThresholds", VarType.FloatArray, Arrays.copyOf(THRESHOLDS, 8));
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
                    || proxy.getMesh() != (group.getLodLevel() == 0 && layouts.containsKey(group.getMesh())
                            ? layouts.get(group.getMesh()).plan.packed : group.getMesh()) || proxy.getMaterial() != group.getMaterial()
                    || group.getDistanceCull() != distanceLimits.get(found)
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

    boolean prepare(RenderManager manager, GeometryList casters, float projectionScale) {
        var predicate = InstancedGeometry.getInstanceCullingFunction();
        if (isEmpty() || (predicate != null && predicate.getClass() != InstancedGeometry.DefaultInstanceCullingFunction.class)) {
            return false;
        }
        for (int i = 0; i < casters.size(); i++) {
            if (draws.containsKey(casters.get(i))) {
                dispatch(manager, manager.getCurrentCamera(), projectionScale);
                return true;
            }
        }
        return false;
    }

    private void dispatch(RenderManager manager, Camera camera, float projectionScale) {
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
        cull.setVector3("CameraPosition", manager.getViewCamera().getLocation());
        cull.setBoolean("Orthographic", camera.isParallelProjection());
        cull.setFloat("ProjectionScale", projectionScale);
        cull.setBoolean("Reset", true);
        cull.dispatchCompute(manager, (drawCount + 63) / 64, 1, 1);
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

    private void releaseLayouts(Renderer renderer) {
        for (Levels layout : layouts.values()) {
            layout.plan.release(renderer);
        }
        layouts.clear();
    }

    void release(Renderer renderer) {
        releaseLayouts(renderer);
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
