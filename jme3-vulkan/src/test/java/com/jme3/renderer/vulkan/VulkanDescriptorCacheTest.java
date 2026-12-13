package com.jme3.renderer.vulkan;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanDescriptorCacheTest {
    @Test
    void activeProgramLeaseSurvivesEvictionWithoutRepeatedLookup() {
        List<String> freed = new ArrayList<>();
        VulkanDescriptorCache<String, String> cache = new VulkanDescriptorCache<>(1, freed::add);
        VulkanDescriptorCache.Entry<String> active = cache.acquire("A", () -> "A");
        VulkanDescriptorCache.Entry<String> draw = cache.retain(active);
        VulkanDescriptorCache.Entry<String> other = cache.acquire("B", () -> "B");
        cache.release(draw);
        assertNull(cache.acquireExisting("A"));
        assertSame(active, cache.retain(active));
        cache.release(active);
        assertTrue(freed.isEmpty());
        cache.release(active);
        assertEquals(List.of("A"), freed);
        assertThrows(IllegalStateException.class, () -> cache.retain(active));
        cache.removeIf(key -> true);
        cache.release(other);
        assertEquals(List.of("A", "B"), freed);
    }

    @Test
    void evictedDescriptorWaitsForEveryInFlightBinding() {
        List<String> freed = new ArrayList<>();
        VulkanDescriptorCache<String, String> cache = new VulkanDescriptorCache<>(1, freed::add);
        VulkanDescriptorCache.Entry<String> first = cache.acquire("A", () -> "old descriptor");
        VulkanDescriptorCache.Entry<String> second = cache.acquire("A", () -> {
            fail("Unchanged resources must reuse the descriptor");
            return null;
        });
        assertSame(first, second);
        VulkanDescriptorCache.Entry<String> replacement = cache.acquire("B", () -> "new descriptor");
        assertTrue(freed.isEmpty());
        cache.release(first);
        assertTrue(freed.isEmpty());
        cache.release(second);
        assertEquals(List.of("old descriptor"), freed);
        cache.removeIf(key -> true);
        assertEquals(1, freed.size());
        cache.release(replacement);
        assertEquals(List.of("old descriptor", "new descriptor"), freed);
        assertThrows(IllegalStateException.class, () -> cache.release(replacement));
    }

    @Test
    void programRemovalAndFailedCreationPreserveOtherLiveEntries() {
        List<Integer> freed = new ArrayList<>();
        VulkanDescriptorCache<String, Integer> cache = new VulkanDescriptorCache<>(2, freed::add);
        VulkanDescriptorCache.Entry<Integer> first = cache.acquire("program A", () -> 1);
        VulkanDescriptorCache.Entry<Integer> second = cache.acquire("program B", () -> 2);
        cache.release(first);
        assertThrows(IllegalStateException.class, () -> cache.acquire("C", () -> {
            throw new IllegalStateException("Allocation failed");
        }));
        cache.removeIf(key -> key.equals("program A"));
        assertEquals(List.of(1), freed);
        cache.release(second);
        assertEquals(List.of(1), freed);
        cache.removeIf(key -> true);
        assertEquals(List.of(1, 2), freed);
    }

    @Test
    void identicalNativeHandlesDoNotHideReplacementResourceOrRangeChanges() {
        Object program = new Object();
        Object buffer = new Object();
        VulkanDescriptorKey original = new VulkanDescriptorKey(program, new Object[]{buffer}, new long[]{5, 0, 64});
        VulkanDescriptorKey matching = new VulkanDescriptorKey(program, new Object[]{buffer}, new long[]{5, 0, 64});
        assertEquals(original, matching);
        assertEquals(original.hashCode(), matching.hashCode());
        assertNotEquals(original, new VulkanDescriptorKey(program, new Object[]{new Object()}, new long[]{5, 0, 64}));
        assertNotEquals(original, new VulkanDescriptorKey(program, new Object[]{buffer}, new long[]{5, 0, 32}));
        assertNotEquals(original, new VulkanDescriptorKey(new Object(), new Object[]{buffer}, new long[]{5, 0, 64}));
    }
}
