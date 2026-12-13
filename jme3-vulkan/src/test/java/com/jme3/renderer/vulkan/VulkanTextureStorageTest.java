/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanTextureStorageTest {
    @Test
    void replacementOnlyInvalidatesDependentSequencesAndRetirementUnsubscribes() {
        VulkanTextureStorage used = new VulkanTextureStorage();
        VulkanTextureStorage unrelated = new VulkanTextureStorage();
        int[] notifications = {0};
        VulkanSampledDependencies first = new VulkanSampledDependencies(() -> notifications[0]++);
        VulkanSampledDependencies second = new VulkanSampledDependencies(() -> notifications[0]++);
        used.watch(first);
        used.watch(first);
        used.watch(second);
        unrelated.replaced();
        assertEquals(0, notifications[0]);
        assertTrue(first.isCurrent());
        assertTrue(second.isCurrent());
        used.replaced();
        assertEquals(2, notifications[0]);
        assertFalse(first.isCurrent());
        assertFalse(second.isCurrent());
        first.close();
        second.close();
        used.replaced();
        assertEquals(2, notifications[0]);
        try (VulkanSampledDependencies recaptured = new VulkanSampledDependencies(() -> notifications[0]++)) {
            used.watch(recaptured);
            assertTrue(recaptured.isCurrent());
            used.replaced();
            assertFalse(recaptured.isCurrent());
            assertEquals(3, notifications[0]);
        }
    }
}
