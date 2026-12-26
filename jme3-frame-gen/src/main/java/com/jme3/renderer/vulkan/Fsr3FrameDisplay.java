/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.nio.LongBuffer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.VK_IMAGE_CREATE_EXTENDED_USAGE_BIT;

/**
 * SDR presentation on the existing graphics queue. The host releases WSI ownership
 * before construction. The same swapchain implementation handles acquisition,
 * per-image semaphores, presentation fences and the single bottom-to-top origin flip.
 * All calls run on the device thread between host submissions.
 */
final class Fsr3FrameDisplay implements AutoCloseable {
    private static final VulkanSurfaceFormat.Request SDR = VulkanSurfaceFormat.Request.HARDWARE;
    private static final int STAGES = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT;
    private static final int READ = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    private static final int SOURCE = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    private static final int DESTINATION = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    private static final int SRGB = VK_FORMAT_R8G8B8A8_SRGB;
    private static final int UNORM = VK_FORMAT_R8G8B8A8_UNORM;

    private final VulkanDrv driver;
    private final VkDevice device;
    private final VulkanSwapchain chain;
    private final int width;
    private final int height;
    private final boolean vsync;
    private final VulkanPresentImage original = new VulkanPresentImage();
    private final VulkanPresentImage synthetic = new VulkanPresentImage();
    private final Image color = new Image();
    private final Image interpolated = new Image();
    private final Image scene = new Image();
    private final Image encoded = new Image();
    private boolean hardware;
    private long pool;
    private VkCommandBuffer commands;
    private long fence;
    private boolean pending;
    private boolean closed;
    private long generated;

    Fsr3FrameDisplay(VulkanDrv driver, int width, int height, boolean vsync) {
        this.driver = driver;
        this.device = driver.nativeDevice();
        this.width = width;
        this.height = height;
        this.vsync = vsync;
        chain = new VulkanSwapchain(driver, false);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (!chain.replace(width, height, vsync, SDR)) {
                return;
            }
            hardware = chain.surfaceFormat().hardwareSrgb;
            requireBlit(stack, VK_FORMAT_R16G16B16A16_SFLOAT, VK_FORMAT_FEATURE_BLIT_SRC_BIT);
            requireBlit(stack, SRGB, VK_FORMAT_FEATURE_BLIT_DST_BIT);
            requireBlit(stack, hardware ? SRGB : UNORM, VK_FORMAT_FEATURE_BLIT_SRC_BIT);
            if (!hardware) {
                encoded.create(stack, SRGB, false);
            }
            color.create(stack, hardware ? SRGB : UNORM, false);
            interpolated.create(stack, hardware ? SRGB : UNORM, true);
            setSource(synthetic, interpolated.handle, hardware ? SRGB : UNORM);
            if (!hardware) {
                setSource(original, color.handle, UNORM);
            }
            LongBuffer handle = stack.mallocLong(1);
            VkCommandPoolCreateInfo create = VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                    .queueFamilyIndex(driver.nativePresentationFamily());
            check(vkCreateCommandPool(device, create, null, handle), "create interpolation command pool");
            pool = handle.get(0);
            VkCommandBufferAllocateInfo alloc = VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                    .commandPool(pool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1);
            PointerBuffer pointer = stack.mallocPointer(1);
            check(vkAllocateCommandBuffers(device, alloc, pointer), "allocate interpolation commands");
            commands = new VkCommandBuffer(pointer.get(0), device);
            check(vkCreateFence(device, VkFenceCreateInfo.calloc(stack).sType$Default(), null, handle),
                    "create interpolation fence");
            fence = handle.get(0);
        } catch (RuntimeException | Error failure) {
            try {
                close();
            } catch (RuntimeException | Error cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with Vulkan result " + result);
        }
    }

    private void requireBlit(MemoryStack stack, int format, int flags) {
        VkFormatProperties properties = VkFormatProperties.calloc(stack);
        vkGetPhysicalDeviceFormatProperties(device.getPhysicalDevice(), format, properties);
        if ((properties.optimalTilingFeatures() & flags) != flags) {
            throw new UnsupportedOperationException("Frame generation requires blit support for VkFormat " + format);
        }
    }

