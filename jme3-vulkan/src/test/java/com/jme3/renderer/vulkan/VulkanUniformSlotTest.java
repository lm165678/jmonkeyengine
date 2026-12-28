/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.shader.Shader;
import com.jme3.shader.Uniform;
import com.jme3.shader.VarType;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanUniformSlotTest {
    @Test
    void disabledShadowUnitsDoNotAliasThePreviousPassesTextures() {
        Shader shader = new Shader();
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("g_ManagedShadows", "bool", 1, false);
        layout.add("g_ShadowRecordCount", "float", 1, false);
        List<String> names = List.of("g_ShadowAtlas", "g_ShadowRecords", "g_BakedShadowAtlas",
                "g_TiledShadowAtlas", "m_Texture");
        VulkanUniformSlot[] slots = VulkanUniformSlot.samplers(names, layout);
        for (String name : names) {
            shader.getUniform(name).setValue(VarType.Int, 0);
        }
        Uniform gate = shader.getUniform("g_ManagedShadows");
        gate.setValue(VarType.Boolean, false);
        for (int i = 0; i < 4; i++) {
            assertEquals(-1, slots[i].textureUnit(shader));
        }
        assertEquals(0, slots[4].textureUnit(shader));
        gate.setValue(VarType.Boolean, true);
        for (int i = 0; i < 4; i++) {
            shader.getUniform(names.get(i)).setValue(VarType.Int, i);
            assertEquals(i, slots[i].textureUnit(shader));
        }
        gate.setValue(VarType.Boolean, false);
        for (int i = 0; i < 4; i++) {
            assertEquals(-1, slots[i].textureUnit(shader));
        }
        assertEquals(0, slots[4].textureUnit(shader));
    }

    @Test
    void unrelatedSamplerWithTheSameNameKeepsItsActiveUnit() {
        Shader shader = new Shader();
        shader.getUniform("g_ShadowAtlas").setValue(VarType.Int, 0);
        VulkanParameterLayout layout = new VulkanParameterLayout();
        VulkanUniformSlot[] slots = VulkanUniformSlot.samplers(List.of("g_ShadowAtlas"), layout);
        assertEquals(0, slots[0].textureUnit(shader));
        assertEquals(1, shader.getUniformMap().size());
        shader.getUniform("g_ShadowAtlas").setValue(VarType.Int, 7);
        assertEquals(7, slots[0].textureUnit(shader));
    }

    @Test
    void sharedSlotFollowsDifferentShadersAndTheirIndependentReplacements() {
        Shader first = new Shader();
        Shader second = new Shader();
        VulkanUniformSlot slot = new VulkanUniformSlot("m_Value");
        Uniform firstValue = first.getUniform("m_Value");
        Uniform secondValue = second.getUniform("m_Value");
        assertSame(firstValue, slot.get(first));
        assertSame(secondValue, slot.get(second));
        Uniform replacement = new Uniform();
        first.getUniformMap().put("m_Value", replacement);
        assertSame(replacement, slot.find(first));
        second.getUniformMap().clear();
        assertNull(slot.find(second));
        assertSame(replacement, slot.find(first));
    }

    @Test
    void escapedMapViewsUseAuthoritativeLookup() {
        Shader shader = new Shader();
        VulkanUniformSlot slot = new VulkanUniformSlot("m_Value");
        Uniform original = shader.getUniform("m_Value");
        assertSame(original, slot.find(shader));
        Uniform replacement = new Uniform();
        shader.getUniformMap().entrySet().iterator().next().setValue(replacement);
        assertSame(replacement, slot.find(shader));
        shader.getUniformMap().keySet().remove("m_Value");
        assertNull(slot.find(shader));
    }

    @Test
    void dependencyLookupDoesNotRecreateRemovedUniforms() {
        Shader shader = new Shader();
        VulkanUniformSlot slot = new VulkanUniformSlot("m_Value");
        assertNull(slot.find(shader));
        assertTrue(shader.getUniformMap().isEmpty());
        Uniform original = shader.getUniform("m_Value");
        assertSame(original, slot.find(shader));
        shader.getUniformMap().clear();
        assertNull(slot.find(shader));
        assertTrue(shader.getUniformMap().isEmpty());
    }

    @Test
    void followsMapShiftsReplacementAndRemovalWithoutKeepingStaleValues() {
        Shader shader = new Shader();
        shader.getUniform("m_Preceding").setValue(VarType.Float, 1f);
        Uniform original = shader.getUniform("m_Value");
        VulkanUniformSlot slot = new VulkanUniformSlot("m_Value");
        assertSame(original, slot.get(shader));
        shader.getUniformMap().remove("m_Preceding");
        assertSame(original, slot.get(shader));
        Uniform replacement = new Uniform();
        replacement.setValue(VarType.Float, 2f);
        shader.getUniformMap().put("m_Value", replacement);
        assertSame(replacement, slot.get(shader));
        shader.getUniformMap().clear();
        shader.getUniform("m_Different").setValue(VarType.Float, 3f);
        Uniform restored = slot.get(shader);
        assertNotSame(replacement, restored);
        assertSame(shader.getUniform("m_Value"), restored);
    }
}
