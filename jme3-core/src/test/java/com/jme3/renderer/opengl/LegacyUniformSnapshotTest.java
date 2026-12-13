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

import com.jme3.math.ColorRGBA;
import com.jme3.math.Matrix3f;
import com.jme3.math.Matrix4f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.shader.Shader;
import com.jme3.shader.Uniform;
import com.jme3.shader.UniformBinding;
import com.jme3.shader.VarType;
import com.jme3.texture.Texture2D;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.*;

class LegacyUniformSnapshotTest {
    @ParameterizedTest
    @EnumSource(value = VarType.class, names = {"Matrix3", "Matrix4"})
    void matrixReuseChecksEveryJavaComponentIncludingSignedZeroAndNanPayloads(VarType type) {
        Shader shader = new Shader();
        Uniform source = shader.getUniform("m_matrix");
        int side = type == VarType.Matrix3 ? 3 : 4;
        source.setValue(type, side == 3 ? new Matrix3f().zero() : new Matrix4f().zero());
        LegacyUniformSnapshot.CapturePlan plan = new LegacyUniformSnapshot.CapturePlan(
                shader, java.util.Set.of("m_matrix"));
        LegacyUniformSnapshot previous = plan.captureMatched(shader, LegacyUniformSnapshot.empty());
        for (int row = 0; row < side; row++) {
            for (int column = 0; column < side; column++) {
                for (int bits : new int[]{0x80000000, 0x7fc00001, 0x7fc00002, 0}) {
                    float changed = Float.intBitsToFloat(bits);
                    if (side == 3) {
                        ((Matrix3f) source.getValue()).set(row, column, changed);
                    } else {
                        ((Matrix4f) source.getValue()).set(row, column, changed);
                    }
                    // Packed upload data is deliberately untouched: Java values
                    // and raw packed values are independently mutable.
                    assertFalse(plan.matchesValues(shader, previous));
                    assertEquals(LegacyUniformSnapshot.CapturePlan.MATCH_LAYOUT,
                            plan.validateAndMatch(shader, previous));
                    LegacyUniformSnapshot next = plan.captureMatched(shader, previous);
                    assertNotSame(previous, next);
                    assertTrue(plan.matchesValues(shader, next));
                    assertEquals(LegacyUniformSnapshot.CapturePlan.MATCH_LAYOUT
                            | LegacyUniformSnapshot.CapturePlan.MATCH_VALUES, plan.validateAndMatch(shader, next));
                    assertSame(next, plan.captureMatched(shader, next));
                    previous = next;
                }
            }
        }
    }

    @Test
    void combinedCaptureValidationChecksFlagsAfterAnEarlyValueMismatch() {
        Shader shader = new Shader();
        Uniform gain = shader.getUniform("m_gain");
        gain.setValue(VarType.Float, 2f);
        Uniform inactive = shader.getUniform("m_inactive");
        LegacyUniformSnapshot.CapturePlan plan = new LegacyUniformSnapshot.CapturePlan(
                shader, java.util.Set.of("m_gain"));
        LegacyUniformSnapshot captured = plan.captureMatched(shader, LegacyUniformSnapshot.empty());
        gain.setValue(VarType.Float, 3f);
        assertEquals(LegacyUniformSnapshot.CapturePlan.MATCH_LAYOUT, plan.validateAndMatch(shader, captured));
        inactive.setBindlessSampler(true);
        assertThrows(UnsupportedOperationException.class, () -> plan.validateAndMatch(shader, captured));
        inactive.setBindlessSampler(false);
        gain.setName("m_changed");
        assertEquals(0, plan.validateAndMatch(shader, captured));
        inactive.setTextureHandle(0xfedcba9876543210L);
        assertThrows(UnsupportedOperationException.class, () -> plan.validateAndMatch(shader, captured));
    }

    @Test
    void combinedCaptureValidationHandlesInactiveSlotsAndDifferentCandidateLayouts() {
        Shader shader = new Shader();
        Uniform inactive = new Uniform() {
            @Override
            public Object getValue() {
                throw new AssertionError("Inactive payload must not be read");
            }
        };
        inactive.setName("m_inactive");
        inactive.setValue(VarType.Float, 9f);
        shader.getUniformMap().put("m_inactive", inactive);
        shader.getUniform("m_gain").setValue(VarType.Float, 2f);
        shader.getUniform("m_untyped");
        Uniform array = shader.getUniform("m_array");
        array.setValue(VarType.FloatArray, new float[]{1, 2, 3});
        LegacyUniformSnapshot.CapturePlan plan = new LegacyUniformSnapshot.CapturePlan(
                shader, java.util.Set.of("m_gain", "m_array"));
        LegacyUniformSnapshot captured = plan.captureMatched(shader, LegacyUniformSnapshot.empty());
        assertEquals(3, plan.validateAndMatch(shader, captured));
        assertEquals(1, plan.validateAndMatch(shader, LegacyUniformSnapshot.empty()));
        Shader other = new Shader();
        other.getUniform("m_other").setValue(VarType.Float, 2f);
        other.getUniform("m_array").setValue(VarType.FloatArray, new float[]{1, 2, 3});
        assertEquals(1, plan.validateAndMatch(shader, LegacyUniformSnapshot.capture(other)));
        array.getMultiData().put(2, -0f);
        assertEquals(1, plan.validateAndMatch(shader, captured));
        Uniform replacement = new Uniform();
        replacement.setName("m_gain");
        replacement.setValue(VarType.Int, 2);
        shader.getUniformMap().put("m_gain", replacement);
        assertEquals(0, plan.validateAndMatch(shader, captured));
    }

