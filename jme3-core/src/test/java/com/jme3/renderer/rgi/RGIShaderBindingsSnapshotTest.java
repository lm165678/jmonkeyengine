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
package com.jme3.renderer.rgi;

import com.jme3.math.ColorRGBA;
import com.jme3.math.Matrix3f;
import com.jme3.math.Matrix4f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.shader.Uniform;
import com.jme3.shader.VarType;
import com.jme3.texture.Texture2D;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.*;

class RGIShaderBindingsSnapshotTest {
    private final RGIShaderProgram program = new RGIShaderProgram() {
    };

    @Test
    void capturesStorageViewsAndRejectsSharedNames() {
        RGITexture texture = new RGITexture() { };
        RGIShaderBindings.StorageImageBinding binding = new RGIShaderBindings.StorageImageBinding(
                "image", texture, 1, 2, com.jme3.texture.TextureImage.Access.ReadOnly);
        RGIShaderBindings.StorageImageBinding[] images = {binding};
        RGIShaderBindings.Descriptor descriptor = new RGIShaderBindings.Descriptor(program,
                new RGIShaderBindings.Value[0], new RGIShaderBindings.BufferBinding[0],
                new RGIShaderBindings.SampledTextureBinding[0], images);
        images[0] = null;
        descriptor.RGIImages()[0] = null;
        assertSame(binding, descriptor.RGIImages()[0]);
        assertSame(texture, descriptor.RGIImages()[0].texture);
        assertThrows(IllegalArgumentException.class, () -> new RGIShaderBindings.Descriptor(program,
                new RGIShaderBindings.Value[]{new RGIShaderBindings.Value("image", VarType.Int, 0)},
                new RGIShaderBindings.BufferBinding[0], new RGIShaderBindings.SampledTextureBinding[0],
                new RGIShaderBindings.StorageImageBinding[]{binding}));
        assertThrows(IllegalArgumentException.class, () -> new RGIShaderBindings.StorageImageBinding(
                "image", texture, -1, 0, com.jme3.texture.TextureImage.Access.ReadWrite));
    }

    @Test
    void constructionAndDescriptorEachCaptureCallerOwnedValues() {
        ColorRGBA source = new ColorRGBA(0.1f, 0.2f, 0.3f, 0.4f);
        RGIShaderBindings.Value value = new RGIShaderBindings.Value("tint", VarType.Vector4, source);
        source.set(1, 1, 1, 1);
        assertEquals(new ColorRGBA(0.1f, 0.2f, 0.3f, 0.4f), value.value);

        RGIShaderBindings.Value[] arguments = {value};
        RGIShaderBindings.Descriptor descriptor = new RGIShaderBindings.Descriptor(program, arguments);
        ((ColorRGBA) value.value).set(0, 0, 0, 0);
        arguments[0] = null;
        RGIShaderBindings.Value[] first = descriptor.RGIValues();
        assertEquals(new ColorRGBA(0.1f, 0.2f, 0.3f, 0.4f), first[0].value);
        ((ColorRGBA) first[0].value).set(1, 0, 1, 0);
        first[0] = null;
        assertEquals(new ColorRGBA(0.1f, 0.2f, 0.3f, 0.4f), descriptor.RGIValues()[0].value);
    }

