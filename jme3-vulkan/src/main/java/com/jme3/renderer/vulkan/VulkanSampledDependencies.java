/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.texture.Texture;
import com.jme3.util.ChangeTracker;
import com.jme3.util.NativeObject;
import java.util.IdentityHashMap;
import java.util.function.Consumer;

/** Publishes sampled-input edits to one sequence; never polled during replay. */
final class VulkanSampledDependencies implements AutoCloseable {
    private IdentityHashMap<ChangeTracker, Boolean> inputs;
    private IdentityHashMap<NativeObject, Boolean> resources;
    private final Runnable invalidated;
    private final Consumer<NativeObject> resourceChanged;
    private volatile boolean changed;

    VulkanSampledDependencies(Runnable invalidated) {
        this.invalidated = () -> {
            changed = true;
            invalidated.run();
        };
        resourceChanged = source -> this.invalidated.run();
    }

    /** Used once when publishing a freshly captured sequence, not during replay. */
    boolean isCurrent() {
        return !changed;
    }

    /** Custom texture implementations retain their existing comparison fallback. */
    boolean add(Texture texture) {
        if (!VulkanSampledState.tracked(texture)) {
            return false;
        }
        if (texture == null) {
            return true;
        }
        addStorage(texture.getChangeTracker());
        NativeObject image = texture.getImage();
        if (image != null) {
            if (resources == null) {
                resources = new IdentityHashMap<>(4);
            }
            if (resources.put(image, Boolean.TRUE) == null) {
                image.addUpdateListener(resourceChanged);
                image.addDisposeListener(resourceChanged);
            }
        }
        return true;
    }

    /** Native handle replacements are independent of CPU Image edits. */
    void addStorage(ChangeTracker changes) {
        if (inputs == null) {
            inputs = new IdentityHashMap<>(4);
        }
        if (inputs.put(changes, Boolean.TRUE) == null) {
            changes.addListener(invalidated);
        }
    }

    @Override
    public void close() {
        if (inputs != null) {
            for (ChangeTracker changes : inputs.keySet()) {
                changes.removeListener(invalidated);
            }
            inputs.clear();
        }
        if (resources != null) {
            for (NativeObject resource : resources.keySet()) {
                resource.removeUpdateListener(resourceChanged);
                resource.removeDisposeListener(resourceChanged);
            }
            resources.clear();
        }
    }
}
