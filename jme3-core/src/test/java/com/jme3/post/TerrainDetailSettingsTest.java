package com.jme3.post;

import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Node;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import org.junit.Test;
import static org.junit.Assert.*;

public class TerrainDetailSettingsTest {
    @Test
    public void defaultsAndRoundTripPreservePolicy() throws Exception {
        WorldSettings world = new WorldSettings();
        assertFalse(world.isTerrainDetailPreservationEnabled());
        assertEquals(1f, world.getTerrainDetailTileScale(), 0f);
        assertEquals(.55f, world.getTerrainDetailRoughnessFloor(), 0f);
        world.setTerrainDetailSettings(true, .5f, .65f);
        Node node = new Node("Scene");
        node.addControl(world);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(node, bytes);
        Node loaded = (Node) BinaryImporter.getInstance().load(new ByteArrayInputStream(bytes.toByteArray()));
        WorldSettings restored = loaded.getControl(WorldSettings.class);
        assertTrue(restored.isTerrainDetailPreservationEnabled());
        assertEquals(.5f, restored.getTerrainDetailTileScale(), 0f);
        assertEquals(.65f, restored.getTerrainDetailRoughnessFloor(), 0f);
        restored.setTerrainDetailSettings(false, .5f, .65f);
        assertFalse(restored.isTerrainDetailPreservationEnabled());
        assertEquals(.5f, restored.getTerrainDetailTileScale(), 0f);
    }

    @Test
    public void invalidSettingsDoNotPartiallyMutatePolicy() {
        WorldSettings world = new WorldSettings();
        for (float scale : new float[]{0f, Float.NaN, Float.POSITIVE_INFINITY, 21f}) {
            try {
                world.setTerrainDetailSettings(true, scale, .6f);
                fail("Invalid scale accepted");
            } catch (IllegalArgumentException expected) {
                assertFalse(world.isTerrainDetailPreservationEnabled());
                assertEquals(1f, world.getTerrainDetailTileScale(), 0f);
            }
        }
        try {
            world.setTerrainDetailSettings(true, .5f, Float.NaN);
            fail("Invalid floor accepted");
        } catch (IllegalArgumentException expected) {
            assertFalse(world.isTerrainDetailPreservationEnabled());
        }
    }

    @Test
    public void viewportsKeepIndependentOverridesAndCanRestoreMaterialPolicy() {
        ViewPort first = new ViewPort("Scene", new Camera(64, 64));
        ViewPort second = new ViewPort("Capture", new Camera(64, 64));
        assertNull(first.getTerrainDetailOverride());
        first.setTerrainDetailSettings(Boolean.TRUE, .5f, .6f);
        assertEquals(Boolean.TRUE, first.getTerrainDetailOverride());
        assertNull(second.getTerrainDetailOverride());
        first.setTerrainDetailSettings(Boolean.FALSE, .5f, .6f);
        assertEquals(Boolean.FALSE, first.getTerrainDetailOverride());
        first.setTerrainDetailSettings(null, 1f, 0f);
        assertNull(first.getTerrainDetailOverride());
    }
}