    @Test
    void matrixAndVectorArraysDoNotBorrowTheirElements() {
        Matrix3f matrix3 = new Matrix3f(1, 2, 3, 4, 5, 6, 7, 8, 9);
        Matrix4f matrix4 = new Matrix4f(1, 2, 3, 4, 5, 6, 7, 8,
                9, 10, 11, 12, 13, 14, 15, 16);
        Vector2f vector2 = new Vector2f(2, 3);
        Vector3f vector3 = new Vector3f(4, 5, 6);
        Vector4f vector4 = new Vector4f(7, 8, 9, 10);
        RGIShaderBindings.Descriptor descriptor = new RGIShaderBindings.Descriptor(program,
                new RGIShaderBindings.Value("m3", VarType.Matrix3, matrix3),
                new RGIShaderBindings.Value("m4", VarType.Matrix4, matrix4),
                new RGIShaderBindings.Value("m3a", VarType.Matrix3Array, new Matrix3f[]{matrix3}),
                new RGIShaderBindings.Value("m4a", VarType.Matrix4Array, new Matrix4f[]{matrix4}),
                new RGIShaderBindings.Value("v2a", VarType.Vector2Array, new Vector2f[]{vector2}),
                new RGIShaderBindings.Value("v3a", VarType.Vector3Array, new Vector3f[]{vector3}),
                new RGIShaderBindings.Value("v4a", VarType.Vector4Array, new Vector4f[]{vector4}));
        matrix3.set(0, 1, 99);
        matrix4.set(0, 1, 99);
        vector2.set(99, 99);
        vector3.set(99, 99, 99);
        vector4.set(99, 99, 99, 99);

        RGIShaderBindings.Value[] captured = descriptor.RGIValues();
        assertEquals(2, ((Matrix3f) captured[0].value).get(0, 1));
        assertEquals(2, ((Matrix4f) captured[1].value).get(0, 1));
        assertEquals(2, ((Matrix3f[]) captured[2].value)[0].get(0, 1));
        assertEquals(2, ((Matrix4f[]) captured[3].value)[0].get(0, 1));
        assertEquals(new Vector2f(2, 3), ((Vector2f[]) captured[4].value)[0]);
        assertEquals(new Vector3f(4, 5, 6), ((Vector3f[]) captured[5].value)[0]);
        assertEquals(new Vector4f(7, 8, 9, 10), ((Vector4f[]) captured[6].value)[0]);
        ((Matrix3f[]) captured[2].value)[0].set(0, 1, -5);
        ((Matrix4f[]) captured[3].value)[0].set(0, 1, -5);
        assertEquals(2, ((Matrix3f[]) descriptor.RGIValues()[2].value)[0].get(0, 1));
        assertEquals(2, ((Matrix4f[]) descriptor.RGIValues()[3].value)[0].get(0, 1));
    }
    @Test
    void quaternionAndPrimitiveArraysAreIndependent() {
        Quaternion source = new Quaternion(1, 2, 3, 4);
        int[] ints = {1, 2};
        float[] floats = {3, 4};
        RGIShaderBindings.Descriptor descriptor = new RGIShaderBindings.Descriptor(program,
                new RGIShaderBindings.Value("rotation", VarType.Vector4, source),
                new RGIShaderBindings.Value("indices", VarType.IntArray, ints),
                new RGIShaderBindings.Value("weights", VarType.FloatArray, floats),
                new RGIShaderBindings.Value("boxedInts", VarType.IntArray, new Integer[]{5, 6}),
                new RGIShaderBindings.Value("boxedFloats", VarType.FloatArray, new Float[]{7f, 8f}));
        source.set(9, 9, 9, 9);
        ints[0] = 9;
        floats[0] = 9;
        RGIShaderBindings.Value[] values = descriptor.RGIValues();
        assertEquals(new Quaternion(1, 2, 3, 4), values[0].value);
        assertArrayEquals(new int[]{1, 2}, (int[]) values[1].value);
        assertArrayEquals(new float[]{3, 4}, (float[]) values[2].value);
        assertArrayEquals(new int[]{5, 6}, (int[]) values[3].value);
        assertArrayEquals(new float[]{7, 8}, (float[]) values[4].value);
    }

