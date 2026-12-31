package com.jme3.renderer.gpuscene;

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector4f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.framegraph.PackedBufferData;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.instancing.FastInstancedNode.Batch;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

/** Per-view storage for a static layer. No per-instance scene graph registrations. */
final class FastVisibility {
    final List<GpuSceneGeometry> packets = new ArrayList<>();
    final Batch source;
    private final Material cull;
    private final Material scatter;
    private final BufferObject pages = PackedBufferData.create(0);
    private final BufferObject output = PackedBufferData.create(1);
    final BufferObject commands = PackedBufferData.create(2);
    private final BufferObject edits = PackedBufferData.create(3);
    private final BufferObject draws = PackedBufferData.create(4);
    private final int[] metadata;
    private int pageCapacity;
    private int visibleCapacity;
    private long revision = -1;
    private long materialRevision;
    private float radius;
    private final Vector4f rotation = new Vector4f();

    FastVisibility(AssetManager assets, Batch source, int levels, float[] thresholds) {
        this.source = source;
        Mesh mesh = source.getMesh();
        levels = Math.min(levels, Math.max(1, mesh.getNumLodLevels()));
        int slots = source.hasInstanceLightmap() ? source.pageCount() * 64 : 0;
        metadata = new int[(levels + slots) * 4];
        for (int i = 0; i < levels; i++) {
            VertexBuffer indices = mesh.getNumLodLevels() == 0
                    ? mesh.getBuffer(VertexBuffer.Type.Index) : mesh.getLodLevel(i);
            metadata[4 * i] = indices.getData().limit();
            packets.add(new GpuSceneGeometry(source, commands, output, i, i));
        }
        materialRevision = source.getMaterial().getContentRevision();
        PackedBufferData.set(commands, new int[levels * 5]);
        cull = new Material(assets, "Common/MatDefs/GpuScene/Cull.j3md");
        cull.setBoolean("FastPages", true);
        if (source.hasInstanceLightmap()) {
            source.writeLightmapRects(metadata, levels * 4);
            cull.setBoolean("UseInstanceLightmap", true);
        }
        cull.setInt("DrawCount", levels);
        cull.setParam("LodThresholds", VarType.FloatArray, thresholds);
        cull.setShaderStorageBufferObject("Instances", pages);
        cull.setShaderStorageBufferObject("Visible", output);
        cull.setShaderStorageBufferObject("Commands", commands);
        cull.setShaderStorageBufferObject("DrawMetadata", draws);
        scatter = new Material(assets, "Common/MatDefs/GpuScene/Update.j3md");
        scatter.setBoolean("FastPages", true);
        scatter.setShaderStorageBufferObject("Instances", pages);
        scatter.setShaderStorageBufferObject("Updates", edits);
    }

    private void upload(RenderManager manager) {
        int count = source.pageCount();
        if (revision == source.revision() && radius == source.modelRadius()) {
            return;
        }
        int changed = 0;
        for (int i = 0; i < count; i++) {
            if (source.pageRevision(i) > revision) {
                changed++;
            }
        }
        if (count > pageCapacity || changed * 2 >= count || radius != source.modelRadius()) {
            if (count > pageCapacity) {
                pageCapacity = count + Math.max(1, count / 16);
                pages.initializeEmpty(Math.multiplyExact(pageCapacity, Batch.PAGE_WORDS * Float.BYTES));
            }
            FloatBuffer data = pages.getData().clear().asFloatBuffer();
            for (int i = 0; i < count; i++) {
                source.writePage(i, data);
            }
            pages.setUpdateNeeded();
        } else if (changed > 0) {
            int bytes = Math.multiplyExact(changed, (Batch.PAGE_WORDS + 1) * Float.BYTES);
            if (edits.getDataSize() < bytes) {
                edits.initializeEmpty(bytes);
            }
            FloatBuffer data = edits.getData().clear().asFloatBuffer();
            for (int i = 0; i < count; i++) {
                if (source.pageRevision(i) > revision) {
                    data.put(i);
                    source.writePage(i, data);
                }
            }
            edits.setUpdateNeeded();
            scatter.dispatchCompute(manager, changed, 1, 1);
            manager.getRenderer().resourceBarrier(RGIBarrier.STORAGE_BUFFER);
        }
        radius = source.modelRadius();
        revision = source.revision();
    }

    void prepare(RenderManager manager, ViewPort view, boolean frustum, float maxDistance,
            float minPixels, HiZPyramid hiz) {
        if (source.isEmpty()) {
            return;
        }
        upload(manager);
        Camera camera = view.getCamera();
        float limit = source.getDistanceCull();
        if (maxDistance > 0f) {
            limit = limit > 0f ? Math.min(limit, maxDistance) : maxDistance;
        }
        int capacity = source.capacity(limit);
        if (visibleCapacity < capacity) {
            visibleCapacity = capacity + Math.max(1, capacity / 16);
            for (int i = 0; i < packets.size(); i++) {
                metadata[4 * i + 3] = i * visibleCapacity;
            }
            PackedBufferData.set(draws, metadata);
            output.initializeEmpty(Math.multiplyExact(visibleCapacity, packets.size() * 64));
            output.setUpdateNeeded();
        }
        long current = source.getMaterial().getContentRevision();
        for (GpuSceneGeometry packet : packets) {
            if (materialRevision != current) {
                packet.refreshMaterial(source);
            }
            packet.refresh(List.of(source));
            // Static cover has camera motion only. Never allocate history for the entire layer.
            packet.setTemporalTransforms(view.getTemporalScene() == null ? null : output);
        }
        materialRevision = current;
        Quaternion q = source.getWorldRotation();
        rotation.set(q.getX(), q.getY(), q.getZ(), q.getW());
        cull.setVector4("LayerRotation", rotation);
        cull.setVector3("LayerPosition", source.getWorldTranslation());
        cull.setVector3("LayerScale", source.getWorldScale());
        cull.setFloat("ModelRadius", radius);
        cull.setFloat("LayerDistance", limit);
        cull.setMatrix4("ViewProjection", camera.getViewProjectionMatrix());
        cull.setMatrix4("OcclusionViewProjection", camera.getViewProjectionMatrix());
        cull.setMatrix4("View", camera.getViewMatrix());
        cull.setVector3("CameraPosition", camera.getLocation());
        cull.setFloat("MaxDistance", maxDistance);
        cull.setFloat("MinPixels", minPixels);
        cull.setBoolean("Orthographic", camera.isParallelProjection());
        cull.setFloat("ProjectionScale", view.getRenderTargetHeight() * Math.abs(camera.getProjectionMatrix().m11) * .5f);
        cull.setInt("Count", source.pageCount());
        cull.setBoolean("Frustum", frustum);
        cull.setBoolean("Occlusion", hiz != null);
        if (hiz != null) {
            hiz.bind(cull);
        }
        cull.setBoolean("Reset", true);
        cull.dispatchCompute(manager, 1, 1, 1);
        cull.setBoolean("Reset", false);
        int rows = (source.pageCount() + 65534) / 65535;
        cull.dispatchCompute(manager, (source.pageCount() + rows - 1) / rows, rows, 1);
        manager.getRenderer().resourceBarrier(RGIBarrier.STORAGE_BUFFER | RGIBarrier.INDIRECT_COMMAND
                | RGIBarrier.VERTEX_BUFFER);
    }

    void release(Renderer renderer) {
        for (BufferObject buffer : List.of(pages, output, commands, draws, edits)) {
            if (buffer.getDataSize() > 0) {
                MeshDrawPlan.releaseBuffer(renderer, buffer);
            }
        }
    }
}
