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

import com.jme3.renderer.RendererException;
import com.jme3.renderer.rgi.RGIPipeline;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Compiles real common GLSL without creating a Vulkan device or touching the GPU. */
class VulkanShaderCompilerTest {
    private static RGIPipeline.Descriptor descriptor() {
        return new RGIPipeline.Descriptor(
                "layout(location=0) in vec2 position;\n"
                + "void main() { gl_Position = vec4(position + float(RGI_INSTANCE_INDEX) * .01, -.5, 1); }",
                "RGI_SAMPLER(0,0) uniform sampler2D image;\n"
                + "layout(location=0) out vec4 color;\n"
                + "void main() { color = texture(image, vec2(.5)); }",
                8, new RGIPipeline.Attribute(0, 2, 0));
    }

    @Test
    void compilesBothSharedStagesAndReleasesTheirStorage() {
        RGIPipeline.Descriptor descriptor = descriptor();
        assertNull(descriptor.vkVertex);
        assertTrue(descriptor.glVertex.startsWith("#version 430\n"));
        assertTrue(descriptor.vkVertexSource.contains("gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5"));
        VulkanShaderCompiler.Compilation vertex = VulkanShaderCompiler.compile(descriptor.vkVertexSource, true);
        try (VulkanShaderCompiler.Compilation fragment = VulkanShaderCompiler.compile(descriptor.vkFragmentSource, false)) {
            assertEquals(0x07230203, vertex.code().order(ByteOrder.nativeOrder()).getInt(0));
            assertEquals(0x07230203, fragment.code().order(ByteOrder.nativeOrder()).getInt(0));
        } finally {
            vertex.close();
        }
        assertThrows(IllegalStateException.class, vertex::code);
        vertex.close();
    }

    @Test
    void reportsSourceErrorsAndStillCompilesTheNextShader() {
        RendererException error = assertThrows(RendererException.class,
                () -> VulkanShaderCompiler.compile("#version 450\nvoid main() { broken; }", true));
        assertTrue(error.getMessage().contains("RGI.vert"));
        try (VulkanShaderCompiler.Compilation valid = VulkanShaderCompiler.compile(descriptor().vkVertexSource, true)) {
            assertTrue(valid.code().isDirect());
        }
    }

    @Test
    void commonSourcesRejectAnAmbiguousVersionDirective() {
        assertThrows(IllegalArgumentException.class, () -> new RGIPipeline.Descriptor(
                "#version 430\nvoid main() {}", "void main() {}", 8,
                new RGIPipeline.Attribute(0, 2, 0)));
    }

    @Test
    void largeImportedSourcesDoNotUseTheThreadLocalNativeStack() {
        String source = "#version 450\n/*" + "expanded import ".repeat(20000)
                + "*/\nvoid main() { gl_Position=vec4(0,0,0,1); }";
        String preprocessed = VulkanShaderCompiler.preprocess(source, true);
        assertTrue(preprocessed.contains("gl_Position"));
        try (VulkanShaderCompiler.Compilation compiled = VulkanShaderCompiler.compile(source, true)) {
            assertTrue(compiled.code().remaining() > 20);
        }
    }
}
