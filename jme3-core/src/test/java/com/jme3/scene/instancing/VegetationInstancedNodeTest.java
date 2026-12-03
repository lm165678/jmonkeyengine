package com.jme3.scene.instancing;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.material.Material;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.vegetation.VegetationInstancedNode;
import com.jme3.scene.vegetation.VegetationType;
import com.jme3.scene.shape.Box;
import java.io.ByteArrayOutputStream;
import org.junit.Test;
import static org.junit.Assert.*;

public class VegetationInstancedNodeTest {
    private final DesktopAssetManager assets = new DesktopAssetManager(true);

    private Geometry plant() {
        Geometry plant = new Geometry("Plant", new Box(1, 2, 1));
        Material material = new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setBoolean("UseInstancing", true);
        plant.setMaterial(material);
        return plant;
    }

    private VegetationInstancedNode collection() {
        return new VegetationInstancedNode(VegetationType.defaults("Grass", "Models/Grass.j3o"),
                "Vegetation/Grass.j3v", -1, 2, 128);
    }

    @Test
    public void localCollectionsKeepDistinctIdentitiesAndExactRemoval() {
        VegetationInstancedNode first = collection();
        VegetationInstancedNode second = new VegetationInstancedNode(first.getType(), first.getTypeAsset(), 0, 2, 128);
        assertNotEquals(first.getCollectionId(), second.getCollectionId());
        Geometry source = plant();
        first.addInstance(source, "one");
        assertSame(source, first.findInstance("one"));
        assertNotNull(first.getInstanceBatch(source));
        assertEquals(1, first.getPlacementCount());
        try {
            first.addInstance(plant(), "one");
            fail("Duplicated placement ID accepted");
        } catch (IllegalArgumentException expected) {
            assertEquals(1, first.getPlacementCount());
        }
        assertSame(source, first.removeInstance("one"));
        assertFalse(source.isGrouped());
        assertEquals(0, first.getPlacementCount());
        first.addInstance(source, "one");
        assertSame(source, first.findInstance("one"));
    }

    @Test
    public void rejectedSourcesDoNotStealOrMutateObjects() {
        VegetationInstancedNode node = collection();
        Geometry source = plant();
        source.getMaterial().setBoolean("UseInstancing", false);
        try {
            node.addInstance(source, "invalid");
            fail("Unsupported material accepted");
        } catch (IllegalArgumentException expected) {
            assertNull(source.getParent());
            assertNull(source.getUserData(VegetationInstancedNode.INSTANCE_ID));
            assertEquals(0, node.getPlacementCount());
        }
        Node owner = new Node();
        source.getMaterial().setBoolean("UseInstancing", true);
        owner.attachChild(source);
        try {
            node.addInstance(source, "owned");
            fail("Owned placement moved implicitly");
        } catch (IllegalArgumentException expected) {
            assertSame(owner, source.getParent());
        }
    }

    @Test
    public void snapshotsPreserveIdsWhileDeliberateDuplicatesGetANewNamespace() {
        VegetationInstancedNode node = collection();
        node.addInstance(plant(), "one");
        VegetationInstancedNode copy = (VegetationInstancedNode) node.clone(false);
        assertEquals(node.getCollectionId(), copy.getCollectionId());
        assertNotSame(node.findInstance("one"), copy.findInstance("one"));
        copy.regenerateIdentity();
        assertNotEquals(node.getCollectionId(), copy.getCollectionId());
        assertNull(copy.findInstance("one"));
        assertNotNull(node.findInstance("one"));
    }

    @Test
    public void binaryRoundTripPreservesTypePlacementAndPacketOwnership() throws Exception {
        VegetationInstancedNode node = collection();
        VegetationType revised = node.getType().withSettings(.5f, 2, .7f, 1.5f, 5, 35, -10, 500, true, false, true, "roof");
        node.setType(revised);
        node.addInstance(plant(), "saved");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(node, bytes);
        BinaryImporter importer = new BinaryImporter();
        importer.setAssetManager(assets);
        importer.setFailOnReadError(true);
        VegetationInstancedNode copy = (VegetationInstancedNode) importer.load(bytes.toByteArray());
        assertEquals(node.getCollectionId(), copy.getCollectionId());
        assertEquals(revised.getId(), copy.getType().getId());
        assertEquals("roof", copy.getType().getSurfaceTag());
        assertEquals(-1, copy.getCellX());
        assertEquals(2, copy.getCellZ());
        assertEquals(1, copy.getPlacementCount());
        assertNotNull(copy.getInstanceBatch((Geometry) copy.findInstance("saved")));
        assertTrue(copy.findInstance("saved").getParent() == copy);
        assertEquals(0, copy.getHierarchyRebuildCount());
    }

    @Test
    public void invalidTypeSettingsFailBeforeReplacingTheConfiguration() {
        VegetationType type = collection().getType();
        try {
            type.withSettings(.1f, 1, 2, 1, 0, 45, 0, 1, true, true, true, "");
            fail("Inverted scale range accepted");
        } catch (IllegalArgumentException expected) {
            assertEquals(.8f, type.getMinimumScale(), 0);
        }
    }

    @Test
    public void emptyAndCustomBlendPrototypesAreRejectedBeforeInstalling() {
        VegetationInstancedNode node = collection();
        for (SpatialInvalidity invalidity : SpatialInvalidity.values()) {
            com.jme3.scene.Spatial source;
            if (invalidity == SpatialInvalidity.EMPTY) {
                source = new Node("Empty model");
            } else {
                Geometry geometry = plant();
                geometry.getMaterial().getAdditionalRenderState().setBlendMode(com.jme3.material.RenderState.BlendMode.Additive);
                source = geometry;
            }
            try {
                node.addInstance(source, "invalid");
                fail("Invalid prototype installed: " + invalidity);
            } catch (IllegalArgumentException expected) {
                assertNull(source.getParent());
                assertEquals(0, node.getPlacementCount());
            }
        }
    }

    private enum SpatialInvalidity { EMPTY, BLENDED }
}
