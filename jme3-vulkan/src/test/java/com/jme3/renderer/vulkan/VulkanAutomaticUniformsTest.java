/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.shader.Shader;
import com.jme3.shader.Uniform;
import com.jme3.shader.UniformBinding;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanAutomaticUniformsTest {
    @org.junit.jupiter.api.Test
    void shaderMembershipVersionReusesSelectionAndDetectsLegacyListMutations() {
        var shader = new com.jme3.shader.Shader();
        shader.addUniformBinding(com.jme3.shader.UniformBinding.WorldMatrix);
        var selection = new VulkanAutomaticUniforms(java.util.Set.of("g_WorldMatrix", "g_ViewMatrix"));
        var first = selection.select(shader);
        org.junit.jupiter.api.Assertions.assertSame(first, selection.select(shader));
        shader.addUniformBinding(com.jme3.shader.UniformBinding.ViewMatrix);
        org.junit.jupiter.api.Assertions.assertEquals(2, selection.select(shader).size());
        shader.getBoundUniforms().remove(0);
        org.junit.jupiter.api.Assertions.assertEquals(1, selection.select(shader).size());
        org.junit.jupiter.api.Assertions.assertEquals("g_ViewMatrix", selection.select(shader).get(0).getName());
    }

    @Test
    void selectionDoesNotMutateSharedBindingsAndCanChangeWithTheProgram() {
        Shader shader = shader();
        List<Uniform> original = List.copyOf(shader.getBoundUniforms());
        VulkanAutomaticUniforms selection = new VulkanAutomaticUniforms(Set.of("g_WorldMatrix"));
        List<Uniform> selected = selection.select(shader.getBoundUniforms());
        assertEquals(List.of(shader.getUniform("g_WorldMatrix")), selected);
        assertSame(selected, selection.select(shader.getBoundUniforms()));
        assertEquals(original, shader.getBoundUniforms());
        assertEquals(-2, shader.getUniform("g_Time").getLocation());
        assertThrows(UnsupportedOperationException.class, selected::clear);
        VulkanAutomaticUniforms recompiled = new VulkanAutomaticUniforms(Set.of("g_Time"));
        assertEquals(List.of(shader.getUniform("g_Time")), recompiled.select(shader.getBoundUniforms()));
        assertEquals(original, shader.getBoundUniforms());
    }

    @Test
    void replacementReorderingAndRemovalDoNotReuseStaleUniformObjects() {
        Shader shader = shader();
        VulkanAutomaticUniforms selection = new VulkanAutomaticUniforms(Set.of("g_WorldMatrix", "g_Time"));
        selection.select(shader.getBoundUniforms());
        Collections.swap(shader.getBoundUniforms(), 0, 1);
        assertEquals(shader.getBoundUniforms(), selection.select(shader.getBoundUniforms()));
        Shader replacement = shader();
        Uniform newTime = replacement.getUniform("g_Time");
        shader.getBoundUniforms().set(0, newTime);
        assertSame(newTime, selection.select(shader.getBoundUniforms()).get(0));
        shader.getBoundUniforms().remove(1);
        assertEquals(List.of(newTime), selection.select(shader.getBoundUniforms()));
        shader.getBoundUniforms().clear();
        assertTrue(selection.select(shader.getBoundUniforms()).isEmpty());
    }

    private static Shader shader() {
        Shader shader = new Shader();
        shader.addUniformBinding(UniformBinding.WorldMatrix);
        shader.addUniformBinding(UniformBinding.Time);
        return shader;
    }
}
