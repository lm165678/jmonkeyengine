/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.*;

class VulkanMemoryTypesTest {
    @Test
    void transferDestinationsTryBothLocalTypesBeforeSystemMemory() {
        int host = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        int local = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
        int[] flags = {host, local, host | local};
        int[] consumers = {VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, VK_BUFFER_USAGE_INDEX_BUFFER_BIT,
            VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT};
        for (int consumer : consumers) {
            int usage = consumer | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
            int compatible = 7;
            int mapped = VulkanMemoryTypes.selectBuffer(compatible, flags, usage, true);
            assertEquals(2, mapped);
            assertTrue(VulkanMemoryTypes.canWriteDirectly(flags[mapped]));
            compatible &= ~(1 << mapped);
            int staged = VulkanMemoryTypes.selectBuffer(compatible, flags, usage, true);
            assertEquals(1, staged);
            assertFalse(VulkanMemoryTypes.canWriteDirectly(flags[staged]));
            compatible &= ~(1 << staged);
            assertEquals(0, VulkanMemoryTypes.selectBuffer(compatible, flags, usage, true));
            assertEquals(-1, VulkanMemoryTypes.selectBuffer(0, flags, usage, true));
        }
    }

    @Test
    void activePassAndCpuBuffersRequireCoherentMapping() {
        int host = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        int local = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
        int[] flags = {local, host};
        int vertex = VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;
        int upload = VK_BUFFER_USAGE_TRANSFER_SRC_BIT;
        int readback = VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        assertEquals(1, VulkanMemoryTypes.selectBuffer(3, flags, vertex | readback, false));
        assertEquals(-1, VulkanMemoryTypes.selectBuffer(1, flags, vertex | readback, false));
        for (int usage : new int[]{vertex, upload, readback, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT}) {
            assertEquals(1, VulkanMemoryTypes.selectBuffer(3, flags, usage, true));
            assertEquals(-1, VulkanMemoryTypes.selectBuffer(1, flags, usage, true));
        }
    }

    @Test
    void nonCoherentLocalStorageNeedsATransferEvenWhenVisible() {
        int[] flags = {VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT | VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT};
        int usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        assertFalse(VulkanMemoryTypes.canWriteDirectly(flags[0]));
        assertEquals(0, VulkanMemoryTypes.selectBuffer(1, flags, usage, true));
        assertEquals(-1, VulkanMemoryTypes.selectBuffer(1, flags, usage, false));
    }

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