    @ParameterizedTest
    @EnumSource(value = VarType.class, names = {"FloatArray", "Vector2Array", "Vector3Array",
            "Vector4Array", "Matrix3Array", "Matrix4Array"})
    void packedFloatBuffersKeepRangeAndUniformColumnOrder(VarType type) {
        int components = type == VarType.Matrix4Array ? 16 : type == VarType.Matrix3Array ? 9
                : type == VarType.Vector4Array ? 4 : type == VarType.Vector3Array ? 3
                : type == VarType.Vector2Array ? 2 : 1;
        FloatBuffer source = ByteBuffer.allocateDirect((2 * components + 2) * Float.BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        for (int i = 0; i < source.capacity(); i++) {
            source.put(i, i + 0.5f);
        }
        source.position(1);
        source.limit(2 * components + 1);
        source.mark();
        FloatBuffer readOnly = source.asReadOnlyBuffer();
        RGIShaderBindings.Value value = new RGIShaderBindings.Value("packed", type, readOnly);
        assertEquals(1, readOnly.position());
        assertEquals(2 * components + 1, readOnly.limit());
        source.reset();
        for (int i = 1; i < source.limit(); i++) {
            source.put(i, -100);
        }
        Uniform uniform = new Uniform();
        uniform.setName("packed");
        uniform.setValue(type, value.value);
        FloatBuffer uploaded = uniform.getMultiData().duplicate();
        assertEquals(2 * components, uploaded.remaining());
        for (int i = 0; i < uploaded.remaining(); i++) {
            assertEquals(i + 1.5f, uploaded.get(i), "Packed element " + i);
        }
    }

    @Test
    void integerBufferCopiesOnlyRemainingElementsWithoutChangingMark() {
        IntBuffer source = IntBuffer.wrap(new int[]{-1, 7, 11, -2});
        source.position(1);
        source.limit(3);
        source.mark();
        RGIShaderBindings.Value value = new RGIShaderBindings.Value("indices", VarType.IntArray, source);
        source.put(1, 99);
        source.reset();
        assertEquals(1, source.position());
        assertEquals(3, source.limit());
        assertArrayEquals(new int[]{7, 11}, (int[]) value.value);
    }

    @Test
    void resourceIdentityIsRetainedInsteadOfCopyingResourceContents() {
        RGITexture texture = new RGITexture() {
        };
        RGIBuffer buffer = new RGIBuffer() {
        };
        RGIShaderBindings.Descriptor descriptor = new RGIShaderBindings.Descriptor(program,
                new RGIShaderBindings.Value("texture", VarType.Texture2D, texture),
                new RGIShaderBindings.Value("storage", VarType.ShaderStorageBufferObject, buffer));
        assertSame(program, descriptor.program);
        assertSame(texture, descriptor.RGIValues()[0].value);
        assertSame(buffer, descriptor.RGIValues()[1].value);
    }

    @Test
    void publishedDescriptorCanBeReadIndependentlyOnWorkers() {
        RGIShaderBindings.Descriptor descriptor = new RGIShaderBindings.Descriptor(program,
                new RGIShaderBindings.Value("matrix", VarType.Matrix4, new Matrix4f()));
        CompletableFuture<Void> first = CompletableFuture.runAsync(() -> {
            Matrix4f owned = (Matrix4f) descriptor.RGIValues()[0].value;
            owned.set(0, 0, 99);
        });
        CompletableFuture<Void> second = CompletableFuture.runAsync(() -> {
            Matrix4f owned = (Matrix4f) descriptor.RGIValues()[0].value;
            owned.set(1, 1, 99);
        });
        CompletableFuture.allOf(first, second).join();
        assertEquals(new Matrix4f(), descriptor.RGIValues()[0].value);
    }

    @Test
    void ambiguousOrUnsupportedMutableInputsFailBeforeDeviceCreation() {
        assertThrows(IllegalArgumentException.class,
                () -> new RGIShaderBindings.Value("null", VarType.Float, null));
        assertThrows(IllegalArgumentException.class,
                () -> new RGIShaderBindings.Value("wrong", VarType.Float, new Object()));
        assertThrows(IllegalArgumentException.class,
                () -> new RGIShaderBindings.Value("texture", VarType.Texture2D, new Texture2D()));
        assertThrows(IllegalArgumentException.class,
                () -> new RGIShaderBindings.Value("packed", VarType.Vector3Array, FloatBuffer.allocate(4)));
        assertThrows(IllegalArgumentException.class,
                () -> new RGIShaderBindings.Value("missing", VarType.Matrix4Array, new Matrix4f[]{null}));
    }
}
