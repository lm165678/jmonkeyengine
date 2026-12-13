/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanParameterReuseTest {
    @Test
    void continuousChangesUseSharedStagingAndStableProbesRestoreSourceStaging() {
        VulkanParameterReuse reuse = new VulkanParameterReuse(0);
        assertFalse(reuse.useShared(0));
        reuse.observe(1, 0);
        assertFalse(reuse.useShared(1));
        reuse.observe(1, 1);
        assertTrue(reuse.useShared(2));
        assertTrue(reuse.useShared(15));
        assertFalse(reuse.useShared(16));
        reuse.observe(0, 16);
        assertFalse(reuse.useShared(17));
    }

    @Test
    void sourceProbesAreStaggeredAndNeverMoreThanSixteenFramesApart() {
        boolean[] visited = new boolean[16];
        for (int phase = 0; phase < 16; phase++) {
            VulkanParameterReuse reuse = new VulkanParameterReuse(phase);
            reuse.observe(1, 40);
            reuse.observe(1, 41);
            int probe = 42;
            while (reuse.useShared(probe)) {
                probe++;
                assertTrue(probe <= 57);
            }
            assertFalse(visited[probe & 15]);
            visited[probe & 15] = true;
        }
    }
}
