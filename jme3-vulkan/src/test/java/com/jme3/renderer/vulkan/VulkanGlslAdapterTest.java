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

import com.jme3.renderer.rgi.RGIShaderProgram;
import com.jme3.shader.Shader;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.shader.UniformBinding;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.*;

class VulkanGlslAdapterTest {
    @Test
    void onlyOptedInScalarMaterialSamplersUseTheDeviceTable() {
        String vertex = "void main(){gl_Position=vec4(0,0,0,1);}";
        String fragment = "uniform sampler2D m_Base; uniform sampler2D m_Normal;\n"
                + "uniform sampler2D g_Aux; uniform samplerCube m_Sky;\n"
                + "layout(binding=12) uniform sampler2D m_Explicit; out vec4 color;\n"
                + "void main(){vec2 p=vec2(0);color=texture(m_Base,p)+texture(m_Normal,p)"
                + "+texture(g_Aux,p)+texture(m_Sky,vec3(1))+texture(m_Explicit,p);}";
        RGIShaderProgram.Descriptor input = program(vertex, fragment);
        VulkanGlslAdapter.Program ordinary = VulkanGlslAdapter.prepare(input);
        assertTrue(ordinary.indexedSamplers.isEmpty());
        assertEquals(5, compile(ordinary).size());
        VulkanGlslAdapter.Program indexed = VulkanGlslAdapter.prepare(input, false, 512);
        assertEquals(List.of("m_Base", "m_Normal", "m_Sky"), new ArrayList<>(indexed.indexedSamplers.keySet()));
        String source = indexed.sources.get(ShaderType.Fragment);
        assertTrue(source.contains("RGI_IndexedTextures[512]"));
        try (VulkanShaderCompiler.Compilation binary = VulkanShaderCompiler.compile(source, ShaderType.Fragment)) {
            assertTrue(VulkanShaderReflection.usedParameters(binary.code(), indexed.parameters)
                    .containsAll(indexed.indexedSamplers.values()));
            assertEquals(3, VulkanShaderReflection.read(binary.code(), VK_SHADER_STAGE_FRAGMENT_BIT, true).size());
            assertThrows(UnsupportedOperationException.class,
                    () -> VulkanShaderReflection.read(binary.code(), VK_SHADER_STAGE_FRAGMENT_BIT));
        }
    }

    @Test
    void typedTextureTablesUseSeparateBindingsAndSharedMaterialIndices() {
        String vertex = "uniform samplerCube m_Cube; void main(){gl_Position=texture(m_Cube,vec3(1));}";
        String fragment = "uniform samplerCube m_Cube; uniform sampler2DArray m_Array; uniform sampler3D m_Volume;\n"
                + "uniform sampler2DShadow m_Compare; uniform sampler2D m_Color; uniform sampler2DMS m_MS;\n"
                + "out vec4 color; void main(){vec3 p=vec3(0.5); color=texture(m_Cube,p)+texture(m_Array,p)\n"
                + "+texture(m_Volume,p)+vec4(texture(m_Compare,p))+texture(m_Color,p.xy)+texelFetch(m_MS,ivec2(0),0);}";
        VulkanGlslAdapter.Program indexed = VulkanGlslAdapter.prepare(program(vertex, fragment), false, 256);
        assertEquals(5, indexed.indexedSamplers.size());
        assertFalse(indexed.indexedSamplers.containsKey("m_MS"));
        assertEquals(VulkanTextureTable.Kind.CUBE, indexed.indexedTypes.get("m_Cube"));
        for (VulkanTextureTable.Kind kind : VulkanTextureTable.Kind.values()) {
            String declaration = "layout(set=1,binding=" + kind.ordinal() + ") uniform " + kind.type
                    + " " + kind.array + "[256];";
            assertTrue(indexed.sources.get(ShaderType.Fragment).contains(declaration));
            assertEquals(kind == VulkanTextureTable.Kind.CUBE, indexed.sources.get(ShaderType.Vertex).contains(declaration));
            assertTrue(VulkanTextureTable.Kind.matches(kind.ordinal(), kind.array));
            assertFalse(VulkanTextureTable.Kind.matches(kind.ordinal() + 1, kind.array));
        }
        for (ShaderType stage : List.of(ShaderType.Vertex, ShaderType.Fragment)) {
            String source = indexed.sources.get(stage);
            try (VulkanShaderCompiler.Compilation binary = VulkanShaderCompiler.compile(source, stage)) {
                int flag = stage == ShaderType.Vertex ? VK_SHADER_STAGE_VERTEX_BIT : VK_SHADER_STAGE_FRAGMENT_BIT;
                assertEquals(stage == ShaderType.Vertex ? 1 : 2, VulkanShaderReflection.read(binary.code(), flag, true).size());
                assertTrue(VulkanShaderReflection.usedParameters(binary.code(), indexed.parameters)
                        .contains(indexed.indexedSamplers.get("m_Cube")));
            }
        }
    }

