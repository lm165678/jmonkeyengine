/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanDrawCacheTest {
    @Test
    void bindingPreferenceKeepsTargetBucketsAndRetirementConsistent() {
        Object source = new Object();
        Object target = new Object();
        ArrayList<Integer> retired = new ArrayList<>();
        try (VulkanDrawCache<Object, Integer> cache = new VulkanDrawCache<>(8, 16,
                value -> 1, retired::add, null, null, null, value -> value == 3 ? null : target)) {
            VulkanDrawCache.Group<Integer> group = cache.source(source);
            cache.add(group, 1);
            cache.add(group, 2);
            group.prefer(target, 2);
            assertEquals(java.util.List.of(2, 1), group.recordsFor(target));
            cache.add(group, 3);
            group.prefer(target, 1);
            assertEquals(java.util.List.of(1, 2), group.recordsFor(target));
            assertEquals(java.util.List.of(3), group.recordsFor(null));
            cache.removeIf(value -> value == 1);
            assertEquals(java.util.List.of(2), group.recordsFor(target));
            group.prefer(target, 1);
            assertEquals(2, cache.size());
        }
        assertEquals(3, retired.size());
        assertTrue(retired.containsAll(java.util.List.of(1, 2, 3)));
    }

    @Test
    void targetIndexUsesIdentityAndRetiresEntriesWithTheirRecords() {
        Object source = new Object();
        Object a = new String("same name");
        Object b = new String("same name");
        java.util.List<Integer> retired = new ArrayList<>();
        try (VulkanDrawCache<Object, Integer> cache = new VulkanDrawCache<>(8, 16, value -> 1,
                retired::add, null, null, null, value -> value == 3 ? null : value < 3 ? a : b)) {
            VulkanDrawCache.Group<Integer> group = cache.source(source);
            cache.add(group, 1);
            cache.add(group, 2);
            assertSame(group.records, group.recordsFor(a));
            assertTrue(group.recordsFor(b).isEmpty());
            cache.add(group, 3);
            cache.add(group, 4);
            assertEquals(java.util.List.of(1, 2), group.recordsFor(a));
            assertEquals(java.util.List.of(3), group.recordsFor(null));
            assertEquals(java.util.List.of(4), group.recordsFor(b));
            cache.removeIf(value -> value == 1 || value == 4);
            assertEquals(java.util.List.of(2), group.recordsFor(a));
            assertTrue(group.recordsFor(b).isEmpty());
            cache.add(group, 4);
            assertEquals(java.util.List.of(4), group.recordsFor(b));
            cache.close();
            assertTrue(group.recordsFor(a).isEmpty());
            assertTrue(group.recordsFor(null).isEmpty());
        }
        assertEquals(java.util.List.of(1, 4, 2, 3, 4), retired);
    }

    @Test
    void temporaryMaterialSwitchRestoresPreparedPassRecords() {
        com.jme3.scene.Geometry geometry = new com.jme3.scene.Geometry("quad", new com.jme3.scene.Mesh());
        com.jme3.material.Material a = new com.jme3.material.Material();
        com.jme3.material.Material b = new com.jme3.material.Material();
        geometry.setMaterial(a);
        ArrayList<Integer> retired = new ArrayList<>();
        try (VulkanDrawCache<com.jme3.scene.Geometry, Integer> cache = new VulkanDrawCache<>(8, 16,
                value -> 1, retired::add, com.jme3.scene.Geometry::getDrawBindingChanges,
                com.jme3.scene.Geometry::getMesh, com.jme3.scene.Geometry::getMaterial)) {
            VulkanDrawCache.Group<Integer> first = cache.source(geometry);
            cache.add(first, 1);
            geometry.setMaterial(b);
            VulkanDrawCache.Group<Integer> second = cache.source(geometry);
            assertNotSame(first, second);
            cache.add(second, 2);
            for (int i = 0; i < 1000; i++) {
                geometry.setMaterial(a);
                assertSame(first, cache.source(geometry));
                geometry.setMaterial(b);
                assertSame(second, cache.source(geometry));
            }
            assertEquals(2, cache.size());
            assertTrue(retired.isEmpty());
            cache.removeIf(value -> value == 1);
            assertEquals(java.util.List.of(1), retired);
        }
        assertEquals(java.util.List.of(1, 2), retired);
        geometry.setMaterial(a);
        assertEquals(2, retired.size());
    }

    @Test
    void geometryReplacementRetiresAllPassesAndUnsubscribesUntilRecreated() {
        com.jme3.scene.Geometry geometry = new com.jme3.scene.Geometry("source", new com.jme3.scene.Mesh());
        com.jme3.material.Material material = new com.jme3.material.Material();
        geometry.setMaterial(material);
        ArrayList<Integer> retired = new ArrayList<>();
        try (VulkanDrawCache<com.jme3.scene.Geometry, Integer> cache = new VulkanDrawCache<>(8, 16,
                value -> 1, retired::add, com.jme3.scene.Geometry::getDrawBindingChanges)) {
            VulkanDrawCache.Group<Integer> first = cache.source(geometry);
            cache.add(first, 1);
            cache.add(first, 2);
            geometry.setMesh(geometry.getMesh());
            geometry.setMaterial(material);
            geometry.setLocalTranslation(1, 2, 3);
            assertSame(first, cache.source(geometry));
            assertTrue(retired.isEmpty());
            geometry.setMesh(new com.jme3.scene.Mesh());
            assertFalse(first.active);
            assertEquals(java.util.List.of(1, 2), retired);
            geometry.setMaterial(new com.jme3.material.Material());
            assertEquals(java.util.List.of(1, 2), retired);
            VulkanDrawCache.Group<Integer> second = cache.source(geometry);
            assertNotSame(first, second);
            cache.add(second, 3);
            geometry.setMaterial(material);
            assertFalse(second.active);
            assertEquals(java.util.List.of(1, 2, 3), retired);
            cache.add(cache.source(geometry), 4);
        }
        geometry.setMesh(new com.jme3.scene.Mesh());
        assertEquals(java.util.List.of(1, 2, 3, 4), retired);
    }

    @Test
    void geometryCloneDoesNotInheritSourceSubscriptions() {
        com.jme3.scene.Geometry source = new com.jme3.scene.Geometry("source", new com.jme3.scene.Mesh());
        int[] changes = {0};
        source.getDrawBindingChanges().addListener(() -> changes[0]++);
        com.jme3.scene.Geometry copy = source.clone(false);
        copy.setMesh(new com.jme3.scene.Mesh());
        assertEquals(0, changes[0]);
        source.setMesh(new com.jme3.scene.Mesh());
        assertEquals(1, changes[0]);
    }

    @Test
    void sourceIdentityIsIndependentOfUserEqualityAndEntriesAreReused() {
        ArrayList<Integer> retired = new ArrayList<>();
        try (VulkanDrawCache<Object, Integer> cache = new VulkanDrawCache<>(4, 8, value -> value, retired::add)) {
            Object a = new String("same");
            Object b = new String("same");
            VulkanDrawCache.Group<Integer> first = cache.source(a);
            assertSame(first, cache.source(a));
            assertNotSame(first, cache.source(b));
            assertTrue(cache.add(first, 3));
            assertEquals(1, cache.size());
            assertEquals(3, cache.source(a).records.get(0));
            cache.removeIf(value -> value == 3);
            assertEquals(0, cache.size());
            assertEquals(java.util.List.of(3), retired);
        }
        assertEquals(java.util.List.of(3), retired);
    }

    @Test
    void budgetsEvictOldSourcesAndRejectOversizedOrOrphanRecords() {
        ArrayList<Integer> retired = new ArrayList<>();
        try (VulkanDrawCache<Object, Integer> cache = new VulkanDrawCache<>(3, 5, value -> value, retired::add)) {
            Object sourceA = new Object();
            Object sourceB = new Object();
            VulkanDrawCache.Group<Integer> a = cache.source(sourceA);
            VulkanDrawCache.Group<Integer> b = cache.source(sourceB);
            assertTrue(cache.add(a, 3));
            assertTrue(cache.add(b, 3));
            assertFalse(a.active);
            assertFalse(cache.add(a, 1));
            assertFalse(cache.add(b, 6));
            assertEquals(java.util.List.of(3), retired);
            assertSame(b, cache.source(sourceB));
        }
        assertEquals(java.util.List.of(3, 3), retired);
    }

    @Test
    void collectedSourceRetiresRecordsWithoutWaitingForAnotherLookup() throws Exception {
        ArrayList<Integer> retired = new ArrayList<>();
        try (VulkanDrawCache<Object, Integer> cache = new VulkanDrawCache<>(3, 5, value -> value, retired::add)) {
            Object source = new Object();
            VulkanDrawCache.Group<Integer> group = cache.source(source);
            cache.add(group, 2);
            Field field = VulkanDrawCache.class.getDeclaredField("table");
            field.setAccessible(true);
            Reference<?> key = java.util.Arrays.stream((Object[]) field.get(cache))
                    .filter(java.util.Objects::nonNull).map(value -> (Reference<?>) value).findFirst().orElseThrow();
            key.clear();
            key.enqueue();
            cache.collect();
            assertFalse(group.active);
            assertEquals(0, cache.size());
            assertEquals(java.util.List.of(2), retired);
        }
    }

    @Test
    void probingAndEvictionMatchReferenceLruAcrossRepeatedWraparound() {
        Object[] sources = new Object[73];
        for (int i = 0; i < sources.length; i++) {
            sources[i] = new Object();
        }
        Random random = new Random(8192);
        Map<Object, VulkanDrawCache.Group<Integer>> expected = new LinkedHashMap<>(16, .75f, true);
        try (VulkanDrawCache<Object, Integer> cache = new VulkanDrawCache<>(7, 7, value -> 1, value -> { })) {
            for (int i = 0; i < 20000; i++) {
                Object source = sources[random.nextInt(sources.length)];
                VulkanDrawCache.Group<Integer> previous = expected.get(source);
                VulkanDrawCache.Group<Integer> actual = cache.source(source);
                if (previous != null) {
                    assertSame(previous, actual);
                } else {
                    if (expected.size() == 7) {
                        var oldest = expected.entrySet().iterator();
                        assertFalse(oldest.next().getValue().active);
                        oldest.remove();
                    }
                    expected.put(source, actual);
                    assertTrue(cache.add(actual, 1));
                }
                assertTrue(actual.active);
                assertEquals(expected.size(), cache.size());
            }
        }
        for (VulkanDrawCache.Group<Integer> group : expected.values()) {
            assertFalse(group.active);
        }
    }

    @Test
    void lateCollectionOfEvictedKeyDoesNotRemoveReplacement() throws Exception {
        Field field = VulkanDrawCache.class.getDeclaredField("table");
        field.setAccessible(true);
        try (VulkanDrawCache<Object, Integer> cache = new VulkanDrawCache<>(1, 1, value -> 1, value -> { })) {
            Object first = new Object();
            cache.add(cache.source(first), 1);
            Reference<?> retired = java.util.Arrays.stream((Object[]) field.get(cache))
                    .filter(java.util.Objects::nonNull).map(value -> (Reference<?>) value).findFirst().orElseThrow();
            Object second = new Object();
            VulkanDrawCache.Group<Integer> replacement = cache.source(second);
            cache.add(replacement, 1);
            retired.clear();
            retired.enqueue();
            cache.collect();
            assertSame(replacement, cache.source(second));
            assertEquals(1, cache.size());
        }
    }

    @Test
    void externalNativePageBudgetRetiresLeastRecentSources() {
        AtomicLong pages = new AtomicLong();
        try (VulkanDrawCache<Object, Integer> cache = new VulkanDrawCache<>(3, 10, value -> 1,
                value -> pages.addAndGet(value))) {
            Object source = new Object();
            cache.add(cache.source(source), -4);
            pages.set(8);
            cache.trim(pages::get, 4);
            assertEquals(4, pages.get());
            assertEquals(0, cache.size());
        }
    }
}
