/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

/** Chooses only compatible types, preferring optional properties without requiring them. */
final class VulkanMemoryTypes {
    private VulkanMemoryTypes() {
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
