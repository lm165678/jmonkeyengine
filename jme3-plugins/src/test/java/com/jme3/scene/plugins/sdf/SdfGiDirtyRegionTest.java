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
    void skipsPlacementsOnOppositeSidesOfTheRing() {
        var region = new SdfGiDirtyRegion();
        Vector3f low = new Vector3f(-200, -200, -200);
        Vector3f high = new Vector3f(200, 200, 200);
        var placement = new BoundingBox(new Vector3f(-8, 5, 6), 1, 1, 1);
        assertTrue(region.includeInterior(placement, low, high));
        placement.setCenter(new Vector3f(80, 5, 6));
        assertTrue(region.includeInterior(placement, low, high));
        assertFalse(region.clip(Vector3f.ZERO, 1, 1, 64, 1));
        assertFalse(region.clip(Vector3f.ZERO, 1, 1, 64, 4));
        assertTrue(region.clip(Vector3f.ZERO, 1, 1, 128, 1));
        assertEquals(new Vector3f(78, 3, 4), region.begin);
        assertEquals(new Vector3f(83, 8, 9), region.end);
        assertTrue(region.clip(new Vector3f(-32, 0, 0), 1, 1, 64, 1));
        assertEquals(new Vector3f(22, 3, 4), region.begin);
        assertEquals(new Vector3f(27, 8, 9), region.end);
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
    void recyclesOppositeRowsWithoutClearingTheMiddle() {
        var region = new SdfGiDirtyRegion();
        Vector3f low = new Vector3f(-10, -10, -10);
        Vector3f high = new Vector3f(150, 150, 150);
        for (int x : new int[]{7, 119}) {
            var box = new BoundingBox(new Vector3f(x, 4, x), 1, 1, 1);
            assertTrue(region.includeInterior(box, low, high));
        }
        assertTrue(region.clip(Vector3f.ZERO, 1, 1, 128, 1));
        assertEquals(5, region.begin.x);
        assertEquals(122, region.end.x);
        assertEquals(12, region.gap.x);
        assertEquals(116, region.gap.z);
        assertEquals(13 * 5 * 13, region.cells());

        // The visibility pass must preserve entire probe blocks.
        assertTrue(region.clip(Vector3f.ZERO, 1, 1, 128, 8));
        assertEquals(16, region.gap.y);
        assertEquals(112, region.gap.w);
        assertEquals(32 * 8 * 32, region.cells());

        // A wide moving object bridges the X gap but leaves Z unchanged.
        var bridge = new BoundingBox(new Vector3f(64, 4, 7), 60, 1, 1);
        assertTrue(region.includeInterior(bridge, low, high));
        assertTrue(region.clip(Vector3f.ZERO, 1, 1, 128, 8));
        assertEquals(128, region.width());
        assertEquals(32, region.depth());
        assertTrue(region.clip(Vector3f.ZERO, 1, 1, 64, 4));
        assertEquals(64, region.width());
        assertEquals(8, region.depth());
    }

    @Test
    void scrollAndEditCoverEachCellOnce() {
        var region = new SdfGiDirtyRegion();
        for (int x : new int[]{7, 119}) {
            region.include(new BoundingBox(new Vector3f(x, 4, x), 1, 1, 1));
        }
        for (int block : new int[]{1, 8}) {
            assertTrue(region.clip(Vector3f.ZERO, 1, 1, 128, block));
            region.retainOverlap(new Vector3f(16, 0, -16), 128);
            assertTrue(region.active);
            assertEquals(block == 1 ? 7 * 5 * 6 : 16 * 8 * 16, region.cells());
            assertTrue(region.intersects(new Vector3f(6, 3, 118), new Vector3f(8, 5, 120),
                    Vector3f.ZERO, 1, 1));
            assertFalse(region.intersects(new Vector3f(50, 3, 50), new Vector3f(60, 5, 60),
                    Vector3f.ZERO, 1, 1));
            region.retainOverlap(new Vector3f(0, -16, 0), 128);
            assertFalse(region.active);
        }
    }

    @Test
    void scrollCanAbsorbEntireEdit() {
        var region = new SdfGiDirtyRegion();
        region.include(new BoundingBox(new Vector3f(61, 3, 1), 1, 1, 1));
        for (Vector3f scroll : new Vector3f[]{new Vector3f(8, 0, 0), new Vector3f(0, 0, -8),
                new Vector3f(64, 0, 0)}) {
            assertTrue(region.clip(Vector3f.ZERO, 1, 1, 64, 4));
            region.retainOverlap(scroll, 64);
            assertFalse(region.active);
        }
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
