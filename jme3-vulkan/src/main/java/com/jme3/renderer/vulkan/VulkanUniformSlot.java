/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.shader.Shader;
import com.jme3.shader.Uniform;
import com.jme3.shader.VarType;
import com.jme3.util.ListMap;
import java.util.List;

/** Index fast path, with name re-resolution after public uniform-map edits. */
class VulkanUniformSlot {
    final String name;
    private int index = -1;
    private String key;

    VulkanUniformSlot(String name) {
        this.name = name;
    }

    /** Resolve the optional managed-shadow gate once at program import. */
    static VulkanUniformSlot[] samplers(List<String> names, VulkanParameterLayout layout) {
        VulkanParameterLayout.Member flag = layout.members.get("g_ManagedShadows");
        VulkanUniformSlot enabled = flag != null && flag.type == VarType.Boolean && !flag.array
                && layout.members.containsKey("g_ShadowRecordCount")
                ? new VulkanUniformSlot(flag.name) : null;
        VulkanUniformSlot[] slots = new VulkanUniformSlot[names.size()];
        for (int i = 0; i < slots.length; i++) {
            String name = names.get(i);
            if (enabled != null && ("g_ShadowAtlas".equals(name) || "g_ShadowRecords".equals(name)
                    || "g_BakedShadowAtlas".equals(name) || "g_TiledShadowAtlas".equals(name))) {
                slots[i] = new ManagedShadow(name, enabled);
            } else {
                slots[i] = new VulkanUniformSlot(name);
            }
        }
        return slots;
    }

    int textureUnit(Shader shader) {
        Object value = get(shader).getValue();
        return value instanceof Integer ? (Integer) value : -1;
    }

    static final class ManagedShadow extends VulkanUniformSlot {
        private final VulkanUniformSlot enabled;

        private ManagedShadow(String name, VulkanUniformSlot enabled) {
            super(name);
            this.enabled = enabled;
        }

        @Override
        int textureUnit(Shader shader) {
            // Inactive managed-shadow samplers may alias a stale unit, including
            // an active color target. Bind the neutral descriptor until enabled.
            return Boolean.TRUE.equals(enabled.get(shader).getValue()) ? super.textureUnit(shader) : -1;
        }
    }

    Uniform get(Shader shader) {
        Uniform value = find(shader);
        if (value != null) {
            return value;
        }
        shader.getUniform(name);
        return find(shader);
    }

    /** A dependency check must not recreate a removed uniform. */
    Uniform find(Shader shader) {
        ListMap<String, Uniform> map = shader.getUniformMap();
        if (map.getContentRevision() < 0) {
            // Collection views can mutate the backing map outside indexed entries.
            return map.get(name);
        }
        if (index >= 0 && index < map.size() && map.getKey(index) == key) {
            return map.getValue(index);
        }
        Uniform value = map.get(name);
        if (value == null) {
            return null;
        }
        for (int i = 0; i < map.size(); i++) {
            if (name.equals(map.getKey(i))) {
                index = i;
                key = map.getKey(i);
                return value;
            }
        }
        throw new IllegalStateException("Uniform disappeared during device-thread import: " + name);
    }
}
