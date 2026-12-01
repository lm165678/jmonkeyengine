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

import com.jme3.material.RenderState;
import com.jme3.texture.Image;

/**
 * Immutable graphics pipeline; resource contents and dynamic viewport are bound separately.
 * The program must outlive this pipeline. Public creation requires a vertex declaration;
 * use an empty declaration for a shader that generates vertices without vertex buffers.
 * The bound target's color formats, depth format and sample count must match the descriptor.
 * The initial explicit OpenGL/Vulkan subset supports offscreen targets; presentation remains
 * with the existing renderer. Unsupported descriptions fail before drawing.
 */
public interface RGIGraphicsPipeline extends RGIPipeline {
    enum Topology {
        POINTS, LINES, LINE_LOOP, LINE_STRIP, TRIANGLES, TRIANGLE_FAN, TRIANGLE_STRIP, PATCHES
    }
    /** Backend-neutral graphics state and render-target compatibility description. */
    final class Descriptor {
        public final RGIShaderProgram program;
        public final RGIVertexLayout vertexLayout;
        public final Topology topology;
        public final int samples;
        public final int patchVertices;
        public final Image.Format depthFormat;
        private final Image.Format[] colorFormats;
        private final RenderState state;
        public Descriptor(RGIShaderProgram program, RenderState state, Topology topology,
                int patchVertices, Image.Format[] colorFormats, Image.Format depthFormat, int samples) {
            this(program, null, state, topology, patchVertices, colorFormats, depthFormat, samples);
        }
        public Descriptor(RGIShaderProgram program, RGIVertexLayout vertexLayout, RenderState state,
                Topology topology, int patchVertices, Image.Format[] colorFormats,
                Image.Format depthFormat, int samples) {
            if (state == null || topology == null || samples < 1 || patchVertices < 0) {
                throw new IllegalArgumentException("Invalid graphics pipeline description");
            }
            this.program = program;
            this.vertexLayout = vertexLayout;
            this.state = state.clone();
            this.topology = topology;
            this.patchVertices = patchVertices;
            this.colorFormats = colorFormats == null ? new Image.Format[0] : colorFormats.clone();
            this.depthFormat = depthFormat;
            this.samples = samples;
        }
        public RenderState RGIRenderState() {
            return state.clone();
        }
        public Image.Format[] RGIColorFormats() {
            return colorFormats.clone();
        }
    }
}