    @Test
    void incompatibleIndexedTypesFailBeforePipelineCreation() {
        RGIShaderProgram.Descriptor input = program(
                "uniform samplerCube m_Map; void main(){gl_Position=texture(m_Map,vec3(0));}",
                "uniform sampler3D m_Map; out vec4 c; void main(){c=texture(m_Map,vec3(0));}");
        assertThrows(IllegalArgumentException.class, () -> VulkanGlslAdapter.prepare(input, false, 512));
    }

    @Test
    void mixedStageSamplerRetainsExplicitBinding() {
        RGIShaderProgram.Descriptor input = program(
                "uniform sampler2D m_Map; void main(){gl_Position=texture(m_Map,vec2(0));}",
                "layout(binding=3) uniform sampler2D m_Map; out vec4 c;"
                        + "void main(){c=texture(m_Map,vec2(0));}");
        VulkanGlslAdapter.Program result = VulkanGlslAdapter.prepare(input, false, 512);
        assertTrue(result.indexedSamplers.isEmpty());
        assertEquals(1, compile(result).size());
    }

    @Test
    void indexedVariantObservesAutomaticBindingChangesAndMutableListEscape() {
        Shader source = new Shader();
        source.addUniformBinding(UniformBinding.ViewMatrix);
        try (VulkanLegacyAdapter.IndexedVariant variant = VulkanLegacyAdapter.IndexedVariant.create(source)) {
            assertTrue(variant.current());
            source.getUniform("g_ViewMatrix").setBinding(UniformBinding.WorldMatrix);
            assertFalse(variant.current());
            assertNull(VulkanLegacyAdapter.IndexedVariant.create(source));
            source.getUniform("g_ViewMatrix").setBinding(null);
            assertNull(VulkanLegacyAdapter.IndexedVariant.create(source));
        }
        source.getUniform("g_ViewMatrix").setBinding(UniformBinding.ViewMatrix);
        try (VulkanLegacyAdapter.IndexedVariant variant = VulkanLegacyAdapter.IndexedVariant.create(source)) {
            assertTrue(variant.current());
            source.addUniformBinding(UniformBinding.WorldMatrix);
            assertFalse(variant.current());
        }
        try (VulkanLegacyAdapter.IndexedVariant variant = VulkanLegacyAdapter.IndexedVariant.create(source)) {
            assertTrue(variant.current());
            source.getBoundUniforms().clear();
            assertFalse(variant.current());
            assertNull(VulkanLegacyAdapter.IndexedVariant.create(source));
        }
    }

    @Test
    void indexedTableFitsTheSmallestUnsignedDeviceLimit() {
        assertEquals(0, VulkanTextureTable.capacity(256, 65536));
        assertEquals(76, VulkanTextureTable.capacity(512, -1, 4096));
        assertEquals(13081, VulkanTextureTable.capacity(-1, 65536));
        assertEquals(16384, VulkanTextureTable.capacity(-1, 1000000));
    }

