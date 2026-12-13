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

import com.jme3.math.*;
import com.jme3.renderer.rgi.RGIShaderBindings;
import com.jme3.shader.VarType;
import java.lang.reflect.Array;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.LinkedHashMap;
import java.util.Map;

/** Creation-time std140 packing for generated default-uniform blocks. */
final class VulkanParameterLayout {
    static final String BLOCK_NAME = "RGI_DefaultParameters";

    static final class Member {
        final String name;
        final String glsl;
        final VarType type;
        final int count;
        final boolean array;
        final int offset;
        final int stride;

        Member(String name, String glsl, VarType type, int count, boolean array, int offset, int stride) {
            this.name = name;
            this.glsl = glsl;
            this.type = type;
            this.count = count;
            this.array = array;
            this.offset = offset;
            this.stride = stride;
        }
    }

    final Map<String, Member> members = new LinkedHashMap<>();
    private int end;

    void add(String name, String glsl, int count, boolean array) {
        if (count < 1) {
            throw new IllegalArgumentException("Uniform arrays require a positive constant size");
        }
        Member existing = members.get(name);
        if (existing != null) {
            if (!existing.glsl.equals(glsl) || existing.count != count || existing.array != array) {
                throw new IllegalArgumentException("Conflicting uniform declaration: " + name);
            }
            return;
        }
        VarType type;
        int alignment;
        int size;
        switch (glsl) {
            case "float":
                type = array ? VarType.FloatArray : VarType.Float;
                alignment = 4;
                size = 4;
                break;
            case "int":
                type = array ? VarType.IntArray : VarType.Int;
                alignment = 4;
                size = 4;
                break;
            case "bool":
                if (array) {
                    throw new UnsupportedOperationException("Boolean uniform arrays are not implemented");
                }
                type = VarType.Boolean;
                alignment = 4;
                size = 4;
                break;
            case "vec2":
                type = array ? VarType.Vector2Array : VarType.Vector2;
                alignment = 8;
                size = 8;
                break;
            case "vec3":
                type = array ? VarType.Vector3Array : VarType.Vector3;
                alignment = 16;
                size = 12;
                break;
            case "vec4":
                type = array ? VarType.Vector4Array : VarType.Vector4;
                alignment = 16;
                size = 16;
                break;
            case "mat3":
                type = array ? VarType.Matrix3Array : VarType.Matrix3;
                alignment = 16;
                size = 48;
                break;
            case "mat4":
                type = array ? VarType.Matrix4Array : VarType.Matrix4;
                alignment = 16;
                size = 64;
                break;
            default:
                throw new UnsupportedOperationException("Unsupported default uniform type: " + glsl);
        }
        if (array) {
            alignment = Math.max(16, alignment);
            size = align(size, 16);
        }
        int offset = align(end, alignment);
        end = Math.addExact(offset, Math.multiplyExact(size, count));
        members.put(name, new Member(name, glsl, type, count, array, offset, size));
    }

    int byteSize() {
        return align(end, 16);
    }

    String declaration(int binding) {
        StringBuilder text = new StringBuilder("layout(std140,set=0,binding=").append(binding)
                .append(") uniform ").append(BLOCK_NAME).append(" {\n");
        for (Member member : members.values()) {
            text.append("layout(offset=").append(member.offset).append(") ")
                    .append(member.glsl).append(' ').append(member.name);
            if (member.array) {
                text.append('[').append(member.count).append(']');
            }
            text.append(";\n");
        }
        return text.append("};\n").toString();
    }

    void write(ByteBuffer destination, RGIShaderBindings.Value value) {
        Member member = members.get(value.name);
        if (member == null || member.type != value.type) {
            throw new IllegalArgumentException("Unknown or incompatible numerical uniform: " + value.name);
        }
        write(destination, member, value.value);
    }

