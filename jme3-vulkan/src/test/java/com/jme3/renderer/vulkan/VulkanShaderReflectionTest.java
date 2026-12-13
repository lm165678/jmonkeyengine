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

import com.jme3.renderer.rgi.RGIGlslSource;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.*;

class VulkanShaderReflectionTest {
    @Test
    void samplerUsageIncludesHelperCallsAndEitherShaderStage() {
        String declarations = "#version 450\nlayout(binding=0) uniform sampler2D sampled;\n"
                + "layout(binding=1) uniform samplerCube unused;\n";
        String fragment = declarations + "layout(location=0) out vec4 color;\n"
                + "vec4 lookup(sampler2D image) { return texture(image, vec2(0.5)); }\n"
                + "void main() { color = lookup(sampled); }\n";
        String vertex = declarations + "void main() { gl_Position = vec4(0,0,0,1); }\n";
        List<VulkanShaderReflection.Binding> stages = new ArrayList<>();
        try (VulkanShaderCompiler.Compilation compiled = VulkanShaderCompiler.compile(vertex, true)) {
            stages.addAll(VulkanShaderReflection.read(compiled.code(), VK_SHADER_STAGE_VERTEX_BIT));
            assertTrue(stages.stream().noneMatch(binding -> binding.staticallyUsed));
        }
        try (VulkanShaderCompiler.Compilation compiled = VulkanShaderCompiler.compile(fragment, false)) {
            stages.addAll(VulkanShaderReflection.read(compiled.code(), VK_SHADER_STAGE_FRAGMENT_BIT));
        }
        List<VulkanShaderReflection.Binding> merged = VulkanShaderReflection.merge(stages);
        assertEquals(2, merged.size());
        assertTrue(merged.get(0).staticallyUsed);
        assertFalse(merged.get(1).staticallyUsed);
        assertEquals(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, merged.get(0).stages);
    }

    @Test
    void unknownInstructionReferencingASamplerKeepsItsBinding() {
        String source = "#version 450\nlayout(binding=0) uniform sampler2D image;\n"
                + "layout(location=0) out vec4 color; void main() { color = texture(image, vec2(0.5)); }\n";
        try (VulkanShaderCompiler.Compilation compiled = VulkanShaderCompiler.compile(source, false)) {
            ByteBuffer code = ByteBuffer.allocate(compiled.code().remaining()).order(ByteOrder.LITTLE_ENDIAN);
            code.put(compiled.code()).flip();
            boolean changed = false;
            for (int cursor = 20; cursor < code.limit();) {
                int header = code.getInt(cursor);
                if ((header & 0xffff) == 61) { // OpLoad
                    code.putInt(cursor, (header & 0xffff0000) | 65534);
                    changed = true;
                }
                cursor += (header >>> 16) * 4;
            }
            assertTrue(changed);
            assertTrue(VulkanShaderReflection.read(code, VK_SHADER_STAGE_FRAGMENT_BIT).get(0).staticallyUsed);
        }
    }

