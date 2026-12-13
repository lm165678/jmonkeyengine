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

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Descriptor reflection for compiler-produced SPIR-V, performed once at program
 * creation. Only the supported resource types are accepted; no GLSL text matching
 * or draw-time reflection is used. Opcodes/decorations follow SPIR-V 1.0.
 */
final class VulkanShaderReflection {
    static final class Binding {
        final int binding;
        final int descriptorType;
        final Set<String> names = new LinkedHashSet<>();
        int stages;
        long minimumBytes;
        int imageViewType = -1;
        boolean shadow;
        boolean multisampled;
        int imageFormat;
        boolean imageRead;
        boolean imageWrite;
        boolean storageWrite;
        boolean staticallyUsed;

        Binding(int binding, int descriptorType, int stages, long minimumBytes) {
            this.binding = binding;
            this.descriptorType = descriptorType;
            this.stages = stages;
            this.minimumBytes = minimumBytes;
        }
    }

    private final Map<Integer, int[]> types = new HashMap<>();
    private final Map<Integer, String> names = new HashMap<>();
    private final Map<Integer, Long> constants = new HashMap<>();
    private final Map<Long, Map<Integer, Integer>> decorations = new HashMap<>();
    private final List<int[]> variables = new ArrayList<>();
    private final List<int[]> functionInstructions = new ArrayList<>();
    private int geometryOutputTopology = -1;

    /** Rasterization follows geometry output, not the input assembly topology. */
    static int geometryOutputTopology(ByteBuffer code) {
        VulkanShaderReflection reflection = new VulkanShaderReflection();
        reflection.parse(code);
        if (reflection.geometryOutputTopology == -1) {
            throw new IllegalArgumentException("Geometry program has no output primitive mode");
        }
        return reflection.geometryOutputTopology;
    }

    /** Read-only liveness for packing; it never rewrites shader code or block offsets. */
    static Set<String> usedParameters(ByteBuffer code, VulkanParameterLayout layout) {
        VulkanShaderReflection reflection = new VulkanShaderReflection();
        reflection.parse(code);
        String[] members = layout.members.keySet().toArray(new String[0]);
        Set<String> used = new LinkedHashSet<>();
        for (int[] variable : reflection.variables) {
            if (variable[2] != 2) {
                continue;
            }
            int[] pointer = reflection.type(variable[0]);
            if (pointer[0] != 32 || !VulkanParameterLayout.BLOCK_NAME.equals(reflection.names.get(pointer[2]))) {
                continue;
            }
            int[] structure = reflection.type(pointer[2]);
            if (structure[0] != 30 || structure.length - 1 != members.length) {
                return new LinkedHashSet<>(layout.members.keySet());
            }
            int id = variable[1];
            for (int[] instruction : reflection.functionInstructions) {
                for (int operand = 1; operand < instruction.length; operand++) {
                    if (instruction[operand] != id) {
                        continue;
                    }
                    // OpAccessChain / OpInBoundsAccessChain: the first constant
                    // index selects the block member, including array members.
                    if ((instruction[0] == 65 || instruction[0] == 66)
                            && operand == 3 && instruction.length > 4) {
                        Long index = reflection.constants.get(instruction[4]);
                        if (index != null && index >= 0 && index < members.length) {
                            used.add(members[index.intValue()]);
                            continue;
                        }
                    }
                    // Whole-block loads, pointer escapes and unrecognized uses
                    // conservatively keep every member. Literal collisions can
                    // only reduce this optimization, never discard live data.
                    return new LinkedHashSet<>(layout.members.keySet());
                }
            }
        }
        return used;
    }

    static List<Binding> read(ByteBuffer code, int stage) {
        return read(code, stage, false);
    }

    static List<Binding> read(ByteBuffer code, int stage, boolean textureTable) {
        VulkanShaderReflection reflection = new VulkanShaderReflection();
        reflection.parse(code);
        return reflection.bindings(stage, textureTable);
    }

