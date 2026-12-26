package com.jme3.scene.instancing;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.material.Material;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.scene.RayFluxMode;
import com.jme3.scene.shape.Box;
import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public class FastInstancedNodeTest {
    private final DesktopAssetManager assets = new DesktopAssetManager(true);

    private FastInstancedNode layer() {
        return new FastInstancedNode("Grass", new Box(.1f, .1f, .1f),
                new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md"));
    }

    private Transform at(float x, float z) {
        return new Transform(new Vector3f(x, 0, z));
    }

    @Test
    public void rayCandidatesRespectTransformsHolesLimitsAndDirtyPages() {
        FastInstancedNode layer = layer();
        layer.setLocalTranslation(2, 0, 0);
        layer.setLocalScale(2f);
        int near = layer.addInstance(at(-1, -2));
        int other = layer.addInstance(at(10, -2));
        int far = layer.addInstance(at(-1, -15));
        layer.setDistanceCull(12);
        layer.updateGeometricState();
        var ray = new com.jme3.math.Ray(new Vector3f(), new Vector3f(0, 0, -1));
        var ids = new java.util.ArrayList<Integer>();
        layer.forEachInstanceAlongRay(ray, Vector3f.ZERO, ids::add);
        assertEquals(java.util.List.of(near), ids);
        layer.removeInstance(near);
        layer.setInstanceTransform(other, at(-1, -3));
        ids.clear();
        layer.forEachInstanceAlongRay(ray, Vector3f.ZERO, ids::add);
        assertEquals(java.util.List.of(other), ids);
        layer.setDistanceCull(0);
        layer.setCellSize(4);
        ray.setLimit(3);
        ids.clear();
        layer.forEachInstanceAlongRay(ray, Vector3f.ZERO, ids::add);
        assertTrue(ids.isEmpty());
        ray.setLimit(50);
        layer.updateGeometricState();
        layer.forEachInstanceAlongRay(ray, Vector3f.ZERO, ids::add);
        assertEquals(java.util.Set.of(other, far), new java.util.HashSet<>(ids));
    }

    @Test
    public void regridPreservesIdsAndRefreshesAllPages() {
        FastInstancedNode layer = layer();
        layer.setLocalTranslation(new Vector3f(20, 4, 5));
        layer.setLocalScale(2);
        for (int i = 0; i < 200; i++) {
            layer.addInstance(at(i * .125f, 0));
        }
        layer.updateGeometricState();
        var ids = new java.util.ArrayList<Integer>();
        var center = new Vector3f(22, 30, 5);
        layer.forEachInstanceInCylinder(center, .13f, Vector3f.ZERO, ids::add);
        assertEquals(java.util.List.of(8), ids);
        layer.removeInstance(3);
        layer.removeInstance(181);
        layer.setInstanceTransform(8, at(-30, 0));
        ids.clear();
        layer.forEachInstanceInCylinder(new Vector3f(-38, 0, 5), .1f, Vector3f.UNIT_X, ids::add);
        assertEquals(java.util.List.of(8), ids);
        var batch = (FastInstancedNode.Batch) layer.getChild(0);
        batch.updateInstances(null);
        long revision = batch.revision();
        layer.setCellSize(16);
        assertEquals(revision, batch.revision());
        layer.setCellSize(4);
        assertEquals(8, layer.getCellCount());
        assertEquals(198, layer.getInstanceCount());
        for (int i = 0; i < batch.pageCount(); i++) {
            assertTrue(batch.pageRevision(i) > revision);
        }
        assertEquals(at(-30, 0), layer.getInstanceTransform(8, null));
        assertEquals(181, layer.addInstance(at(1, 0)));
        assertEquals(3, layer.addInstance(at(-2, 4)));
        layer.updateGeometricState();
        batch.updateInstances(null);
        assertEquals(200, batch.getNumVisibleInstances());
        ids.clear();
        layer.forEachInstanceInCylinder(center, .13f, Vector3f.ZERO, ids::add);
        assertEquals(java.util.List.of(181), ids);
        assertThrows(IllegalArgumentException.class, () -> layer.setCellSize(Float.NaN));
        assertEquals(4f, layer.getCellSize(), 0);
    }

    @Test
    public void preservesSlotsAndFreeOrderAcrossSaveAndClone() throws Exception {
        FastInstancedNode layer = layer();
        layer.setDistanceCull(32);
        for (int i = 0; i < 150; i++) {
            assertEquals(i, layer.addInstance(at(-.01f, -2)));
        }
        assertEquals(1, layer.getCellCount());
        assertEquals(1, layer.getQuantity());
        assertEquals(3, ((FastInstancedNode.Batch) layer.getChild(0)).pageCount());
        layer.removeInstance(0);
        layer.removeInstance(80);
        layer.setInstanceTransform(64, at(19, 45));
        layer.updateGeometricState();
        assertEquals(2, layer.getCellCount());
        assertEquals(148, layer.getInstanceCount());
        assertFalse(layer.hasInstance(80));
        assertThrows(IllegalArgumentException.class, () -> layer.removeInstance(80));
        assertThrows(IllegalArgumentException.class, () -> layer.addInstance(at(Float.NaN, 0)));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(layer, bytes);
        BinaryImporter importer = new BinaryImporter();
        importer.setAssetManager(assets);
        importer.setFailOnReadError(true);
        FastInstancedNode restored = (FastInstancedNode) importer.load(bytes.toByteArray());
        FastInstancedNode clone = (FastInstancedNode) layer.clone();
        for (FastInstancedNode copy : new FastInstancedNode[]{restored, clone}) {
            assertEquals(RayFluxMode.Disabled, copy.getRayFluxMode());
            assertEquals(32f, copy.getDistanceCull(), 0f);
            assertEquals(150, copy.getSlotCount());
            assertEquals(at(19, 45), copy.getInstanceTransform(64, null));
            assertEquals(80, copy.addInstance(at(4, 3)));
            assertEquals(0, copy.addInstance(at(6, 7)));
            copy.setInstanceTransform(64, at(-20, 2));
            copy.updateGeometricState();
            assertTrue(copy.getWorldBound().contains(new Vector3f(-20, 0, 2)));
        }
        assertFalse(layer.hasInstance(0));
        assertEquals(at(19, 45), layer.getInstanceTransform(64, null));
    }

    @Test
    public void cameraCullsWholeCellsEvenWithMixedDistancesAndMultiplePages() {
        FastInstancedNode layer = layer();
        layer.setDistanceCull(6);
        for (int i = 0; i < 65; i++) {
            layer.addInstance(at(0, -14));
        }
        layer.addInstance(at(0, -4));
        layer.addInstance(at(0, 6));
        layer.addInstance(at(0, -20));
        layer.updateGeometricState();
        FastInstancedNode.Batch batch = (FastInstancedNode.Batch) layer.getChild(0);
        Camera camera = new Camera(640, 360);
        camera.setFrustumPerspective(60, 16f / 9f, .1f, 100);
        camera.lookAtDirection(new Vector3f(0, 0, -1), Vector3f.UNIT_Y);
        camera.setPlaneState(3);
        batch.updateInstances(camera);
        assertEquals(66, batch.getNumVisibleInstances());
        assertEquals(3, camera.getPlaneState());
        layer.removeInstance(65);
        layer.updateGeometricState();
        batch.updateInstances(camera);
        assertEquals(0, batch.getNumVisibleInstances());
        layer.setDistanceCull(0);
        batch.updateInstances(camera);
        assertEquals(66, batch.getNumVisibleInstances());
        layer.move(90, 0, 0);
        layer.updateGeometricState();
        batch.updateInstances(camera);
        assertEquals(0, batch.getNumVisibleInstances());
    }

    @Test
    public void randomEditsKeepTheOtherTransformsAndRecyclePages() {
        FastInstancedNode layer = layer();
        Random random = new Random(724);
        HashMap<Integer, Transform> expected = new HashMap<>();
        ArrayDeque<Integer> free = new ArrayDeque<>();
        int next = 0;
        for (int n = 0; n < 8000; n++) {
            int id = random.nextInt(Math.max(1, next));
            Transform transform = at(random.nextInt(64) - 32, random.nextInt(64) - 32);
            if (expected.containsKey(id) && random.nextBoolean()) {
                layer.removeInstance(id);
                free.push(id);
                expected.remove(id);
            } else if (expected.containsKey(id)) {
                layer.setInstanceTransform(id, transform);
                expected.put(id, transform);
            } else {
                int target = free.isEmpty() ? next++ : free.pop();
                assertEquals(target, layer.addInstance(transform));
                expected.put(target, transform);
            }
        }
        for (int id : expected.keySet()) {
            assertEquals(expected.get(id), layer.getInstanceTransform(id, null));
            layer.removeInstance(id);
        }
        assertEquals(0, layer.getCellCount());
        assertEquals(0, layer.getInstanceCount());
        FastInstancedNode.Batch batch = (FastInstancedNode.Batch) layer.getChild(0);
        int pages = batch.pageCount();
        for (int i = 0; i < 1000; i++) {
            int id = layer.addInstance(at(i * 20, 0));
            layer.removeInstance(id);
        }
        assertEquals(pages, batch.pageCount());
    }
}
