/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

/** Selects CPU staging only; current values are packed on every draw in either mode. */
final class VulkanParameterReuse {
    private final int phase;
    private int changes;
    private long nextProbe;

    VulkanParameterReuse(int sequence) {
        phase = sequence & 15;
    }

    boolean useShared(long frame) {
        return changes >= 2 && frame < nextProbe;
    }

    void observe(int changed, long frame) {
        if (changed == 0) {
            changes = 0;
            return;
        }
        changes = Math.min(2, changes + 1);
        nextProbe = frame + 1 + ((phase - (int) frame - 1) & 15);
    }
}
