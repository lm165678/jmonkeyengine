/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.shader.Shader;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanShaderSourcesTest {
    @Test
    void tracksSourceDefinesLanguageAndMembershipWithoutPollingContents() {
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "v", "void main(){}", "", "GLSL150");
        Shader.ShaderSource stage = shader.getSources().iterator().next();
        try (VulkanShaderSources snapshot = new VulkanShaderSources(shader)) {
            assertTrue(snapshot.matches(shader));
            assertFalse(snapshot.matches(new Shader()));
            stage.setSource("void main(){gl_Position=vec4(0);}");
            assertFalse(snapshot.matches(shader));
        }
        try (VulkanShaderSources snapshot = new VulkanShaderSources(shader)) {
            stage.setDefines("#define CHANGED 1");
            assertFalse(snapshot.matches(shader));
        }
        try (VulkanShaderSources snapshot = new VulkanShaderSources(shader)) {
            stage.setLanguage("GLSL330");
            assertFalse(snapshot.matches(shader));
        }
        try (VulkanShaderSources snapshot = new VulkanShaderSources(shader)) {
            shader.addSource(Shader.ShaderType.Fragment, "f", "void main(){}", "", "GLSL150");
            assertFalse(snapshot.matches(shader));
        }
        try (VulkanShaderSources snapshot = new VulkanShaderSources(shader)) {
            assertThrows(UnsupportedOperationException.class, () -> shader.getSources().clear());
            assertTrue(snapshot.matches(shader));
            assertTrue(shader.removeSource(stage));
            assertFalse(snapshot.matches(shader));
        }
    }
}