    @Test
    void cachedLayoutRequiresSupportedTypesBeforeItCanSkipRepeatedTypeChecks() {
        Shader shader = new Shader();
        shader.getUniform("m_texture").setValue(VarType.Texture2D, new Texture2D());
        assertThrows(UnsupportedOperationException.class,
                () -> new LegacyUniformSnapshot.CapturePlan(shader, java.util.Set.of()));
    }

    @Test
    void warmCaptureLayoutStillRejectsInactiveHandlesAndValidatesAfterMismatch() {
        Shader shader = new Shader();
        Uniform gain = shader.getUniform("m_gain");
        gain.setValue(VarType.Float, 2f);
        Uniform inactive = shader.getUniform("m_inactive");
        LegacyUniformSnapshot.CapturePlan plan = new LegacyUniformSnapshot.CapturePlan(
                shader, java.util.Set.of("m_gain"));
        assertTrue(plan.matchesAndValidate(shader));

        inactive.setBindlessSampler(true);
        assertThrows(UnsupportedOperationException.class, () -> plan.matchesAndValidate(shader));
        inactive.setBindlessSampler(false);
        gain.setName("m_changed");
        assertFalse(plan.matchesAndValidate(shader));
        inactive.setTextureHandle(0xfedcba9876543210L);
        assertThrows(UnsupportedOperationException.class, () -> plan.matchesAndValidate(shader));
        assertThrows(UnsupportedOperationException.class, () -> LegacyUniformSnapshot.validateNumerical(shader));

        inactive.setValue(VarType.Int, 0);
        shader.getUniform("m_extra");
        assertFalse(plan.matchesAndValidate(shader));
        shader.getUniform("m_extra").setValue(VarType.Texture2D, new Texture2D());
        assertThrows(UnsupportedOperationException.class, () -> plan.matchesAndValidate(shader));
    }

    @Test
    void snapshotSizeFollowsCapturedArrayRangeAndPreservedPrefixTail() {
        Shader shader = new Shader();
        Uniform array = shader.getUniform("m_array");
        array.setValue(VarType.FloatArray, new float[]{1, 2, 3});
        shader.getUniform("m_gain").setValue(VarType.Float, 1f);
        LegacyUniformSnapshot first = LegacyUniformSnapshot.capture(shader);
        assertEquals(16, first.byteSize());
        array.setValue(VarType.FloatArray, new float[]{9});
        LegacyUniformSnapshot shortPrefix = LegacyUniformSnapshot.capture(shader);
        assertEquals(8, shortPrefix.byteSize());
        assertEquals(16, shortPrefix.overPrefixes(first).byteSize());
        assertEquals(16, first.byteSize());
        assertEquals(0, LegacyUniformSnapshot.empty().byteSize());
    }

    @Test
    void linkedCapturePlanKeepsActivePrefixHistoryAndRevalidatesSourceAliases() {
        Shader shader = new Shader();
        Uniform inactive = new Uniform() {
            @Override
            public Object getValue() {
                throw new AssertionError("Inactive payload must not be copied");
            }
        };
        inactive.setName("m_inactive");
        inactive.setValue(VarType.Float, 2f);
        shader.getUniformMap().put("m_inactive", inactive);
        shader.getUniform("m_gain").setValue(VarType.Float, 3f);
        shader.getUniform("m_array").setValue(VarType.FloatArray, new float[]{1, 2, 3});
        java.util.Set<String> active = java.util.Set.of("m_gain", "m_array");
        LegacyUniformSnapshot.CapturePlan plan = new LegacyUniformSnapshot.CapturePlan(shader, active);
        assertTrue(plan.matches(shader));
        LegacyUniformSnapshot first = plan.captureMatched(shader, LegacyUniformSnapshot.empty());
        assertEquals(2, first.size());
        shader.getUniform("m_array").setValue(VarType.FloatArray, new float[]{9});
        assertTrue(plan.matches(shader));
        LegacyUniformSnapshot next = plan.captureMatched(shader, first).overPrefixes(first);
        Uniform[] execution = next.createExecutionUniforms();
        try {
            assertEquals(3f, execution[0].getValue());
            assertArrayEquals(new float[]{9, 2, 3}, floats(execution[1]));
        } finally {
            LegacyUniformSnapshot.releaseExecutionUniforms(execution);
        }
        shader.getUniform("m_array[0]");
        assertFalse(plan.matches(shader));
        plan = new LegacyUniformSnapshot.CapturePlan(shader, active);
        shader.getUniform("m_array[0]").setValue(VarType.FloatArray, new float[]{4});
        assertFalse(plan.matches(shader));
        assertThrows(IllegalArgumentException.class, () -> new LegacyUniformSnapshot.CapturePlan(shader, active));
    }