    private void setSource(VulkanPresentImage target, long image, int format) {
        if (target.image != image) {
            // Command buffers cached by VulkanSwapchain refer to this exact allocation.
            target.allocation = new Object();
            target.image = image;
            target.width = width;
            target.height = height;
            target.format = format;
        }
    }

    /** Stable HUD-less input for AMD's configure step. Allocate only for a separate scene capture. */
    long sceneColor() {
        if (closed || chain.handle() == VK_NULL_HANDLE) {
            return VK_NULL_HANDLE;
        }
        if (scene.handle == VK_NULL_HANDLE) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                scene.create(stack, SRGB, false);
            }
        }
        return scene.handle;
    }

    long generatedCount() {
        return generated;
    }

    long presentCount() {
        return chain.presentedFrames();
    }

    /**
     * Leave both borrowed linear images in TRANSFER_SRC. The first dispatch seeds
     * AMD history after a cut. Only subsequent pairs have an intermediate image.
     * A false return requires a fresh surface and history before the next pair.
     */
    boolean present(long renderedImage, long sceneImage, Fsr3FrameApi api, boolean reset, long frameId) {
        if (closed || chain.requiresReplacement(width, height, vsync, SDR)) {
            return false;
        }
        if (renderedImage == VK_NULL_HANDLE) {
            throw new IllegalArgumentException("Missing rendered frame");
        }
        if (hardware) {
            setSource(original, renderedImage, VK_FORMAT_R16G16B16A16_SFLOAT);
        }
        if (api != null || !hardware) {
            submit(renderedImage, sceneImage, api, reset, frameId);
        }
        if (api != null && !reset) {
            if (!chain.present(synthetic)) {
                return false;
            }
            generated++;
        }
        return chain.present(original) && !chain.requiresReplacement(width, height, vsync, SDR);
    }

    private void submit(long renderedImage, long sceneImage, Fsr3FrameApi api, boolean reset, long frameId) {
        // Joins the render worker's CPU submissions before using its VkQueue.
        VkQueue queue = driver.nativePresentationQueue();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (pending) {
                // The AMD 1.1.4 backend advances its four dynamic-view slots on both
                // Prepare and Interpolate. Finish the previous pair before it recycles
                // those views. This fence excludes WSI and all subsequent scene work.
                check(vkWaitForFences(device, fence, true, Long.MAX_VALUE), "wait interpolation");
                check(vkResetFences(device, fence), "reset interpolation fence");
                pending = false;
            }
            check(vkResetCommandPool(device, pool, 0), "reset interpolation commands");
            VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            check(vkBeginCommandBuffer(commands, begin), "begin interpolation commands");
            VkMemoryBarrier.Buffer dependency = VkMemoryBarrier.calloc(1, stack);
            dependency.get(0).sType$Default().srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT);
            vkCmdPipelineBarrier(commands, STAGES, STAGES, 0, dependency, null, null);

            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            if (hardware) {
                encode(stack, barrier, renderedImage, color.handle, READ);
            } else {
                // An UNORM-only WSI surface expects encoded bytes. Copy without
                // decoding them again, which a second sRGB blit would do.
                encode(stack, barrier, renderedImage, encoded.handle, SOURCE);
                transition(barrier, color.handle, VK_IMAGE_LAYOUT_UNDEFINED, DESTINATION);
                VkImageCopy.Buffer copy = VkImageCopy.calloc(1, stack);
                copy.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
                copy.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
                copy.get(0).extent().set(width, height, 1);
                vkCmdCopyImage(commands, encoded.handle, SOURCE, color.handle, DESTINATION, copy);
                transition(barrier, color.handle, DESTINATION, api == null ? SOURCE : READ);
            }
            if (api != null) {
                if (scene.handle != VK_NULL_HANDLE && sceneImage != VK_NULL_HANDLE) {
                    encode(stack, barrier, sceneImage, scene.handle, READ);
                }
                transition(barrier, interpolated.handle, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL);
                api.interpolate(commands, color.handle, interpolated.handle, reset, frameId);
                transition(barrier, interpolated.handle, VK_IMAGE_LAYOUT_GENERAL, SOURCE);
                if (!hardware) {
                    transition(barrier, color.handle, READ, SOURCE);
                }
            }
            check(vkEndCommandBuffer(commands), "end interpolation commands");
            VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType$Default()
                    .pCommandBuffers(stack.pointers(commands));
            check(vkQueueSubmit(queue, submit, fence), "submit interpolation");
            pending = true;
        }
    }

    private void encode(MemoryStack stack, VkImageMemoryBarrier.Buffer barrier, long source,
            long target, int nextLayout) {
        transition(barrier, target, VK_IMAGE_LAYOUT_UNDEFINED, DESTINATION);
        VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
        region.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
        region.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
        region.get(0).srcOffsets(1).set(width, height, 1);
        region.get(0).dstOffsets(1).set(width, height, 1);
        vkCmdBlitImage(commands, source, SOURCE, target, DESTINATION, region, VK_FILTER_NEAREST);
        transition(barrier, target, DESTINATION, nextLayout);
    }

    private void transition(VkImageMemoryBarrier.Buffer barrier, long image, int from, int to) {
        VkImageMemoryBarrier item = barrier.get(0);
        item.sType$Default().oldLayout(from).newLayout(to).image(image)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .srcAccessMask(from == VK_IMAGE_LAYOUT_UNDEFINED ? 0 : VK_ACCESS_MEMORY_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT);
        item.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
        vkCmdPipelineBarrier(commands, STAGES, STAGES, 0, null, null, barrier);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            chain.close();
        } finally {
            if (pool != VK_NULL_HANDLE) {
                vkDestroyCommandPool(device, pool, null);
            }
            if (fence != VK_NULL_HANDLE) {
                vkDestroyFence(device, fence, null);
            }
            interpolated.release();
            color.release();
            encoded.release();
            scene.release();
        }
    }

    static VkImageCreateInfo imageInfo(MemoryStack stack, int width, int height, int format, boolean output) {
        int usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        // Blits apply the sRGB transfer function. AMD reads and writes the
        // encoded bits via compatible RGBA8_UNORM views of these images.
        int flags = format == SRGB ? VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT : 0;
        if (output) {
            usage |= VK_IMAGE_USAGE_STORAGE_BIT;
            if (format == SRGB) {
                // Storage is used only by the UNORM view.
                flags |= VK_IMAGE_CREATE_EXTENDED_USAGE_BIT;
            }
        }
        VkImageCreateInfo info = VkImageCreateInfo.calloc(stack).sType$Default()
                .imageType(VK_IMAGE_TYPE_2D).format(format).mipLevels(1).arrayLayers(1)
                .samples(VK_SAMPLE_COUNT_1_BIT).tiling(VK_IMAGE_TILING_OPTIMAL)
                .usage(usage).flags(flags).sharingMode(VK_SHARING_MODE_EXCLUSIVE);
        info.extent().set(width, height, 1);
        return info;
    }

    private final class Image {
        long handle;
        long memory;

        void create(MemoryStack stack, int format, boolean output) {
            VkPhysicalDevice physical = device.getPhysicalDevice();
            VkImageCreateInfo info = imageInfo(stack, width, height, format, output);
            LongBuffer value = stack.mallocLong(1);
            check(vkCreateImage(device, info, null, value), "create frame image");
            handle = value.get(0);
            VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, handle, requirements);
            VkPhysicalDeviceMemoryProperties properties = VkPhysicalDeviceMemoryProperties.malloc(stack);
            vkGetPhysicalDeviceMemoryProperties(physical, properties);
            for (int i = 0; i < properties.memoryTypeCount(); i++) {
                if ((requirements.memoryTypeBits() & (1 << i)) != 0
                        && (properties.memoryTypes(i).propertyFlags() & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) != 0) {
                    VkMemoryAllocateInfo allocate = VkMemoryAllocateInfo.calloc(stack).sType$Default()
                            .memoryTypeIndex(i).allocationSize(requirements.size());
                    check(vkAllocateMemory(device, allocate, null, value), "allocate frame image");
                    memory = value.get(0);
                    check(vkBindImageMemory(device, handle, memory, 0), "bind frame image");
                    return;
                }
            }
            throw new UnsupportedOperationException("Missing local image memory for frame generation");
        }

        void release() {
            if (handle != VK_NULL_HANDLE) {
                vkDestroyImage(device, handle, null);
            }
            if (memory != VK_NULL_HANDLE) {
                vkFreeMemory(device, memory, null);
            }
        }
    }
}
