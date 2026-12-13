/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.IdentityHashMap;
import java.util.Set;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.EXTDescriptorIndexing.*;

/**
 * Device-wide sampled image table at set 1. A draw uses a dynamically uniform
 * index from its existing parameter block. Set 0 keeps the dynamic UBO, which
 * cannot belong to an update-after-bind set. Only the context thread publishes
 * new entries. Workers record the immutable set handle, never a Java map.
 * Each sampler type has a distinct binding. A shared free list reserves a
 * slot in all bindings, but only the matching typed descriptor is populated.
 */
final class VulkanTextureTable {
    static final String ARRAY = "RGI_IndexedTextures";
    static final String PREFIX = "m_RGI_TextureIndex_";
    static final String MAINTENANCE3 = "VK_KHR_maintenance3";
    private static final int MAX_SLOTS = 16384;
    private static final int RESERVED = 128;
    private static final Kind[] KINDS = Kind.values();

    enum Kind {
        TWO_D("sampler2D", "", VK_IMAGE_VIEW_TYPE_2D),
        CUBE("samplerCube", "Cube", VK_IMAGE_VIEW_TYPE_CUBE),
        ARRAY_2D("sampler2DArray", "Array", VK_IMAGE_VIEW_TYPE_2D_ARRAY),
        THREE_D("sampler3D", "3D", VK_IMAGE_VIEW_TYPE_3D),
        SHADOW_2D("sampler2DShadow", "Shadow", VK_IMAGE_VIEW_TYPE_2D);

        final String type;
        final String array;
        final int view;

        Kind(String type, String suffix, int view) {
            this.type = type;
            this.array = ARRAY + suffix;
            this.view = view;
        }

        static Kind forType(String type) {
            for (Kind kind : KINDS) {
                if (kind.type.equals(type)) {
                    return kind;
                }
            }
            return null;
        }

        static boolean matches(int binding, String name) {
            return binding >= 0 && binding < KINDS.length && KINDS[binding].array.equals(name);
        }
    }

    static final class Input {
        final Kind kind;
        final int offset;

        Input(Kind kind, int offset) {
            this.kind = kind;
            this.offset = offset;
        }
    }

    static final class Support {
        final int capacity;
        final boolean extension;
        final boolean maintenance3;

        Support(int capacity, boolean extension, boolean maintenance3) {
            this.capacity = capacity;
            this.extension = extension;
            this.maintenance3 = maintenance3;
        }

        void enable(VkDeviceCreateInfo info, VkPhysicalDeviceFeatures enabled, MemoryStack stack) {
            enabled.shaderSampledImageArrayDynamicIndexing(true);
            VkPhysicalDeviceDescriptorIndexingFeatures features =
                    VkPhysicalDeviceDescriptorIndexingFeatures.calloc(stack).sType$Default()
                            .descriptorBindingSampledImageUpdateAfterBind(true)
                            .descriptorBindingUpdateUnusedWhilePending(true)
                            .descriptorBindingPartiallyBound(true)
                            .pNext(info.pNext());
            info.pNext(features.address());
        }
    }

    static Support query(VkPhysicalDevice physical, int api, boolean properties2, Set<String> available,
            VkPhysicalDeviceFeatures supported, VkPhysicalDeviceLimits limits, MemoryStack stack) {
        boolean extension = api < VK12.VK_API_VERSION_1_2;
        boolean maintenance3 = api < VK11.VK_API_VERSION_1_1;
        if (!properties2 || !supported.shaderSampledImageArrayDynamicIndexing()
                || limits.maxBoundDescriptorSets() < 2
                || extension && !available.contains(VK_EXT_DESCRIPTOR_INDEXING_EXTENSION_NAME)
                || maintenance3 && !available.contains(MAINTENANCE3)
                || !Boolean.parseBoolean(System.getProperty("jme.vulkan.bindlessTextures", "true"))) {
            return null;
        }
        VkPhysicalDeviceDescriptorIndexingFeatures features =
                VkPhysicalDeviceDescriptorIndexingFeatures.calloc(stack).sType$Default();
        KHRGetPhysicalDeviceProperties2.vkGetPhysicalDeviceFeatures2KHR(physical,
                VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(features.address()));
        if (!features.descriptorBindingSampledImageUpdateAfterBind()
                || !features.descriptorBindingUpdateUnusedWhilePending()
                || !features.descriptorBindingPartiallyBound()) {
            return null;
        }
        VkPhysicalDeviceDescriptorIndexingProperties props =
                VkPhysicalDeviceDescriptorIndexingProperties.calloc(stack).sType$Default();
        KHRGetPhysicalDeviceProperties2.vkGetPhysicalDeviceProperties2KHR(physical,
                VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(props.address()));
        int capacity = capacity(props.maxUpdateAfterBindDescriptorsInAllPools(),
                props.maxPerStageDescriptorUpdateAfterBindSamplers(),
                props.maxPerStageDescriptorUpdateAfterBindSampledImages(),
                props.maxDescriptorSetUpdateAfterBindSamplers(),
                props.maxDescriptorSetUpdateAfterBindSampledImages(),
                props.maxPerStageUpdateAfterBindResources());
        return capacity == 0 ? null : new Support(capacity, extension, maintenance3);
    }

    static int capacity(int... limits) {
        // All five arrays count against update-after-bind limits even when
        // only a subset of the shader's sampler types is used by this draw.
        long size = (long) MAX_SLOTS * KINDS.length;
        for (int limit : limits) {
            size = Math.min(size, Integer.toUnsignedLong(limit) - RESERVED);
        }
        return size >= 256 ? (int) (size / KINDS.length) : 0;
    }