    static List<Binding> merge(List<Binding> declarations) {
        Map<Integer, Binding> slots = new TreeMap<>();
        Map<String, Integer> names = new HashMap<>();
        for (Binding declaration : declarations) {
            Binding merged = slots.get(declaration.binding);
            if (merged == null) {
                merged = new Binding(declaration.binding, declaration.descriptorType,
                        declaration.stages, declaration.minimumBytes);
                merged.imageViewType = declaration.imageViewType;
                merged.shadow = declaration.shadow;
                merged.multisampled = declaration.multisampled;
                merged.imageFormat = declaration.imageFormat;
                merged.imageRead = declaration.imageRead;
                merged.imageWrite = declaration.imageWrite;
                merged.storageWrite = declaration.storageWrite;
                merged.staticallyUsed = declaration.staticallyUsed;
                slots.put(merged.binding, merged);
            } else {
                if (merged.descriptorType != declaration.descriptorType || merged.imageViewType != declaration.imageViewType
                        || merged.shadow != declaration.shadow
                        || merged.multisampled != declaration.multisampled
                        || merged.imageFormat != declaration.imageFormat
                        || (merged.stages & declaration.stages) != 0) {
                    throw new IllegalArgumentException("Conflicting shader binding " + declaration.binding);
                }
                merged.stages |= declaration.stages;
                merged.minimumBytes = Math.max(merged.minimumBytes, declaration.minimumBytes);
                merged.imageRead |= declaration.imageRead;
                merged.imageWrite |= declaration.imageWrite;
                merged.storageWrite |= declaration.storageWrite;
                merged.staticallyUsed |= declaration.staticallyUsed;
            }
            for (String name : declaration.names) {
                Integer previous = names.putIfAbsent(name, declaration.binding);
                if (previous != null && previous != declaration.binding) {
                    throw new IllegalArgumentException("Ambiguous shader resource name: " + name);
                }
                merged.names.add(name);
            }
        }
        return new ArrayList<>(slots.values());
    }

    private void parse(ByteBuffer code) {
        if (code.remaining() < 20 || (code.remaining() & 3) != 0) {
            throw new IllegalArgumentException("Invalid SPIR-V byte length");
        }
        IntBuffer words = code.duplicate().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        if (words.get(0) != 0x07230203) {
            throw new IllegalArgumentException("Invalid SPIR-V header");
        }
        boolean inFunction = false;
        for (int cursor = 5; cursor < words.limit();) {
            int header = words.get(cursor);
            int count = header >>> 16;
            int opcode = header & 0xffff;
            if (count == 0 || count > words.limit() - cursor) {
                throw new IllegalArgumentException("Truncated SPIR-V instruction");
            }
            int[] operands = new int[count - 1];
            for (int i = 0; i < operands.length; i++) {
                operands[i] = words.get(cursor + 1 + i);
            }
            if (opcode == 54) { // OpFunction
                inFunction = true;
            }
            if (inFunction) {
                int[] instruction = new int[count];
                instruction[0] = opcode;
                System.arraycopy(operands, 0, instruction, 1, operands.length);
                functionInstructions.add(instruction);
            }
            if (opcode == 56) { // OpFunctionEnd
                inFunction = false;
            }
            switch (opcode) {
                case 16: // OpExecutionMode; SPIR-V OutputPoints/LineStrip/TriangleStrip.
                    require(operands, 2);
                    if (operands[1] == 27) {
                        geometryOutputTopology = VK_PRIMITIVE_TOPOLOGY_POINT_LIST;
                    } else if (operands[1] == 28) {
                        geometryOutputTopology = VK_PRIMITIVE_TOPOLOGY_LINE_STRIP;
                    } else if (operands[1] == 29) {
                        geometryOutputTopology = VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP;
                    }
                    break;
                case 5: // OpName
                    require(operands, 2);
                    names.put(operands[0], string(operands, 1));
                    break;
                case 21: // OpTypeInt
                case 22: // OpTypeFloat
                case 23: // OpTypeVector
                case 24: // OpTypeMatrix
                case 25: // OpTypeImage
                case 26: // OpTypeSampler
                case 27: // OpTypeSampledImage
                case 28: // OpTypeArray
                case 29: // OpTypeRuntimeArray
                case 30: // OpTypeStruct
                case 32: // OpTypePointer
                    require(operands, 1);
                    int id = operands[0];
                    operands[0] = opcode;
                    types.put(id, operands);
                    break;
                case 43: // OpConstant: integer array lengths only
                    require(operands, 3);
                    int[] constantType = type(operands[0]);
                    if (constantType[0] == 21 && constantType[1] == 32) {
                        constants.put(operands[1], Integer.toUnsignedLong(operands[2]));
                    }
                    break;
                case 59: // OpVariable
                    require(operands, 3);
                    variables.add(operands);
                    break;
                case 71: // OpDecorate
                    require(operands, 2);
                    decorate(key(operands[0], -1), operands[1], operands.length > 2 ? operands[2] : 1);
                    break;
                case 72: // OpMemberDecorate
                    require(operands, 3);
                    decorate(key(operands[0], operands[1]), operands[2], operands.length > 3 ? operands[3] : 1);
                    break;
                default:
                    break;
            }
            cursor += count;
        }
    }

