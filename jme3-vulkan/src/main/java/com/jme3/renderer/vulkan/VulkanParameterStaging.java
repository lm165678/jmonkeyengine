/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.shader.Shader;
import com.jme3.shader.Uniform;
import com.jme3.shader.UniformBinding;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** Device-thread packed values; changed data gets a new immutable GPU binding. */
final class VulkanParameterStaging {
    final ByteBuffer bytes;
    private final VulkanParameterLayout layout;
    private final VulkanParameterLayout.Member[] members;
    private final VulkanUniformSlot[] slots;
    private final Uniform[] sources;
    private final long[] revisions;
    private final boolean compareValues;
    private long revision;
    private MaterialValues materialValues;

    /** Immutable packed material subset; dynamic globals remain draw-owned. */
    static final class MaterialValues {
        private final VulkanParameterLayout layout;
        private final byte[] bytes;

        MaterialValues(VulkanParameterStaging source) {
            layout = source.layout;
            bytes = source.bytes == null ? new byte[0] : new byte[source.bytes.capacity()];
            for (int i = 0; i < bytes.length; i++) {
                bytes[i] = source.bytes.get(i);
            }
        }
    }

    /** Owner-thread values for one draw, never shared with a Material's Shader. */
    static final class AutomaticValues {
        private final Uniform[] values;
        private final int[] indices;
        final List<Uniform> bindings;

        private AutomaticValues(Uniform[] values, int[] indices, List<Uniform> bindings) {
            this.values = values;
            this.indices = indices;
            this.bindings = Collections.unmodifiableList(bindings);
        }
    }

    /** A fixed subset of this staging layout, selected when the draw is captured. */
    static final class Globals {
        private final VulkanParameterStaging owner;
        private final int[] indices;

        private Globals(VulkanParameterStaging owner, int[] indices) {
            this.owner = owner;
            this.indices = indices;
        }
    }

    VulkanParameterStaging(VulkanParameterLayout layout) {
        this(layout, layout.members.keySet());
    }

    VulkanParameterStaging(VulkanParameterLayout layout, Set<String> used) {
        this(layout, used, false);
    }

    VulkanParameterStaging(VulkanParameterLayout layout, Set<String> used, boolean compareValues) {
        this.layout = layout;
        this.compareValues = compareValues;
        members = layout.members.values().stream().filter(member -> used.contains(member.name))
                .toArray(VulkanParameterLayout.Member[]::new);
        slots = new VulkanUniformSlot[members.length];
        sources = new Uniform[members.length];
        revisions = new long[members.length];
        bytes = layout.byteSize() == 0 ? null
                : ByteBuffer.allocateDirect(layout.byteSize()).order(ByteOrder.nativeOrder());
        for (int i = 0; i < members.length; i++) {
            slots[i] = new VulkanUniformSlot(members[i].name);
        }
    }

