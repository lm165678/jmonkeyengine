/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import static org.lwjgl.vulkan.VK10.*;

/** Device-owned optional queue. No command pools or per-frame work until a pass opts in. */
final class VulkanComputeQueue {
    final int family;
    final VkQueue queue;

    VulkanComputeQueue(MemoryStack stack, VkDevice device, int graphics, int family) {
        this.family = family;
        var handle = stack.mallocPointer(1);
        vkGetDeviceQueue(device, family, family == graphics ? 1 : 0, handle);
        queue = new VkQueue(handle.get(0), device);
    }

    static int selectFamily(int graphics, VkQueueFamilyProperties.Buffer families) {
        // Prefer siblings so exclusive resources do not require ownership transfers.
        if (families.get(graphics).queueCount() > 1) {
            return graphics;
        }
        for (int i = 0; i < families.capacity(); i++) {
            VkQueueFamilyProperties candidate = families.get(i);
            if (i != graphics && candidate.queueCount() > 0
                    && (candidate.queueFlags() & VK_QUEUE_COMPUTE_BIT) != 0) {
                return i;
            }
        }
        return -1;
    }

    static VkDeviceQueueCreateInfo.Buffer requests(MemoryStack stack, int graphics, int compute) {
        boolean separateFamily = compute >= 0 && compute != graphics;
        VkDeviceQueueCreateInfo.Buffer queues = VkDeviceQueueCreateInfo.calloc(separateFamily ? 2 : 1, stack);
        queues.get(0).sType(VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO).queueFamilyIndex(graphics)
                .pQueuePriorities(compute == graphics ? stack.floats(1f, 1f) : stack.floats(1f));
        if (separateFamily) {
            queues.get(1).sType(VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO).queueFamilyIndex(compute)
                    .pQueuePriorities(stack.floats(1f));
        }
        return queues;
    }
}
