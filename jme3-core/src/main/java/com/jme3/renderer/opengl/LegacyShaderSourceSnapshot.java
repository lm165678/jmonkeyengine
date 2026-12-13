/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors may
 *   be used to endorse or promote products derived from this software without
 *   specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.opengl;

import com.jme3.shader.Shader;
import com.jme3.shader.Shader.ShaderSource;
import com.jme3.shader.Shader.ShaderType;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Immutable shader text; unlike destructible clones, it never copies native IDs. */
final class LegacyShaderSourceSnapshot {
    private final Stage[] stages;
    private final boolean linearizeSrgb;

    LegacyShaderSourceSnapshot(Shader shader, boolean linearizeSrgb) {
        List<Stage> captured = new ArrayList<>();
        for (ShaderSource source : shader.getSources()) {
            captured.add(new Stage(source));
        }
        if (captured.isEmpty()) {
            throw new IllegalArgumentException("A legacy shader source is required");
        }
        stages = captured.toArray(new Stage[0]);
        this.linearizeSrgb = linearizeSrgb;
    }

    boolean matches(Shader shader, boolean currentLinearizeSrgb) {
        if (linearizeSrgb != currentLinearizeSrgb || shader.getSources().size() != stages.length) {
            return false;
        }
        int index = 0;
        for (ShaderSource source : shader.getSources()) {
            if (!stages[index++].matches(source)) {
                return false;
            }
        }
        return true;
    }

    Shader createShader() {
        Shader result = new Shader();
        for (Stage stage : stages) {
            result.addSource(stage.type, stage.name, stage.source, stage.defines, stage.language);
        }
        return result;
    }

    boolean isComputeOnly() {
        return stages.length == 1 && stages[0].type == ShaderType.Compute;
    }

    private static final class Stage {
        final ShaderType type;
        final String name;
        final String source;
        final String defines;
        final String language;

        Stage(ShaderSource source) {
            type = Objects.requireNonNull(source.getType(), "shader type");
            name = source.getName();
            this.source = Objects.requireNonNull(source.getSource(), "shader source");
            defines = source.getDefines();
            language = Objects.requireNonNull(source.getLanguage(), "shader language");
        }

        boolean matches(ShaderSource other) {
            return type == other.getType() && Objects.equals(name, other.getName())
                    && source.equals(other.getSource()) && Objects.equals(defines, other.getDefines())
                    && language.equals(other.getLanguage());
        }
    }
}
