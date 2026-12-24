/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import static org.lwjgl.vulkan.VK10.*;

/** Chooses only compatible types, preferring optional properties without requiring them. */
final class VulkanMemoryTypes {
    private static final int MAPPED = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    private static final int TRANSFER = VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
    private static final int LOCAL = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;

    private VulkanMemoryTypes() {
    }

    static boolean canWriteDirectly(int flags) {
        return (flags & MAPPED) == MAPPED;
    }

    /**
     * Only parameter buffers and pure transfer buffers may use system memory.
     * A storage buffer with uniform usage still belongs to the GPU. Prefer
     * non-mappable VRAM for transfer destinations to preserve the small mapped
     * local heap. Unified memory devices may expose only mapped local memory.
     * The caller removes exhausted types and retries with the remaining mask.
     */
    static int selectBuffer(int compatible, int[] flags, int usage, boolean outsidePass) {
        if ((usage & ~TRANSFER) == VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT) {
            return select(compatible, flags, MAPPED, LOCAL);
        }
        if (usage == VK_BUFFER_USAGE_TRANSFER_SRC_BIT || usage == VK_BUFFER_USAGE_TRANSFER_DST_BIT) {
            return select(compatible, flags, MAPPED, 0);
        }
        if (!outsidePass || (usage & VK_BUFFER_USAGE_TRANSFER_DST_BIT) == 0) {
            return select(compatible, flags, LOCAL | MAPPED, 0);
        }
        int local = -1;
        for (int i = 0; i < flags.length; i++) {
            if ((compatible & (1 << i)) != 0 && (flags[i] & LOCAL) != 0) {
                if ((flags[i] & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) == 0) {
                    return i;
                }
                if (local < 0 || canWriteDirectly(flags[i])) {
                    local = i;
                }
            }
        }
        return local;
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
