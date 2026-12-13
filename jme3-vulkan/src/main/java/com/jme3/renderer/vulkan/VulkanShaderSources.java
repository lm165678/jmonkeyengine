/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.shader.Shader;
import com.jme3.util.NativeObject;
import java.util.function.Consumer;

/** Constant-time source validity, driven by stage/program mutation notifications. */
final class VulkanShaderSources implements AutoCloseable {
    private final Shader shader;
    private final Shader.ShaderSource[] sources;
    private volatile boolean current = true;
    private final Consumer<NativeObject> invalidated = source -> current = false;

    VulkanShaderSources(Shader shader) {
        this.shader = shader;
        sources = shader.getSources().toArray(new Shader.ShaderSource[0]);
        shader.addUpdateListener(invalidated);
        shader.addDisposeListener(invalidated);
        for (Shader.ShaderSource source : sources) {
            source.addUpdateListener(invalidated);
            source.addDisposeListener(invalidated);
        }
    }

    boolean matches(Shader shader) {
        return current && this.shader == shader;
    }

    @Override
    public void close() {
        current = false;
        shader.removeUpdateListener(invalidated);
        shader.removeDisposeListener(invalidated);
        for (Shader.ShaderSource source : sources) {
            source.removeUpdateListener(invalidated);
            source.removeDisposeListener(invalidated);
        }
    }
}
