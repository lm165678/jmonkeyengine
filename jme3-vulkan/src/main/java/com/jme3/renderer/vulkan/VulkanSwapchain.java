/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;

/** Owns WSI resources only. Scene rendering and its retirement stay in VulkanDrv. */
final class VulkanSwapchain implements AutoCloseable {
    private final VulkanDrv driver;
    private final VkDevice device;
    private final boolean canvas;
    private final Slot[] slots = new Slot[3];
    private long swapchain;
    private long[] images;
    // A presentation wait can outlive a submission fence. Recycle finished
    // semaphores by acquired IMAGE, never merely by the CPU frame slot.
    private long[] finished;
    private VulkanSurfaceFormat surfaceFormat;
    private VulkanSurfaceFormat.Request requestedOutput;
    private int width;
    private int height;
    private int requestedWidth;
    private int requestedHeight;
    private int nextSlot;
    private boolean vsync;
    private boolean stale;
    private boolean closed;
    private long presentedFrames;

    private static final class Slot {
        long pool;
        long fence;
        long acquired;
        VkCommandBuffer[] transfers = new VkCommandBuffer[0];
        boolean[] recorded;
        Object source;
    }

    VulkanSwapchain(VulkanDrv driver, boolean canvas) {
        this.driver = driver;
        this.canvas = canvas;
        device = driver.nativeDevice();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer handle = stack.mallocLong(1);
            for (int i = 0; i < slots.length; i++) {
                Slot slot = new Slot();
                slots[i] = slot;
                VkCommandPoolCreateInfo pool = VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                        .queueFamilyIndex(driver.nativePresentationFamily());
                check(vkCreateCommandPool(device, pool, null, handle), "create present command pool");
                slot.pool = handle.get(0);
                VkFenceCreateInfo fence = VkFenceCreateInfo.calloc(stack).sType$Default().flags(VK_FENCE_CREATE_SIGNALED_BIT);
                check(vkCreateFence(device, fence, null, handle), "create present fence");
                slot.fence = handle.get(0);
                VkSemaphoreCreateInfo semaphore = VkSemaphoreCreateInfo.calloc(stack).sType$Default();
                check(vkCreateSemaphore(device, semaphore, null, handle), "create acquire semaphore");
                slot.acquired = handle.get(0);
            }
        } catch (RuntimeException | Error failure) {
            try {
                close();
            } catch (RuntimeException | Error cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    static final class SurfaceLost extends IllegalStateException {
        SurfaceLost(String operation) {
            super(operation + " failed: VK_ERROR_SURFACE_LOST_KHR");
        }
    }

    private static void check(int result, String operation) {
        if (result == VK_ERROR_SURFACE_LOST_KHR) {
            throw new SurfaceLost(operation);
        }
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed: " + result);
        }
    }

    int width() {
        return width;
    }

    int height() {
        return height;
    }

    long handle() {
        return swapchain;
    }


    long presentedFrames() {
        return presentedFrames;
    }

    VulkanSurfaceFormat surfaceFormat() {
        return surfaceFormat;
    }

    void invalidate() {
        stale = true;
    }

    boolean requiresReplacement(int w, int h, boolean sync, VulkanSurfaceFormat.Request output) {
        // AWT logical size and native extent may differ on a high-DPI desktop.
        return stale || swapchain == 0 || w != requestedWidth || h != requestedHeight || sync != vsync
                || output != requestedOutput;
    }

    /** Resize/provider ownership transitions are explicit GPU drain boundaries. */
    void awaitIdle() {
        VkQueue queue = driver.nativePresentationQueue();
        check(vkQueueWaitIdle(queue), "drain presentation ownership");
    }

    boolean replace(int requestedWidth, int requestedHeight, boolean sync, VulkanSurfaceFormat.Request output) {
        if (closed) {
            throw new IllegalStateException("Swapchain is closed");
        }
        if (requestedWidth <= 0 || requestedHeight <= 0) {
            return false;
        }
        awaitIdle();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDevice physical = driver.nativePhysicalDevice();
            long surface = driver.nativePresentationSurface();
            VkSurfaceCapabilitiesKHR capabilities = VkSurfaceCapabilitiesKHR.calloc(stack);
            check(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physical, surface, capabilities), "query surface capabilities");
            if ((capabilities.supportedUsageFlags() & VK_IMAGE_USAGE_TRANSFER_DST_BIT) == 0) {
                throw new UnsupportedOperationException("Surface images do not support native transfer presentation");
            }
            int w = capabilities.currentExtent().width();
            int h = capabilities.currentExtent().height();
            if (w == -1) {
                w = Math.max(capabilities.minImageExtent().width(), Math.min(requestedWidth, capabilities.maxImageExtent().width()));
                h = Math.max(capabilities.minImageExtent().height(), Math.min(requestedHeight, capabilities.maxImageExtent().height()));
            }
            if (w == 0 || h == 0) {
                return false;
            }
            IntBuffer count = stack.mallocInt(1);
            check(vkGetPhysicalDeviceSurfaceFormatsKHR(physical, surface, count, null), "query surface format count");
            VkSurfaceFormatKHR.Buffer formats = VkSurfaceFormatKHR.calloc(count.get(0), stack);
            check(vkGetPhysicalDeviceSurfaceFormatsKHR(physical, surface, count, formats), "query surface formats");
            VkFormatProperties features = VkFormatProperties.calloc(stack);
            VulkanSurfaceFormat selected = VulkanSurfaceFormat.select(output, driver.supportsSwapchainColorSpace(),
                    formats, format -> {
                        vkGetPhysicalDeviceFormatProperties(physical, format, features);
                        return features.optimalTilingFeatures();
                    });
            int mode = VK_PRESENT_MODE_FIFO_KHR;
            check(vkGetPhysicalDeviceSurfacePresentModesKHR(physical, surface, count, null), "query present mode count");
            IntBuffer modes = stack.mallocInt(count.get(0));
            check(vkGetPhysicalDeviceSurfacePresentModesKHR(physical, surface, count, modes), "query present modes");
            if (!sync) {
                for (int i = 0; i < modes.limit(); i++) {
                    if (modes.get(i) == VK_PRESENT_MODE_IMMEDIATE_KHR) {
                        mode = VK_PRESENT_MODE_IMMEDIATE_KHR;
                        break;
                    }
                    if (modes.get(i) == VK_PRESENT_MODE_MAILBOX_KHR) {
                        mode = VK_PRESENT_MODE_MAILBOX_KHR;
                    }
                }
            }
            int imageCount = Math.max(3, capabilities.minImageCount());
            if (capabilities.maxImageCount() > 0) {
                imageCount = Math.min(imageCount, capabilities.maxImageCount());
            }
            int alpha = Integer.lowestOneBit(capabilities.supportedCompositeAlpha());
            // Window compositors and overlays may create color views of WSI
            // images. Transfer-only images cannot legally back those views.
            int usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT
                    | (capabilities.supportedUsageFlags() & VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT);
            VkSwapchainCreateInfoKHR create = VkSwapchainCreateInfoKHR.calloc(stack).sType$Default()
                    .surface(surface).minImageCount(imageCount).imageFormat(selected.format)
                    .imageColorSpace(selected.colorSpace).imageArrayLayers(1)
                    .imageUsage(usage).imageSharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .preTransform(capabilities.currentTransform()).compositeAlpha(alpha)
                    .presentMode(mode).clipped(true).oldSwapchain(swapchain);
            create.imageExtent().set(w, h);
            LongBuffer value = stack.mallocLong(1);
            check(vkCreateSwapchainKHR(device, create, null, value), "create swapchain");
            long replacement = value.get(0);
            long[] nextFinished = null;
            try {
                check(vkGetSwapchainImagesKHR(device, replacement, count, null), "query swapchain image count");
                LongBuffer nativeImages = stack.mallocLong(count.get(0));
                check(vkGetSwapchainImagesKHR(device, replacement, count, nativeImages), "query swapchain images");
                long[] nextImages = new long[count.get(0)];
                nativeImages.get(nextImages);
                nextFinished = new long[nextImages.length];
                VkSemaphoreCreateInfo semaphore = VkSemaphoreCreateInfo.calloc(stack).sType$Default();
                for (int i = 0; i < nextFinished.length; i++) {
                    check(vkCreateSemaphore(device, semaphore, null, value), "create present completion semaphore");
                    nextFinished[i] = value.get(0);
                }
                for (Slot slot : slots) {
                    reserveTransfers(slot, nextImages.length, stack);
                }
                destroyChain();
                swapchain = replacement;
                images = nextImages;
                finished = nextFinished;
                width = w;
                height = h;
                this.requestedWidth = requestedWidth;
                this.requestedHeight = requestedHeight;
                // Remember the request separately so a fallback does not recreate WSI every frame.
                requestedOutput = output;
                surfaceFormat = selected;
                vsync = sync;
                stale = false;
                return true;
            } catch (RuntimeException | Error failure) {
                if (nextFinished != null) {
                    for (long semaphore : nextFinished) {
                        if (semaphore != 0) {
                            vkDestroySemaphore(device, semaphore, null);
                        }
                    }
                }
                vkDestroySwapchainKHR(device, replacement, null);
                throw failure;
            }
        }
    }

    // Size the command pools at swapchain creation. Retain their capacity
    // across resizes but never reuse a recording across generations.
    private void reserveTransfers(Slot slot, int count, MemoryStack stack) {
        int previous = slot.transfers.length;
        if (previous >= count) {
            return;
        }
        int extra = count - previous;
        VkCommandBufferAllocateInfo allocate = VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                .commandPool(slot.pool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(extra);
        PointerBuffer pointers = stack.mallocPointer(extra);
        check(vkAllocateCommandBuffers(device, allocate, pointers), "allocate present commands");
        slot.transfers = java.util.Arrays.copyOf(slot.transfers, count);
        slot.recorded = new boolean[count];
        for (int i = 0; i < extra; i++) {
            slot.transfers[previous + i] = new VkCommandBuffer(pointers.get(i), device);
        }
    }

    static VkSubmitInfo transferSubmit(MemoryStack stack, long acquired, long commands, long finished) {
        // LWJGL cannot derive the shared count from either of the two wait arrays.
        return VkSubmitInfo.calloc(stack).sType$Default()
                .waitSemaphoreCount(1).pWaitSemaphores(stack.longs(acquired))
                .pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_TRANSFER_BIT))
                .pCommandBuffers(stack.pointers(commands)).pSignalSemaphores(stack.longs(finished));
    }

    private void recordTransfer(VkCommandBuffer commands, VulkanPresentImage source, int index, MemoryStack stack) {
        // The slot fence prevents concurrent reuse. Only the source contents
        // change across frames. Layout transitions execute on every submission.
        VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack).sType$Default();
        check(vkBeginCommandBuffer(commands, begin), "begin present commands");
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default().oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL).dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(images[index]);
        barrier.get(0).subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
        vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                0, null, null, barrier);
        VkImageBlit.Buffer copy = VkImageBlit.calloc(1, stack);
        copy.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
        copy.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
        copy.get(0).srcOffsets(0).set(0, 0, 0);
        copy.get(0).srcOffsets(1).set(source.width, source.height, 1);
        // Compatibility render targets retain GL's bottom-origin row order.
        // WSI images are top-origin; flip once at the presentation boundary.
        copy.get(0).dstOffsets(0).set(0, height, 0);
        copy.get(0).dstOffsets(1).set(width, 0, 1);
        vkCmdBlitImage(commands, source.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                images[index], VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy, VK_FILTER_NEAREST);
        barrier.get(0).oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_PRESENT_SRC_KHR)
                .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(0);
        vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                0, null, null, barrier);
        check(vkEndCommandBuffer(commands), "end present commands");
    }

    boolean present(VulkanPresentImage source) {
        if (closed || swapchain == 0 || stale) {
            return false;
        }
        Slot slot = slots[nextSlot];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            check(vkWaitForFences(device, slot.fence, true, Long.MAX_VALUE), "wait recycled present slot");
            IntBuffer acquiredIndex = stack.mallocInt(1);
            // AWT may hide the peer between visibility notification and acquire.
            // Let the owner handle peer removal or stop even if no image arrives.
            int acquire = vkAcquireNextImageKHR(device, swapchain,
                    canvas ? 50_000_000L : Long.MAX_VALUE, slot.acquired, 0, acquiredIndex);
            if (canvas && (acquire == VK_TIMEOUT || acquire == VK_NOT_READY)) {
                return false;
            }
            if (acquire == VK_ERROR_OUT_OF_DATE_KHR) {
                stale = true;
                return false;
            }
            if (acquire != VK_SUBOPTIMAL_KHR) {
                check(acquire, "acquire swapchain image");
            }
            int index = acquiredIndex.get(0);
            if (slot.source != source.allocation) {
                check(vkResetCommandPool(device, slot.pool, 0), "reset present commands");
                java.util.Arrays.fill(slot.recorded, false);
                slot.source = source.allocation;
            }
            VkCommandBuffer commands = slot.transfers[index];
            if (!slot.recorded[index]) {
                recordTransfer(commands, source, index, stack);
                slot.recorded[index] = true;
            }
            VkSubmitInfo submit = transferSubmit(stack, slot.acquired, commands.address(), finished[index]);
            VkQueue queue = driver.nativePresentationQueue();
            check(vkResetFences(device, slot.fence), "reset present fence");
            check(vkQueueSubmit(queue, submit, slot.fence), "submit present copy");
            VkPresentInfoKHR present = VkPresentInfoKHR.calloc(stack).sType$Default()
                    .pWaitSemaphores(stack.longs(finished[index])).swapchainCount(1)
                    .pSwapchains(stack.longs(swapchain)).pImageIndices(acquiredIndex);
            int result = vkQueuePresentKHR(queue, present);
            nextSlot = (nextSlot + 1) % slots.length;
            stale = acquire == VK_SUBOPTIMAL_KHR || result == VK_SUBOPTIMAL_KHR || result == VK_ERROR_OUT_OF_DATE_KHR;
            if (result != VK_SUBOPTIMAL_KHR && result != VK_ERROR_OUT_OF_DATE_KHR) {
                check(result, "present swapchain image");
            }
            if (result != VK_ERROR_OUT_OF_DATE_KHR) {
                presentedFrames++;
            }
            return result != VK_ERROR_OUT_OF_DATE_KHR;
        }
    }

    private void destroyChain() {
        for (Slot slot : slots) {
            if (slot != null) {
                slot.source = null;
            }
        }
        if (finished != null) {
            for (long semaphore : finished) {
                vkDestroySemaphore(device, semaphore, null);
            }
            finished = null;
        }
        if (swapchain != 0) {
            vkDestroySwapchainKHR(device, swapchain, null);
            swapchain = 0;
        }
        images = null;
    }

    void releaseSwapchain() {
        awaitIdle();
        destroyChain();
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            awaitIdle();
        } finally {
            // Device loss can fail the drain; native child objects still need
            // destruction before the owning Vulkan device is released.
            destroyChain();
            for (Slot slot : slots) {
                if (slot != null) {
                    if (slot.acquired != 0) {
                        vkDestroySemaphore(device, slot.acquired, null);
                    }
                    if (slot.fence != 0) {
                        vkDestroyFence(device, slot.fence, null);
                    }
                    if (slot.pool != 0) {
                        vkDestroyCommandPool(device, slot.pool, null);
                    }
                }
            }
        }
    }
}
