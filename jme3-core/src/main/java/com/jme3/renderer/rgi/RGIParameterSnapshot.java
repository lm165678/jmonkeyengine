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
import com.jme3.shader.VarType;
import java.lang.reflect.Array;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/** Copies explicit binding data without involving a device or the legacy draw path. */
final class RGIParameterSnapshot {
    private RGIParameterSnapshot() {
    }

    static Object copy(VarType type, Object value) {
        if (value == null) {
            throw new IllegalArgumentException("Null RGI parameter: " + type);
        }
        if (type.isTextureType() || type.isImageType()
                || type == VarType.UniformBufferObject || type == VarType.ShaderStorageBufferObject) {
            return require(RGIResource.class, value, type);
        }
        if (value instanceof FloatBuffer) {
            return copyPacked(type, ((FloatBuffer) value).duplicate());
        }
        switch (type) {
            case Float:
                return require(Float.class, value, type);
            case Int:
                return require(Integer.class, value, type);
            case Boolean:
                return require(Boolean.class, value, type);
            case Vector2:
                return new Vector2f(require(Vector2f.class, value, type));
            case Vector3:
                return new Vector3f(require(Vector3f.class, value, type));
            case Vector4:
                if (value instanceof ColorRGBA) {
                    ColorRGBA color = (ColorRGBA) value;
                    return new ColorRGBA(color.r, color.g, color.b, color.a);
                }
                if (value instanceof Quaternion) {
                    Quaternion rotation = (Quaternion) value;
                    return new Quaternion(rotation.getX(), rotation.getY(), rotation.getZ(), rotation.getW());
                }
                return new Vector4f(require(Vector4f.class, value, type));
            case Matrix3:
                return new Matrix3f(require(Matrix3f.class, value, type));
            case Matrix4:
                return new Matrix4f(require(Matrix4f.class, value, type));
            case IntArray:
                if (value instanceof IntBuffer) {
                    IntBuffer source = ((IntBuffer) value).duplicate();
                    int[] result = new int[source.remaining()];
                    source.get(result);
                    return result;
                }
                if (value instanceof Integer[]) {
                    Integer[] source = (Integer[]) value;
                    int[] result = new int[source.length];
                    for (int i = 0; i < result.length; i++) {
                        result[i] = require(Integer.class, source[i], type);
                    }
                    return result;
                }
                return require(int[].class, value, type).clone();
            case FloatArray:
                if (value instanceof Float[]) {
                    Float[] source = (Float[]) value;
                    float[] result = new float[source.length];
                    for (int i = 0; i < result.length; i++) {
                        result[i] = require(Float.class, source[i], type);
                    }
                    return result;
                }
                return require(float[].class, value, type).clone();
            case Vector2Array:
                return copyArray(VarType.Vector2, Vector2f.class, require(Vector2f[].class, value, type));
            case Vector3Array:
                return copyArray(VarType.Vector3, Vector3f.class, require(Vector3f[].class, value, type));
            case Vector4Array:
                return copyArray(VarType.Vector4, Vector4f.class, require(Vector4f[].class, value, type));
            case Matrix3Array:
                return copyArray(VarType.Matrix3, Matrix3f.class, require(Matrix3f[].class, value, type));
            case Matrix4Array:
                return copyArray(VarType.Matrix4, Matrix4f.class, require(Matrix4f[].class, value, type));
            default:
                throw invalid(type, value);
        }
    }

    private static Object[] copyArray(VarType elementType, Class<?> elementClass, Object[] source) {
        Object[] result = (Object[]) Array.newInstance(elementClass, source.length);
        for (int i = 0; i < result.length; i++) {
            result[i] = copy(elementType, source[i]);
        }
        return result;
    }

    private static Object copyPacked(VarType type, FloatBuffer source) {
        int components;
        Class<?> elementClass;
        switch (type) {
            case FloatArray:
                float[] result = new float[source.remaining()];
                source.get(result);
                return result;
            case Vector2Array:
                components = 2;
                elementClass = Vector2f.class;
                break;
            case Vector3Array:
                components = 3;
                elementClass = Vector3f.class;
                break;
            case Vector4Array:
                components = 4;
                elementClass = Vector4f.class;
                break;
            case Matrix3Array:
                components = 9;
                elementClass = Matrix3f.class;
                break;
            case Matrix4Array:
                components = 16;
                elementClass = Matrix4f.class;
                break;
            default:
                throw invalid(type, source);
        }
        if (source.remaining() % components != 0) {
            throw new IllegalArgumentException("Incomplete packed RGI parameter: " + type);
        }
        Object[] result = (Object[]) Array.newInstance(elementClass, source.remaining() / components);
        for (int i = 0; i < result.length; i++) {
            switch (type) {
                case Vector2Array:
                    result[i] = new Vector2f(source.get(), source.get());
                    break;
                case Vector3Array:
                    result[i] = new Vector3f(source.get(), source.get(), source.get());
                    break;
                case Vector4Array:
                    result[i] = new Vector4f(source.get(), source.get(), source.get(), source.get());
                    break;
                case Matrix3Array:
                    Matrix3f matrix3 = new Matrix3f();
                    for (int column = 0; column < 3; column++) {
                        for (int row = 0; row < 3; row++) {
                            matrix3.set(row, column, source.get());
                        }
                    }
                    result[i] = matrix3;
                    break;
                case Matrix4Array:
                    Matrix4f matrix4 = new Matrix4f();
                    for (int column = 0; column < 4; column++) {
                        for (int row = 0; row < 4; row++) {
                            matrix4.set(row, column, source.get());
                        }
                    }
                    result[i] = matrix4;
                    break;
                default:
                    throw new AssertionError(type);
            }
        }
        return result;
    }

    private static <T> T require(Class<T> expected, Object value, VarType type) {
        if (!expected.isInstance(value)) {
            throw invalid(type, value);
        }
        return expected.cast(value);
    }

    private static IllegalArgumentException invalid(VarType type, Object value) {
        return new IllegalArgumentException("Unsupported RGI parameter " + type + ": "
                + (value == null ? "null" : value.getClass().getName()));
    }
}