    @Test
    void linkedMatrixCaptureReusesOnlyUnchangedJavaAndPackedValues() {
        Shader shader = new Shader();
        Uniform matrix = shader.getUniform("m_matrix");
        matrix.setValue(VarType.Matrix4, new Matrix4f());
        LegacyUniformSnapshot history = LegacyUniformSnapshot.capture(shader)
                .overPrefixes(LegacyUniformSnapshot.empty());
        LegacyUniformSnapshot.CapturePlan plan = new LegacyUniformSnapshot.CapturePlan(
                shader, java.util.Collections.singleton("m_matrix"));
        assertSame(history, plan.captureMatched(shader, history));
        matrix.clearUpdateNeeded();
        matrix.getMultiData().put(12, -0f);
        LegacyUniformSnapshot packedChange = plan.captureMatched(shader, history);
        assertNotSame(history, packedChange);
        assertFalse(matrix.isUpdateNeeded());
        ((Matrix4f) matrix.getValue()).m03 = 7f;
        LegacyUniformSnapshot javaChange = plan.captureMatched(shader, packedChange);
        assertNotSame(packedChange, javaChange);
        assertSame(javaChange, plan.captureMatched(shader, javaChange));
        Uniform[] old = history.createExecutionUniforms();
        Uniform[] changed = javaChange.createExecutionUniforms();
        try {
            assertEquals(0, Float.floatToRawIntBits(old[0].getMultiData().get(12)));
            assertEquals(Integer.MIN_VALUE, Float.floatToRawIntBits(changed[0].getMultiData().get(12)));
            assertEquals(7f, ((Matrix4f) changed[0].getValue()).m03);
            matrix.clearValue();
            LegacyUniformSnapshot cleared = plan.captureMatched(shader, javaChange);
            assertNotSame(javaChange, cleared);
            assertSame(cleared, plan.captureMatched(shader, cleared));
        } finally {
            LegacyUniformSnapshot.releaseExecutionUniforms(old);
            LegacyUniformSnapshot.releaseExecutionUniforms(changed);
        }
    }

    @Test
    void incrementalVectorsPreserveSignedZeroAndNanPayloadsWithoutSharingMutableValues() {
        Shader shader = new Shader();
        Uniform source = shader.getUniform("m_vector");
        source.setValue(VarType.Vector3, new Vector3f(0f, Float.intBitsToFloat(0x7fc00001), 3f));
        source.clearUpdateNeeded();
        LegacyUniformSnapshot first = LegacyUniformSnapshot.capture(shader);
        LegacyUniformSnapshot unchanged = LegacyUniformSnapshot.capture(shader, first);
        Vector3f mutable = (Vector3f) source.getValue();
        mutable.x = -0f;
        mutable.y = Float.intBitsToFloat(0x7fc00002);
        LegacyUniformSnapshot changed = LegacyUniformSnapshot.capture(shader, unchanged);
        Uniform[] before = unchanged.createExecutionUniforms();
        Uniform[] after = changed.createExecutionUniforms();
        try {
            Vector3f oldValue = (Vector3f) before[0].getValue();
            assertEquals(0, Float.floatToRawIntBits(oldValue.x));
            assertEquals(0x7fc00001, Float.floatToRawIntBits(oldValue.y));
            ((Vector3f) after[0].getValue()).set(5, 6, 7);
            changed.restoreExecutionUniforms(after);
            Vector3f newValue = (Vector3f) after[0].getValue();
            assertEquals(Integer.MIN_VALUE, Float.floatToRawIntBits(newValue.x));
            assertEquals(0x7fc00002, Float.floatToRawIntBits(newValue.y));
            assertFalse(source.isUpdateNeeded());
            assertNotSame(mutable, newValue);
        } finally {
            LegacyUniformSnapshot.releaseExecutionUniforms(before);
            LegacyUniformSnapshot.releaseExecutionUniforms(after);
        }
    }

    @Test
    void reusablePrefixPlanKeepsDefaultsAliasesAndChangingArrayPrefixLengths() {
        Shader defaults = new Shader();
        defaults.getUniform("m_default").setValue(VarType.Float, 5f);
        defaults.getUniform("m_values[0]").setValue(VarType.FloatArray, new float[]{1, 2, 3});
        defaults.getUniform("m_gain").setValue(VarType.Float, 2f);
        LegacyUniformSnapshot base = LegacyUniformSnapshot.capture(defaults);
        Shader source = new Shader();
        source.getUniform("m_gain").setValue(VarType.Float, 7f);
        source.getUniform("m_values").setValue(VarType.FloatArray, new float[]{9});
        LegacyUniformSnapshot first = LegacyUniformSnapshot.capture(source);
        LegacyUniformSnapshot.PrefixPlan plan = first.planOverPrefixes(base);
        source.getUniform("m_values").setValue(VarType.FloatArray, new float[]{10, 11});
        source.getUniform("m_gain").setValue(VarType.Float, 8f);
        LegacyUniformSnapshot next = LegacyUniformSnapshot.capture(source);
        assertTrue(plan.matches(next));
        Uniform[] before = plan.apply(first).createExecutionUniforms();
        Uniform[] after = plan.apply(next).createExecutionUniforms();
        try {
            assertEquals(5f, after[0].getValue());
            assertArrayEquals(new float[]{9, 2, 3}, floats(before[1]));
            assertArrayEquals(new float[]{10, 11, 3}, floats(after[1]));
            assertEquals(7f, before[2].getValue());
            assertEquals(8f, after[2].getValue());
        } finally {
            LegacyUniformSnapshot.releaseExecutionUniforms(before);
            LegacyUniformSnapshot.releaseExecutionUniforms(after);
        }
        source.getUniform("m_values[0]").setValue(VarType.FloatArray, new float[]{12});
        LegacyUniformSnapshot alias = LegacyUniformSnapshot.capture(source);
        assertFalse(plan.matches(alias));
        assertThrows(IllegalArgumentException.class, () -> plan.apply(alias));
        assertThrows(IllegalArgumentException.class, () -> alias.planOverPrefixes(base));
    }

