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
import com.jme3.shader.VarType;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyShaderSourceSnapshotTest {
    @Test
    void copiesExactSourcesWithoutNativeIdsUniformsOrLocationCaches() {
        Shader source = shader();
        source.setId(41);
        ShaderSource stage = source.getSources().iterator().next();
        stage.setId(42);
        source.getUniform("m_gain").setValue(VarType.Float, 2f);
        source.getUniform("m_gain").setLocation(8);
        LegacyShaderSourceSnapshot captured = new LegacyShaderSourceSnapshot(source, false);
        Shader execution = captured.createShader();
        ShaderSource copied = execution.getSources().iterator().next();
        assertEquals(-1, execution.getId());
        assertEquals(-1, copied.getId());
        assertNotSame(stage, copied);
        assertEquals(stage.getType(), copied.getType());
        assertEquals(stage.getName(), copied.getName());
        assertEquals(stage.getSource(), copied.getSource());
        assertEquals(stage.getDefines(), copied.getDefines());
        assertEquals(stage.getLanguage(), copied.getLanguage());
        assertTrue(execution.getUniformMap().isEmpty());
        assertTrue(execution.isUpdateNeeded());
        assertTrue(copied.isUpdateNeeded());
        assertTrue(captured.matches(source, false));
        assertFalse(captured.matches(source, true));
    }

    @Test
    void sourceDeletionAndChangesCannotMutateCapturedVersion() {
        Shader source = shader();
        LegacyShaderSourceSnapshot captured = new LegacyShaderSourceSnapshot(source, false);
        ShaderSource stage = source.getSources().iterator().next();
        String original = stage.getSource();
        source.resetObject();
        stage.setSource(original + " // version two");
        stage.setDefines("#define SECOND 1\n");
        assertFalse(captured.matches(source, false));
        ShaderSource copied = captured.createShader().getSources().iterator().next();
        assertEquals(original, copied.getSource());
        assertEquals("#define FIRST 1\n", copied.getDefines());
        stage.setSource(original);
        stage.setDefines("#define FIRST 1\n");
        assertTrue(captured.matches(source, false));
        stage.setLanguage("GLSL150");
        assertFalse(captured.matches(source, false));
    }

    @Test
    void sourceNamesAndAdditionalStagesBelongToTheirCapturedVersion() {
        Shader source = shader();
        LegacyShaderSourceSnapshot captured = new LegacyShaderSourceSnapshot(source, false);
        ShaderSource stage = source.getSources().iterator().next();
        stage.setName("renamed vertex");
        assertFalse(captured.matches(source, false));
        stage.setName("literal vertex");
        source.addSource(ShaderType.Fragment, "extra", "void main() {}", "", "GLSL100");
        assertFalse(captured.matches(source, false));
        assertEquals(1, captured.createShader().getSources().size());
    }

    @Test
    void emptySourceCollectionsAreRejectedBeforeNativeCompilation() {
        assertThrows(IllegalArgumentException.class,
                () -> new LegacyShaderSourceSnapshot(new Shader(), false));
    }

    private static Shader shader() {
        Shader shader = new Shader();
        shader.addSource(ShaderType.Vertex, "literal vertex", "uniform float m_gain; void main() {}",
                "#define FIRST 1\n", "GLSL100");
        return shader;
    }
}
