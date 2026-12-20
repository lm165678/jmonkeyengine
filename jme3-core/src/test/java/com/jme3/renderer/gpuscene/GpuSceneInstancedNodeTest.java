package com.jme3.renderer.gpuscene;

import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.instancing.InstancedGeometry;
import com.jme3.scene.instancing.InstancedNode;
import com.jme3.scene.shape.Box;
import com.jme3.shader.VarType;
import com.jme3.util.BufferUtils;
import org.junit.Test;
import static org.junit.Assert.*;

/** Eligibility must be atomic for a packet to avoid fallback/GPU duplication. */
public class GpuSceneInstancedNodeTest {
    private InstancedNode plants() {
        MaterialDef definition = new MaterialDef(null, "Instance test");
        definition.addMaterialParam(VarType.Boolean, "UseInstancing", false);
        Material material = new Material(definition);
        material.setBoolean("UseInstancing", true);
        Box mesh = new Box(1, 1, 1);
        InstancedNode node = new InstancedNode("Plants");
        for (int i = 0; i < 2; i++) {
            Geometry source = new Geometry("Plant " + i, mesh);
            source.setMaterial(material);
            source.setLocalTranslation(i * 4, 0, -10);
            node.attachChild(source);
        }
        node.instance();
        node.updateGeometricState();
        return node;
    }

    @Test
    public void standardGroupAdoptsSourcesWithoutUngrouping() {
        InstancedNode node = plants();
        Geometry source = (Geometry) node.getChild(0);
        InstancedGeometry group = node.getInstanceBatch(source);
        assertTrue(GpuScenePipeline.supportsInstanceGroup(group));
        assertFalse(GpuScenePipeline.supportsGeometry(group));
        assertFalse(GpuScenePipeline.supportsGeometry(source));
        assertTrue(source.isGrouped());
        assertEquals(2, group.getNumInstances());
        assertSame(group, node.getInstanceBatch((Geometry) node.getChild(1)));
    }

    @Test
    public void groupedBuiltInLodCanUseProjectedSizeWithoutRunningItsRenderControl() {
        InstancedNode node = plants();
        Geometry source = (Geometry) node.getChild(0);
        InstancedGeometry group = node.getInstanceBatch(source);
        var lod = new com.jme3.scene.control.LodControl();
        source.addControl(lod);
        assertTrue(GpuScenePipeline.supportsInstanceGroup(group));
        lod.setEnabled(false);
        assertFalse(GpuScenePipeline.supportsInstanceGroup(group));
    }

    @Test
    public void oneUnsupportedSourceRejectsTheWholeGroupAndRestores() {
        InstancedNode node = plants();
        Geometry source = (Geometry) node.getChild(0);
        InstancedGeometry group = node.getInstanceBatch(source);
        source.setQueueBucket(RenderQueue.Bucket.Transparent);
        assertFalse(GpuScenePipeline.supportsInstanceGroup(group));
        source.setQueueBucket(RenderQueue.Bucket.Opaque);
        source.setBatchHint(Spatial.BatchHint.Never);
        assertFalse(GpuScenePipeline.supportsInstanceGroup(group));
        source.setBatchHint(Spatial.BatchHint.Inherit);
        assertTrue(GpuScenePipeline.supportsInstanceGroup(group));
    }

    @Test
    public void customAttributesAndCpuPredicatesRemainOnTheLegacyPath() {
        InstancedNode node = plants();
        InstancedGeometry group = node.getInstanceBatch((Geometry) node.getChild(0));
        VertexBuffer attribute = new VertexBuffer(VertexBuffer.Type.TexCoord8);
        attribute.setInstanced(true);
        attribute.setupData(VertexBuffer.Usage.Static, 1, VertexBuffer.Format.Float,
                BufferUtils.createFloatBuffer(2));
        group.setGlobalUserInstanceData(new VertexBuffer[]{attribute});
        assertFalse(GpuScenePipeline.supportsInstanceGroup(group));
        group.setGlobalUserInstanceData(null);
        assertTrue(GpuScenePipeline.supportsInstanceGroup(group));
        java.util.function.BiFunction<com.jme3.renderer.Camera, Geometry, Boolean> previous =
                InstancedGeometry.getInstanceCullingFunction();
        try {
            InstancedGeometry.setInstanceCullingFunction((camera, geometry) -> true);
            assertFalse(GpuScenePipeline.supportsInstanceGroup(group));
        } finally {
            InstancedGeometry.setInstanceCullingFunction(previous);
        }
        assertTrue(GpuScenePipeline.supportsInstanceGroup(group));
    }

    @Test
    public void removalAndMaterialRelocationUpdateMembership() {
        InstancedNode node = plants();
        Geometry first = (Geometry) node.getChild(0);
        Geometry second = (Geometry) node.getChild(1);
        InstancedGeometry original = node.getInstanceBatch(first);
        first.setMaterial(first.getMaterial().clone());
        assertNotSame(original, node.getInstanceBatch(first));
        assertSame(original, node.getInstanceBatch(second));
        node.updateGeometricState();
        assertTrue(GpuScenePipeline.supportsInstanceGroup(node.getInstanceBatch(first)));
        first.removeFromParent();
        assertNull(node.getInstanceBatch(first));
        assertFalse(first.isGrouped());
        assertEquals(1, original.getNumInstances());
    }

    @Test
    public void cloningKeepsIndependentSourcesPacketsAndSingleControl() {
        InstancedNode original = plants();
        InstancedNode clone = original.clone(false);
        Geometry source = (Geometry) original.getChild(0);
        Geometry copy = (Geometry) clone.getChild(0);
        assertNotSame(source, copy);
        assertSame(source.getMaterial(), copy.getMaterial());
        assertNotSame(original.getInstanceBatch(source), clone.getInstanceBatch(copy));
        assertEquals(1, clone.getNumControls());
        assertTrue(copy.isGrouped());
        copy.removeFromParent();
        assertEquals(2, original.getInstanceBatch(source).getNumInstances());
        assertEquals(1, clone.getInstanceBatch((Geometry) clone.getChild(0)).getNumInstances());
    }

    @Test
    public void applicationRenderControlsPreventWholeNodeBypass() {
        InstancedNode node = plants();
        assertTrue(node.hasOnlyInstanceRenderControl());
        node.addControl(new com.jme3.scene.control.AbstractControl() {
            @Override
            protected void controlUpdate(float tpf) {
            }

            @Override
            protected void controlRender(com.jme3.renderer.RenderManager manager, com.jme3.renderer.ViewPort viewport) {
            }
        });
        assertFalse(node.hasOnlyInstanceRenderControl());
    }
}
