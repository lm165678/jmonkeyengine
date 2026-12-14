/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.math.Vector3f;
import com.jme3.shader.Shader;
import com.jme3.shader.Uniform;
import com.jme3.shader.UniformBinding;
import com.jme3.shader.VarType;
import org.junit.jupiter.api.Test;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class VulkanParameterStagingTest {
    @Test
    void depthReuseRequiresLiveAutomaticInputsAndNoMaterialValues() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("g_Time", "float", 1, false);
        layout.add("m_Threshold", "float", 1, false);
        Shader shader = new Shader();
        shader.addUniformBinding(UniformBinding.Time);
        shader.getUniform("m_Threshold").setValue(VarType.Float, 0.5f);
        var bindings = shader.getBoundUniformsView();
        var solid = new VulkanParameterStaging(layout, Set.of("g_Time"));
        var masked = new VulkanParameterStaging(layout);
        assertTrue(solid.onlyAutomatic(shader, bindings));
        assertFalse(masked.onlyAutomatic(shader, bindings));
        assertFalse(masked.onlyAutomatic(shader, java.util.List.of(
                bindings.get(0), shader.getUniform("m_Threshold"))));

        // A replaced uniform cannot borrow the previous object's world binding.
        shader.removeUniform("g_Time");
        shader.getUniform("g_Time").setBinding(UniformBinding.Time);
        assertFalse(solid.onlyAutomatic(shader, bindings));
        shader.getBoundUniforms().set(0, shader.getUniform("g_Time"));
        assertTrue(solid.onlyAutomatic(shader, bindings));
        shader.getUniform("g_Time").setBinding(null);
        assertFalse(solid.onlyAutomatic(shader, bindings));
    }

    @Test
    void declaredLightWorldParametersKeepCapturedCallbackValues() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        Shader shader = new Shader();
        com.jme3.shader.UniformBinding[] lights = {
            com.jme3.shader.UniformBinding.LightColor,
            com.jme3.shader.UniformBinding.LightDirection,
            com.jme3.shader.UniformBinding.LightPosition,
            com.jme3.shader.UniformBinding.AmbientLightColor
        };
        for (com.jme3.shader.UniformBinding light : lights) {
            String name = "g_" + light;
            layout.add(name, "vec4", 1, false);
            shader.addUniformBinding(light);
            shader.getUniform(name).setValue(VarType.Vector4, new com.jme3.math.ColorRGBA(1, 2, 3, 4));
        }
        VulkanParameterStaging staging = new VulkanParameterStaging(layout);
        assertFalse(staging.onlyAutomatic(shader, shader.getBoundUniformsView()));
        staging.update(shader);
        VulkanParameterStaging.AutomaticValues owned = staging.createAutomaticValues(shader);
        assertTrue(owned.bindings.isEmpty());
        for (com.jme3.shader.UniformBinding light : lights) {
            shader.getUniform("g_" + light).setValue(VarType.Vector4, com.jme3.math.ColorRGBA.Black);
        }
        assertEquals(0, staging.updateAutomatic(owned));
        assertEquals(0, staging.updateAutomatic(shader));
        for (com.jme3.shader.UniformBinding light : lights) {
            assertEquals(1f, staging.bytes.getFloat(layout.members.get("g_" + light).offset));
        }
    }

    @Test
    void completeCapturePreservesLightsWhileRefreshingSelectedGlobals() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("m_Color", "vec3", 1, false);
        layout.add("g_LightIntensity", "float", 1, false);
        layout.add("g_ShadowReceive", "bool", 1, false);
        Shader shader = new Shader();
        shader.getUniform("m_Color").setValue(VarType.Vector3, new Vector3f(1, 2, 3));
        shader.getUniform("g_LightIntensity").setValue(VarType.Float, 2f);
        shader.getUniform("g_ShadowReceive").setValue(VarType.Boolean, true);
        VulkanParameterStaging shared = new VulkanParameterStaging(layout);
        shared.update(shader);
        VulkanParameterStaging owned = new VulkanParameterStaging(layout);
        owned.captureFrom(shared);
        shader.getUniform("m_Color").setValue(VarType.Vector3, new Vector3f(7, 8, 9));
        shader.getUniform("g_LightIntensity").setValue(VarType.Float, 5f);
        shader.getUniform("g_ShadowReceive").setValue(VarType.Boolean, false);
        shared.update(shader);
        VulkanParameterStaging.Globals globals = owned.selectGlobals(Set.of("g_ShadowReceive", "unused"));
        owned.updateGlobals(shader, globals);
        assertEquals(1f, owned.bytes.getFloat(0));
        assertEquals(2f, owned.bytes.getFloat(layout.members.get("g_LightIntensity").offset));
        assertEquals(0, owned.bytes.getInt(layout.members.get("g_ShadowReceive").offset));
        assertEquals(0, owned.updateGlobals(shader, globals));
        assertThrows(IllegalArgumentException.class, () -> shared.updateGlobals(shader, globals));
        owned.update(shader);
        assertEquals(7f, owned.bytes.getFloat(0));
    }
    @Test
    void materialSnapshotPreservesValuesWhileLightsChangeAndFallbackRestores() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("m_Color", "vec3", 1, false);
        layout.add("g_LightIntensity", "float", 1, false);
        layout.add("m_Array", "float", 2, true);
        Shader shader = new Shader();
        shader.getUniform("m_Color").setValue(VarType.Vector3, new Vector3f(1, 2, 3));
        shader.getUniform("m_Array").setValue(VarType.FloatArray, new float[]{7});
        shader.getUniform("g_LightIntensity").setValue(VarType.Float, 2f);
        VulkanParameterStaging a = new VulkanParameterStaging(layout);
        a.update(shader);
        VulkanParameterStaging.MaterialValues material = new VulkanParameterStaging.MaterialValues(a);
        shader.getUniform("m_Color").setValue(VarType.Vector3, new Vector3f(9, 8, 7));
        shader.getUniform("m_Array").setValue(VarType.FloatArray, new float[]{4, 5});
        shader.getUniform("g_LightIntensity").setValue(VarType.Float, 6f);
        VulkanParameterStaging b = new VulkanParameterStaging(layout);
        b.update(shader, material);
        assertEquals(1f, b.bytes.getFloat(0));
        assertEquals(6f, b.bytes.getFloat(layout.members.get("g_LightIntensity").offset));
        assertEquals(7f, b.bytes.getFloat(layout.members.get("m_Array").offset));
        assertEquals(0f, b.bytes.getFloat(layout.members.get("m_Array").offset + 16));
        assertEquals(0, b.update(shader, material));
        b.update(shader);
        assertEquals(9f, b.bytes.getFloat(0));
        b.update(shader, material);
        assertEquals(1f, b.bytes.getFloat(0));
        assertEquals(6f, b.bytes.getFloat(layout.members.get("g_LightIntensity").offset));
        assertEquals(1f, a.bytes.getFloat(0));
    }

    @Test
    void ownedAutomaticValuesSurviveSharedShaderChangesAndFallback() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("g_WorldMatrix", "mat4", 1, false);
        layout.add("m_Color", "vec3", 1, false);
        Shader shader = new Shader();
        shader.addUniformBinding(com.jme3.shader.UniformBinding.WorldMatrix);
        com.jme3.math.Matrix4f matrix = new com.jme3.math.Matrix4f();
        shader.getUniform("g_WorldMatrix").setValue(VarType.Matrix4, matrix);
        shader.getUniform("m_Color").setValue(VarType.Vector3, new Vector3f(1, 0, 0));
        VulkanParameterStaging staging = new VulkanParameterStaging(layout, layout.members.keySet(), true);
        staging.update(shader);
        VulkanParameterStaging.AutomaticValues owned = staging.createAutomaticValues(shader);
        assertEquals(1, owned.bindings.size());
        Uniform world = owned.bindings.get(0);
        assertNotSame(shader.getUniform("g_WorldMatrix"), world);
        world.setValue(VarType.Matrix4, matrix);
        assertEquals(0, staging.updateAutomatic(owned));
        long stableRevision = staging.revision();
        matrix.m03 = 10;
        shader.getUniform("g_WorldMatrix").setValue(VarType.Matrix4, matrix);
        shader.getUniform("m_Color").setValue(VarType.Vector3, new Vector3f(0, 1, 0));
        assertEquals(0, staging.updateAutomatic(owned));
        assertEquals(stableRevision, staging.revision());
        assertEquals(0, staging.bytes.getFloat(48));
        matrix.m03 = 4;
        world.setValue(VarType.Matrix4, matrix);
        assertEquals(1, staging.updateAutomatic(owned));
        assertEquals(4, staging.bytes.getFloat(48));
        assertEquals(10, ((com.jme3.math.Matrix4f) shader.getUniform("g_WorldMatrix").getValue()).m03);
        assertEquals(1, staging.bytes.getFloat(layout.members.get("m_Color").offset));
        staging.update(shader);
        assertEquals(1, staging.updateAutomatic(owned));
        assertEquals(4, staging.bytes.getFloat(48));
        assertEquals(0, staging.updateAutomatic(owned));
    }

    @Test
    void automaticValuesBelongToEachDrawAndIgnoreUnusedBindings() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("g_WorldMatrix", "mat4", 1, false);
        layout.add("g_Time", "float", 1, false);
        Shader shader = new Shader();
        shader.addUniformBinding(com.jme3.shader.UniformBinding.WorldMatrix);
        shader.addUniformBinding(com.jme3.shader.UniformBinding.Time);
        VulkanParameterStaging first = new VulkanParameterStaging(layout, Set.of("g_WorldMatrix"), true);
        VulkanParameterStaging second = new VulkanParameterStaging(layout, Set.of("g_WorldMatrix"), true);
        VulkanParameterStaging.AutomaticValues a = first.createAutomaticValues(shader);
        VulkanParameterStaging.AutomaticValues b = second.createAutomaticValues(shader);
        assertEquals(1, a.bindings.size());
        assertNotSame(a.bindings.get(0), b.bindings.get(0));
        com.jme3.math.Matrix4f matrix = new com.jme3.math.Matrix4f();
        matrix.m13 = 3;
        a.bindings.get(0).setValue(VarType.Matrix4, matrix);
        first.updateAutomatic(a);
        matrix.m13 = 9;
        b.bindings.get(0).setValue(VarType.Matrix4, matrix);
        second.updateAutomatic(b);
        assertEquals(3, first.bytes.getFloat(52));
        assertEquals(9, second.bytes.getFloat(52));
        assertEquals(0, first.updateAutomatic(a));
    }

    @Test
    void automaticRefreshNeverCopiesAnotherMaterialsColor() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("g_WorldMatrix", "mat4", 1, false);
        layout.add("m_Color", "vec3", 1, false);
        Shader shader = new Shader();
        shader.addUniformBinding(com.jme3.shader.UniformBinding.WorldMatrix);
        com.jme3.math.Matrix4f matrix = new com.jme3.math.Matrix4f();
        shader.getUniform("g_WorldMatrix").setValue(VarType.Matrix4, matrix);
        shader.getUniform("m_Color").setValue(VarType.Vector3, new Vector3f(1, 0, 0));
        VulkanParameterStaging first = new VulkanParameterStaging(layout, layout.members.keySet(), true);
        first.update(shader);
        shader.getUniform("m_Color").setValue(VarType.Vector3, new Vector3f(0, 1, 0));
        matrix.m03 = 7;
        shader.getUniform("g_WorldMatrix").setValue(VarType.Matrix4, matrix);
        assertEquals(1, first.updateAutomatic(shader));
        assertEquals(7, first.bytes.getFloat(48));
        int color = layout.members.get("m_Color").offset;
        assertEquals(1, first.bytes.getFloat(color));
        assertEquals(0, first.bytes.getFloat(color + 4));
        assertEquals(0, first.updateAutomatic(shader));
    }

    @Test
    void sourceOwnedStateSurvivesOtherObjectsChangingTheSharedShader() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("g_World", "mat4", 1, false);
        layout.add("m_Color", "vec3", 1, false);
        Shader shader = new Shader();
        VulkanParameterStaging first = new VulkanParameterStaging(layout, layout.members.keySet(), true);
        VulkanParameterStaging second = new VulkanParameterStaging(layout, layout.members.keySet(), true);
        com.jme3.math.Matrix4f matrix = new com.jme3.math.Matrix4f();
        shader.getUniform("g_World").setValue(VarType.Matrix4, matrix);
        shader.getUniform("m_Color").setValue(VarType.Vector3, new Vector3f(1, 2, 3));
        first.update(shader);
        long firstVersion = first.revision();
        matrix.m03 = 10;
        shader.getUniform("g_World").setValue(VarType.Matrix4, matrix);
        second.update(shader);
        matrix.m03 = 0;
        shader.getUniform("g_World").setValue(VarType.Matrix4, matrix);
        assertEquals(0, first.update(shader));
        assertEquals(firstVersion, first.revision());
        matrix.m13 = 4;
        shader.getUniform("g_World").setValue(VarType.Matrix4, matrix);
        assertEquals(1, first.update(shader));
        assertEquals(4f, first.bytes.getFloat(52));
        assertEquals(10f, second.bytes.getFloat(48));
    }

    @Test
    void sourceOwnedComparisonPreservesSignedZeroAndShortenedArrays() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("m_Value", "float", 1, false);
        layout.add("m_Array", "float", 3, true);
        Shader shader = new Shader();
        VulkanParameterStaging state = new VulkanParameterStaging(layout, layout.members.keySet(), true);
        shader.getUniform("m_Value").setValue(VarType.Float, -0f);
        shader.getUniform("m_Array").setValue(VarType.FloatArray, new float[]{2, 3, 4});
        state.update(shader);
        assertEquals(Float.floatToRawIntBits(-0f), state.bytes.getInt(0));
        shader.getUniform("m_Value").setValue(VarType.Float, 0f);
        shader.getUniform("m_Array").setValue(VarType.FloatArray, new float[]{9});
        state.update(shader);
        assertEquals(0, state.bytes.getInt(0));
        int offset = layout.members.get("m_Array").offset;
        assertEquals(9f, state.bytes.getFloat(offset));
        assertEquals(0f, state.bytes.getFloat(offset + 16));
        assertEquals(0f, state.bytes.getFloat(offset + 32));
        long unchanged = state.revision();
        shader.getUniform("m_Array").setValue(VarType.FloatArray, new float[]{9});
        assertEquals(0, state.update(shader));
        assertEquals(unchanged, state.revision());
    }

    @Test
    void sourceOwnedMatrixAndIntegerArraysCompareTheirStridesAndTails() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("m_Matrices", "mat3", 2, true);
        layout.add("m_Indices", "int", 3, true);
        Shader shader = new Shader();
        VulkanParameterStaging state = new VulkanParameterStaging(layout, layout.members.keySet(), true);
        com.jme3.math.Matrix3f[] matrices = {new com.jme3.math.Matrix3f(), new com.jme3.math.Matrix3f()};
        shader.getUniform("m_Matrices").setValue(VarType.Matrix3Array, matrices);
        shader.getUniform("m_Indices").setValue(VarType.IntArray, new int[]{1, 2, 3});
        assertEquals(2, state.update(shader));
        shader.getUniform("m_Matrices").setValue(VarType.Matrix3Array, matrices);
        shader.getUniform("m_Indices").setValue(VarType.IntArray, new int[]{1, 2, 3});
        assertEquals(0, state.update(shader));
        matrices[1].set(1, 2, 7);
        shader.getUniform("m_Matrices").setValue(VarType.Matrix3Array, matrices);
        assertEquals(1, state.update(shader));
        assertEquals(7f, state.bytes.getFloat(48 + 32 + 4));
    }
    @Test
    void inactiveMembersDoNotCreateUniformsOrChangeBlockOffsets() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("m_Unused", "mat4", 1, false);
        layout.add("m_Color", "vec3", 1, false);
        Shader shader = new Shader();
        shader.getUniform("m_Color").setValue(VarType.Vector3, new Vector3f(2, 3, 4));
        VulkanParameterStaging staging = new VulkanParameterStaging(layout, Set.of("m_Color"));
        assertEquals(1, staging.update(shader));
        assertNull(shader.getUniformMap().get("m_Unused"));
        assertEquals(layout.byteSize(), staging.bytes.remaining());
        assertEquals(0f, staging.bytes.getFloat(0));
        assertEquals(2f, staging.bytes.getFloat(64));
        assertEquals(0, staging.update(shader));
    }

    @Test
    void partialFailureInvalidatesThePreviousGpuSnapshot() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("m_First", "float", 1, false);
        layout.add("m_Second", "vec3", 1, false);
        Shader shader = new Shader();
        shader.getUniform("m_First").setValue(VarType.Float, 1f);
        shader.getUniform("m_Second").setValue(VarType.Vector3, new Vector3f(2, 3, 4));
        VulkanParameterStaging staging = new VulkanParameterStaging(layout);
        staging.update(shader);
        long previous = staging.revision();
        shader.getUniform("m_First").setValue(VarType.Float, 5f);
        Uniform incompatible = new Uniform();
        incompatible.setName("m_Second");
        incompatible.setValue(VarType.Float, 6f);
        shader.getUniformMap().put("m_Second", incompatible);
        assertThrows(IllegalArgumentException.class, () -> staging.update(shader));
        assertNotEquals(previous, staging.revision());
        shader.removeUniform("m_Second");
        shader.getUniform("m_Second").setValue(VarType.Vector3, new Vector3f(7, 8, 9));
        staging.update(shader);
        assertEquals(5f, staging.bytes.getFloat(0));
        assertEquals(7f, staging.bytes.getFloat(16));
    }

    @Test
    void preservesAdjacentValuesAndIndependentConsumers() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("m_Direction", "vec3", 1, false);
        layout.add("m_Scale", "float", 1, false);
        Shader shader = new Shader();
        shader.getUniform("m_Direction").setValue(VarType.Vector3, new Vector3f(1, 2, 3));
        Uniform scale = shader.getUniform("m_Scale");
        scale.setValue(VarType.Float, 4f);
        VulkanParameterStaging a = new VulkanParameterStaging(layout);
        VulkanParameterStaging b = new VulkanParameterStaging(layout);
        assertEquals(2, a.update(shader));
        assertEquals(2, b.update(shader));
        long unchanged = a.revision();
        assertEquals(0, a.update(shader));
        assertEquals(unchanged, a.revision());
        scale.setValue(VarType.Float, 7f);
        scale.clearUpdateNeeded();
        assertEquals(1, a.update(shader));
        assertNotEquals(unchanged, a.revision());
        assertEquals(1, b.update(shader));
        assertEquals(3f, a.bytes.getFloat(8));
        assertEquals(7f, a.bytes.getFloat(12));
        shader.getUniform("m_Direction").clearValue();
        assertEquals(1, a.update(shader));
        assertEquals(0f, a.bytes.getFloat(8));
        assertEquals(7f, a.bytes.getFloat(12));
    }

    @Test
    void shortenedArraysAndReplacedUniformsDoNotKeepOldContents() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("m_Values", "float", 3, true);
        Shader shader = new Shader();
        Uniform values = shader.getUniform("m_Values");
        values.setValue(VarType.FloatArray, new float[]{2, 3, 4});
        VulkanParameterStaging staging = new VulkanParameterStaging(layout);
        staging.update(shader);
        assertEquals(4f, staging.bytes.getFloat(32));
        values.setValue(VarType.FloatArray, new float[]{9});
        staging.update(shader);
        assertEquals(9f, staging.bytes.getFloat(0));
        assertEquals(0f, staging.bytes.getFloat(16));
        assertEquals(0f, staging.bytes.getFloat(32));
        shader.getUniformMap().remove("m_Values");
        staging.update(shader);
        assertEquals(0f, staging.bytes.getFloat(0));
        assertEquals(0, staging.update(shader));
    }

    @Test
    void borrowedValuesRequireNotificationAndCustomUniformsStayConservative() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("m_Direction", "vec3", 1, false);
        Shader shader = new Shader();
        Uniform value = shader.getUniform("m_Direction");
        value.setValue(VarType.Vector3, new Vector3f(1, 2, 3));
        VulkanParameterStaging staging = new VulkanParameterStaging(layout);
        staging.update(shader);
        ((Vector3f) value.getValue()).x = 5;
        value.markValueChanged();
        assertEquals(1, staging.update(shader));
        assertEquals(5f, staging.bytes.getFloat(0));
        Uniform custom = new Uniform() { };
        custom.setName("m_Direction");
        custom.setValue(VarType.Vector3, new Vector3f(6, 7, 8));
        shader.getUniformMap().put("m_Direction", custom);
        staging.update(shader);
        ((Vector3f) custom.getValue()).z = 12;
        assertEquals(1, staging.update(shader));
        assertEquals(12f, staging.bytes.getFloat(8));
    }
}
