/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.util.ChangeTracker;
import java.util.IdentityHashMap;

/** Owner-thread native storage dependencies, registered only at input creation. */
final class VulkanStorageWatch implements AutoCloseable {
    private IdentityHashMap<ChangeTracker, Boolean> sources;
    private boolean valid = true;
    private boolean closed;
    private final Runnable replaced = () -> valid = false;

    void add(ChangeTracker source) {
        if (closed) {
            throw new IllegalStateException("Storage watch is closed");
        }
        if (sources == null) {
            sources = new IdentityHashMap<>(4);
        }
        if (sources.put(source, Boolean.TRUE) == null) {
            source.addListener(replaced);
        }
    }

    boolean isCurrent() {
        return valid;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        valid = false;
        if (sources != null) {
            for (ChangeTracker source : sources.keySet()) {
                source.removeListener(replaced);
            }
            sources.clear();
        }
    }
}