    /** Packs borrowed legacy values immediately; no scene object survives this call. */
    void write(ByteBuffer destination, Member member, Object value) {
        if (destination.remaining() < byteSize()) {
            throw new IllegalArgumentException("Uniform destination is too small");
        }
        ByteBuffer bytes = destination.order() == ByteOrder.nativeOrder() ? destination
                : destination.duplicate().order(ByteOrder.nativeOrder());
        int base = destination.position();
        if (member.array && value instanceof FloatBuffer) {
            FloatBuffer source = (FloatBuffer) value;
            int columns = member.glsl.equals("mat3") ? 3 : member.glsl.equals("mat4") ? 4 : 1;
            int rows = columns > 1 ? columns : member.glsl.equals("vec4") ? 4
                    : member.glsl.equals("vec3") ? 3 : member.glsl.equals("vec2") ? 2 : 1;
            int components = rows * columns;
            if (source.remaining() % components != 0 || source.remaining() / components > member.count) {
                throw new IllegalArgumentException("Uniform array has incompatible size: " + member.name);
            }
            for (int i = 0; i < source.remaining(); i++) {
                int component = i % components;
                int offset = base + member.offset + i / components * member.stride;
                offset += columns > 1 ? component / rows * 16 + component % rows * 4 : component * 4;
                bytes.putFloat(offset, source.get(source.position() + i));
            }
            return;
        }
        if (member.array && value instanceof IntBuffer) {
            IntBuffer source = (IntBuffer) value;
            if (member.type != VarType.IntArray || source.remaining() > member.count) {
                throw new IllegalArgumentException("Uniform array has incompatible size: " + member.name);
            }
            for (int i = 0; i < source.remaining(); i++) {
                bytes.putInt(base + member.offset + i * member.stride, source.get(source.position() + i));
            }
            return;
        }
        int count = member.array ? Array.getLength(value) : 1;
        if (count > member.count) {
            throw new IllegalArgumentException("Uniform array exceeds declared size: " + member.name);
        }
        for (int i = 0; i < count; i++) {
            Object element = member.array ? Array.get(value, i) : value;
            writeElement(bytes, base + member.offset + i * member.stride, element);
        }
    }

    /** Exact comparison with source-owned packed state; no whole-buffer hashing. */
    boolean matches(ByteBuffer bytes, Member member, Object value) {
        int at = member.offset;
        if (value == null) {
            for (int i = at; i < at + member.stride * member.count; i += 4) {
                if (bytes.getInt(i) != 0) {
                    return false;
                }
            }
            return true;
        }
        if (member.array) {
            int columns = member.glsl.equals("mat3") ? 3 : member.glsl.equals("mat4") ? 4 : 1;
            int rows = columns > 1 ? columns : member.glsl.equals("vec4") ? 4
                    : member.glsl.equals("vec3") ? 3 : member.glsl.equals("vec2") ? 2 : 1;
            int components = rows * columns;
            java.nio.Buffer source = value instanceof FloatBuffer ? (FloatBuffer) value
                    : value instanceof IntBuffer && member.type == VarType.IntArray ? (IntBuffer) value : null;
            if (source == null || source.remaining() % components != 0
                    || source.remaining() / components > member.count) {
                return false;
            }
            int available = source.remaining();
            for (int element = 0; element < member.count; element++) {
                for (int component = 0; component < components; component++) {
                    int sourceIndex = element * components + component;
                    int word = 0;
                    if (sourceIndex < available) {
                        int index = source.position() + sourceIndex;
                        word = source instanceof FloatBuffer
                                ? Float.floatToRawIntBits(((FloatBuffer) source).get(index))
                                : ((IntBuffer) source).get(index);
                    }
                    int offset = at + element * member.stride;
                    offset += columns > 1 ? component / rows * 16 + component % rows * 4 : component * 4;
                    if (bytes.getInt(offset) != word) {
                        return false;
                    }
                }
            }
            return true;
        }
        if (value instanceof Float) {
            return same(bytes, at, (Float) value);
        }
        if (value instanceof Integer) {
            return bytes.getInt(at) == (Integer) value;
        }
        if (value instanceof Boolean) {
            return bytes.getInt(at) == ((Boolean) value ? 1 : 0);
        }
        if (value instanceof Vector2f) {
            Vector2f v = (Vector2f) value;
            return same(bytes, at, v.x) && same(bytes, at + 4, v.y);
        }
        if (value instanceof Vector3f) {
            Vector3f v = (Vector3f) value;
            return same(bytes, at, v.x) && same(bytes, at + 4, v.y) && same(bytes, at + 8, v.z);
        }
        if (value instanceof Vector4f) {
            Vector4f v = (Vector4f) value;
            return same4(bytes, at, v.x, v.y, v.z, v.w);
        }
        if (value instanceof ColorRGBA) {
            ColorRGBA v = (ColorRGBA) value;
            return same4(bytes, at, v.r, v.g, v.b, v.a);
        }
        if (value instanceof Quaternion) {
            Quaternion v = (Quaternion) value;
            return same4(bytes, at, v.getX(), v.getY(), v.getZ(), v.getW());
        }
        if (value instanceof Matrix4f) {
            Matrix4f m = (Matrix4f) value;
            return same4(bytes, at, m.m00, m.m10, m.m20, m.m30)
                    && same4(bytes, at + 16, m.m01, m.m11, m.m21, m.m31)
                    && same4(bytes, at + 32, m.m02, m.m12, m.m22, m.m32)
                    && same4(bytes, at + 48, m.m03, m.m13, m.m23, m.m33);
        }
        if (value instanceof Matrix3f) {
            Matrix3f m = (Matrix3f) value;
            for (int column = 0; column < 3; column++) {
                for (int row = 0; row < 3; row++) {
                    if (!same(bytes, at + column * 16 + row * 4, m.get(row, column))) {
                        return false;
                    }
                }
            }
            return true;
        }
        return false;
    }

