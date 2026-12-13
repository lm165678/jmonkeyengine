/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Owner-thread descriptors stay immutable until every in-flight binding releases its lease. */
final class VulkanDescriptorCache<K, V> {
    static final class Entry<V> {
        final V value;
        private int users;
        private boolean cached = true;

        Entry(V value) {
            this.value = value;
        }
    }

    private final Map<K, Entry<V>> entries = new LinkedHashMap<>(16, .75f, true);
    private final int limit;
    private final Consumer<V> retire;

    VulkanDescriptorCache(int limit, Consumer<V> retire) {
        if (limit < 1) {
            throw new IllegalArgumentException("Descriptor cache limit must be positive");
        }
        this.limit = limit;
        this.retire = retire;
    }

    Entry<V> acquire(K key, Supplier<V> create) {
        Entry<V> result = entries.get(key);
        if (result == null) {
            result = new Entry<>(create.get());
            entries.put(key, result);
            if (entries.size() > limit) {
                Iterator<Entry<V>> iterator = entries.values().iterator();
                Entry<V> oldest = iterator.next();
                iterator.remove();
                evict(oldest);
            }
        }
        result.users++;
        return result;
    }

    Entry<V> acquireExisting(K key) {
        Entry<V> result = entries.get(key);
        if (result != null) {
            result.users++;
        }
        return result;
    }

    void release(Entry<V> entry) {
        if (entry.users <= 0) {
            throw new IllegalStateException("Descriptor lease was already released");
        }
        entry.users--;
        if (!entry.cached && entry.users == 0) {
            retire.accept(entry.value);
        }
    }

    /** A caller-held lease keeps a pending binding usable even after LRU eviction. */
    Entry<V> retain(Entry<V> entry) {
        if (entry.users <= 0) {
            throw new IllegalStateException("A retained descriptor requires an existing lease");
        }
        entry.users++;
        return entry;
    }

    void removeIf(Predicate<K> predicate) {
        Iterator<Map.Entry<K, Entry<V>>> iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<K, Entry<V>> entry = iterator.next();
            if (predicate.test(entry.getKey())) {
                iterator.remove();
                evict(entry.getValue());
            }
        }
    }

    private void evict(Entry<V> entry) {
        entry.cached = false;
        if (entry.users == 0) {
            retire.accept(entry.value);
        }
    }
}
