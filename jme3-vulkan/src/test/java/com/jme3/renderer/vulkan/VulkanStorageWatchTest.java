/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.util.ChangeTracker;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanStorageWatchTest {
    @Test
    void replacementInvalidatesOnlyDependentInputsAndRetirementUnsubscribes() {
        ChangeTracker a = new ChangeTracker();
        ChangeTracker b = new ChangeTracker();
        try (VulkanStorageWatch first = new VulkanStorageWatch();
                VulkanStorageWatch second = new VulkanStorageWatch()) {
            first.add(a);
            first.add(a);
            second.add(b);
            b.invalidate();
            assertTrue(first.isCurrent());
            assertFalse(second.isCurrent());
            a.invalidate();
            assertFalse(first.isCurrent());
        }
        try (VulkanStorageWatch fresh = new VulkanStorageWatch()) {
            fresh.add(a);
            assertTrue(fresh.isCurrent());
            fresh.close();
            assertFalse(fresh.isCurrent());
            a.invalidate();
            assertThrows(IllegalStateException.class, () -> fresh.add(b));
        }
    }

    @Test
    void aliasViewRebindingIsIndependentOfItsSharedStorage() {
        ChangeTracker storage = new ChangeTracker();
        ChangeTracker viewA = new ChangeTracker();
        ChangeTracker viewB = new ChangeTracker();
        try (VulkanStorageWatch first = new VulkanStorageWatch();
                VulkanStorageWatch second = new VulkanStorageWatch()) {
            first.add(storage);
            first.add(viewA);
            second.add(storage);
            second.add(viewB);
            viewA.invalidate();
            assertFalse(first.isCurrent());
            assertTrue(second.isCurrent());
            storage.invalidate();
            assertFalse(second.isCurrent());
        }
    }
}
