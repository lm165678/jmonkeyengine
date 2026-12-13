/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.*;

class VulkanMemoryTypesTest {
    @Test
    void hostWritesPreferDeviceLocalStorageWithoutLosingCoherency() {
        int host = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        int local = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
        int[] flags = {host, local, host | local, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | local};
        assertEquals(2, VulkanMemoryTypes.select(15, flags, host, local));
        assertEquals(0, VulkanMemoryTypes.select(11, flags, host, local));
        assertEquals(-1, VulkanMemoryTypes.select(10, flags, host, local));
        assertEquals(0, VulkanMemoryTypes.select(15, flags, host, 0));
    }

    @Test
    void exhaustedOrIncompatibleHeapsAreExcludedIncludingType31() {
        int[] flags = new int[32];
        flags[0] = 2;
        flags[31] = 3;
        assertEquals(31, VulkanMemoryTypes.select(-1, flags, 2, 1));
        assertEquals(0, VulkanMemoryTypes.select(Integer.MAX_VALUE, flags, 2, 1));
        assertEquals(-1, VulkanMemoryTypes.select(0, flags, 2, 1));
    }
}
