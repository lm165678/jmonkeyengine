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
package com.jme3.renderer.rgi;

import java.nio.ByteBuffer;

/** An opaque graphics pipeline for the initial triangle-list, single-texture resource contract. */
public interface RGIPipeline extends RGIResource {
    /** One floating-point vertex attribute in the single per-vertex binding. */
    final class Attribute {
        public final int location;
        public final int components;
        public final int byteOffset;

        public Attribute(int location, int components, int byteOffset) {
            if (location < 0 || location >= 16 || components < 1 || components > 4 || byteOffset < 0) {
                throw new IllegalArgumentException("Invalid vertex attribute");
            }
            this.location = location;
            this.components = components;
            this.byteOffset = byteOffset;
        }
    }

    /**
     * Low-level shader and vertex-layout descriptor. Application materials should
     * continue declaring their shaders in J3MD files. The common-source constructor
     * accepts GLSL bodies without a version directive. The backend supplies the
     * version, resource-binding declarations, instance index and clip-depth mapping.
     * Vulkan compiles those sources to SPIR-V when the pipeline is created, never
     * during a draw. The explicit binary constructor remains available for tools.
     * One combined image sampler occupies set 0/binding 0 (OpenGL texture unit 0).
     * OpenGL vertex shaders can add uniform int m_RGI_FirstInstance to gl_InstanceID
     * to match Vulkan's gl_InstanceIndex, which includes the first-instance offset.
     * Pipeline creation consumes the buffers synchronously without moving positions.
     */
    final class Descriptor {
        public final String glVertex;
        public final String glFragment;
        public final ByteBuffer vkVertex;
        public final ByteBuffer vkFragment;
        public final String vkVertexSource;
        public final String vkFragmentSource;
        public final int vertexStride;
        private final Attribute[] attributes;

        /**
         * Creates a descriptor from one GLSL source pair shared by both backends.
         * Vertex positions use OpenGL clip depth [-w,w]; Vulkan remaps depth in its
         * generated vertex entry point. Readback orientation remains the resource
         * command contract. Use RGI_INSTANCE_INDEX for an instance index including
         * firstInstance, and RGI_SAMPLER(set,binding) for combined sampler bindings.
         * This initial resource pipeline supports only sampler set 0/binding 0.
         * GLSL bodies must not contain a version directive or redefine main.
         *
         * <pre>{@code
         * // 第一步：用同一份 GLSL 声明输入；不需要另写 Vulkan shader。
         * String vertex = "layout(location=0) in vec2 position;\n"
         *         + "void main() { gl_Position = vec4(position, 0, 1); }";
         * String fragment = "layout(location=0) out vec4 color;\n"
         *         + "void main() { color = vec4(1); }";
         * // 第二步：在渲染线程创建并缓存管线；Vulkan 在此编译 SPIR-V。
         * RGIPipeline pipeline = commands.RGICreatePipelineResource(
         *         new RGIPipeline.Descriptor(vertex, fragment, 8,
         *                 new RGIPipeline.Attribute(0, 2, 0)));
         * // 第三步：按 RGICommands 的 pass/绑定/绘制流程使用，结束后显式释放。
         * commands.RGIDestroyResource(pipeline);
         * }</pre>
         *
         * @param vertex common GLSL vertex source body
         * @param fragment common GLSL fragment source body
         * @param vertexStride bytes per vertex
         * @param attributes vertex layout
         */
        public Descriptor(String vertex, String fragment, int vertexStride, Attribute... attributes) {
            this(prepare(vertex, false, true), prepare(fragment, false, false),
                    null, null, prepare(vertex, true, true), prepare(fragment, true, false),
                    vertexStride, attributes);
        }

        /**
         * Creates explicit backend variants for shader tools and precompiled assets.
         * GLSL strings include their version; SPIR-V uses entry point main and
         * Vulkan clip-depth conventions. The caller owns the supplied module bytes
         * until pipeline creation returns. Prefer the common-source constructor
         * when authoring a low-level effect.
         */
        public Descriptor(String glVertex, String glFragment, ByteBuffer vkVertex,
                ByteBuffer vkFragment, int vertexStride, Attribute... attributes) {
            this(glVertex, glFragment, vkVertex, vkFragment, null, null, vertexStride, attributes);
        }

        private Descriptor(String glVertex, String glFragment, ByteBuffer vkVertex,
                ByteBuffer vkFragment, String vkVertexSource, String vkFragmentSource,
                int vertexStride, Attribute... attributes) {
            if (vertexStride <= 0 || attributes == null || attributes.length == 0) {
                throw new IllegalArgumentException("A vertex layout is required");
            }
            int locations = 0;
            for (Attribute attribute : attributes) {
                if (attribute == null || (long) attribute.byteOffset + attribute.components * 4 > vertexStride) {
                    throw new IllegalArgumentException("Attribute exceeds vertex stride");
                }
                if ((locations & (1 << attribute.location)) != 0) {
                    throw new IllegalArgumentException("Duplicate vertex attribute location");
                }
                locations |= 1 << attribute.location;
            }
            this.glVertex = glVertex;
            this.glFragment = glFragment;
            this.vkVertex = vkVertex == null ? null : vkVertex.asReadOnlyBuffer();
            this.vkFragment = vkFragment == null ? null : vkFragment.asReadOnlyBuffer();
            this.vkVertexSource = vkVertexSource;
            this.vkFragmentSource = vkFragmentSource;
            this.vertexStride = vertexStride;
            this.attributes = attributes.clone();
        }

        private static String prepare(String source, boolean vulkan, boolean vertex) {
            return vulkan ? RGIGlslSource.RGIForVulkan(source, vertex)
                    : "#version 430\n" + RGIGlslSource.RGIForOpenGLBody(source, vertex);
        }
        public Attribute[] RGIAttributes() {
            return attributes.clone();
        }
    }
}
