/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.vulkan;

import com.jme3.math.Matrix3f;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.rgi.RGIShaderBindings.Value;
import com.jme3.shader.Uniform;
import com.jme3.shader.VarType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanParameterLayoutTest {
    @Test
    void importsOrdinaryUniformArraysAndKeepsEarlierDrawSnapshotsAfterUpdates() {
        VarType[] types = {VarType.FloatArray, VarType.Vector2Array, VarType.Vector3Array,
            VarType.Vector4Array, VarType.Matrix3Array, VarType.Matrix4Array};
        String[] declarations = {"float", "vec2", "vec3", "vec4", "mat3", "mat4"};
        Object[] initial = arrayParameters(1);
        Object[] updated = arrayParameters(21);
        for (int i = 0; i < types.length; i++) {
            Uniform uniform = new Uniform();
            uniform.setValue(types[i], initial[i]);
            assertNull(uniform.getValue(), types[i].name());
            int position = uniform.getMultiData().position();
            int limit = uniform.getMultiData().limit();
            Value before = new Value("data", types[i], VulkanLegacyAdapter.numericalValue(uniform));
            assertEquals(position, uniform.getMultiData().position());
            assertEquals(limit, uniform.getMultiData().limit());
            uniform.setValue(types[i], updated[i]);
            Value after = new Value("data", types[i], VulkanLegacyAdapter.numericalValue(uniform));
            VulkanParameterLayout layout = new VulkanParameterLayout();
            layout.add("data", declarations[i], 2, true);
            ByteBuffer immediate = ByteBuffer.allocate(layout.byteSize()).order(ByteOrder.nativeOrder());
            layout.write(immediate, layout.members.get("data"), VulkanLegacyAdapter.numericalValue(uniform));
            assertArrayEquals(pack(layout, after), immediate.array(), "Borrowed packing: " + types[i]);
            assertEquals(position, uniform.getMultiData().position());
            assertEquals(limit, uniform.getMultiData().limit());
            assertArrayEquals(pack(layout, new Value("data", types[i], initial[i])), pack(layout, before));
            assertArrayEquals(pack(layout, new Value("data", types[i], updated[i])), pack(layout, after));
        }
        Uniform integer = new Uniform();
        integer.setValue(VarType.Int, 7);
        assertEquals(7, VulkanLegacyAdapter.numericalValue(integer));
        Uniform integers = new Uniform();
        integers.setValue(VarType.IntArray, new int[]{3, 5});
        assertArrayEquals(new int[]{3, 5}, (int[]) new Value("ids", VarType.IntArray,
                VulkanLegacyAdapter.numericalValue(integers)).value);
        assertNull(VulkanLegacyAdapter.numericalValue(new Uniform()));
    }

    @Test
    void borrowedArrayPackingHonorsPositionsAndRejectsOversizeWithoutMovingSources() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("data", "vec3", 2, true);
        java.nio.FloatBuffer source = java.nio.FloatBuffer.wrap(new float[]{99, 1, 2, 3, 4, 5, 6, 99});
        source.position(1).limit(7);
        ByteBuffer bytes = ByteBuffer.allocate(layout.byteSize()).order(ByteOrder.nativeOrder());
        layout.write(bytes, layout.members.get("data"), source);
        assertArrayEquals(pack(layout, new Value("data", VarType.Vector3Array,
                new Vector3f[]{new Vector3f(1, 2, 3), new Vector3f(4, 5, 6)})), bytes.array());
        assertEquals(1, source.position());
        assertEquals(7, source.limit());
        source.limit(8);
        assertThrows(IllegalArgumentException.class, () -> layout.write(bytes, layout.members.get("data"), source));
    }

    private static byte[] pack(VulkanParameterLayout layout, Value value) {
        ByteBuffer bytes = ByteBuffer.allocate(layout.byteSize()).order(ByteOrder.nativeOrder());
        layout.write(bytes, value);
        return bytes.array();
    }

    private static Object[] arrayParameters(float a) {
        Matrix3f matrix3 = new Matrix3f(a, 2, 3, 4, 5, 6, 7, 8, 9);
        Matrix4f matrix4 = new Matrix4f(a, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16);
        return new Object[]{
            new float[]{a, a + 1},
            new Vector2f[]{new Vector2f(a, 2), new Vector2f(3, a + 1)},
            new Vector3f[]{new Vector3f(a, 2, 3), new Vector3f(4, 5, a + 1)},
            new Vector4f[]{new Vector4f(a, 2, 3, 4), new Vector4f(5, 6, 7, a + 1)},
            new Matrix3f[]{matrix3, matrix3.transpose()},
            new Matrix4f[]{matrix4, matrix4.transpose()}
        };
    }

    @Test
    void packsVectorPaddingMatrixColumnsAndScalarArraysWithoutMovingDestination() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("normal", "vec3", 1, false);
        layout.add("scale", "float", 1, false);
        layout.add("basis", "mat3", 2, true);
        layout.add("weights", "float", 2, true);
        assertEquals(12, layout.members.get("scale").offset);
        assertEquals(16, layout.members.get("basis").offset);
        assertEquals(112, layout.members.get("weights").offset);
        assertEquals(144, layout.byteSize());
        ByteBuffer bytes = ByteBuffer.allocate(layout.byteSize() + 8).order(ByteOrder.nativeOrder());
        bytes.position(8);
        Matrix3f matrix = new Matrix3f(1, 2, 3, 4, 5, 6, 7, 8, 9);
        layout.write(bytes, new Value("normal", VarType.Vector3, new Vector3f(1, 2, 3)));
        layout.write(bytes, new Value("scale", VarType.Float, 4f));
        layout.write(bytes, new Value("basis", VarType.Matrix3Array, new Matrix3f[]{matrix, matrix}));
        layout.write(bytes, new Value("weights", VarType.FloatArray, new float[]{10, 20}));
        assertEquals(8, bytes.position());
        assertEquals(3f, bytes.getFloat(16));
        assertEquals(4f, bytes.getFloat(20));
        assertEquals(1f, bytes.getFloat(24));
        assertEquals(4f, bytes.getFloat(28));
        assertEquals(7f, bytes.getFloat(32));
        assertEquals(0, bytes.getInt(36));
        assertEquals(2f, bytes.getFloat(40));
        assertEquals(9f, bytes.getFloat(112));
        assertEquals(10f, bytes.getFloat(120));
        assertEquals(20f, bytes.getFloat(136));
    }

    @Test
    void packsBooleanAndSignedIntegerBitsAndRejectsBadTypesOrLengths() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("enabled", "bool", 1, false);
        layout.add("ids", "int", 2, true);
        ByteBuffer bytes = ByteBuffer.allocate(layout.byteSize()).order(ByteOrder.nativeOrder());
        layout.write(bytes, new Value("enabled", VarType.Boolean, true));
        layout.write(bytes, new Value("ids", VarType.IntArray, new int[]{-1, 123}));
        assertEquals(1, bytes.getInt(0));
        assertEquals(-1, bytes.getInt(16));
        assertEquals(123, bytes.getInt(32));
        assertThrows(IllegalArgumentException.class, () -> layout.write(bytes, new Value("enabled", VarType.Int, 1)));
        assertThrows(IllegalArgumentException.class, () -> layout.write(bytes, new Value("unknown", VarType.Int, 1)));
        assertThrows(IllegalArgumentException.class, () -> layout.write(bytes, new Value("ids", VarType.IntArray, new int[]{1, 2, 3})));
        assertThrows(IllegalArgumentException.class, () -> layout.add("ids", "float", 2, true));
        assertThrows(ArithmeticException.class, () -> layout.add("overflow", "mat4", Integer.MAX_VALUE, true));
    }
}