    @Test
    void indicesSurviveCameraUpdatesWithoutRepackingOrMutatingShaderUniforms() {
        VulkanParameterLayout layout = new VulkanParameterLayout();
        layout.add("m_RGI_TextureIndex_Base", "int", 1, false);
        layout.add("g_Time", "float", 1, false);
        VulkanParameterStaging staging = new VulkanParameterStaging(layout, java.util.Set.of("g_Time"));
        com.jme3.shader.Shader shader = new com.jme3.shader.Shader();
        int offset = layout.members.get("m_RGI_TextureIndex_Base").offset;
        staging.putTextureIndex(offset, 7);
        long revision = staging.revision();
        staging.putTextureIndex(offset, 7);
        assertEquals(revision, staging.revision());
        shader.getUniform("g_Time").setValue(com.jme3.shader.VarType.Float, 0.1f);
        staging.update(shader);
        assertEquals(7, staging.bytes.getInt(offset));
        staging.putTextureIndex(offset, 0);
        assertEquals(0, staging.bytes.getInt(offset));
    }

    @Test
    void broadcastsImplicitLegacyColorWithoutChangingResourceBindings() {
        String vertex = "void main() { gl_Position = vec4(0,0,0,1); }";
        String body = "uniform sampler2D tex;\n"
                + "void main() { gl_FragColor = texture(tex, vec2(0.5));\n"
                + "if (gl_FragColor.a < 0.1) discard;\n"
                + "if (gl_FragColor.r < 0.1) return;\n"
                + "gl_FragColor.g = 0.5; }";
        for (String preamble : List.of("", "out vec4 outFragColor;\n#  define gl_FragColor outFragColor\n")) {
            VulkanGlslAdapter.Program adapted = VulkanGlslAdapter.prepare(program(vertex, preamble + body));
            String original = adapted.sources.get(ShaderType.Fragment);
            assertNotNull(adapted.broadcastColor);
            assertSame(original, VulkanGlslAdapter.broadcastFragment(original, adapted.broadcastColor, 1));
            VulkanShaderReflection.Binding sampler = compile(adapted).get(0);
            for (int targets : new int[]{2, 6}) {
                String broadcast = VulkanGlslAdapter.broadcastFragment(original, adapted.broadcastColor, targets);
                assertTrue(broadcast.contains("layout(location=1) out vec4 RGI_BroadcastColors[" + (targets - 1) + "]"));
                assertTrue(broadcast.contains("RGI_BroadcastColors[" + (targets - 2) + "] = " + adapted.broadcastColor));
                adapted.sources.put(ShaderType.Fragment, broadcast);
                List<VulkanShaderReflection.Binding> bindings = compile(adapted);
                assertEquals(1, bindings.size());
                assertEquals(sampler.binding, bindings.get(0).binding);
                assertEquals(sampler.descriptorType, bindings.get(0).descriptorType);
            }
        }
    }

    @Test
    void explicitCustomAndPerTargetOutputsDoNotBroadcast() {
        String vertex = "void main() { gl_Position = vec4(0,0,0,1); }";
        String compat = "#define gl_FragColor outFragColor\n";
        String body = "void main() { outFragColor = vec4(1); }";
        for (String declarations : List.of(
                "out vec4 outFragColor;",
                compat + "layout(location=0) out vec4 outFragColor;",
                compat + "layout(location=1) out vec4 outFragColor;",
                compat + "out vec4 outFragColor; layout(location=1) out vec4 second;")) {
            VulkanGlslAdapter.Program adapted = VulkanGlslAdapter.prepare(program(vertex, declarations + body));
            assertNull(adapted.broadcastColor);
            String original = adapted.sources.get(ShaderType.Fragment);
            assertSame(original, VulkanGlslAdapter.broadcastFragment(original, adapted.broadcastColor, 6));
            compile(adapted);
        }
    }