    private final VkDevice device;
    private final int capacity;
    private int[] available;
    private int returned;
    private int used;
    private long layout;
    private long pool;
    private long set;
    private long writes;

    // Both directions allow retirement proportional to the affected slots.
    private final IdentityHashMap<Object, IdentityHashMap<Object, Integer>> images = new IdentityHashMap<>();
    private final IdentityHashMap<Object, IdentityHashMap<Object, Integer>> samplers = new IdentityHashMap<>();

    VulkanTextureTable(VkDevice device, int capacity) {
        this.device = device;
        this.capacity = capacity;
    }

    long layout(MemoryStack stack) {
        if (layout != 0) {
            return layout;
        }
        // No slot array for devices that never create an indexed pipeline.
        available = new int[capacity];
        LongBuffer result = stack.mallocLong(1);
        VkDescriptorSetLayoutBinding.Buffer binding = VkDescriptorSetLayoutBinding.calloc(KINDS.length, stack);
        IntBuffer bindingFlags = stack.mallocInt(KINDS.length);
        for (Kind kind : KINDS) {
            binding.get(kind.ordinal()).binding(kind.ordinal()).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(capacity).stageFlags(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT);
            bindingFlags.put(VK_DESCRIPTOR_BINDING_PARTIALLY_BOUND_BIT_EXT
                    | VK_DESCRIPTOR_BINDING_UPDATE_AFTER_BIND_BIT_EXT
                    | VK_DESCRIPTOR_BINDING_UPDATE_UNUSED_WHILE_PENDING_BIT_EXT);
        }
        VkDescriptorSetLayoutBindingFlagsCreateInfo flags = VkDescriptorSetLayoutBindingFlagsCreateInfo
                .calloc(stack).sType$Default().pBindingFlags(bindingFlags.flip());
        try {
            VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                    .pNext(flags.address()).flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_UPDATE_AFTER_BIND_POOL_BIT_EXT)
                    .pBindings(binding);
            check(vkCreateDescriptorSetLayout(device, info, null, result), "texture table layout");
            layout = result.get(0);
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(1, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(capacity * KINDS.length);
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                    .flags(VK_DESCRIPTOR_POOL_CREATE_UPDATE_AFTER_BIND_BIT_EXT).maxSets(1).pPoolSizes(sizes);
            check(vkCreateDescriptorPool(device, poolInfo, null, result), "texture table pool");
            pool = result.get(0);
            VkDescriptorSetAllocateInfo alloc = VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                    .descriptorPool(pool).pSetLayouts(stack.longs(layout));
            check(vkAllocateDescriptorSets(device, alloc, result), "texture table set");
            set = result.get(0);
            return layout;
        } catch (RuntimeException | Error failure) {
            closeAfterIdle();
            throw failure;
        }
    }

    private static void check(int status, String operation) {
        if (status != VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with VkResult " + status);
        }
    }

    long descriptor() {
        return set;
    }

    int capacity() {
        return capacity;
    }

    int count() {
        return used - returned;
    }

    long writes() {
        return writes;
    }

    int acquire(Kind kind, Object image, Object sampler, long imageView, long sampling, MemoryStack scratch) {
        // The immutable image view and sampler comparison mode determine
        // the only compatible kind. The caller validates both before lookup.
        IdentityHashMap<Object, Integer> slots = images.get(image);
        if (slots != null) {
            Integer slot = slots.get(sampler);
            if (slot != null) {
                return slot;
            }
        }
        if (count() == capacity || set == 0) {
            throw new IllegalStateException("No unused slot in the Vulkan texture table");
        }
        int index = returned == 0 ? used : available[returned - 1];
        // Never rewrite a pending slot, even on a sampler-only change.
        try (MemoryStack stack = scratch.push()) {
            VkDescriptorImageInfo.Buffer value = VkDescriptorImageInfo.calloc(1, stack);
            value.get(0).imageView(imageView).sampler(sampling).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
            write.get(0).sType$Default().dstSet(set).dstBinding(kind.ordinal()).dstArrayElement(index)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).pImageInfo(value);
            vkUpdateDescriptorSets(device, write, null);
        }
        if (returned == 0) {
            used++;
        } else {
            returned--;
        }
        Integer value = index;
        images.computeIfAbsent(image, ignored -> new IdentityHashMap<>()).put(sampler, value);
        samplers.computeIfAbsent(sampler, ignored -> new IdentityHashMap<>()).put(image, value);
        if (VulkanDrv.DRAW_DIAGNOSTICS) {
            writes++;
        }
        return index;
    }

    /** Called only on the GPU-completed native destruction path. */
    void release(Object resource, boolean image) {
        IdentityHashMap<Object, Integer> removed = (image ? images : samplers).remove(resource);
        if (removed == null) {
            return;
        }
        IdentityHashMap<Object, IdentityHashMap<Object, Integer>> other = image ? samplers : images;
        removed.forEach((key, index) -> {
            IdentityHashMap<Object, Integer> slots = other.get(key);
            slots.remove(resource);
            if (slots.isEmpty()) {
                other.remove(key);
            }
            available[returned++] = index;
        });
    }

    void closeAfterIdle() {
        if (pool != 0) {
            vkDestroyDescriptorPool(device, pool, null);
            pool = 0;
            set = 0;
        }
        if (layout != 0) {
            vkDestroyDescriptorSetLayout(device, layout, null);
            layout = 0;
        }
    }
}
