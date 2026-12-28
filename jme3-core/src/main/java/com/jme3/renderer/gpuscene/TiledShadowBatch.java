package com.jme3.renderer.gpuscene;

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.framegraph.PackedBufferData;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.shader.bufferobject.BufferObject;

/** Cross-light depth packet. Mesh storage stays with ShadowCasterBatch. */
final class TiledShadowBatch {
    private final BufferObject inputs = PackedBufferData.create(0);
    private final BufferObject faces = PackedBufferData.create(1);
    private final BufferObject visible = PackedBufferData.create(2);
    private final BufferObject commands = PackedBufferData.create(3);
    private final Vector3f extent = new Vector3f();
    private final Material cull;
    private final GpuSceneGeometry packet;
    private float[] records = new float[0];
    private int[] vertices = new int[0];
    private int capacity;

    TiledShadowBatch(AssetManager assets, Mesh packed) {
        cull = new Material(assets, "Common/MatDefs/Shadow/Tiled/Cull.j3md");
        cull.setShaderStorageBufferObject("Casters", inputs);
        cull.setShaderStorageBufferObject("Faces", faces);
        cull.setShaderStorageBufferObject("Visible", visible);
        cull.setShaderStorageBufferObject("Commands", commands);
        Geometry source = new Geometry("Tiled local casters", packed);
        source.setMaterial(new Material(assets, "Common/MatDefs/Shadow/Tiled/Depth.j3md"));
        packet = new GpuSceneGeometry(source, commands, visible, 0, 0);
        packet.getMaterial().setShaderStorageBufferObject("Faces", faces);
    }

    void reserve(int count, int faceCount) {
        if (vertices.length != count) {
            records = new float[count * 24];
            vertices = new int[count];
            PackedBufferData.set(commands, new int[count * 5]);
        }
        if (count * faceCount > capacity) {
            capacity = count * faceCount;
            PackedBufferData.set(visible, new int[capacity * 16]);
        }
    }

    void set(int index, Geometry geometry, int count, int first, int base) {
        int offset = index * 24;
        GpuScenePipeline.packRecord(geometry, records, offset, extent);
        records[offset + 20] = Float.intBitsToFloat(count);
        records[offset + 21] = Float.intBitsToFloat(first);
        records[offset + 22] = Float.intBitsToFloat(base);
        vertices[index] = geometry.getVertexCount();
    }

    void draw(RenderManager manager, float[] views, Vector2f size) {
        Renderer renderer = manager.getRenderer();
        PackedBufferData.set(inputs, records);
        PackedBufferData.set(faces, views);
        cull.setInt("FaceCount", views.length / 20);
        cull.setInt("CasterCount", vertices.length);
        cull.dispatchCompute(manager, (vertices.length + 63) / 64, 1, 1);
        renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER | RGIBarrier.INDIRECT_COMMAND | RGIBarrier.VERTEX_BUFFER);
        packet.getMaterial().setVector2("AtlasSize", size);
        if (packet.getMaterial().getActiveTechnique() == null) {
            packet.getMaterial().selectTechnique("PreShadow", manager);
        }
        packet.enableMultiDraw(packet.getMesh(), vertices.length, renderer.getStatistics().isEnabled() ? vertices : null);
        manager.renderGeometry(packet);
    }

    void release(Renderer renderer) {
        MeshDrawPlan.releaseBuffer(renderer, inputs);
        MeshDrawPlan.releaseBuffer(renderer, faces);
        MeshDrawPlan.releaseBuffer(renderer, visible);
        MeshDrawPlan.releaseBuffer(renderer, commands);
    }
}