    private List<Binding> bindings(int stage, boolean textureTable) {
        List<Binding> result = new ArrayList<>();
        for (int[] variable : variables) {
            int storage = variable[2];
            if (storage == 9) {
                throw new UnsupportedOperationException("Push constants are not implemented");
            }
            if (storage != 0 && storage != 2 && storage != 12) {
                continue;
            }
            int id = variable[1];
            long variableKey = key(id, -1);
            int set = decoration(variableKey, 34, -1);
            if (textureTable && set == 1 && storage == 0
                    && VulkanTextureTable.Kind.matches(decoration(variableKey, 33, -1), names.get(id))) {
                // Owned by the device. Set 0 is still fully reflected and validated.
                continue;
            }
            if (set != 0) {
                throw new UnsupportedOperationException("Explicit bindings currently require descriptor set 0");
            }
            int binding = decoration(variableKey, 33, -1);
            if (binding < 0) {
                throw new IllegalArgumentException("Shader resource lacks a binding");
            }
            int[] pointer = type(variable[0]);
            require(pointer, 3);
            if (pointer[0] != 32 || pointer[1] != storage) {
                throw new IllegalArgumentException("Invalid resource pointer");
            }
            int valueId = pointer[2];
            int[] value = type(valueId);
            int descriptorType;
            long minimum = 0;
            int imageViewType = -1;
            boolean shadow = false;
            boolean multisampled = false;
            boolean unsignedSample = false;
            boolean storageWrite = false;
            if (storage == 0) {
                if (value[0] == 25) {
                    require(value, 8);
                    int[] component = type(value[1]);
                    boolean compatible = value[7] == 33 ? isUint32(component) : component[0] == 22;
                    if (stage != VK_SHADER_STAGE_COMPUTE_BIT || value[5] != 0 || value[6] != 2
                            || !compatible || value[2] != 1 && value[2] != 2
                            || value[2] == 2 && value[4] != 0) {
                        throw new UnsupportedOperationException("Expected a compatible compute storage image");
                    }
                    Binding declaration = new Binding(binding, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, stage, 0);
                    declaration.staticallyUsed = referencedInFunctions(id);
                    declaration.imageViewType = value[2] == 2 ? VK_IMAGE_VIEW_TYPE_3D
                            : value[4] == 0 ? VK_IMAGE_VIEW_TYPE_2D : VK_IMAGE_VIEW_TYPE_2D_ARRAY;
                    declaration.imageFormat = storageFormat(value[7]);
                    declaration.imageRead = decoration(variableKey, 25, 0) == 0;
                    declaration.imageWrite = decoration(variableKey, 24, 0) == 0;
                    addName(declaration, names.get(id));
                    if (declaration.names.isEmpty()) {
                        throw new IllegalArgumentException("Image resource name is required");
                    }
                    result.add(declaration);
                    continue;
                }
                if (value[0] != 27) {
                    throw new UnsupportedOperationException("Expected a scalar combined image sampler descriptor");
                }
                require(value, 2);
                int[] image = type(value[1]);
                require(image, 8);
                unsignedSample = isUint32(type(image[1])) && image[2] == 1
                        && image[3] == 0 && image[4] == 0 && image[5] == 0;
                if (image[0] != 25 || (image[2] != 1 && image[2] != 2 && image[2] != 3) || image[3] > 1
                        || image[2] != 1 && image[4] != 0
                        || image[5] != 0 && (image[2] != 1 || image[4] != 0 || image[3] != 0)
                        || image[6] != 1 || !unsignedSample && type(image[1])[0] != 22) {
                    throw new UnsupportedOperationException("Expected a floating-point sampler or uint sampler2D");
                }
                imageViewType = image[2] == 3 ? VK_IMAGE_VIEW_TYPE_CUBE
                        : image[2] == 2 ? VK_IMAGE_VIEW_TYPE_3D
                        : image[4] == 0 ? VK_IMAGE_VIEW_TYPE_2D : VK_IMAGE_VIEW_TYPE_2D_ARRAY;
                descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
                shadow = image[3] == 1;
                multisampled = image[5] != 0;
            } else {
                boolean uniform = storage == 2 && decoration(key(valueId, -1), 2, 0) != 0;
                if (value[0] != 30 || (!uniform && storage != 12
                        && decoration(key(valueId, -1), 3, 0) == 0)) {
                    throw new UnsupportedOperationException("Expected a scalar uniform or storage block");
                }
                descriptorType = uniform ? VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER : VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
                storageWrite = !uniform && decoration(variableKey, 24, 0) == 0 && !readOnlyStruct(valueId);
                minimum = size(valueId, -1, 0);
            }
            Binding declaration = new Binding(binding, descriptorType, stage, minimum);
            declaration.staticallyUsed = referencedInFunctions(id);
            declaration.imageViewType = imageViewType;
            if (unsignedSample) {
                declaration.imageFormat = VK_FORMAT_R32_UINT;
            }
            declaration.shadow = shadow;
            declaration.multisampled = multisampled;
            declaration.storageWrite = storageWrite;
            addName(declaration, names.get(id));
            if (storage != 0) {
                addName(declaration, names.get(valueId));
            }
            if (declaration.names.isEmpty()) {
                throw new IllegalArgumentException("Shader resource names are required for explicit bindings");
            }
            result.add(declaration);
        }
        return result;
    }