    @Test
    void parameterUsageIncludesDynamicArrayReadsAndCalledFunctions() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("g_World", "mat4", 1, false);
        layout.add("m_Unused", "vec4", 1, false);
        layout.add("m_Weights", "float", 4, true);
        String source = "#version 450\n" + layout.declaration(0)
                + "layout(location=0) in vec3 position;\n"
                + "vec4 transformed() { return g_World * vec4(position, 1); }\n"
                + "void main() { gl_Position = transformed() * m_Weights[gl_VertexIndex & 3]; }\n";
        try (VulkanShaderCompiler.Compilation compiled = VulkanShaderCompiler.compile(source, true)) {
            assertEquals(Set.of("g_World", "m_Weights"), VulkanShaderReflection.usedParameters(compiled.code(), layout));
        }
        String fragment = "#version 450\n" + layout.declaration(0)
                + "layout(location=0) out vec4 color; void main() { color = m_Unused; }\n";
        try (VulkanShaderCompiler.Compilation compiled = VulkanShaderCompiler.compile(fragment, false)) {
            assertEquals(Set.of("m_Unused"), VulkanShaderReflection.usedParameters(compiled.code(), layout));
        }
    }

    @Test
    void unknownParameterPointerUseKeepsTheWholeBlock() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("m_First", "vec4", 1, false);
        layout.add("m_Second", "vec4", 1, false);
        String source = "#version 450\n" + layout.declaration(0)
                + "layout(location=0) out vec4 color; void main() { color = m_First; }\n";
        try (VulkanShaderCompiler.Compilation compiled = VulkanShaderCompiler.compile(source, false)) {
            ByteBuffer code = ByteBuffer.allocate(compiled.code().remaining()).order(ByteOrder.LITTLE_ENDIAN);
            code.put(compiled.code()).flip();
            for (int cursor = 20; cursor < code.limit();) {
                int header = code.getInt(cursor);
                if ((header & 0xffff) == 65) {
                    // Model an instruction this liveness reader does not know.
                    code.putInt(cursor, (header & 0xffff0000) | 65534);
                    break;
                }
                cursor += (header >>> 16) * 4;
            }
            assertEquals(layout.members.keySet(), VulkanShaderReflection.usedParameters(code, layout));
        }
    }

    private static List<VulkanShaderReflection.Binding> reflect(String declarations, boolean vertex) {
        String source = declarations + (vertex ? "\nvoid main() { gl_Position = vec4(0,0,0,1); }"
                : "\nlayout(location=0) out vec4 result; void main() { result=vec4(1); }");
        try (VulkanShaderCompiler.Compilation compiled = VulkanShaderCompiler.compile(
                RGIGlslSource.RGIForVulkan(source, vertex), vertex)) {
            int position = compiled.code().position();
            List<VulkanShaderReflection.Binding> result = VulkanShaderReflection.read(compiled.code(), vertex
                    ? VK_SHADER_STAGE_VERTEX_BIT : VK_SHADER_STAGE_FRAGMENT_BIT);
            assertEquals(position, compiled.code().position());
            return result;
        }
    }

    @Test
    void reflectsSparseNamedTexturesAndBufferRanges() {
        List<VulkanShaderReflection.Binding> declarations = reflect(
                "RGI_SAMPLER(0,7) uniform sampler2D albedo;\n"
                + "RGI_SAMPLER(0,11) uniform sampler2D detail;\n"
                + "layout(std140,binding=3) uniform TransformBlock { mat4 transform; vec4 offset; } frame;\n"
                + "layout(std430,binding=5) readonly buffer TintBlock { vec4 tint; };", true);
        List<VulkanShaderReflection.Binding> bindings = VulkanShaderReflection.merge(declarations);
        assertEquals(4, bindings.size());
        assertEquals(3, bindings.get(0).binding);
        assertEquals(80, bindings.get(0).minimumBytes);
        assertEquals(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, bindings.get(0).descriptorType);
        assertTrue(bindings.get(0).names.contains("TransformBlock"));
        assertTrue(bindings.get(0).names.contains("frame"));
        assertEquals(16, bindings.get(1).minimumBytes);
        assertEquals(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, bindings.get(1).descriptorType);
        assertTrue(bindings.get(2).names.contains("albedo"));
        assertEquals(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, bindings.get(3).descriptorType);
    }

    @Test
    void includesMatrixStridesArraysNestedStructsAndRuntimePrefix() {
        List<VulkanShaderReflection.Binding> bindings = VulkanShaderReflection.merge(reflect(
                "struct Item { vec4 a; vec4 b; };\n"
                + "layout(std140,row_major,binding=1) uniform Data { mat2x3 matrix; float weights[3]; Item item; };\n"
                + "layout(std430,binding=2) readonly buffer DynamicData { vec4 header; vec4 values[]; };", true));
        assertEquals(128, bindings.get(0).minimumBytes);
        assertEquals(16, bindings.get(1).minimumBytes);
    }

    @Test
    void mergesStageVisibilityAndRetainsAllAliases() {
        List<VulkanShaderReflection.Binding> declarations = new ArrayList<>(reflect(
                "RGI_SAMPLER(0,2) uniform sampler2D first;", true));
        declarations.addAll(reflect("RGI_SAMPLER(0,2) uniform sampler2D second;", false));
        List<VulkanShaderReflection.Binding> merged = VulkanShaderReflection.merge(declarations);
        assertEquals(1, merged.size());
        assertEquals(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, merged.get(0).stages);
        assertTrue(merged.get(0).names.contains("first"));
        assertTrue(merged.get(0).names.contains("second"));
    }

    @Test
    void rejectsConflictingTypesAliasedNamesAndDuplicateStageSlots() {
        List<VulkanShaderReflection.Binding> declarations = new ArrayList<>(reflect(
                "RGI_SAMPLER(0,2) uniform sampler2D commonTexture;", true));
        declarations.addAll(reflect("layout(std140,binding=2) uniform Values { vec4 v; };", false));
        assertThrows(IllegalArgumentException.class, () -> VulkanShaderReflection.merge(declarations));
        List<VulkanShaderReflection.Binding> aliases = new ArrayList<>(reflect(
                "RGI_SAMPLER(0,2) uniform sampler2D commonTexture;", true));
        aliases.addAll(reflect("RGI_SAMPLER(0,3) uniform sampler2D commonTexture;", false));
        assertThrows(IllegalArgumentException.class, () -> VulkanShaderReflection.merge(aliases));
        List<VulkanShaderReflection.Binding> duplicates = reflect(
                "RGI_SAMPLER(0,2) uniform sampler2D first; RGI_SAMPLER(0,2) uniform sampler2D second;", true);
        assertThrows(IllegalArgumentException.class, () -> VulkanShaderReflection.merge(duplicates));
    }

    @Test
    void recordsImageViewTypesAndRejectsCrossStageDimensionConflicts() {
        List<VulkanShaderReflection.Binding> bindings = VulkanShaderReflection.merge(reflect(
                "RGI_SAMPLER(0,0) uniform samplerCube sky;\n"
                + "RGI_SAMPLER(0,1) uniform sampler2DArray layers;\n"
                + "RGI_SAMPLER(0,2) uniform sampler3D volume;", false));
        assertEquals(VK_IMAGE_VIEW_TYPE_CUBE, bindings.get(0).imageViewType);
        assertEquals(VK_IMAGE_VIEW_TYPE_2D_ARRAY, bindings.get(1).imageViewType);
        assertEquals(VK_IMAGE_VIEW_TYPE_3D, bindings.get(2).imageViewType);
        List<VulkanShaderReflection.Binding> conflict = new ArrayList<>(reflect(
                "RGI_SAMPLER(0,0) uniform samplerCube sky;", true));
        conflict.addAll(reflect("RGI_SAMPLER(0,0) uniform sampler2D sky;", false));
        assertThrows(IllegalArgumentException.class, () -> VulkanShaderReflection.merge(conflict));
        List<VulkanShaderReflection.Binding> shadow = reflect("RGI_SAMPLER(0,0) uniform sampler2DShadow depth;", false);
        assertTrue(shadow.get(0).shadow);
        assertEquals(VK_IMAGE_VIEW_TYPE_2D, shadow.get(0).imageViewType);
        shadow.addAll(reflect("RGI_SAMPLER(0,0) uniform sampler2D depth;", true));
        assertThrows(IllegalArgumentException.class, () -> VulkanShaderReflection.merge(shadow));
    }

    @Test
    void recordsWritableGraphicsBlocksForDeviceFeatureValidation() {
        List<VulkanShaderReflection.Binding> bindings = reflect(
                "layout(std430,binding=0) buffer Writable { vec4 data; };", false);
        assertEquals(1, bindings.size());
        assertTrue(bindings.get(0).storageWrite);
        assertEquals(VK_SHADER_STAGE_FRAGMENT_BIT, bindings.get(0).stages);
        assertFalse(reflect("layout(std430,binding=0) readonly buffer ReadOnly { vec4 data; };", false).get(0).storageWrite);
    }

    @Test
    void distinguishesMultisampleTextureBindingsAndPipelineCompatibility() {
        List<VulkanShaderReflection.Binding> bindings = reflect("RGI_SAMPLER(0,0) uniform sampler2DMS samples;", false);
        assertTrue(bindings.get(0).multisampled);
        assertEquals(VK_IMAGE_VIEW_TYPE_2D, bindings.get(0).imageViewType);
        bindings.addAll(reflect("RGI_SAMPLER(0,0) uniform sampler2D samples;", true));
        assertThrows(IllegalArgumentException.class, () -> VulkanShaderReflection.merge(bindings));
        com.jme3.texture.Image.Format[] colors = {com.jme3.texture.Image.Format.RGBA8};
        assertNotEquals(new VulkanAttachmentLayout(colors, null, 1), new VulkanAttachmentLayout(colors, null, 4));
        assertEquals(new VulkanAttachmentLayout(colors, null, 4), new VulkanAttachmentLayout(colors, null, 4));
        assertThrows(IllegalArgumentException.class, () -> new VulkanAttachmentLayout(colors, null, 3));
    }

    @Test
    void distinguishesUnsignedDepthBitsFromFloatingPointSamplesAndStorage() {
        List<VulkanShaderReflection.Binding> samples = reflect("RGI_SAMPLER(0,0) uniform usampler2D tex;", false);
        assertEquals(VK_FORMAT_R32_UINT, samples.get(0).imageFormat);
        assertEquals(VK_IMAGE_VIEW_TYPE_2D, samples.get(0).imageViewType);
        List<VulkanShaderReflection.Binding> mixed = new ArrayList<>(samples);
        mixed.addAll(reflect("RGI_SAMPLER(0,0) uniform sampler2D tex;", true));
        assertThrows(IllegalArgumentException.class, () -> VulkanShaderReflection.merge(mixed));

        String source = "#version 450\nlayout(local_size_x=1) in;\n"
                + "layout(r32ui,binding=0) uniform uimage2D bits;\n"
                + "void main() { imageAtomicMin(bits, ivec2(0), floatBitsToUint(0.5)); }";
        try (VulkanShaderCompiler.Compilation compiled = VulkanShaderCompiler.compileCompute(source)) {
            VulkanShaderReflection.Binding image = VulkanShaderReflection.read(
                    compiled.code(), VK_SHADER_STAGE_COMPUTE_BIT).get(0);
            assertEquals(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, image.descriptorType);
            assertEquals(VK_FORMAT_R32_UINT, image.imageFormat);
            assertTrue(image.imageRead);
            assertTrue(image.imageWrite);
        }
    }

    @Test
    void rejectsUnsupportedDescriptorsBeforeNativeLayoutCreation() {
        for (String declaration : new String[]{
            "RGI_SAMPLER(1,0) uniform sampler2D tex;",
            "RGI_SAMPLER(0,0) uniform sampler2D tex[2];",
            "RGI_SAMPLER(0,0) uniform samplerCubeArray tex;",
            "RGI_SAMPLER(0,0) uniform isampler2D tex;",
            "RGI_SAMPLER(0,0) uniform usampler2DArray tex;",
            "layout(push_constant) uniform Push { vec4 data; };"
        }) {
            assertThrows(UnsupportedOperationException.class, () -> reflect(declaration, false), declaration);
        }
    }

    @Test
    void acceptsResourceFreeProgramsAndRejectsMalformedBytecode() {
        assertTrue(reflect("", true).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> VulkanShaderReflection.read(ByteBuffer.allocate(4), 1));
        ByteBuffer data = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        data.putInt(0, 0x07230203);
        data.putInt(20, (3 << 16) | 5);
        assertThrows(IllegalArgumentException.class, () -> VulkanShaderReflection.read(data, 1));
        data.putInt(20, 0);
        assertThrows(IllegalArgumentException.class, () -> VulkanShaderReflection.read(data, 1));
    }
}
