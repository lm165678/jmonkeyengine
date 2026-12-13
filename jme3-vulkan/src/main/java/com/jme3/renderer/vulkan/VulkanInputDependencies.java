/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.util.ChangeTracker;
import com.jme3.util.NativeObject;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.IdentityHashMap;

/** Owner-thread inputs coalesce edits until the next validated snapshot. */
final class VulkanInputDependencies implements AutoCloseable {
    private final IdentityHashMap<ChangeTracker, Integer> sources = new IdentityHashMap<>();
    private final Runnable changed = this::invalidate;
    private final IdentityHashMap<NativeObject, Boolean> resources = new IdentityHashMap<>();
    private boolean ownerDirty;
    private final AtomicBoolean resourceDirty = new AtomicBoolean();
    private final Consumer<NativeObject> resourceChanged = source -> resourceDirty.set(true);
    private long generation;
    private long resourceGeneration;
    private boolean closed;

    void addInput(ChangeTracker source) {
        if (closed) {
            throw new IllegalStateException("Input dependencies are closed");
        }
        Integer users = sources.get(source);
        sources.put(source, users == null ? 1 : users + 1);
        if (users == null) {
            source.addListener(changed);
            invalidate();
        }
    }

    void removeInput(ChangeTracker source) {
        Integer users = sources.get(source);
        if (users == null) {
            return;
        }
        if (users == 1) {
            sources.remove(source);
            source.removeListener(changed);
        } else {
            sources.put(source, users - 1);
        }
    }

    void addResource(NativeObject source) {
        if (closed) {
            throw new IllegalStateException("Input dependencies are closed");
        }
        if (resources.put(source, Boolean.TRUE) == null) {
            source.addUpdateListener(resourceChanged);
            source.addDisposeListener(resourceChanged);
            resourceDirty.set(true);
        }
    }

    void invalidate() {
        // Material edits and consumption both belong to the preparation thread.
        ownerDirty = true;
    }

    long version() {
        // Avoid an atomic write for owner-thread edits. A resource notification
        // racing the read remains pending and makes the returned generation stale.
        boolean changed = ownerDirty;
        ownerDirty = false;
        if (resourceDirty.get() && resourceDirty.getAndSet(false)) {
            resourceGeneration++;
            changed = true;
        }
        if (changed) {
            generation++;
        }
        return generation;
    }

    boolean isCurrent(long version) {
        return !closed && !ownerDirty && !resourceDirty.get() && generation == version;
    }

    long resourceVersion() {
        return resourceGeneration;
    }

    boolean areResourcesCurrent(long version) {
        return !closed && !resourceDirty.get() && resourceGeneration == version;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (ChangeTracker source : sources.keySet()) {
            source.removeListener(changed);
        }
        sources.clear();
        for (NativeObject source : resources.keySet()) {
            source.removeUpdateListener(resourceChanged);
            source.removeDisposeListener(resourceChanged);
        }
        resources.clear();
    }
}