    private boolean referencedInFunctions(int id) {
        // Scan every function, including unreachable helpers and unknown opcodes.
        // A literal equal to an ID only retains an unnecessary binding; it cannot
        // discard a resource accessed through loads, pointer aliases or calls.
        for (int[] instruction : functionInstructions) {
            for (int operand = 1; operand < instruction.length; operand++) {
                if (instruction[operand] == id) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isUint32(int[] type) {
        return type.length >= 3 && type[0] == 21 && type[1] == 32 && type[2] == 0;
    }

    private static int storageFormat(int format) {
        switch (format) { // SPIR-V ImageFormat enumerants, not Vulkan values.
            case 1:
                return VK_FORMAT_R32G32B32A32_SFLOAT;
            case 2:
                return VK_FORMAT_R16G16B16A16_SFLOAT;
            case 3:
                return VK_FORMAT_R32_SFLOAT;
            case 4:
                return VK_FORMAT_R8G8B8A8_UNORM;
            case 6:
                return VK_FORMAT_R32G32_SFLOAT;
            case 7:
                return VK_FORMAT_R16G16_SFLOAT;
            case 8:
                return VK_FORMAT_B10G11R11_UFLOAT_PACK32;
            case 9:
                return VK_FORMAT_R16_SFLOAT;
            case 33:
                return VK_FORMAT_R32_UINT;
            default:
                throw new UnsupportedOperationException("Storage image requires a supported explicit format");
        }
    }

    private boolean readOnlyStruct(int id) {
        int[] members = type(id);
        for (int i = 1; i < members.length; i++) {
            if (decoration(key(id, i - 1), 24, 0) == 0) {
                return false;
            }
        }
        return true;
    }

    private long size(int id, long member, int depth) {
        if (depth > 64) {
            throw new IllegalArgumentException("Excessively nested shader resource type");
        }
        int[] value = type(id);
        switch (value[0]) {
            case 21:
            case 22:
                require(value, 2);
                if (value[1] != 32) {
                    throw new UnsupportedOperationException("Only 32-bit block scalars are implemented");
                }
                return 4;
            case 23:
                require(value, 3);
                return Math.multiplyExact(size(value[1], member, depth + 1), value[2]);
            case 24:
                require(value, 3);
                int matrixStride = decoration(member, 7, -1);
                int[] column = type(value[1]);
                require(column, 3);
                if (matrixStride <= 0 || column[0] != 23) {
                    throw new IllegalArgumentException("Matrix block member lacks a valid stride");
                }
                int vectors = decoration(member, 4, 0) != 0 ? column[2] : value[2];
                return Math.multiplyExact((long) matrixStride, vectors);
            case 28:
                require(value, 3);
                Long length = constants.get(value[2]);
                int stride = decoration(key(id, -1), 6, -1);
                if (length == null || length <= 0 || stride <= 0) {
                    throw new UnsupportedOperationException("Array requires a constant length and explicit stride");
                }
                size(value[1], member, depth + 1);
                return Math.multiplyExact(length, stride);
            case 29:
                // Only the fixed prefix is known; dynamic indices are caller-owned.
                return 0;
            case 30:
                long end = 0;
                for (int i = 1; i < value.length; i++) {
                    long memberKey = key(id, i - 1);
                    int offset = decoration(memberKey, 35, -1);
                    if (offset < 0) {
                        throw new IllegalArgumentException("Buffer member lacks a byte offset");
                    }
                    end = Math.max(end, Math.addExact(offset, size(value[i], memberKey, depth + 1)));
                }
                return end;
            default:
                throw new UnsupportedOperationException("Unsupported shader block type: " + value[0]);
        }
    }

    private int[] type(int id) {
        int[] value = types.get(id);
        if (value == null) {
            throw new IllegalArgumentException("Missing SPIR-V type " + id);
        }
        return value;
    }

    private void decorate(long key, int decoration, int value) {
        decorations.computeIfAbsent(key, ignored -> new HashMap<>()).put(decoration, value);
    }

    private int decoration(long key, int decoration, int fallback) {
        Map<Integer, Integer> values = decorations.get(key);
        return values == null ? fallback : values.getOrDefault(decoration, fallback);
    }

    private static long key(int id, int member) {
        return ((long) id << 32) | Integer.toUnsignedLong(member);
    }

    private static void addName(Binding binding, String name) {
        if (name != null && !name.isEmpty()) {
            binding.names.add(name);
        }
    }

    private static void require(int[] operands, int count) {
        if (operands.length < count) {
            throw new IllegalArgumentException("Malformed SPIR-V operands");
        }
    }

    private static String string(int[] words, int first) {
        byte[] bytes = new byte[(words.length - first) * 4];
        int length = 0;
        for (int i = first; i < words.length; i++) {
            for (int shift = 0; shift < 32; shift += 8) {
                byte value = (byte) (words[i] >>> shift);
                if (value == 0) {
                    return new String(bytes, 0, length, StandardCharsets.UTF_8);
                }
                bytes[length++] = value;
            }
        }
        throw new IllegalArgumentException("Unterminated SPIR-V name");
    }
}
