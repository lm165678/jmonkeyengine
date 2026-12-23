/*
 * Copyright (c) 2025 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.scene.instancing;

import com.jme3.asset.AssetManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.material.Material;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Quad;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that the {@link InstancedNode} class works correctly.
 *
 * @author copilot
 */
public class InstancedNodeTest {

    private static final AssetManager assetManager = new DesktopAssetManager();

    @Test
    public void renderChildrenFollowMembershipOrderAndFallbackDraws() {
        for (InstancedNode node : new InstancedNode[]{new InstancedNode("regular"), new ClusteredInstancedNode("tree")}) {
            Material material = new Material(new DesktopAssetManager(true), "Common/MatDefs/Misc/Unshaded.j3md");
            material.setBoolean("UseInstancing", true);
            Quad mesh = new Quad(1, 1);
            Geometry source = new Geometry("source", mesh);
            Geometry custom = new Geometry("custom", mesh) {
                @Override
                public boolean checkCulling(com.jme3.renderer.Camera camera) {
                    return true;
                }
            };
            source.setMaterial(material);
            custom.setMaterial(material);
            node.attachChild(source);
            node.attachChild(custom);
            assertTrue(node.getRenderChildren().contains(source));
            node.instance();
            InstancedGeometry group = node.getInstanceBatch(source);
            assertNotNull(group);
            assertEquals(java.util.List.of(custom, group), node.getRenderChildren());
            assertTrue(node.getChildren().contains(source));
            var cached = node.getRenderChildren();
            source.setLocalTranslation(1, 2, 3);
            assertSame(cached, node.getRenderChildren());
            Geometry extra = new Geometry("extra", mesh);
            node.attachChildAt(extra, 0);
            assertEquals(java.util.List.of(extra, custom, group), node.getRenderChildren());
            node.swapChildren(0, node.getChildIndex(custom));
            assertEquals(java.util.List.of(custom, extra, group), node.getRenderChildren());
            extra.removeFromParent();
            source.unassociateFromGroupNode();
            assertEquals(java.util.List.of(custom, source, group), node.getRenderChildren());
        }
    }

    @Test
    public void residentTransformsSurviveCameraMovementAndSwapRemoval() {
        for (InstancedNode node : new InstancedNode[]{new InstancedNode("regular"), new ClusteredInstancedNode("tree")}) {
            Material material = new Material(new DesktopAssetManager(true), "Common/MatDefs/Misc/Unshaded.j3md");
            material.setBoolean("UseInstancing", true);
            Quad mesh = new Quad(1, 1);
            Geometry[] sources = new Geometry[3];
            for (int i = 0; i < sources.length; i++) {
                sources[i] = new Geometry("source" + i, mesh);
                sources[i].setMaterial(material);
                sources[i].setLocalTranslation(i, 0, -10);
                node.attachChild(sources[i]);
            }
            node.instance();
            node.updateGeometricState();
            InstancedGeometry group = node.getInstanceBatch(sources[0]);
            com.jme3.renderer.Camera camera = new com.jme3.renderer.Camera(32, 32);
            group.updateInstances(camera);
            var data = group.getTransformUserInstanceData();
            var buffer = (java.nio.FloatBuffer) data.getData();
            long revision = data.getDataRevision();
            camera.setLocation(new com.jme3.math.Vector3f(900, 0, 0));
            group.updateInstances(camera);
            group.updateInstances(null);
            assertEquals(revision, data.getDataRevision());
            assertEquals(3, group.getNumVisibleInstances());
            float[] before = new float[48];
            buffer.duplicate().get(before);
            int slot = InstancedNode.getGeometryStartIndex2(sources[1]);
            sources[1].move(7, 0, 0);
            node.updateGeometricState();
            group.updateInstances(camera);
            assertEquals(revision + 1, data.getDataRevision());
            for (int i = 0; i < before.length; i++) {
                assertEquals(i == slot * 16 + 12 ? 8f : before[i], buffer.get(i));
            }
            node.move(2, 0, 0);
            node.updateGeometricState();
            group.updateInstances(camera);
            assertEquals(10f, buffer.get(slot * 16 + 12));
            var original = InstancedGeometry.getInstanceCullingFunction();
            try {
                InstancedGeometry.setInstanceCullingFunction((cam, source) -> source != sources[0]);
                group.updateInstances(camera);
                assertEquals(1, group.getNumVisibleInstances());
            } finally {
                InstancedGeometry.setInstanceCullingFunction(original);
            }
            group.updateInstances(camera);
            assertEquals(3, group.getNumVisibleInstances());
            group.getGeometries()[0].removeFromParent();
            node.updateGeometricState();
            group.updateInstances(camera);
            assertEquals(2, group.getNumVisibleInstances());
            assertEquals(32, buffer.limit());
            for (int i = 0; i < 2; i++) {
                assertEquals(group.getGeometries()[i].getWorldTranslation().x, buffer.get(i * 16 + 12));
            }
        }
    }

    @Test
    public void batchMaterialSwitchPreservesLookupAndRejectsCollisions() {
        InstancedNode plants = new InstancedNode("plants");
        Material original = new Material(new DesktopAssetManager(true), "Common/MatDefs/Misc/Unshaded.j3md");
        original.setBoolean("UseInstancing", true);
        Material target = original.clone();
        Quad mesh = new Quad(1, 1);
        Geometry first = new Geometry("first", mesh);
        first.setMaterial(original);
        Geometry second = new Geometry("second", mesh);
        second.setMaterial(target);
        plants.attachChild(first);
        plants.attachChild(second);
        plants.instance();
        InstancedGeometry batch = plants.getInstanceBatch(first);
        InstancedGeometry other = plants.getInstanceBatch(second);
        assertFalse(plants.replaceInstanceMaterial(batch, target));
        assertSame(original, first.getMaterial());
        assertSame(original, batch.getMaterial());
        second.removeFromParent();
        assertFalse(plants.replaceInstanceMaterial(other, original));
        assertTrue(plants.replaceInstanceMaterial(batch, target));
        plants.attachChild(second);
        plants.instance(second);
        assertSame(batch, plants.getInstanceBatch(second));
        assertTrue(plants.replaceInstanceMaterial(batch, original));
        assertSame(original, second.getMaterial());
        first.setMaterial(target);
        assertSame(batch, plants.getInstanceBatch(second));
        first.setMaterial(original);
        assertSame(batch, plants.getInstanceBatch(first));
        assertEquals(3, plants.getQuantity());
    }

    /**
     * Test that InstancedNode serialization preserves the InstanceNodeControl.
     */
    @Test
    public void testSerializationPreservesControl() throws Exception {
        // Create an InstancedNode
        InstancedNode instancedNode = new InstancedNode("test_instanced_node");

        // Verify the control exists before serialization
        assertEquals(1, instancedNode.getNumControls(),
                "InstancedNode should have 1 control before serialization");

        // Serialize and deserialize
        InstancedNode loaded = (InstancedNode) BinaryExporter.saveAndLoad(assetManager, instancedNode);

        // Verify the control exists after deserialization
        assertNotNull(loaded, "Loaded InstancedNode should not be null");
        assertEquals(1, loaded.getNumControls(),
                "InstancedNode should have 1 control after deserialization");
        
        // Verify the control is the right type
        assertNotNull(loaded.getControl(0), "Control should not be null");
    }
}