    @Test
    void prefixReplayRestoresBothArrayTailsAndMatrixStateWithoutTouchingSources() {
        Shader defaults = new Shader();
        defaults.getUniform("m_default").setValue(VarType.Float, 5f);
        defaults.getUniform("m_values[0]").setValue(VarType.FloatArray, new float[]{1, 2, 3});
        defaults.getUniform("m_ints[0]").setValue(VarType.IntArray, new int[]{4, 5, 6});
        Shader source = new Shader();
        source.getUniform("m_values").setValue(VarType.FloatArray, new float[]{9});
        source.getUniform("m_ints").setValue(VarType.IntArray, new int[]{10});
        Uniform matrix = source.getUniform("m_matrix");
        matrix.setValue(VarType.Matrix4, new Matrix4f());
        LegacyUniformSnapshot first = LegacyUniformSnapshot.capture(source);
        LegacyUniformSnapshot.PrefixPlan plan = first.planOverPrefixes(LegacyUniformSnapshot.capture(defaults));
        Uniform[] execution = plan.apply(first).createExecutionUniforms();
        source.getUniform("m_values").setValue(VarType.FloatArray, new float[]{20, 21, 22, 23});
        source.getUniform("m_ints").setValue(VarType.IntArray, new int[]{30, 31});
        matrix.clearValue();
        matrix.clearUpdateNeeded();
        LegacyUniformSnapshot changed = LegacyUniformSnapshot.capture(source);
        try {
            execution[0].setValue(VarType.Float, 90f);
            execution[3].setLocation(42);
            assertTrue(plan.restoreIfCompatible(changed, execution));
            assertEquals(5f, execution[0].getValue());
            assertArrayEquals(new float[]{20, 21, 22, 23}, floats(execution[1]));
            assertEquals(IntBuffer.wrap(new int[]{30, 31, 6}), execution[2].getValue());
            assertNull(execution[3].getValue());
            assertEquals(42, execution[3].getLocation());
            assertTrue(plan.restoreIfCompatible(first, execution));
            assertArrayEquals(new float[]{9, 2, 3}, floats(execution[1]));
            assertEquals(IntBuffer.wrap(new int[]{10, 5, 6}), execution[2].getValue());
            assertEquals(new Matrix4f(), execution[3].getValue());
            assertTrue(execution[3].isUpdateNeeded());
            assertNull(matrix.getValue());
            assertFalse(matrix.isUpdateNeeded());
        } finally {
            LegacyUniformSnapshot.releaseExecutionUniforms(execution);
        }
        assertFalse(plan.restoreIfCompatible(first, execution));
    }

    @Test
    void privatePrefixReplayReusesAppliedValuesButPreservesInvalidationAndDefaultTails() {
        Shader defaults = new Shader();
        defaults.getUniform("m_values").setValue(VarType.FloatArray, new float[]{1, 2, 3});
        Shader source = new Shader();
        source.getUniform("m_values").setValue(VarType.FloatArray, new float[]{9});
        LegacyUniformSnapshot value = LegacyUniformSnapshot.capture(source);
        LegacyUniformSnapshot.PrefixPlan plan = value.planOverPrefixes(LegacyUniformSnapshot.capture(defaults));
        Uniform[] execution = plan.apply(value).createExecutionUniforms();
        try {
            assertTrue(plan.restoreOwnedIfCompatible(value, execution));
            execution[0].clearUpdateNeeded();
            assertTrue(plan.restoreOwnedIfCompatible(value, execution));
            assertFalse(execution[0].isUpdateNeeded());
            assertArrayEquals(new float[]{9, 2, 3}, floats(execution[0]));
            execution[0].setValue(VarType.FloatArray, new float[]{88, 88, 88});
            assertTrue(plan.restoreOwnedIfCompatible(value, execution));
            assertTrue(execution[0].isUpdateNeeded());
            assertArrayEquals(new float[]{9, 2, 3}, floats(execution[0]));
            execution[0].clearUpdateNeeded();
            defaults.getUniform("m_values").setValue(VarType.FloatArray, new float[]{1, 4, 5});
            var otherTail = value.planOverPrefixes(LegacyUniformSnapshot.capture(defaults));
            assertTrue(otherTail.restoreOwnedIfCompatible(value, execution));
            assertTrue(execution[0].isUpdateNeeded());
            assertArrayEquals(new float[]{9, 4, 5}, floats(execution[0]));
            execution[0].clearUpdateNeeded();
            execution[0].getMultiData().put(0, 77);
            assertTrue(plan.restoreIfCompatible(value, execution));
            assertArrayEquals(new float[]{9, 2, 3}, floats(execution[0]),
                    "Externally accessible restoration still copies every value");
        } finally {
            LegacyUniformSnapshot.releaseExecutionUniforms(execution);
        }
        assertFalse(plan.restoreOwnedIfCompatible(value, execution));
    }