    private static boolean same(ByteBuffer bytes, int offset, float value) {
        return bytes.getInt(offset) == Float.floatToRawIntBits(value);
    }

    private static boolean same4(ByteBuffer bytes, int offset, float x, float y, float z, float w) {
        return same(bytes, offset, x) && same(bytes, offset + 4, y)
                && same(bytes, offset + 8, z) && same(bytes, offset + 12, w);
    }

    private static void writeElement(ByteBuffer bytes, int offset, Object value) {
        if (value instanceof Float) {
            bytes.putFloat(offset, (Float) value);
        } else if (value instanceof Integer) {
            bytes.putInt(offset, (Integer) value);
        } else if (value instanceof Boolean) {
            bytes.putInt(offset, (Boolean) value ? 1 : 0);
        } else if (value instanceof Vector2f) {
            Vector2f vector = (Vector2f) value;
            bytes.putFloat(offset, vector.x).putFloat(offset + 4, vector.y);
        } else if (value instanceof Vector3f) {
            Vector3f vector = (Vector3f) value;
            bytes.putFloat(offset, vector.x).putFloat(offset + 4, vector.y).putFloat(offset + 8, vector.z);
        } else if (value instanceof Vector4f) {
            Vector4f vector = (Vector4f) value;
            vector4(bytes, offset, vector.x, vector.y, vector.z, vector.w);
        } else if (value instanceof ColorRGBA) {
            ColorRGBA color = (ColorRGBA) value;
            vector4(bytes, offset, color.r, color.g, color.b, color.a);
        } else if (value instanceof Quaternion) {
            Quaternion quaternion = (Quaternion) value;
            vector4(bytes, offset, quaternion.getX(), quaternion.getY(), quaternion.getZ(), quaternion.getW());
        } else if (value instanceof Matrix3f) {
            Matrix3f matrix = (Matrix3f) value;
            for (int column = 0; column < 3; column++) {
                for (int row = 0; row < 3; row++) {
                    bytes.putFloat(offset + column * 16 + row * 4, matrix.get(row, column));
                }
            }
        } else if (value instanceof Matrix4f) {
            Matrix4f matrix = (Matrix4f) value;
            vector4(bytes, offset, matrix.m00, matrix.m10, matrix.m20, matrix.m30);
            vector4(bytes, offset + 16, matrix.m01, matrix.m11, matrix.m21, matrix.m31);
            vector4(bytes, offset + 32, matrix.m02, matrix.m12, matrix.m22, matrix.m32);
            vector4(bytes, offset + 48, matrix.m03, matrix.m13, matrix.m23, matrix.m33);
        } else {
            throw new IllegalArgumentException("Unsupported numerical uniform value");
        }
    }

    private static void vector4(ByteBuffer bytes, int offset, float x, float y, float z, float w) {
        bytes.putFloat(offset, x).putFloat(offset + 4, y).putFloat(offset + 8, z).putFloat(offset + 12, w);
    }

    private static int align(int value, int alignment) {
        return Math.multiplyExact(Math.addExact(value, alignment - 1) / alignment, alignment);
    }
}
