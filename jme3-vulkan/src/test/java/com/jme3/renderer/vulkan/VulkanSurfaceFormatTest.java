/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.rgi.RGIPresent.ColorEncoding;
import com.jme3.renderer.vulkan.VulkanSurfaceFormat.Request;
import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.EXTSwapchainColorspace.VK_COLOR_SPACE_EXTENDED_SRGB_LINEAR_EXT;
import static org.lwjgl.vulkan.KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
import static org.lwjgl.vulkan.VK10.*;

class VulkanSurfaceFormatTest {
    private static final int BOTH = VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_BLIT_DST_BIT;
    private static final int SDR = VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
    private static final int HDR = VK_COLOR_SPACE_EXTENDED_SRGB_LINEAR_EXT;
    private static final int FP16 = VK_FORMAT_R16G16B16A16_SFLOAT;

    private static VkSurfaceFormatKHR.Buffer formats(int... pairs) {
        VkSurfaceFormatKHR.Buffer formats = VkSurfaceFormatKHR.calloc(pairs.length / 2);
        for (int i = 0; i < pairs.length; i += 2) {
            VkSurfaceFormatKHR pair = formats.get(i / 2);
            org.lwjgl.system.MemoryUtil.memPutInt(pair.address() + VkSurfaceFormatKHR.FORMAT, pairs[i]);
            org.lwjgl.system.MemoryUtil.memPutInt(pair.address() + VkSurfaceFormatKHR.COLORSPACE, pairs[i + 1]);
        }
        return formats;
    }

    @Test
    void fifoWindowRequestsTwoImagesWithinSurfaceLimits() {
        assertEquals(2, VulkanSwapchain.requestedImageCount(true, false, 1, 0));
        assertEquals(2, VulkanSwapchain.requestedImageCount(true, false, 2, 3));
        assertEquals(3, VulkanSwapchain.requestedImageCount(true, false, 3, 0));
        assertEquals(1, VulkanSwapchain.requestedImageCount(true, false, 1, 1));
        assertEquals(3, VulkanSwapchain.requestedImageCount(false, false, 2, 0));
        assertEquals(3, VulkanSwapchain.requestedImageCount(true, true, 2, 0));
        assertEquals(2, VulkanSwapchain.requestedImageCount(false, true, 1, 2));
    }