    @Test
    void prefixReplayRejectsAnIncompatibleTargetBeforeMutatingAnyEarlierTarget() {
        Shader source = new Shader();
        source.getUniform("m_a").setValue(VarType.Float, 1f);
        source.getUniform("m_b").setValue(VarType.Float, 2f);
        LegacyUniformSnapshot first = LegacyUniformSnapshot.capture(source);
        LegacyUniformSnapshot.PrefixPlan plan = first.planOverPrefixes(LegacyUniformSnapshot.capture(new Shader()));
        Uniform[] execution = first.createExecutionUniforms();
        source.getUniform("m_a").setValue(VarType.Float, 3f);
        source.getUniform("m_b").setValue(VarType.Float, 4f);
        LegacyUniformSnapshot changed = LegacyUniformSnapshot.capture(source);
        try {
            assertFalse(plan.restoreIfCompatible(changed, null));
            assertFalse(plan.restoreIfCompatible(changed, new Uniform[]{execution[0]}));
            assertFalse(plan.restoreIfCompatible(changed, new Uniform[]{execution[0], source.getUniform("m_b")}));
            assertEquals(1f, execution[0].getValue());
            execution[1].setName("wrong");
            assertFalse(plan.restoreIfCompatible(changed, execution));
            assertEquals(1f, execution[0].getValue());
            source.getUniform("m_c").setValue(VarType.Float, 5f);
            LegacyUniformSnapshot layoutChange = LegacyUniformSnapshot.capture(source);
            assertThrows(IllegalArgumentException.class, () -> plan.restoreIfCompatible(layoutChange, execution));
            assertEquals(1f, execution[0].getValue());
        } finally {
            LegacyUniformSnapshot.releaseExecutionUniforms(execution);
        }
    }

    @Test
    void incrementalCaptureDetectsCleanPackedMutationsAndPreservesEarlierValues() {
        Shader shader = new Shader();
        Uniform array = shader.getUniform("m_values");
        array.setValue(VarType.FloatArray, new float[]{1, 2, 3});
        Uniform scalar = shader.getUniform("m_scalar");
        scalar.setValue(VarType.Float, 0f);
        LegacyUniformSnapshot first = LegacyUniformSnapshot.capture(shader);
        LegacyUniformSnapshot unchanged = LegacyUniformSnapshot.capture(shader, first);
        array.clearUpdateNeeded();
        scalar.clearUpdateNeeded();
        array.getMultiData().put(1, 7f);
        scalar.setValue(VarType.Float, -0f);
        LegacyUniformSnapshot changed = LegacyUniformSnapshot.capture(shader, unchanged);
        Uniform[] before = first.createExecutionUniforms();
        Uniform[] after = changed.createExecutionUniforms();
        try {
            assertArrayEquals(new float[]{1, 2, 3}, floats(before[0]));
            assertArrayEquals(new float[]{1, 7, 3}, floats(after[0]));
            assertEquals(0, Float.floatToRawIntBits((Float) before[1].getValue()));
            assertEquals(Integer.MIN_VALUE, Float.floatToRawIntBits((Float) after[1].getValue()));
            assertFalse(array.isUpdateNeeded());
            assertEquals(0, array.getMultiData().position());
        } finally {
            LegacyUniformSnapshot.releaseExecutionUniforms(before);
            LegacyUniformSnapshot.releaseExecutionUniforms(after);
        }
    }

    @Test
    void repeatedLayoutsKeepArrayTailsAndRejectTypeChangesAndAliases() {
        Shader shader = new Shader();
        shader.getUniform("m_values").setValue(VarType.FloatArray, new float[]{1, 2, 3});
        shader.getUniform("m_gain").setValue(VarType.Float, 4f);
        LegacyUniformSnapshot history = LegacyUniformSnapshot.capture(shader)
                .overPrefixes(LegacyUniformSnapshot.empty());
        shader.getUniform("m_values").setValue(VarType.FloatArray, new float[]{9});
        shader.getUniform("m_gain").setValue(VarType.Float, 8f);
        LegacyUniformSnapshot result = LegacyUniformSnapshot.capture(shader).overPrefixes(history);
        Uniform[] execution = result.createExecutionUniforms();
        try {
            assertArrayEquals(new float[]{9, 2, 3}, floats(execution[0]));
            assertEquals(8f, execution[1].getValue());
        } finally {
            LegacyUniformSnapshot.releaseExecutionUniforms(execution);
        }
        Shader changedType = new Shader();
        changedType.getUniform("m_values").setValue(VarType.FloatArray, new float[]{9});
        changedType.getUniform("m_gain").setValue(VarType.Int, 8);
        assertThrows(IllegalArgumentException.class,
                () -> LegacyUniformSnapshot.capture(changedType).overPrefixes(result));
        shader.getUniform("m_values[0]").setValue(VarType.FloatArray, new float[]{7});
        assertThrows(IllegalArgumentException.class,
                () -> LegacyUniformSnapshot.capture(shader).overPrefixes(result));
    }

