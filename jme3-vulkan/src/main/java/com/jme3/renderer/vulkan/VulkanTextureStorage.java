/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.util.ChangeTracker;

/** Owner-thread native image identity; upload-in-place retains subscriptions. */
final class VulkanTextureStorage {
    private ChangeTracker changes;

    void watch(VulkanSampledDependencies dependencies) {
        if (changes == null) {
            changes = new ChangeTracker();
        }
        dependencies.addStorage(changes);
    }

    void replaced() {
        if (changes != null) {
            changes.invalidate();
        }
    }
}
