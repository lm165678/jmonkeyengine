package com.jme3.scene.plugins.sdf;

import com.jme3.bounding.BoundingBox;
import com.jme3.math.Vector3f;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SdfGiDirtyRegionTest {
    @Test
    void fastReconstructionPreservesLegacyResolution() {
        SDFGISettings defaults = new SDFGISettings();
        assertFalse(defaults.isFastReconstruction());
        Properties values = new Properties();
        values.setProperty("sdfgi.fastReconstruction", "true");
        SDFGISettings fast = defaults.withOverrides(values);
        assertTrue(fast.isFastReconstruction());
        assertFalse(fast.isHalfResolution());
        fast.setHalfResolution(true);
        new SDFGISettings(fast).writeTo(values);
        SDFGISettings restored = SDFGISettings.fromProperties(values);
        assertTrue(restored.isFastReconstruction());
        restored.setFastReconstruction(false);
        assertTrue(restored.isHalfResolution());
        assertFalse(defaults.isFastReconstruction());
        values.setProperty("sdfgi.fastReconstruction", "invalid");
        assertThrows(IllegalArgumentException.class, () -> defaults.withOverrides(values));
    }

    @Test
    void includesOldAndNewPlacementAndAlignsVisibility() {
        var region = new SdfGiDirtyRegion();
        Vector3f low = new Vector3f(-10, -10, -10);
        Vector3f high = new Vector3f(30, 30, 30);
        assertTrue(region.includeInterior(new BoundingBox(new Vector3f(2, 5, 6), 1, 1, 1), low, high));
        assertTrue(region.includeInterior(new BoundingBox(new Vector3f(17, 5, 6), 1, 1, 1), low, high));
        assertTrue(region.clip(Vector3f.ZERO, 1, 1, 64, 1));
        assertEquals(new Vector3f(0, 3, 4), region.begin);
        assertEquals(new Vector3f(20, 8, 9), region.end);
        assertEquals(500, region.cells());
        assertTrue(region.clip(Vector3f.ZERO, 1, 0.5f, 128, 8));
        assertEquals(Vector3f.ZERO, region.begin);
        assertEquals(new Vector3f(24, 16, 16), region.end);
        assertFalse(region.clip(high, 1, 1, 64, 1));
        region.reset();
        assertFalse(region.clip(Vector3f.ZERO, 1, 1, 64, 1));
        assertFalse(region.includeInterior(new BoundingBox(new Vector3f(29, 0, 0), 1, 1, 1), low, high));
    }

    @Test
    void preferenceIsExplicitAndRestorable() {
        var options = SDFGISettings.fromProperties(new Properties());
        assertTrue(options.isIncrementalTransforms());
        var values = new Properties();
        new SDFGISettings(options).writeTo(values);
        assertTrue(SDFGISettings.fromProperties(values).isIncrementalTransforms());
        values.setProperty("sdfgi.incrementalTransforms", "false");
        assertFalse(options.withOverrides(values).isIncrementalTransforms());
        assertTrue(options.isIncrementalTransforms());
    }
}