    @Test
    void capturesCleanUniformsWithoutChangingSourceFlagsOrLocations() {
        Shader shader = new Shader();
        shader.getUniform("m_untyped");
        Uniform source = shader.getUniform("m_gain");
        source.setValue(VarType.Float, 2f);
        source.setBinding(UniformBinding.Time);
        source.setLocation(17);
        source.clearSetByCurrentMaterial();
        source.clearUpdateNeeded();

        LegacyUniformSnapshot snapshot = LegacyUniformSnapshot.capture(shader);
        assertEquals(1, snapshot.size());
        Uniform[] execution = snapshot.createExecutionUniforms();
        assertEquals("m_gain", execution[0].getName());
        assertEquals(2f, execution[0].getValue());
        assertEquals(UniformBinding.Time, execution[0].getBinding());
        assertFalse(execution[0].isSetByCurrentMaterial());
        assertEquals(Uniform.LOC_UNKNOWN, execution[0].getLocation());
        assertTrue(execution[0].isUpdateNeeded());

        execution[0].setLocation(25);
        execution[0].clearUpdateNeeded();
        snapshot.restoreExecutionUniforms(execution);
        assertEquals(25, execution[0].getLocation());
        assertTrue(execution[0].isUpdateNeeded());
        assertEquals(17, source.getLocation());
        assertFalse(source.isUpdateNeeded());
        assertFalse(source.isSetByCurrentMaterial());
        assertEquals(2f, source.getValue());
    }

    @Test
    void scalarVectorsColorsAndQuaternionsNeverShareMutableValues() {
        Shader shader = new Shader();
        shader.getUniform("m_float").setValue(VarType.Float, 2f);
        shader.getUniform("m_integer").setValue(VarType.Int, 3);
        shader.getUniform("m_boolean").setValue(VarType.Boolean, true);
        shader.getUniform("m_vector2").setValue(VarType.Vector2, new Vector2f(4, 5));
        shader.getUniform("m_vector3").setValue(VarType.Vector3, new Vector3f(6, 7, 8));
        shader.getUniform("m_vector4").setValue(VarType.Vector4, new Vector4f(9, 10, 11, 12));
        shader.getUniform("m_color").setValue(VarType.Vector4, new ColorRGBA(13, 14, 15, 16));
        shader.getUniform("m_rotation").setValue(VarType.Vector4, new Quaternion(17, 18, 19, 20));
        LegacyUniformSnapshot snapshot = LegacyUniformSnapshot.capture(shader);

        for (int i = 0; i < shader.getUniformMap().size(); i++) {
            shader.getUniformMap().getValue(i).clearValue();
        }
        Uniform[] execution = snapshot.createExecutionUniforms();
        assertEquals(2f, execution[0].getValue());
        assertEquals(3, execution[1].getValue());
        assertEquals(true, execution[2].getValue());
        assertEquals(new Vector2f(4, 5), execution[3].getValue());
        assertEquals(new Vector3f(6, 7, 8), execution[4].getValue());
        assertEquals(new Vector4f(9, 10, 11, 12), execution[5].getValue());
        assertEquals(new ColorRGBA(13, 14, 15, 16), execution[6].getValue());
        assertEquals(new Quaternion(17, 18, 19, 20), execution[7].getValue());

        ((ColorRGBA) execution[6].getValue()).set(0, 0, 0, 0);
        ((Quaternion) execution[7].getValue()).set(0, 0, 0, 0);
        Uniform[] second = snapshot.createExecutionUniforms();
        assertEquals(new ColorRGBA(13, 14, 15, 16), second[6].getValue());
        assertEquals(new Quaternion(17, 18, 19, 20), second[7].getValue());
        snapshot.restoreExecutionUniforms(execution);
        assertEquals(second[6].getValue(), execution[6].getValue());
        assertNotSame(second[6].getValue(), execution[6].getValue());
    }

    @ParameterizedTest
    @EnumSource(value = VarType.class, names = {"Matrix3", "Matrix4"})
    void clearedMatrixWithNullJavaValueKeepsZeroUploadAndCanReplayABA(VarType type) {
        Shader shader = new Shader();
        Uniform source = shader.getUniform("m_matrix");
        source.setValue(type, type == VarType.Matrix3 ? new Matrix3f() : new Matrix4f());
        float[] original = floats(source);
        LegacyUniformSnapshot first = LegacyUniformSnapshot.capture(shader);
        source.clearValue();
        source.clearUpdateNeeded();
        assertNull(source.getValue());
        LegacyUniformSnapshot cleared = LegacyUniformSnapshot.capture(shader);
        Uniform[] execution = first.createExecutionUniforms();
        execution[0].setLocation(19);
        cleared.restoreExecutionUniforms(execution);
        assertNull(execution[0].getValue());
        assertArrayEquals(new float[original.length], floats(execution[0]));
        assertEquals(19, execution[0].getLocation());
        execution[0].clearUpdateNeeded();
        first.restoreExecutionUniforms(execution);
        assertArrayEquals(original, floats(execution[0]));
        assertTrue(execution[0].isUpdateNeeded());
        assertNull(source.getValue());
        assertFalse(source.isUpdateNeeded());
        assertArrayEquals(new float[original.length], floats(source));
    }

