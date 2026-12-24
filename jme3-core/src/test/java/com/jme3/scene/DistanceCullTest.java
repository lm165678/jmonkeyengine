package com.jme3.scene;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.scene.instancing.ClusteredInstancedNode;
import com.jme3.scene.instancing.InstancedGeometry;
import com.jme3.scene.instancing.InstancedNode;
import com.jme3.scene.shape.Box;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DistanceCullTest {
    @Test
    void inheritanceFollowsParentAndSurvivesSave() {
        Node root = new Node("root");
        Node branch = new Node("branch");
        Geometry leaf = new Geometry("leaf", new Box(1, 1, 1));
        branch.attachChild(leaf);
        root.attachChild(branch);
        assertEquals(-1f, leaf.getLocalDistanceCull());
        assertEquals(0f, leaf.getDistanceCull());
        root.setDistanceCull(20);
        assertEquals(20f, leaf.getDistanceCull());
        branch.setDistanceCull(0);
        assertEquals(0f, leaf.getDistanceCull());
        Node copy = BinaryExporter.saveAndLoad(new DesktopAssetManager(), root);
        assertEquals(0f, copy.getChild("leaf").getDistanceCull());
        copy.getChild("branch").setDistanceCull(-1);
        assertEquals(20f, copy.getChild("leaf").getDistanceCull());
        new Node().attachChild(leaf);
        assertEquals(0f, leaf.getDistanceCull());
        for (float invalid : new float[]{-2, -0.5f, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> root.setDistanceCull(invalid));
        }
    }

    @Test
    void groupsUseOneCutoffAndKeepSources() {
        for (Node group : new Node[]{new InstancedNode("regular"),
                new ClusteredInstancedNode("cluster"), new BatchNode("merged")}) {
            Material material = new Material(new DesktopAssetManager(true), "Common/MatDefs/Misc/Unshaded.j3md");
            material.setBoolean("UseInstancing", group instanceof InstancedNode);
            Mesh mesh = new Box(1, 1, 1);
            Geometry near = new Geometry("near", mesh);
            Geometry far = new Geometry("far", mesh);
            near.setMaterial(material);
            far.setMaterial(material);
            near.setDistanceCull(1);
            far.setDistanceCull(500);
            near.setLocalTranslation(0, 0, -5);
            far.setLocalTranslation(0, 0, -35);
            group.attachChild(near);
            group.attachChild(far);
            if (group instanceof BatchNode) {
                ((BatchNode) group).batch();
            } else {
                ((InstancedNode) group).instance();
            }
            group.updateGeometricState();
            assertEquals(-1f, group.getLocalDistanceCull());
            assertEquals(0f, near.getDistanceCull());
            group.setDistanceCull(10);
            assertEquals(10f, far.getDistanceCull());
            assertEquals(500f, far.getLocalDistanceCull());
            Camera cam = new Camera(32, 32);
            assertFalse(near.isDistanceCulled(cam));
            if (group instanceof InstancedNode) {
                InstancedGeometry batch = ((InstancedNode) group).getInstanceBatch(near);
                assertFalse(far.isDistanceCulled(cam));
                assertFalse(batch.isDistanceCulled(cam));
                batch.updateInstances(cam);
                assertEquals(2, batch.getNumVisibleInstances());
                long revision = batch.getTransformUserInstanceData().getDataRevision();
                cam.setLocation(new Vector3f(100, 0, 0));
                assertTrue(group.isDistanceCulled(cam));
                assertTrue(batch.isDistanceCulled(cam));
                batch.updateInstances(cam);
                assertEquals(revision, batch.getTransformUserInstanceData().getDataRevision());
                group.setDistanceCull(0);
                assertFalse(batch.isDistanceCulled(cam));
                assertEquals(2, batch.getNumVisibleInstances());
            } else {
                assertTrue(far.isDistanceCulled(cam));
            }
        }
    }
}
