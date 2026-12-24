package com.jme3.scene.plugins.sdf;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class SdfGiTriangleBlocksTest {
    @Test
    public void compactDispatchIncludesLastPartialMask() {
        assertEquals(0, SdfGiTriangleBlocks.rasterGroups(0, true));
        assertEquals(1, SdfGiTriangleBlocks.rasterGroups(1, true));
        assertEquals(1, SdfGiTriangleBlocks.rasterGroups(8 * 64, true));
        assertEquals(2, SdfGiTriangleBlocks.rasterGroups(8 * 64 + 1, true));
        assertEquals(2048, SdfGiTriangleBlocks.rasterGroups(1 << 20, true));
    }

    @Test
    public void fullDispatchKeepsOneGroupPerBlock() {
        assertEquals(1, SdfGiTriangleBlocks.rasterGroups(64, false));
        assertEquals(2, SdfGiTriangleBlocks.rasterGroups(65, false));
        assertEquals(16384, SdfGiTriangleBlocks.rasterGroups(1 << 20, false));
    }
}
