package com.jme3.post;

import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.scene.Node;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.junit.Test;

import static org.junit.Assert.*;

public class WorldSettingsVolumetricFogTest {
    @Test
    public void gridSurvivesSceneSaveAndRestore() throws IOException {
        Node root = new Node("Fog");
        WorldSettings world = new WorldSettings();
        root.addControl(world);
        // Default values are omitted from J3O, as in scenes saved before grid controls.
        WorldSettings defaults = roundTrip(root);
        assertEquals(0, defaults.getVolumetricFogGridPixelSize());
        assertEquals(48, defaults.getVolumetricFogGridSizeZ());
        world.setVolumetricFogGridPixelSize(8);
        world.setVolumetricFogGridSizeZ(65);
        WorldSettings saved = roundTrip(root);
        assertEquals(8, saved.getVolumetricFogGridPixelSize());
        assertEquals(65, saved.getVolumetricFogGridSizeZ());
        assertFalse(saved.isVolumetricFogEnabled());
    }

    @Test
    public void invalidGridLeavesPreviousSelectionIntact() {
        WorldSettings world = new WorldSettings();
        world.setVolumetricFogGridPixelSize(64);
        world.setVolumetricFogGridSizeZ(128);
        assertThrows(IllegalArgumentException.class, () -> world.setVolumetricFogGridPixelSize(-1));
        assertThrows(IllegalArgumentException.class, () -> world.setVolumetricFogGridPixelSize(65));
        assertThrows(IllegalArgumentException.class, () -> world.setVolumetricFogGridSizeZ(7));
        assertThrows(IllegalArgumentException.class, () -> world.setVolumetricFogGridSizeZ(129));
        assertEquals(64, world.getVolumetricFogGridPixelSize());
        assertEquals(128, world.getVolumetricFogGridSizeZ());
    }

    private static WorldSettings roundTrip(Node scene) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(scene, out);
        Node saved = (Node) new BinaryImporter().load(out.toByteArray());
        return saved.getControl(WorldSettings.class);
    }
}
