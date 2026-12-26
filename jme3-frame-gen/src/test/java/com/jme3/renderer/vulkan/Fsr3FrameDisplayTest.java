/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkImageCreateInfo;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.VK_IMAGE_CREATE_EXTENDED_USAGE_BIT;

class Fsr3FrameDisplayTest {
    @Test
    void hardwareSrgbAllowsUnormStorageViewsOnlyForGeneratedImages() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo scene = Fsr3FrameDisplay.imageInfo(stack, 1280, 720, VK_FORMAT_R8G8B8A8_SRGB, false);
            assertEquals(VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT, scene.flags());
            assertEquals(VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                    | VK_IMAGE_USAGE_TRANSFER_SRC_BIT, scene.usage());
            VkImageCreateInfo result = Fsr3FrameDisplay.imageInfo(stack, 1280, 720, VK_FORMAT_R8G8B8A8_SRGB, true);
            assertEquals(VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT | VK_IMAGE_CREATE_EXTENDED_USAGE_BIT, result.flags());
            assertEquals(scene.usage() | VK_IMAGE_USAGE_STORAGE_BIT, result.usage());
            assertEquals(VK_FORMAT_R8G8B8A8_SRGB, result.format());
        }
    }

    @Test
    void encodedUnormOutputPreservesNativeExtentAndNeedsNoMutableFormat() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo result = Fsr3FrameDisplay.imageInfo(stack, 1271, 719, VK_FORMAT_R8G8B8A8_UNORM, true);
            assertEquals(0, result.flags());
            assertEquals(VK_FORMAT_R8G8B8A8_UNORM, result.format());
            assertEquals(1271, result.extent().width());
            assertEquals(719, result.extent().height());
            assertEquals(1, result.extent().depth());
            assertEquals(VK_SAMPLE_COUNT_1_BIT, result.samples());
            assertNotEquals(0, result.usage() & VK_IMAGE_USAGE_STORAGE_BIT);
        }
    }
}