    // Reflection filters unused declarations. Recheck the live slots too:
    // applications can replace uniforms and edit the legacy binding list.
    boolean onlyAutomatic(Shader shader, List<Uniform> bindings) {
        if (slots.length != bindings.size()) {
            return false;
        }
        for (VulkanUniformSlot slot : slots) {
            Uniform value = slot.find(shader);
            if (value == null || value.getClass() != Uniform.class || !slot.name.startsWith("g_")
                    || !automaticBinding(value.getBinding())) {
                return false;
            }
            boolean found = false;
            for (int i = 0; i < bindings.size(); i++) {
                if (bindings.get(i) == value) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    int update(Shader shader) {
        materialValues = null;
        return update(shader, false);
    }

    /** Keep captured m_ bytes while updating automatic, lighting and view globals. */
    int update(Shader shader, MaterialValues material) {
        if (material.layout != layout) {
            throw new IllegalArgumentException("Material snapshot belongs to a different parameter layout");
        }
        if (bytes == null) {
            return 0;
        }
        bytes.clear();
        int changed = 0;
        for (int i = 0; i < members.length; i++) {
            VulkanParameterLayout.Member member = members[i];
            if (member.name.startsWith("m_")) {
                if (materialValues != material) {
                    int size = member.count * member.stride;
                    for (int offset = member.offset; offset < member.offset + size; offset++) {
                        bytes.put(offset, material.bytes[offset]);
                    }
                    sources[i] = null;
                    revisions[i] = 0;
                    changed++;
                    revision++;
                }
            } else {
                changed += updateMember(i, slots[i].get(shader), false);
            }
        }
        materialValues = material;
        return changed;
    }

    /** Preserve captured material values when another object changed the shared shader. */
    int updateAutomatic(Shader shader) {
        return update(shader, true);
    }

    AutomaticValues createAutomaticValues(Shader shader) {
        Uniform[] values = new Uniform[members.length];
        int[] indices = new int[members.length];
        List<Uniform> bindings = new ArrayList<>();
        for (int i = 0; i < members.length; i++) {
            Uniform source = slots[i].get(shader);
            if (automaticBinding(source.getBinding())) {
                Uniform owned = new Uniform();
                owned.setName(source.getName());
                owned.setBinding(source.getBinding());
                values[i] = owned;
                indices[bindings.size()] = i;
                bindings.add(owned);
            }
        }
        return new AutomaticValues(values, java.util.Arrays.copyOf(indices, bindings.size()), bindings);
    }

    private static boolean automaticBinding(UniformBinding binding) {
        // Node techniques may declare light uniforms as WorldParameters, but
        // their lighting callback supplies them, not UniformBindingManager.
        // Leave those bytes in the captured draw instead of replacing with null.
        return binding != null && binding != UniformBinding.LightColor
                && binding != UniformBinding.LightPosition && binding != UniformBinding.LightDirection
                && binding != UniformBinding.AmbientLightColor;
    }

    int updateAutomatic(AutomaticValues automatic) {
        if (bytes == null) {
            return 0;
        }
        bytes.clear();
        int changed = 0;
        for (int i : automatic.indices) {
            Uniform source = automatic.values[i];
            changed += updateMember(i, source, true);
        }
        return changed;
    }

    /** Copies a completed preparation before a shared program is overwritten. */
    void captureFrom(VulkanParameterStaging prepared) {
        if (prepared == this) {
            return;
        }
        if (prepared.layout != layout) {
            throw new IllegalArgumentException("Prepared values use a different layout");
        }
        if (bytes != null) {
            bytes.clear();
            for (int i = 0; i < bytes.capacity(); i++) {
                bytes.put(i, prepared.bytes.get(i));
            }
        }
        java.util.Arrays.fill(sources, null);
        java.util.Arrays.fill(revisions, 0);
        materialValues = null;
        revision++;
    }

    Globals selectGlobals(Set<String> names) {
        int[] indices = new int[members.length];
        int count = 0;
        for (int i = 0; i < members.length; i++) {
            if (names.contains(members[i].name)) {
                indices[count++] = i;
            }
        }
        return new Globals(this, java.util.Arrays.copyOf(indices, count));
    }

    /** Refreshes selected view/geometry globals without scanning material or light fields. */
    int updateGlobals(Shader shader, Globals globals) {
        if (globals.owner != this) {
            throw new IllegalArgumentException("Global selection belongs to a different staging layout");
        }
        if (bytes == null) {
            return 0;
        }
        bytes.clear();
        int changed = 0;
        for (int i : globals.indices) {
            changed += updateMember(i, slots[i].get(shader), false);
        }
        return changed;
    }

    private int update(Shader shader, boolean automaticOnly) {
        if (bytes == null) {
            return 0;
        }
        bytes.clear();
        int changed = 0;
        for (int i = 0; i < members.length; i++) {
            Uniform source = slots[i].get(shader);
            if (automaticOnly && !automaticBinding(source.getBinding())) {
                continue;
            }
            changed += updateMember(i, source, false);
        }
        return changed;
    }

    private int updateMember(int i, Uniform source, boolean owned) {
        long sourceRevision = source.getValueRevision();
        // Custom Uniform subclasses may mutate protected storage directly.
        if (source.getClass() == Uniform.class && sources[i] == source && revisions[i] == sourceRevision) {
            return 0;
        }
        VulkanParameterLayout.Member member = members[i];
        Object value = VulkanLegacyAdapter.numericalValue(source);
        if (value != null && source.getVarType() != member.type) {
            throw new IllegalArgumentException("Uniform type does not match the program: " + member.name);
        }
        // Compare a shared Shader's values, and the first owned update after a
        // fallback/capture. Thereafter the private setter revision is sufficient.
        if (compareValues && (!owned || sources[i] != source) && layout.matches(bytes, member, value)) {
            sources[i] = source;
            revisions[i] = sourceRevision;
            return 0;
        }
        revision++;
        if (value == null || member.array) {
            int end = member.offset + member.count * member.stride;
            for (int offset = member.offset; offset < end; offset += 4) {
                bytes.putInt(offset, 0);
            }
        }
        if (value != null) {
            layout.write(bytes, member, value);
        }
        sources[i] = source;
        revisions[i] = sourceRevision;
        return 1;
    }

    /** Table indices are owned by the binding snapshot, never by a shared Shader. */
    void putTextureIndex(int offset, int value) {
        if (bytes.getInt(offset) != value) {
            bytes.putInt(offset, value);
            revision++;
        }
    }

    long revision() {
        return revision;
    }
}