    @ParameterizedTest
    @EnumSource(value = VarType.class, names = {"Matrix3", "Matrix4"})
    void packedMatrixBytesAreAuthoritativeAndNotRebuiltFromJavaMatrix(VarType type) {
        Shader shader = new Shader();
        Uniform source = shader.getUniform("m_matrix");
        source.setValue(type, type == VarType.Matrix3 ? new Matrix3f() : new Matrix4f());
        FloatBuffer packed = source.getMultiData();
        for (int i = 0; i < packed.limit(); i++) {
            packed.put(i, i + 0.25f);
        }
        float[] expected = floats(source);
        LegacyUniformSnapshot snapshot = LegacyUniformSnapshot.capture(shader);
        source.clearValue();
        Uniform[] execution = snapshot.createExecutionUniforms();
        assertArrayEquals(expected, floats(execution[0]));
        assertNotSame(packed, execution[0].getMultiData());
        execution[0].getMultiData().put(0, -99);
        snapshot.restoreExecutionUniforms(execution);
        assertArrayEquals(expected, floats(execution[0]));
    }

    @ParameterizedTest
    @EnumSource(value = VarType.class, names = {"FloatArray", "Vector2Array", "Vector3Array",
            "Vector4Array", "Matrix3Array", "Matrix4Array"})
    void floatingArraysCaptureNativePackedDataAndRestoreExactLength(VarType type) {
        Shader shader = new Shader();
        Uniform source = shader.getUniform("m_array");
        setArray(source, type);
        FloatBuffer packed = source.getMultiData();
        for (int i = 0; i < packed.limit(); i++) {
            packed.put(i, i + 1.5f);
        }
        float[] expected = floats(source);
        LegacyUniformSnapshot first = LegacyUniformSnapshot.capture(shader);
        Uniform[] execution = first.createExecutionUniforms();
        assertArrayEquals(expected, floats(execution[0]));

        packed.limit(packed.limit() / 2);
        LegacyUniformSnapshot shorter = LegacyUniformSnapshot.capture(shader);
        shorter.restoreExecutionUniforms(execution);
        assertEquals(expected.length / 2, execution[0].getMultiData().remaining());
        execution[0].getMultiData().put(0, -100);
        source.clearValue();
        first.restoreExecutionUniforms(execution);
        assertArrayEquals(expected, floats(execution[0]));
        assertTrue(execution[0].getMultiData().isDirect());
    }

    @Test
    void packedLightArrayPreservesRangeMarkAndValueBufferAlias() {
        Shader shader = new Shader();
        Uniform source = shader.getUniform("m_lights");
        source.setVector4Length(3);
        source.setVector4InArray(-1, -2, -3, -4, 0);
        source.setVector4InArray(1, 2, 3, 4, 1);
        source.setVector4InArray(5, 6, 7, 8, 2);
        FloatBuffer packed = source.getMultiData();
        packed.position(4);
        packed.mark();
        source.clearUpdateNeeded();
        LegacyUniformSnapshot snapshot = LegacyUniformSnapshot.capture(shader);
        assertEquals(4, packed.position());
        assertEquals(12, packed.limit());
        packed.reset();
        Uniform[] execution = snapshot.createExecutionUniforms();
        assertArrayEquals(new float[]{1, 2, 3, 4, 5, 6, 7, 8}, floats(execution[0]));
        assertSame(execution[0].getValue(), execution[0].getMultiData());
        assertNotSame(source.getValue(), execution[0].getValue());
        packed.put(4, 99);
        assertEquals(1, execution[0].getMultiData().get(0));
        assertFalse(source.isUpdateNeeded());
    }

    @Test
    void integerArrayUsesOnlyRemainingValuesAndOwnsItsBuffer() {
        Shader shader = new Shader();
        Uniform source = shader.getUniform("m_indices");
        source.setValue(VarType.IntArray, new int[]{-1, 11, 19, -2});
        IntBuffer packed = (IntBuffer) source.getValue();
        packed.position(1);
        packed.limit(3);
        packed.mark();
        LegacyUniformSnapshot first = LegacyUniformSnapshot.capture(shader);
        packed.reset();
        assertEquals(1, packed.position());
        assertEquals(3, packed.limit());
        Uniform[] execution = first.createExecutionUniforms();
        assertArrayEquals(new int[]{11, 19}, integers(execution[0]));
        packed.put(1, 99);
        packed.limit(2);
        LegacyUniformSnapshot second = LegacyUniformSnapshot.capture(shader);
        second.restoreExecutionUniforms(execution);
        assertArrayEquals(new int[]{99}, integers(execution[0]));
        first.restoreExecutionUniforms(execution);
        assertArrayEquals(new int[]{11, 19}, integers(execution[0]));
        assertTrue(((IntBuffer) execution[0].getValue()).isDirect());
        assertNotSame(packed, execution[0].getValue());
    }

    @Test
    void bindlessHandleKeepsAllBitsAndRestoresHandleUnitHandleAtInactiveLocation() {
        Shader shader = new Shader();
        Uniform source = shader.getUniform("m_albedo");
        long handle = 0xfedcba9876543210L;
        source.setBindlessSampler(true);
        source.setTextureHandle(handle);
        source.clearUpdateNeeded();
        LegacyUniformSnapshot first = LegacyUniformSnapshot.capture(shader);
        source.setValue(VarType.Int, 7);
        source.setBindlessSampler(false);
        source.clearUpdateNeeded();
        LegacyUniformSnapshot second = LegacyUniformSnapshot.capture(shader);
        Uniform[] execution = first.createExecutionUniforms();
        assertTrue(execution[0].hasTextureHandle());
        assertTrue(execution[0].isBindlessSampler());
        assertEquals(handle, execution[0].getTextureHandle());

        execution[0].setLocation(Uniform.LOC_NOT_DEFINED);
        second.restoreExecutionUniforms(execution);
        assertFalse(execution[0].hasTextureHandle());
        assertFalse(execution[0].isBindlessSampler());
        assertEquals(7, execution[0].getValue());
        first.restoreExecutionUniforms(execution);
        assertTrue(execution[0].hasTextureHandle());
        assertEquals(handle, execution[0].getTextureHandle());
        assertEquals(Uniform.LOC_NOT_DEFINED, execution[0].getLocation());
        assertTrue(execution[0].isUpdateNeeded());
        assertFalse(source.hasTextureHandle());
        assertEquals(7, source.getValue());
        assertFalse(source.isUpdateNeeded());
    }

