/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.shader.Uniform;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** Program-local selection; application-owned Uniform metadata is never modified. */
final class VulkanAutomaticUniforms {
    private final Set<String> used;
    private Uniform[] sources;
    private List<Uniform> selected;
    private com.jme3.shader.Shader selectedShader;
    private long selectedRevision;

    VulkanAutomaticUniforms(Set<String> used) {
        this.used = Set.copyOf(used);
    }

    List<Uniform> select(com.jme3.shader.Shader shader) {
        long revision = shader.getBoundUniformRevision();
        if (shader == selectedShader && revision >= 0 && revision == selectedRevision) {
            return selected;
        }
        List<Uniform> result = select(shader.getBoundUniformsView());
        selectedShader = shader;
        selectedRevision = revision;
        return result;
    }

    List<Uniform> select(List<Uniform> current) {
        selectedShader = null;
        if (matches(current)) {
            return selected;
        }
        sources = current.toArray(new Uniform[0]);
        List<Uniform> active = new ArrayList<>();
        for (Uniform uniform : sources) {
            if (used.contains(uniform.getName())) {
                active.add(uniform);
            }
        }
        selected = Collections.unmodifiableList(active);
        return selected;
    }

    private boolean matches(List<Uniform> current) {
        if (sources == null || sources.length != current.size()) {
            return false;
        }
        for (int i = 0; i < sources.length; i++) {
            if (sources[i] != current.get(i)) {
                return false;
            }
        }
        return true;
    }
}
