package com.jme3.renderer.gpuscene;

import com.jme3.bounding.BoundingVolume;
import com.jme3.renderer.Renderer;
import com.jme3.scene.Geometry;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.util.BufferUtils;
import java.util.List;

/**
 * Draw packet that uses the existing material and technique. Produced by
 * GpuScenePipeline, never attached as a second copy to the scene graph. GPU storage
 * is owned by the pipeline; the attribute view must never be disposed independently.
 */
public final class GpuSceneGeometry extends Geometry {
    private BufferObject commands;
    private BufferObject transforms;
    private final VertexBuffer attribute = new VertexBuffer(VertexBuffer.Type.InstanceData);
    private final VertexBuffer[] attributes = {attribute};
    private final VertexBuffer previousAttribute = new VertexBuffer(VertexBuffer.Type.PreviousInstanceData);
    private final VertexBuffer[] temporalAttributes = {attribute, previousAttribute};
    private BufferObject previousTransforms;

    // The attribute views the compacted output buffer owned by the batch.
    void setTemporalTransforms(BufferObject transforms) {
        previousTransforms = transforms;
    }

    private final int lod;
    private int commandIndex;
    private int[] vertexCounts;
    private int multiDrawCount;
    private BufferObject compacted;
    private BufferObject drawCount;

    void enableCompaction(BufferObject compacted, BufferObject drawCount) {
        this.compacted = compacted;
        this.drawCount = drawCount;
    }

    GpuSceneGeometry(Geometry source, BufferObject commands, BufferObject transforms, int lod, int commandIndex) {
        this(source, lod);
        bindVisibility(commands, transforms, commandIndex);
    }

    void bindVisibility(BufferObject commands, BufferObject transforms, int commandIndex) {
        this.commands = commands;
        this.transforms = transforms;
        this.commandIndex = commandIndex;
    }

    GpuSceneGeometry(Geometry source, int lod) {
        this(source, lod, 16);
    }

    // A separate, immutable vertex layout. Never rebind a temporal/main draw as a shadow packet.
    static GpuSceneGeometry tiledShadow(Geometry source, BufferObject commands, BufferObject pairs) {
        GpuSceneGeometry packet = new GpuSceneGeometry(source, 0, 2);
        packet.bindVisibility(commands, pairs, 0);
        return packet;
    }

    private GpuSceneGeometry(Geometry source, int lod, int components) {
        super(source.getName() + " GPU instances", source.getMesh());
        this.lod = lod;
        setIgnoreTransform(true);
        setShadowMode(source.getShadowMode());
        setMobility(source.getMobility());
        refreshMaterial(source);
        attribute.setupData(VertexBuffer.Usage.Stream, components, VertexBuffer.Format.Float,
                BufferUtils.createFloatBuffer(components));
        attribute.setInstanced(true);
        if (components == 2) {
            return;
        }
        previousAttribute.setupData(VertexBuffer.Usage.Stream, 16, VertexBuffer.Format.Float, BufferUtils.createFloatBuffer(16));
        previousAttribute.setInstanced(true);
    }

    void refreshMaterial(Geometry source) {
        setMaterial(source.getMaterial().clone());
        getMaterial().setBoolean("UseInstancing", true);
    }

    void enableMultiDraw(com.jme3.scene.Mesh packedMesh, int count, int[] vertexCounts) {
        if (getMesh() != packedMesh) {
            setMesh(packedMesh);
        }
        multiDrawCount = count;
        this.vertexCounts = vertexCounts;
    }

    void refresh(List<Geometry> instances) {
        worldBound = null;
        getWorldLightList().clear();
        for (int i = 0; i < instances.get(0).getWorldLightList().size(); i++) {
            getWorldLightList().add(instances.get(0).getWorldLightList().get(i));
        }
        for (Geometry geometry : instances) {
            BoundingVolume bound = geometry.getWorldBound();
            if (bound != null) {
                if (worldBound == null) {
                    worldBound = bound.clone();
                } else {
                    worldBound.mergeLocal(bound);
                }
            }
        }
    }

    // Bounds conservatively expand between rebuilds. This avoids scanning every
    // static instance when one moves; GPU per-instance culling remains exact to
    // its individual bounds. Rebuild recomputes a tight aggregate bound.
    void expandBound(BoundingVolume bound) {
        if (worldBound == null) {
            worldBound = bound.clone();
        } else {
            worldBound.mergeLocal(bound);
        }
    }

    void shareBoundsAndLights(GpuSceneGeometry first) {
        worldBound = first.worldBound;
        getWorldLightList().clear();
        for (int i = 0; i < first.getWorldLightList().size(); i++) {
            getWorldLightList().add(first.getWorldLightList().get(i));
        }
    }

    /** Called by ordinary technique logic after shader, lights and render states are bound. */
    public void draw(Renderer renderer) {
        renderer.shareVertexBufferStorage(attribute, transforms);
        VertexBuffer[] drawAttributes = attributes;
        if (previousTransforms != null) {
            renderer.shareVertexBufferStorage(previousAttribute, previousTransforms);
            drawAttributes = temporalAttributes;
        }
        if (compacted != null) {
            renderer.renderMeshCompactedIndirect(getMesh(), compacted, drawCount, commands,
                    multiDrawCount, drawAttributes, vertexCounts);
        } else if (multiDrawCount > 0) {
            renderer.renderMeshMultiDrawIndirect(getMesh(), commands, commandIndex * 20L, multiDrawCount,
                    drawAttributes, vertexCounts);
        } else {
            renderer.renderMeshIndirect(getMesh(), lod, commands, commandIndex * 20L, drawAttributes);
        }
    }
}
