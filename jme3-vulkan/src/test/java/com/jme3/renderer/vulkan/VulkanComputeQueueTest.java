/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.*;

class VulkanComputeQueueTest {
    @Test
    void queueSelectionAndDeviceRequests() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var families = VkQueueFamilyProperties.calloc(3, stack);
            family(families.get(0), VK_QUEUE_TRANSFER_BIT, 1);
            family(families.get(1), VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT, 1);
            int selected = VulkanComputeQueue.selectFamily(1, families);
            assertEquals(-1, selected);
            var single = VulkanComputeQueue.requests(stack, 1, selected);
            assertEquals(1, single.remaining());
            assertEquals(1, single.get(0).queueCount());
            assertEquals(1, single.get(0).queueFamilyIndex());

            family(families.get(2), VK_QUEUE_COMPUTE_BIT, 1);
            selected = VulkanComputeQueue.selectFamily(1, families);
            assertEquals(2, selected);
            var separate = VulkanComputeQueue.requests(stack, 1, selected);
            assertEquals(2, separate.remaining());
            assertEquals(1, separate.get(0).queueFamilyIndex());
            assertEquals(2, separate.get(1).queueFamilyIndex());
            assertEquals(1, separate.get(1).queueCount());

            family(families.get(1), VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT, 2);
            selected = VulkanComputeQueue.selectFamily(1, families);
            assertEquals(1, selected);
            var siblings = VulkanComputeQueue.requests(stack, 1, selected);
            assertEquals(1, siblings.remaining());
            assertEquals(2, siblings.get(0).queueCount());
        }
    }

    private static void family(VkQueueFamilyProperties family, int flags, int count) {
        // Driver output structs have no Java setters.
        MemoryUtil.memPutInt(family.address() + VkQueueFamilyProperties.QUEUEFLAGS, flags);
        MemoryUtil.memPutInt(family.address() + VkQueueFamilyProperties.QUEUECOUNT, count);
    }
}
