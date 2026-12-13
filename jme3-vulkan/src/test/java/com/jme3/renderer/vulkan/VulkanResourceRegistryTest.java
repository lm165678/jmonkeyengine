/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanResourceRegistryTest {
    @Test
    void outOfOrderRetirementKeepsEverySurvivingResource() {
        VulkanResourceRegistry<VulkanResourceRegistry.Entry> registry = new VulkanResourceRegistry<>();
        List<VulkanResourceRegistry.Entry> handles = new ArrayList<>();
        for (int i = 0; i < 2048; i++) {
            VulkanResourceRegistry.Entry entry = new VulkanResourceRegistry.Entry();
            handles.add(entry);
            registry.add(entry);
        }
        List<VulkanResourceRegistry.Entry> shutdown = registry.snapshot();
        Collections.shuffle(handles, new Random(42));
        for (int i = 0; i < handles.size(); i++) {
            assertTrue(registry.remove(handles.get(i)));
            assertFalse(registry.remove(handles.get(i)));
            assertEquals(handles.size() - i - 1, registry.snapshot().size());
        }
        assertEquals(2048, shutdown.size());
        assertTrue(registry.snapshot().isEmpty());
    }

    @Test
    void ownershipAndCleanupDoNotAffectOtherRegistries() {
        VulkanResourceRegistry<VulkanResourceRegistry.Entry> first = new VulkanResourceRegistry<>();
        VulkanResourceRegistry<VulkanResourceRegistry.Entry> second = new VulkanResourceRegistry<>();
        VulkanResourceRegistry.Entry entry = new VulkanResourceRegistry.Entry();
        first.add(entry);
        assertThrows(IllegalStateException.class, () -> first.add(entry));
        assertThrows(IllegalStateException.class, () -> second.add(entry));
        assertFalse(second.remove(entry));
        first.clear();
        second.add(entry);
        assertFalse(first.remove(entry));
        assertTrue(second.remove(entry));
    }
}