    @Test
    void acceptsTypeLevelUniformArraysUsedBySsaoWithoutChangingTheirLayout() {
        String vertex = "void main(){gl_Position=vec4(0,0,0,1);}";
        String a = "uniform vec2[4] first, second; out vec4 color; "
                + "void main(){color=vec4(first[3],second[2]);}";
        String b = "uniform vec2 first[4], second[4]; out vec4 color; "
                + "void main(){color=vec4(first[3],second[2]);}";
        VulkanGlslAdapter.Program prefix = VulkanGlslAdapter.prepare(program(vertex, a));
        VulkanGlslAdapter.Program suffix = VulkanGlslAdapter.prepare(program(vertex, b));
        assertEquals(suffix.sources.get(ShaderType.Fragment), prefix.sources.get(ShaderType.Fragment));
        assertEquals(1, compile(prefix).size());
    }

    @Test
    void tessellationLinksAdjacentStagesAndConvertsOnlyTheFinalPosition() {
        RGIShaderProgram.Stage vertex = new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL400",
                "in vec3 p; out vec2 uv; void main(){uv=p.xy; gl_Position=vec4(p,1);}", "");
        RGIShaderProgram.Stage control = new RGIShaderProgram.Stage(ShaderType.TessellationControl, "GLSL400",
                "#ifndef TESSELLATIONCONTROL_SHADER\n#error Missing control macro\n#endif\n"
                + "layout(vertices=3) out; in vec2 uv[]; out vec2 coord[]; patch out float weights[2];"
                + "uniform float factor; void main(){coord[gl_InvocationID]=uv[gl_InvocationID];"
                + "gl_out[gl_InvocationID].gl_Position=gl_in[gl_InvocationID].gl_Position;"
                + "if(gl_InvocationID==0){weights[0]=factor; weights[1]=1; gl_TessLevelInner[0]=factor;}}", "");
        RGIShaderProgram.Stage evaluation = new RGIShaderProgram.Stage(ShaderType.TessellationEvaluation, "GLSL400",
                "#ifndef TESSELLATIONEVALUATION_SHADER\n#error Missing evaluation macro\n#endif\n"
                + "layout(triangles) in; in vec2 coord[]; patch in float weights[2]; out vec3 uv;"
                + "void main(){uv=vec3(coord[0],weights[0]); gl_Position=gl_in[0].gl_Position;}", "");
        RGIShaderProgram.Stage fragment = new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL400",
                "in vec3 uv; out vec4 color; void main(){color=vec4(uv,1);}", "");
        RGIShaderProgram.Descriptor descriptor = new RGIShaderProgram.Descriptor(
                evaluation, vertex, fragment, control);
        VulkanGlslAdapter.Program adapted = VulkanGlslAdapter.prepare(descriptor);
        assertFalse(adapted.sources.get(ShaderType.Vertex).replaceAll("\\s+", "").contains("gl_Position.z="));
        assertTrue(adapted.sources.get(ShaderType.TessellationEvaluation).replaceAll("\\s+", "")
                .contains("gl_Position.z=(gl_Position.z+gl_Position.w)*0.5;"));
        assertEquals(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT
                | VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT | VK_SHADER_STAGE_FRAGMENT_BIT,
                compile(adapted).get(0).stages);
        VulkanGlslAdapter.Program nativeDepth = VulkanGlslAdapter.prepare(descriptor, true);
        assertFalse(nativeDepth.sources.get(ShaderType.TessellationEvaluation).contains("RGI_SourceMain"));
        compile(nativeDepth);
        assertThrows(IllegalArgumentException.class, () -> VulkanGlslAdapter.prepare(
                new RGIShaderProgram.Descriptor(vertex, control, fragment)));
        assertThrows(IllegalArgumentException.class, () -> VulkanGlslAdapter.prepare(
                new RGIShaderProgram.Descriptor(vertex, evaluation, fragment)));
    }

    @Test
    void geometryRasterizationUsesReflectedOutputRatherThanInputPrimitive() {
        String[] outputs = {"points", "line_strip", "triangle_strip"};
        int[] topologies = {VK_PRIMITIVE_TOPOLOGY_POINT_LIST,
            VK_PRIMITIVE_TOPOLOGY_LINE_STRIP, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP};
        for (int i = 0; i < outputs.length; i++) {
            String source = "#version 450\nlayout(points) in; layout(" + outputs[i]
                    + ",max_vertices=3) out;\nvoid main(){gl_Position=gl_in[0].gl_Position; EmitVertex(); EndPrimitive();}";
            try (VulkanShaderCompiler.Compilation compiled = VulkanShaderCompiler.compile(source, ShaderType.Geometry)) {
                assertEquals(topologies[i], VulkanShaderReflection.geometryOutputTopology(compiled.code()));
            }
        }
    }

    @Test
    void geometryResourceVisibilityAndVertexArrayDoNotLeakIntoFragmentInterface() {
        RGIShaderProgram.Descriptor descriptor = new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430",
                        "in vec3 position; out vec2 uv; void main(){ uv=position.xy; gl_Position=vec4(position,1); }", ""),
                new RGIShaderProgram.Stage(ShaderType.Geometry, "GLSL430",
                        "layout(triangles) in; layout(points,max_vertices=1) out;\n"
                        + "in vec2 uv[3]; out vec4 tint; uniform sampler2D sourceImage;\n"
                        + "void main(){tint=textureLod(sourceImage,uv[1],0); gl_Position=gl_in[1].gl_Position; EmitVertex();}", ""),
                new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430",
                        "in vec4 tint; out vec4 result; void main(){result=tint;}", ""));
        List<VulkanShaderReflection.Binding> resources = compile(VulkanGlslAdapter.prepare(descriptor));
        assertEquals(1, resources.size());
        assertEquals(VK_SHADER_STAGE_GEOMETRY_BIT, resources.get(0).stages);
        assertEquals(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, resources.get(0).descriptorType);
    }

    @Test
    void geometryInputsMatchVertexOutputsAndDepthConversionOccursAtEmission() {
        RGIShaderProgram.Descriptor descriptor = new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL330",
                        "in vec3 inPosition; out vec2 uv; void main(){ uv=inPosition.xy; gl_Position=vec4(inPosition,1); }", ""),
                new RGIShaderProgram.Stage(ShaderType.Geometry, "GLSL330",
                        "layout(points) in; layout(triangle_strip,max_vertices=3) out;\n"
                        + "in vec2 uv[]; out vec2 colorUv; uniform mat4 transform;\n"
                        + "void main(){ for(int i=0;i<3;i++){ colorUv=uv[0]; gl_Position=transform*gl_in[0].gl_Position; EmitVertex(); } EndPrimitive(); }", ""),
                new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL330",
                        "in vec2 colorUv; out vec4 result; void main(){ result=vec4(colorUv,0,1); }", ""));
        VulkanGlslAdapter.Program fallback = VulkanGlslAdapter.prepare(descriptor, false);
        assertFalse(fallback.sources.get(ShaderType.Vertex).contains("gl_Position.z ="));
        String geometry = fallback.sources.get(ShaderType.Geometry);
        assertTrue(geometry.contains("RGI_EmitVertex();"));
        assertTrue(geometry.contains("gl_Position.z = (rgiPosition.z + rgiPosition.w) * 0.5;"));
        assertEquals(1, compile(fallback).size());
        assertEquals(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_GEOMETRY_BIT
                | VK_SHADER_STAGE_FRAGMENT_BIT, compile(fallback).get(0).stages);
        VulkanGlslAdapter.Program nativeDepth = VulkanGlslAdapter.prepare(descriptor, true);
        assertFalse(nativeDepth.sources.get(ShaderType.Geometry).contains("RGI_EmitVertex"));
        compile(nativeDepth);
    }

    @Test
    void retainsPointSizeWritesAndConvertsPointCoordinates() {
        VulkanGlslAdapter.Program adapted = VulkanGlslAdapter.prepare(program(
                "uniform float size; void main() { gl_Position=vec4(0,0,0,1); gl_PointSize=size; }",
                "out vec4 result; void main() { result=vec4(gl_PointCoord,0,1); }"));
        String vertex = adapted.sources.get(ShaderType.Vertex).replaceAll("\\s+", "");
        String fragment = adapted.sources.get(ShaderType.Fragment).replaceAll("\\s+", "");
        assertTrue(vertex.contains("gl_PointSize=size;"));
        assertTrue(vertex.contains("gl_PointSize=1.0;RGI_SourceMain();"));
        assertTrue(fragment.contains("vec2(gl_PointCoord.x,1.0-gl_PointCoord.y)"));
        assertEquals(1, compile(adapted).size());
    }

    @Test
    void legacyVertexDefaultsCoverMatrixColumnsAndIntegerInputs() {
        VulkanGlslAdapter.Program adapted = VulkanGlslAdapter.prepare(program(
                "layout(location=3) in mat4 inTransform; layout(location=1) in ivec3 inIndex;\n"
                + "void main(){ gl_Position=inTransform*vec4(inIndex,1); }",
                "out vec4 color; void main(){ color=vec4(1); }"));
        assertEquals(5, adapted.vertexDefaults.size());
        assertEquals(VK_FORMAT_R32_SINT, adapted.vertexDefaults.get(1));
        for (int location = 3; location < 7; location++) {
            assertEquals(VK_FORMAT_R32_SFLOAT, adapted.vertexDefaults.get(location));
        }
        compile(adapted);
    }

    @Test
    void adaptsLegacyAttributesVaryingsTextureCallsAndFragmentOutput() {
        VulkanGlslAdapter.Program adapted = VulkanGlslAdapter.prepare(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL100",
                        "attribute vec3 inPosition; varying vec2 uv; void main(){uv=inPosition.xy;gl_Position=vec4(uv*2.0-1.0,0.0,1.0);}", ""),
                new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL100",
                        "uniform sampler2D m_Depth; varying vec2 uv; void main(){gl_FragColor=vec4(texture2D(m_Depth,uv).r);}", "")));
        assertEquals(0, adapted.vertexLocations.get("inPosition"));
        assertTrue(adapted.sources.get(ShaderType.Vertex).contains("in vec3 inPosition"));
        String fragment = adapted.sources.get(ShaderType.Fragment);
        assertTrue(fragment.contains("out vec4 rgiLegacyFragmentColor"));
        assertFalse(fragment.contains("gl_FragColor"));
        assertFalse(fragment.contains("texture2D"));
        assertEquals(1, compile(adapted).size());
    }

    @Test
    void nativeClipDepthDoesNotApplyShaderDepthConversionAgain() {
        RGIShaderProgram.Descriptor descriptor = program(
                "void main() { gl_Position = vec4(0,0,-0.5,1); }",
                "out vec4 result; void main() { result=vec4(1); }");
        VulkanGlslAdapter.Program fallback = VulkanGlslAdapter.prepare(descriptor);
        VulkanGlslAdapter.Program nativeDepth = VulkanGlslAdapter.prepare(descriptor, true);
        assertTrue(fallback.sources.get(ShaderType.Vertex).contains("gl_Position.z ="));
        assertFalse(nativeDepth.sources.get(ShaderType.Vertex).contains("gl_Position.z ="));
        compile(fallback);
        compile(nativeDepth);
    }

    private static RGIShaderProgram.Descriptor program(String vertex, String fragment) {
        return new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", vertex, ""),
                new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430", fragment, ""));
    }

    private static List<VulkanShaderReflection.Binding> compile(VulkanGlslAdapter.Program program) {
        List<VulkanShaderReflection.Binding> declarations = new ArrayList<>();
        for (ShaderType stage : program.sources.keySet()) {
            try (VulkanShaderCompiler.Compilation compiled = VulkanShaderCompiler.compile(
                    program.sources.get(stage), stage)) {
                int stageBit = switch (stage) {
                    case Vertex -> VK_SHADER_STAGE_VERTEX_BIT;
                    case TessellationControl -> VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT;
                    case TessellationEvaluation -> VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT;
                    case Geometry -> VK_SHADER_STAGE_GEOMETRY_BIT;
                    case Fragment -> VK_SHADER_STAGE_FRAGMENT_BIT;
                    case Compute -> VK_SHADER_STAGE_COMPUTE_BIT;
                };
                declarations.addAll(VulkanShaderReflection.read(compiled.code(), stageBit));
            }
        }
        return VulkanShaderReflection.merge(declarations);
    }

    @Test
    void preprocessesConditionsAndSharesUniformLayoutWithoutChangingCalculations() {
        String expression = "gl_Position = transform * vec4(position + displacement, 0, 1);";
        VulkanGlslAdapter.Program adapted = VulkanGlslAdapter.prepare(program(
                "#define ENABLED 1\n#if ENABLED\nuniform mat4 transform; uniform vec2 displacement;\n#endif\n"
                + "#if 0\nuniform UnknownType ignored;\n#endif\n"
                + "layout(location=0) in vec2 position; out vec2 uv;\nvoid main() { uv=position; " + expression + " }",
                "uniform vec4 color; in vec2 uv; out vec4 result; void main() { result=color*vec4(uv,1,1); }"));
        assertEquals(3, adapted.parameters.members.size());
        assertEquals(0, adapted.parameters.members.get("transform").offset);
        assertEquals(64, adapted.parameters.members.get("displacement").offset);
        assertEquals(80, adapted.parameters.members.get("color").offset);
        assertEquals(96, adapted.parameters.byteSize());
        assertTrue(adapted.sources.get(ShaderType.Vertex).replace(" ", "").contains(expression.replace(" ", "")));
        List<VulkanShaderReflection.Binding> reflected = compile(adapted);
        assertEquals(1, reflected.size());
        assertEquals(96, reflected.get(0).minimumBytes);
        assertEquals(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, reflected.get(0).stages);
    }

    @Test
    void unqualifiedVaryingsConnectByNameInsteadOfDeclarationOrder() {
        VulkanGlslAdapter.Program adapted = VulkanGlslAdapter.prepare(program(
                "out vec2 uv; out vec3 normal; void main() { uv=vec2(1); normal=vec3(1); gl_Position=vec4(0,0,0,1); }",
                "in vec3 normal; in vec2 uv; out vec4 result; void main() { result=vec4(normal*uv.x,1); }"));
        assertTrue(adapted.sources.get(ShaderType.Vertex).contains("layout(location=0) out vec2 uv"));
        assertTrue(adapted.sources.get(ShaderType.Fragment).contains("layout(location=0) in vec2 uv"));
        assertTrue(adapted.sources.get(ShaderType.Fragment).contains("layout(location=1) in vec3 normal"));
        assertTrue(compile(adapted).isEmpty());
    }

    @Test
    void respectsExplicitSlotsAndAssignsOtherResourcesWithoutCollision() {
        VulkanGlslAdapter.Program adapted = VulkanGlslAdapter.prepare(program(
                "layout(std140,binding=0) uniform Frame { vec4 shift; }; uniform mat3 normalMatrix;\n"
                + "uniform sampler2D tex; void main() { gl_Position=vec4(normalMatrix[0]+shift.xyz,1); }",
                "RGI_SAMPLER(0,4) uniform sampler2D tex; uniform sampler2D other;\n"
                + "out vec4 result; void main() { result=texture(tex,vec2(0))+texture(other,vec2(0)); }"));
        List<VulkanShaderReflection.Binding> reflected = compile(adapted);
        assertEquals(4, reflected.size());
        assertEquals(2, adapted.parameterBinding);
        VulkanShaderReflection.Binding shared = reflected.stream().filter(b -> b.names.contains("tex")).findFirst().get();
        assertEquals(4, shared.binding);
        assertEquals(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, shared.stages);
    }

    @Test
    void handlesArraysPrecisionAndFunctionParameterQualifiers() {
        VulkanGlslAdapter.Program adapted = VulkanGlslAdapter.prepare(program(
                "uniform highp mat3 matrices[2]; uniform float weights[3];\n"
                + "vec3 rotate(in vec3 p) { return matrices[1]*p*weights[2]; }\n"
                + "void main() { gl_Position=vec4(rotate(vec3(1)),1); }",
                "uniform bool enabled; out vec4 result; void main() { result=enabled ? vec4(1) : vec4(0); }"));
        assertEquals(160, adapted.parameters.byteSize());
        assertEquals(148, compile(adapted).get(0).minimumBytes);
    }

    @Test
    void preservesStorageImageFormatAccessAndDimension() {
        VulkanGlslAdapter.Program adapted = VulkanGlslAdapter.prepare(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Compute, "GLSL430",
                        "layout(local_size_x=1) in; layout(rgba16f) uniform writeonly image3D outputImage; "
                        + "layout(r32f) uniform readonly image2D inputImage; void main() { "
                        + "imageStore(outputImage,ivec3(0),imageLoad(inputImage,ivec2(0))); }", "")));
        try (VulkanShaderCompiler.Compilation code = VulkanShaderCompiler.compileCompute(adapted.sources.get(ShaderType.Compute))) {
            List<VulkanShaderReflection.Binding> bindings = VulkanShaderReflection.read(code.code(), VK_SHADER_STAGE_COMPUTE_BIT);
            assertEquals(2, bindings.size());
            VulkanShaderReflection.Binding output = bindings.stream().filter(b -> b.names.contains("outputImage")).findFirst().get();
            assertEquals(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, output.descriptorType);
            assertEquals(VK_FORMAT_R16G16B16A16_SFLOAT, output.imageFormat);
            assertEquals(VK_IMAGE_VIEW_TYPE_3D, output.imageViewType);
            assertFalse(output.imageRead);
            assertTrue(output.imageWrite);
            VulkanShaderReflection.Binding input = bindings.stream().filter(b -> b.names.contains("inputImage")).findFirst().get();
            assertTrue(input.imageRead);
            assertFalse(input.imageWrite);
            assertEquals(VK_FORMAT_R32_SFLOAT, input.imageFormat);
        }
    }

    @Test
    void preservesOpenGLInstanceIdsForNonzeroFirstInstance() {
        VulkanGlslAdapter.Program adapted = VulkanGlslAdapter.prepare(program(
                "void main() { gl_Position=vec4(gl_VertexID, gl_InstanceID, 0, 1); }",
                "out vec4 result; void main() { result=vec4(1); }"));
        assertTrue(adapted.usesDrawParameters);
        assertTrue(adapted.sources.get(ShaderType.Vertex).contains("(gl_InstanceIndex - gl_BaseInstanceARB)"));
        assertTrue(compile(adapted).isEmpty());
    }

    @Test
    void acceptsCommaSeparatedUniformsWithoutRemovingFollowingCode() {
        VulkanGlslAdapter.Program adapted = VulkanGlslAdapter.prepare(program(
                "uniform mat4 View, Projection; uniform float weights[2], scale;\n"
                        + "void main(){ gl_Position=Projection*View*vec4(weights[1]*scale,0,0,1); }",
                "out vec4 result; void main(){result=vec4(1);}"));
        assertEquals(4, adapted.parameters.members.size());
        assertEquals(64, adapted.parameters.members.get("Projection").offset);
        assertEquals(2, adapted.parameters.members.get("weights").count);
        assertEquals(1, compile(adapted).size());
    }

    @Test
    void rejectsConflictingDeclarationsAndUnsupportedSyntax() {
        assertThrows(IllegalArgumentException.class, () -> VulkanGlslAdapter.prepare(program(
                "uniform float value; void main() { gl_Position=vec4(value); }",
                "uniform vec4 value; out vec4 result; void main() { result=value; }")));
        assertThrows(IllegalArgumentException.class, () -> VulkanGlslAdapter.prepare(program(
                "layout(location=2) out vec2 uv; void main() { uv=vec2(1); gl_Position=vec4(1); }",
                "layout(location=3) in vec2 uv; out vec4 result; void main() { result=vec4(uv,0,1); }")));
        assertThrows(UnsupportedOperationException.class, () -> VulkanGlslAdapter.prepare(program(
                "uniform float first=1; void main() { gl_Position=vec4(first); }",
                "out vec4 result; void main() { result=vec4(1); }")));
    }
}