    @Test
    void rejectsProducerUniformsAndIncompatibleLayoutBeforeAnyWrites() {
        Shader shader = new Shader();
        Uniform firstSource = shader.getUniform("m_first");
        Uniform secondSource = shader.getUniform("m_second");
        firstSource.setValue(VarType.Float, 1f);
        secondSource.setValue(VarType.Float, 2f);
        Uniform[] execution = LegacyUniformSnapshot.capture(shader).createExecutionUniforms();
        firstSource.setValue(VarType.Float, 8f);
        secondSource.setValue(VarType.Float, 9f);
        LegacyUniformSnapshot changed = LegacyUniformSnapshot.capture(shader);
        assertThrows(IllegalArgumentException.class,
                () -> changed.restoreExecutionUniforms(new Uniform[]{execution[0], secondSource}));
        assertEquals(1f, execution[0].getValue());
        assertEquals(9f, secondSource.getValue());
        assertThrows(IllegalArgumentException.class,
                () -> changed.restoreExecutionUniforms(new Uniform[]{execution[0]}));
        execution[1].setName("m_wrong");
        assertThrows(IllegalArgumentException.class, () -> changed.restoreExecutionUniforms(execution));
        assertEquals(1f, execution[0].getValue());
    }

    @Test
    void publishedSnapshotCreatesIndependentExecutionSets() {
        Shader shader = new Shader();
        shader.getUniform("m_color").setValue(VarType.Vector4, new ColorRGBA(1, 2, 3, 4));
        LegacyUniformSnapshot snapshot = LegacyUniformSnapshot.capture(shader);
        CompletableFuture<Uniform[]> first = CompletableFuture.supplyAsync(snapshot::createExecutionUniforms);
        CompletableFuture<Uniform[]> second = CompletableFuture.supplyAsync(snapshot::createExecutionUniforms);
        Uniform[] a = first.join();
        Uniform[] b = second.join();
        ((ColorRGBA) a[0].getValue()).set(0, 0, 0, 0);
        assertEquals(new ColorRGBA(1, 2, 3, 4), b[0].getValue());
        snapshot.restoreExecutionUniforms(a);
        assertEquals(b[0].getValue(), a[0].getValue());
        assertNotSame(b[0].getValue(), a[0].getValue());
    }

    @Test
    void emptyShadersAreValidButUnsupportedResourceUniformsFailExplicitly() {
        Shader shader = new Shader();
        shader.getUniform("m_unset");
        LegacyUniformSnapshot empty = LegacyUniformSnapshot.capture(shader);
        assertEquals(0, empty.size());
        empty.restoreExecutionUniforms(empty.createExecutionUniforms());
        shader.getUniform("m_texture").setValue(VarType.Texture2D, new Texture2D());
        assertThrows(IllegalArgumentException.class, () -> LegacyUniformSnapshot.capture(shader));
    }

    @Test
    void incompletePackedElementsFailBeforeReplay() {
        Shader shader = new Shader();
        Uniform source = shader.getUniform("m_array");
        source.setVector4Length(2);
        source.getMultiData().limit(7);
        assertThrows(IllegalArgumentException.class, () -> LegacyUniformSnapshot.capture(shader));
    }

    private static float[] floats(Uniform uniform) {
        FloatBuffer buffer = uniform.getMultiData().duplicate();
        float[] result = new float[buffer.remaining()];
        buffer.get(result);
        return result;
    }

    private static int[] integers(Uniform uniform) {
        IntBuffer buffer = ((IntBuffer) uniform.getValue()).duplicate();
        int[] result = new int[buffer.remaining()];
        buffer.get(result);
        return result;
    }

    private static void setArray(Uniform uniform, VarType type) {
        switch (type) {
            case FloatArray:
                uniform.setValue(type, new float[]{1, 2});
                break;
            case Vector2Array:
                uniform.setValue(type, new Vector2f[]{new Vector2f(), new Vector2f()});
                break;
            case Vector3Array:
                uniform.setValue(type, new Vector3f[]{new Vector3f(), new Vector3f()});
                break;
            case Vector4Array:
                uniform.setValue(type, new Vector4f[]{new Vector4f(), new Vector4f()});
                break;
            case Matrix3Array:
                uniform.setValue(type, new Matrix3f[]{new Matrix3f(), new Matrix3f()});
                break;
            case Matrix4Array:
                uniform.setValue(type, new Matrix4f[]{new Matrix4f(), new Matrix4f()});
                break;
            default:
                throw new AssertionError(type);
        }
    }
}