    @Test
    void fenceAcquiredImageOnlySignalsThePresentationSemaphore() {
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkSubmitInfo submit = VulkanSwapchain.transferSubmit(stack, VK_NULL_HANDLE, 11L, 13L);
            assertEquals(0, submit.waitSemaphoreCount());
            assertNull(submit.pWaitSemaphores());
            assertNull(submit.pWaitDstStageMask());
            assertEquals(11L, submit.pCommandBuffers().get(0));
            assertEquals(13L, submit.pSignalSemaphores().get(0));
        }
    }

    @Test
    void presentSubmissionConsumesTheAcquiredImageSemaphore() {
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkSubmitInfo submit = VulkanSwapchain.transferSubmit(stack, 7L, 11L, 13L);
            assertEquals(1, submit.waitSemaphoreCount());
            assertEquals(7L, submit.pWaitSemaphores().get(0));
            assertEquals(VK_PIPELINE_STAGE_TRANSFER_BIT, submit.pWaitDstStageMask().get(0));
            assertEquals(11L, submit.pCommandBuffers().get(0));
            assertEquals(13L, submit.pSignalSemaphores().get(0));
        }
    }

    @Test
    void gammaOffBypassesBothTransfers() {
        assertEquals(Request.LINEAR, Request.forDisplay(false, false, true));
        try (VkSurfaceFormatKHR.Buffer available = formats(FP16, HDR,
                VK_FORMAT_R8G8B8A8_SRGB, SDR, VK_FORMAT_B8G8R8A8_UNORM, SDR)) {
            VulkanSurfaceFormat selected = VulkanSurfaceFormat.select(Request.LINEAR, true, available, f -> BOTH);
            assertEquals(ColorEncoding.LINEAR, selected.encoding);
            assertEquals(VK_FORMAT_B8G8R8A8_UNORM, selected.format);
        }
    }

    @Test
    void switchesBetweenSingleEncodingPaths() {
        try (VkSurfaceFormatKHR.Buffer available = formats(VK_FORMAT_B8G8R8A8_UNORM, SDR,
                VK_FORMAT_R8G8B8A8_SRGB, SDR, FP16, HDR)) {
            VulkanSurfaceFormat shader = VulkanSurfaceFormat.select(Request.forDisplay(true, true, false),
                    true, available, f -> BOTH);
            VulkanSurfaceFormat hardware = VulkanSurfaceFormat.select(Request.forDisplay(true, false, false),
                    true, available, f -> BOTH);
            assertFalse(shader.hardwareSrgb);
            assertEquals(VK_FORMAT_B8G8R8A8_UNORM, shader.format);
            assertTrue(hardware.hardwareSrgb);
            assertEquals(VK_FORMAT_R8G8B8A8_SRGB, hardware.format);
            assertEquals(ColorEncoding.SRGB, hardware.encoding);
            assertEquals(ColorEncoding.SRGB, shader.encoding);
        }
    }

    @Test
    void hdrRequiresExtensionAndBlitSupportAndRestoresPreferredSdr() {
        try (VkSurfaceFormatKHR.Buffer available = formats(VK_FORMAT_R8G8B8A8_UNORM, SDR,
                VK_FORMAT_B8G8R8A8_SRGB, SDR, FP16, HDR)) {
            for (boolean shader : new boolean[]{true, false}) {
                Request request = Request.forDisplay(true, shader, true);
                VulkanSurfaceFormat selected = VulkanSurfaceFormat.select(request, true, available, f -> BOTH);
                assertEquals(FP16, selected.format);
                assertEquals(HDR, selected.colorSpace);
                assertEquals(ColorEncoding.SCRGB, selected.encoding);
                assertFalse(selected.hardwareSrgb);
                assertEquals(!shader, VulkanSurfaceFormat.select(request, false, available, f -> BOTH).hardwareSrgb);
                assertEquals(!shader, VulkanSurfaceFormat.select(request, true, available,
                        f -> f == FP16 ? VK_FORMAT_FEATURE_BLIT_SRC_BIT : BOTH).hardwareSrgb);
                assertFalse(VulkanSurfaceFormat.select(request, true, available,
                        f -> f == FP16 ? VK_FORMAT_FEATURE_BLIT_DST_BIT : BOTH).hardwareSrgb);
            }
        }
    }

    @Test
    void neverCombinesUnrelatedFormatAndColorSpace() {
        try (VkSurfaceFormatKHR.Buffer available = formats(FP16, SDR, VK_FORMAT_B8G8R8A8_SRGB, HDR,
                VK_FORMAT_R8G8B8A8_UNORM, SDR)) {
            VulkanSurfaceFormat selected = VulkanSurfaceFormat.select(Request.HDR_WITH_HARDWARE_FALLBACK,
                    true, available, f -> BOTH);
            assertEquals(ColorEncoding.SRGB, selected.encoding);
            assertEquals(VK_FORMAT_R8G8B8A8_UNORM, selected.format);
            assertFalse(selected.hardwareSrgb);
        }
    }

    @Test
    void rejectsIncompatibleSurfacesAndTriesAlternativeChannels() {
        try (VkSurfaceFormatKHR.Buffer available = formats(VK_FORMAT_UNDEFINED, SDR)) {
            assertEquals(VK_FORMAT_R8G8B8A8_SRGB, VulkanSurfaceFormat.select(Request.HARDWARE, true, available,
                    f -> f == VK_FORMAT_B8G8R8A8_SRGB ? 0 : BOTH).format);
            assertThrows(UnsupportedOperationException.class,
                    () -> VulkanSurfaceFormat.select(Request.SHADER, true, available, f -> 0));
        }
    }
}
