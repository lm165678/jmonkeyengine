/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.shader.Shader;
import com.jme3.shader.Uniform;
import com.jme3.shader.UniformBinding;
import com.jme3.util.ChangeTracker;
import com.jme3.util.ListMap;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Set;

/** Stable uniform layouts are reconciled only after owner-thread publications. */
final class VulkanUniformLayout implements AutoCloseable {
    /** Shared subscriptions are looked up only while capturing a Draw. */
    static final class Cache {
        private final IdentityHashMap<Shader, ArrayList<VulkanUniformLayout>> entries = new IdentityHashMap<>();

        VulkanUniformLayout acquire(Shader shader, Set<String> used) {
            ArrayList<VulkanUniformLayout> layouts = entries.computeIfAbsent(shader, key -> new ArrayList<>());
            for (VulkanUniformLayout layout : layouts) {
                if (layout.used.equals(used) && layout.matches()) {
                    layout.users++;
                    return layout;
                }
            }
            VulkanUniformLayout layout = new VulkanUniformLayout(shader, used, this);
            layouts.add(layout);
            return layout;
        }

        private void release(VulkanUniformLayout layout) {
            ArrayList<VulkanUniformLayout> layouts = entries.get(layout.shader);
            layouts.remove(layout);
            if (layouts.isEmpty()) {
                entries.remove(layout.shader);
            }
        }
    }

    private final Shader shader;
    private final Set<String> used;
    private final Cache cache;
    private int users = 1;
    private final ListMap<String, Uniform> mapping;
    private final ArrayList<Uniform> bound;
    private final VulkanUniformSlot[] slots;
    private final Uniform[] uniforms;
    private final UniformBinding[] bindings;
    private final ChangeTracker mappingChanges;
    private final ChangeTracker membershipChanges;
    private final boolean tracked;
    private final Runnable invalidated = () -> dirty = true;
    private boolean dirty;
    private boolean valid = true;
    private boolean closed;

    VulkanUniformLayout(Shader shader, Set<String> used) {
        this(shader, used, null);
    }

    private VulkanUniformLayout(Shader shader, Set<String> used, Cache cache) {
        this.shader = shader;
        this.used = Set.copyOf(used);
        this.cache = cache;
        slots = new VulkanUniformSlot[used.size()];
        uniforms = new Uniform[used.size()];
        bindings = new UniformBinding[used.size()];
        boolean standard = shader.getClass() == Shader.class;
        int i = 0;
        for (String name : used) {
            slots[i] = new VulkanUniformSlot(name);
            uniforms[i] = slots[i].get(shader);
            bindings[i] = uniforms[i].getBinding();
            standard &= uniforms[i].getClass() == Uniform.class;
            i++;
        }
        mapping = shader.getUniformMap();
        bound = new ArrayList<>(shader.getBoundUniformsView());
        tracked = standard;
        dirty = !standard || mapping.getContentRevision() < 0 || shader.getBoundUniformRevision() < 0;
        mappingChanges = mapping.getInputChangeTracker();
        membershipChanges = shader.getBoundUniformChanges();
        mappingChanges.addListener(invalidated);
        membershipChanges.addListener(invalidated);
        for (Uniform uniform : uniforms) {
            uniform.getBindingChanges().addListener(invalidated);
        }
        // Each subscriber has its own dirty latch. Acknowledging the shared
        // publication does not consume another subscriber's pending edits.
        mappingChanges.acknowledge();
    }

    boolean matches() {
        if (dirty) {
            valid = sameLayout();
            dirty = !tracked || mapping.getContentRevision() < 0 || shader.getBoundUniformRevision() < 0;
            mappingChanges.acknowledge();
        }
        return valid;
    }

    private boolean sameLayout() {
        if (shader.getUniformMap() != mapping || !bound.equals(shader.getBoundUniformsView())) {
            return false;
        }
        for (int i = 0; i < uniforms.length; i++) {
            if (slots[i].find(shader) != uniforms[i] || uniforms[i].getBinding() != bindings[i]) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        if (--users != 0) {
            return;
        }
        if (cache != null) {
            cache.release(this);
        }
        closed = true;
        valid = false;
        dirty = false;
        mappingChanges.removeListener(invalidated);
        membershipChanges.removeListener(invalidated);
        for (Uniform uniform : uniforms) {
            uniform.getBindingChanges().removeListener(invalidated);
        }
    }
}
