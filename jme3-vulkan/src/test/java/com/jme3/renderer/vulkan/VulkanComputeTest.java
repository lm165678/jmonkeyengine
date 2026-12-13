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

import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.renderer.rgi.RGIShaderProgram;
import com.jme3.shader.Shader.ShaderType;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.*;

class VulkanComputeTest {
    @Test
    void shaderConsumersIncludeGeometryOnlyWhenEnabled() {
        assertEquals(0, new VulkanBarrierState(RGIBarrier.SAMPLED_TEXTURE).stages
                & VK_PIPELINE_STAGE_GEOMETRY_SHADER_BIT);
        assertNotEquals(0, new VulkanBarrierState(RGIBarrier.SAMPLED_TEXTURE, true).stages
                & VK_PIPELINE_STAGE_GEOMETRY_SHADER_BIT);
        assertEquals(0, new VulkanBarrierState(RGIBarrier.VERTEX_BUFFER, true).stages
                & VK_PIPELINE_STAGE_GEOMETRY_SHADER_BIT);
    }

    @Test
    void tessellationBarriersFollowDeviceFeaturesAndConsumerDomains() {
        int tessellation = VK_PIPELINE_STAGE_TESSELLATION_CONTROL_SHADER_BIT
                | VK_PIPELINE_STAGE_TESSELLATION_EVALUATION_SHADER_BIT;
        int geometry = VulkanBarrierState.shaderStages(true, false);
        int patches = VulkanBarrierState.shaderStages(false, true);
        int both = VulkanBarrierState.shaderStages(true, true);
        assertEquals(0, geometry & tessellation);
        assertEquals(0, patches & VK_PIPELINE_STAGE_GEOMETRY_SHADER_BIT);
        assertEquals(geometry | tessellation, both);
        assertEquals(tessellation, new VulkanBarrierState(RGIBarrier.SAMPLED_TEXTURE, patches).stages & tessellation);
        assertEquals(both, new VulkanBarrierState(RGIBarrier.UNIFORM_BUFFER, both).stages);
        assertEquals(both, new VulkanBarrierState(RGIBarrier.STORAGE_BUFFER, both).stages);
        assertEquals(0, new VulkanBarrierState(RGIBarrier.VERTEX_BUFFER | RGIBarrier.INDEX_BUFFER, both).stages
                & tessellation);
    }

    @Test
    void adaptsAndReflectsWritableComputeWithNumericParameters() {
        VulkanGlslAdapter.Program program = VulkanGlslAdapter.prepare(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Compute, "GLSL430",
                        "layout(local_size_x=4) in;\nlayout(std430,binding=2) buffer Values { vec4 colors[]; };\n"
                        + "uniform vec4 tint;\nvoid main() { colors[gl_GlobalInvocationID.x]=tint; }", "")));
        assertEquals(16, program.parameters.byteSize());
        try (VulkanShaderCompiler.Compilation code = VulkanShaderCompiler.compileCompute(program.sources.get(ShaderType.Compute))) {
            java.util.List<VulkanShaderReflection.Binding> bindings = VulkanShaderReflection.read(code.code(), VK_SHADER_STAGE_COMPUTE_BIT);
            assertEquals(2, bindings.size());
            assertTrue(bindings.stream().anyMatch(value -> value.descriptorType == VK_DESCRIPTOR_TYPE_STORAGE_BUFFER && value.binding == 2));
            assertTrue(bindings.stream().allMatch(value -> value.stages == VK_SHADER_STAGE_COMPUTE_BIT));
        }
    }

    @Test
    void computeCannotBeLinkedWithGraphicsStages() {
        assertThrows(IllegalArgumentException.class, () -> VulkanGlslAdapter.prepare(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Compute, "GLSL430", "layout(local_size_x=1) in; void main() {}", ""),
                new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", "void main() { gl_Position=vec4(0); }", ""))));
    }

    @Test
    void consumerDomainsIncludeReadAndWriteHazards() {
        VulkanBarrierState state = new VulkanBarrierState(RGIBarrier.STORAGE_BUFFER | RGIBarrier.INDIRECT_COMMAND | RGIBarrier.VERTEX_BUFFER);
        assertTrue((state.stages & VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT) != 0);
        assertTrue((state.stages & VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT) != 0);
        assertTrue((state.stages & VK_PIPELINE_STAGE_VERTEX_INPUT_BIT) != 0);
        assertTrue((state.access & VK_ACCESS_SHADER_WRITE_BIT) != 0);
        assertTrue((state.access & VK_ACCESS_INDIRECT_COMMAND_READ_BIT) != 0);
        assertTrue((state.access & VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT) != 0);
        assertThrows(IllegalArgumentException.class, () -> new VulkanBarrierState(1 << 20));
    }
}
