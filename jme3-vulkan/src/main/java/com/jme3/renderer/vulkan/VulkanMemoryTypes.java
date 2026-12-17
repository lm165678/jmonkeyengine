/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import static org.lwjgl.vulkan.VK10.*;

/** Chooses only compatible types, preferring optional properties without requiring them. */
final class VulkanMemoryTypes {
    private static final int MAPPED = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    private static final int GPU_DATA = VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT
            | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT;

    private VulkanMemoryTypes() {
    }

    static boolean canWriteDirectly(int flags) {
        return (flags & MAPPED) == MAPPED;
    }

    /**
     * Try mapped local memory, then a local transfer destination, then mapped
     * system memory. The caller removes exhausted types between attempts.
     * Transfers cannot be recorded inside an active render pass. Parameter
     * arenas, upload sources and readback destinations must stay mappable.
     */
    static int selectBuffer(int compatible, int[] flags, int usage, boolean outsidePass) {
        int preferred = (usage & (GPU_DATA | VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT)) == 0
                ? 0 : VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
        int mapped = select(compatible, flags, MAPPED, preferred);
        if (outsidePass && (usage & GPU_DATA) != 0 && (usage & VK_BUFFER_USAGE_TRANSFER_DST_BIT) != 0
                && (mapped < 0 || (flags[mapped] & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) == 0)) {
            int local = select(compatible, flags, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, 0);
            if (local >= 0) {
                return local;
            }
        }
        return mapped;
    }

    static int select(int compatible, int[] flags, int required, int preferred) {
        int selected = -1;
        int best = -1;
        for (int i = 0; i < flags.length; i++) {
            if ((compatible & (1 << i)) == 0 || (flags[i] & required) != required) {
                continue;
            }
            int score = Integer.bitCount(flags[i] & preferred);
            if (score > best) {
                selected = i;
                best = score;
            }
        }
        return selected;
    }
}
