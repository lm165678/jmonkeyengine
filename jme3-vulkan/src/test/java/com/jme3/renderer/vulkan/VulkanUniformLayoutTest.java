/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.shader.Shader;
import com.jme3.shader.Uniform;
import com.jme3.shader.UniformBinding;
import com.jme3.shader.VarType;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanUniformLayoutTest {
    @Test
    void sharedDrawsKeepOneLayoutSubscriptionUntilTheLastRecordRetires() {
        Shader shader = new Shader();
        VulkanUniformLayout.Cache cache = new VulkanUniformLayout.Cache();
        VulkanUniformLayout first = cache.acquire(shader, Set.of("m_Test"));
        VulkanUniformLayout second = cache.acquire(shader, Set.of("m_Test"));
        assertSame(first, second);
        first.close();
        assertTrue(second.matches());
        shader.getUniform("m_Test").setBinding(UniformBinding.Time);
        assertFalse(second.matches());
        try (VulkanUniformLayout changed = cache.acquire(shader, Set.of("m_Test"))) {
            assertNotSame(second, changed);
            assertTrue(changed.matches());
            shader.getUniform("m_Test").setBinding(null);
            assertTrue(second.matches());
            assertFalse(changed.matches());
        }
        second.close();
        assertFalse(second.matches());
        try (VulkanUniformLayout recreated = cache.acquire(shader, Set.of("m_Test"))) {
            assertNotSame(second, recreated);
            assertTrue(recreated.matches());
        }
    }

    @Test
    void valuesDoNotInvalidateButBindingsAndMappingReplacementsDo() {
        Shader shader = new Shader();
        Uniform original = shader.getUniform("m_Color");
        try (VulkanUniformLayout first = new VulkanUniformLayout(shader, Set.of("m_Color"));
                VulkanUniformLayout second = new VulkanUniformLayout(shader, Set.of("m_Color"))) {
            for (int i = 0; i < 1000; i++) {
                original.setValue(VarType.Float, (float) i);
                assertTrue(first.matches());
            }
            original.setBinding(UniformBinding.Time);
            assertFalse(first.matches());
            original.setBinding(null);
            assertTrue(first.matches());
            assertTrue(second.matches());
            shader.removeUniform("m_Color");
            assertFalse(first.matches());
            shader.getUniform("m_Color");
            assertFalse(second.matches());
            shader.getUniformMap().put("m_Color", original);
            assertTrue(first.matches());
            assertTrue(second.matches());
            shader.addUniformBinding(UniformBinding.WorldMatrix);
            assertFalse(first.matches());
            assertFalse(second.matches());
        }
    }

    @Test
    void mutableMappingAndBoundListExposureCannotHideChanges() {
        Shader shader = new Shader();
        shader.addUniformBinding(UniformBinding.WorldMatrix);
        try (VulkanUniformLayout saved = new VulkanUniformLayout(shader, Set.of("g_WorldMatrix"))) {
            var entry = shader.getUniformMap().entrySet().iterator().next();
            Uniform original = entry.getValue();
            assertTrue(saved.matches());
            entry.setValue(new Uniform());
            assertFalse(saved.matches());
            entry.setValue(original);
            assertTrue(saved.matches());
            var list = shader.getBoundUniforms();
            assertTrue(saved.matches());
            list.clear();
            assertFalse(saved.matches());
        }
    }

    @Test
    void retiredRecordStaysInvalidAndLaterSubscribersSeeFutureChanges() {
        Shader shader = new Shader();
        VulkanUniformLayout retired = new VulkanUniformLayout(shader, Set.of("m_Test"));
        retired.close();
        try (VulkanUniformLayout current = new VulkanUniformLayout(shader, Set.of("m_Test"))) {
            shader.getUniform("m_Test").setBinding(UniformBinding.Time);
            assertFalse(retired.matches());
            assertFalse(current.matches());
            shader.getUniform("m_Test").setBinding(null);
            assertTrue(current.matches());
            assertFalse(retired.matches());
        }
    }
}
