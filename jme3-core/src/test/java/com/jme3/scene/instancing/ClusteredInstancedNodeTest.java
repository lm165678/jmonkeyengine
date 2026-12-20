package com.jme3.scene.instancing;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.shader.VarType;
import java.io.ByteArrayOutputStream;
import org.junit.Test;
import static org.junit.Assert.*;

/** Conservative cluster visibility and stable instance slots across camera changes. */
public class ClusteredInstancedNodeTest {
    private ClusteredInstancedNode scene() {
        MaterialDef definition = new MaterialDef(null, "Cluster fixture");
        definition.addMaterialParam(VarType.Boolean, "UseInstancing", false);
        Material material = new Material(definition);
        material.setBoolean("UseInstancing", true);
        ClusteredInstancedNode node = new ClusteredInstancedNode("Rocks");
        Box mesh = new Box(.2f, .2f, .2f);
        for (int i = 0; i < 4096; i++) {
            Geometry source = new Geometry("Rock " + i, mesh);
            source.setMaterial(material);
            source.setLocalTranslation(i < 64 ? i % 8 - 3.5f : 100 + i % 64,
                    i < 64 ? i / 8 - 3.5f : i / 64, -20);
            node.attachChild(source);
        }
        node.instance();
        node.updateGeometricState();
        return node;
    }

    private Camera camera() {
        Camera camera = new Camera(256, 256);
        camera.setParallelProjection(true);
        camera.setFrustum(1, 100, -10, 10, 10, -10);
        camera.lookAtDirection(new Vector3f(0, 0, -1), Vector3f.UNIT_Y);
        camera.update();
        return camera;
    }

    private void assertVisible(ClusteredInstancedNode node, Camera camera) {
        Geometry first = (Geometry) node.getChild(0);
        InstancedGeometry group = node.getInstanceBatch(first);
        int expected = 0;
        for (var child : node.getChildren()) {
            if (child instanceof Geometry && !(child instanceof InstancedGeometry)) {
                camera.setPlaneState(0);
                if (camera.contains(child.getWorldBound()) != Camera.FrustumIntersect.Outside) {
                    expected++;
                }
            }
        }
        camera.setPlaneState(37);
        node.prepareInstances(group, camera);
        boolean submitted = group.checkCulling(camera);
        assertEquals("Candidate traversal must preserve the camera's mutable plane cache", 37, camera.getPlaneState());
        assertTrue("No visible source may be dropped", expected == 0 || submitted);
        assertEquals(group.getNumInstances(), group.getNumVisibleInstances());
    }

    @Test
    public void staticHierarchyMatchesSourcesAndDoesNotRebuildForCameraMovement() {
        ClusteredInstancedNode node = scene();
        Camera camera = camera();
        assertVisible(node, camera);
        assertTrue(node.getLastCandidateCount() < 512);
        assertEquals(1, node.getHierarchyRebuildCount());
        InstancedGeometry group = node.getInstanceBatch((Geometry) node.getChild(0));
        long revision = group.getTransformUserInstanceData().getDataRevision();
        camera.setLocation(new Vector3f(125, 25, 0));
        camera.update();
        assertVisible(node, camera);
        assertEquals(1, node.getHierarchyRebuildCount());
        camera.setLocation(new Vector3f(500, 0, 0));
        camera.update();
        assertFalse(group.checkCulling(camera));
        assertEquals(revision, group.getTransformUserInstanceData().getDataRevision());
        node.setCpuClusterCullingEnabled(false);
        assertVisible(node, camera);
        assertEquals(0, node.getLastClusterTestCount());
    }

    @Test
    public void transformsRemovalAndMaterialChangesInvalidateBounds() {
        ClusteredInstancedNode node = scene();
        Camera camera = camera();
        assertVisible(node, camera);
        Geometry source = (Geometry) node.getChild(100);
        source.setLocalTranslation(0, 0, -20);
        node.updateGeometricState();
        assertVisible(node, camera);
        assertEquals(1, node.getHierarchyRebuildCount());
        assertEquals(4096, node.getInstanceBatch(source).getNumVisibleInstances());
        source.removeFromParent();
        node.updateGeometricState();
        assertVisible(node, camera);
        node.setLeafCapacity(8);
        assertVisible(node, camera);
        assertEquals(3, node.getHierarchyRebuildCount());
    }

    @Test
    public void customPredicateAndNullPredicateKeepOriginalSemantics() {
        ClusteredInstancedNode node = scene();
        InstancedGeometry group = node.getInstanceBatch((Geometry) node.getChild(0));
        var previous = InstancedGeometry.getInstanceCullingFunction();
        try {
            InstancedGeometry.setInstanceCullingFunction((camera, geometry) -> false);
            node.prepareInstances(group, camera());
            assertEquals(4096, group.getNumVisibleInstances());
            assertEquals(0, node.getLastClusterTestCount());
            InstancedGeometry.setInstanceCullingFunction(null);
            node.prepareInstances(group, camera());
            assertEquals(4096, group.getNumVisibleInstances());
        } finally {
            InstancedGeometry.setInstanceCullingFunction(previous);
        }
    }

    @Test
    public void cloneDoesNotRetainTheOriginalHierarchyOrSources() {
        ClusteredInstancedNode original = scene();
        assertVisible(original, camera());
        ClusteredInstancedNode copy = (ClusteredInstancedNode) original.clone(false);
        assertEquals(0, copy.getHierarchyRebuildCount());
        ((Geometry) copy.getChild(0)).setLocalTranslation(300, 0, -20);
        copy.updateGeometricState();
        assertVisible(copy, camera());
        assertEquals(4096, copy.getInstanceBatch((Geometry) copy.getChild(0)).getNumVisibleInstances());
        assertVisible(original, camera());
        assertEquals(4096, original.getInstanceBatch((Geometry) original.getChild(0)).getNumVisibleInstances());
    }

    @Test
    public void binaryRoundTripKeepsConfigurationAndReconstructsPackets() throws Exception {
        DesktopAssetManager assets = new DesktopAssetManager(true);
        ClusteredInstancedNode original = new ClusteredInstancedNode("Saved clusters");
        Material material = new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setBoolean("UseInstancing", true);
        Geometry source = new Geometry("Saved source", new Box(.2f, .2f, .2f));
        source.setMaterial(material);
        source.setLocalTranslation(0, 0, -20);
        original.attachChild(source);
        original.setLeafCapacity(8);
        original.instance();
        original.updateGeometricState();
        assertVisible(original, camera());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(original, bytes);
        BinaryImporter importer = new BinaryImporter();
        importer.setAssetManager(assets);
        importer.setFailOnReadError(true);
        ClusteredInstancedNode restored = (ClusteredInstancedNode) importer.load(bytes.toByteArray());
        restored.updateGeometricState();
        assertEquals(8, restored.getLeafCapacity());
        assertEquals(0, restored.getHierarchyRebuildCount());
        assertVisible(restored, camera());
        assertEquals(1, restored.getHierarchyRebuildCount());
    }
}
