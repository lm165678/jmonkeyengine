/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.util.ArrayList;
import java.util.List;

/** Device-thread live handles with constant-time removal and no identity hashing. */
final class VulkanResourceRegistry<T extends VulkanResourceRegistry.Entry> {
    static class Entry {
        private Object registry;
        private int registryIndex = -1;
    }

    private final ArrayList<T> entries = new ArrayList<>();

    void add(T entry) {
        Entry state = entry;
        if (state.registry != null) {
            throw new IllegalStateException("Resource is already registered");
        }
        int index = entries.size();
        entries.add(entry);
        state.registry = this;
        state.registryIndex = index;
    }

    boolean remove(T entry) {
        Entry state = entry;
        if (state.registry != this) {
            return false;
        }
        int index = state.registryIndex;
        T last = entries.remove(entries.size() - 1);
        if (last != entry) {
            entries.set(index, last);
            ((Entry) last).registryIndex = index;
        }
        state.registry = null;
        state.registryIndex = -1;
        return true;
    }

    /** Shutdown may remove owned attachments while visiting this stable copy. */
    List<T> snapshot() {
        return new ArrayList<>(entries);
    }

    void clear() {
        for (T entry : entries) {
            Entry state = entry;
            state.registry = null;
            state.registryIndex = -1;
        }
        entries.clear();
    }
}
