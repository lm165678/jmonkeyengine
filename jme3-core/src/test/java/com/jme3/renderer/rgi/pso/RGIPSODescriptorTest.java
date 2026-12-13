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
package com.jme3.renderer.rgi.pso;

import com.jme3.material.RenderState;
import com.jme3.material.RenderState.BlendFunc;
import com.jme3.material.RenderState.StencilOperation;
import com.jme3.material.RenderState.TestFunction;
import com.jme3.renderer.rgi.RGIGraphicsPipeline;
import com.jme3.renderer.rgi.RGIGraphicsPipeline.Topology;
import com.jme3.renderer.rgi.RGIPipelineKey;
import com.jme3.renderer.rgi.RGIShaderProgram;
import com.jme3.renderer.rgi.RGIVertexLayout;
import com.jme3.renderer.rgi.pso.RGIPSODescriptor.ProgramMode;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.texture.Image.Format;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RGIPSODescriptorTest {
    private static final RGIShaderProgram.Stage VERTEX = new RGIShaderProgram.Stage(
            ShaderType.Vertex, "GLSL430", "void main(){gl_Position=vec4(1);}", "#define A 2\n");
    private static final RGIShaderProgram.Stage FRAGMENT = new RGIShaderProgram.Stage(
            ShaderType.Fragment, "GLSL430", "out vec4 color; void main(){color=vec4(1);}", "");
    private static final RGIShaderProgram.Stage COMPUTE = new RGIShaderProgram.Stage(
            ShaderType.Compute, "GLSL430", "void main(){}", null);
    private static final RGIShaderProgram.Descriptor SHADERS = new RGIShaderProgram.Descriptor(VERTEX, FRAGMENT);
    private static final RGIVertexLayout.Attribute POSITION = new RGIVertexLayout.Attribute(
            0, 0, VertexBuffer.Type.Position, VertexBuffer.Format.Float, 3, 12, 0, 0, false);
    private static final RGIVertexLayout.Attribute COLOR = new RGIVertexLayout.Attribute(
            5, 2, VertexBuffer.Type.Color, VertexBuffer.Format.UnsignedByte, 4, 16, 8, 1, true);

    @Test
    void graphicsRoundTripPreservesAllResolvedStateAndReplacesTheProgram() throws IOException {
        RGIShaderProgram oldProgram = new RGIShaderProgram() {
            @Override
            public int hashCode() {
                throw new AssertionError("A native identity cannot identify portable content");
            }
        };
        RenderState state = new RenderState();
        state.setWireframe(true);
        state.setFaceCullMode(RenderState.FaceCullMode.Front);
        state.setDepthWrite(false);
        state.setDepthTest(false);
        state.setColorWrite(false);
        state.setDepthFunc(TestFunction.Greater);
        state.setBlendMode(RenderState.BlendMode.Custom);
        state.setBlendEquation(RenderState.BlendEquation.Max);
        state.setBlendEquationAlpha(RenderState.BlendEquationAlpha.Min);
        state.setCustomBlendFactors(BlendFunc.Src_Color, BlendFunc.Dst_Color,
                BlendFunc.Src_Alpha, BlendFunc.One_Minus_Src_Alpha);
        state.setLineWidth(1.25f);
        state.setPolyOffset(3f, -0f);
        state.setPolyOffset(0f, 0f);
        state.setStencil(true, StencilOperation.Zero, StencilOperation.Replace, StencilOperation.Increment,
                StencilOperation.Invert, StencilOperation.Decrement, StencilOperation.DecrementWrap,
                TestFunction.Equal, TestFunction.NotEqual);
        state.setFrontStencilReference(42);
        state.setBackStencilReference(27);
        state.setFrontStencilMask(0xff);
        state.setBackStencilMask(-1);
        RGIGraphicsPipeline.Descriptor graphics = new RGIGraphicsPipeline.Descriptor(oldProgram,
                new RGIVertexLayout(COLOR, POSITION), state, Topology.PATCHES, 3,
                new Format[]{Format.RGBA16F, Format.RGBA8}, Format.Depth24Stencil8, 4);
        RGIPSODescriptor first = RGIPSODescriptor.graphics(SHADERS, ProgramMode.INDEXED, graphics, true, true);
        assertNull(first.graphics(null).program);
        byte[] encoded = first.encode();
        RGIPSODescriptor restored = RGIPSODescriptor.decode(encoded);
        Arrays.fill(encoded, (byte) 0);
        assertArrayEquals(first.encode(), restored.encode());
        assertEquals(first.key(), restored.key());
        assertEquals(first.shaderKey(), restored.shaderKey());
        assertEquals(ProgramMode.INDEXED, restored.mode());
        assertFalse(restored.isCompute());
        assertTrue(restored.alphaToCoverage());
        assertTrue(restored.srgbWrite());
        RGIShaderProgram handle = new RGIShaderProgram() { };
        RGIGraphicsPipeline.Descriptor replay = restored.graphics(handle);
        assertSame(handle, replay.program);
        assertTrue(state.hasSameConfiguration(replay.RGIRenderState()));
        assertEquals(RGIPipelineKey.forGraphics(SHADERS, graphics, "profile", "layout"),
                RGIPipelineKey.forGraphics(restored.shader(), replay, "profile", "layout"));
    }

    @Test
    void canonicalDeclarationsAndCachedProgramCanBeReusedAcrossVariants() throws IOException {
        RGIPSODescriptor.Program program = RGIPSODescriptor.program(SHADERS, ProgramMode.IMPORTED);
        RGIGraphicsPipeline.Descriptor graphics = graphics(new RGIVertexLayout(POSITION, COLOR), Format.RGBA8);
        RGIPSODescriptor first = RGIPSODescriptor.graphics(program, graphics, false, false);
        RGIPSODescriptor reversed = RGIPSODescriptor.graphics(new RGIShaderProgram.Descriptor(FRAGMENT, VERTEX),
                ProgramMode.IMPORTED, graphics(new RGIVertexLayout(COLOR, POSITION), Format.RGBA8), false, false);
        assertEquals(first.key(), reversed.key());
        assertArrayEquals(first.encode(), reversed.encode());
        assertSame(first.key(), first.key());
        assertSame(program, first.program());
        assertSame(program.key(), first.shaderKey());
        assertSame(program.shader(), first.shader());
        assertEquals(RGIPSODescriptor.shaderKey(SHADERS, ProgramMode.IMPORTED), first.shaderKey());
        assertNotEquals(first.key(), RGIPSODescriptor.graphics(program, graphics, true, false).key());
        assertNotEquals(first.key(), RGIPSODescriptor.graphics(program, graphics, false, true).key());
        RGIPSODescriptor indexed = RGIPSODescriptor.graphics(SHADERS, ProgramMode.INDEXED, graphics, false, false);
        assertNotEquals(first.key(), indexed.key());
        assertNotEquals(first.shaderKey(), indexed.shaderKey());
        RGIPSODescriptor empty = RGIPSODescriptor.graphics(program,
                graphics(new RGIVertexLayout(), Format.RGBA16F), false, false);
        assertNotEquals(first.key(), empty.key());
        assertSame(first.shaderKey(), empty.shaderKey());
        RGIGraphicsPipeline.Descriptor replay = RGIPSODescriptor.decode(empty.encode()).graphics(null);
        assertNull(replay.depthFormat);
        assertEquals(0, replay.vertexLayout.RGIAttributes().length);
    }

    @Test
    void computeHasVersionedIdentitiesAndNoGraphicsState() throws IOException {
        RGIPSODescriptor first = RGIPSODescriptor.compute(new RGIShaderProgram.Descriptor(COMPUTE), ProgramMode.EXPLICIT);
        RGIPSODescriptor restored = RGIPSODescriptor.decode(first.encode());
        // Independently generated with big-endian integers, UTF-8 and SHA-256.
        assertEquals("96633d260f15e1b9dca0b92b9d4f7bf8d8adad3983daa8070e67877f193e6933", restored.shaderKey());
        assertEquals("426dcbcceea7d695a10bb786c1d3134cfe279193edbeef88915f9bf7631f831f", restored.key());
        assertTrue(restored.isCompute());
        assertFalse(restored.alphaToCoverage());
        assertFalse(restored.srgbWrite());
        assertThrows(IllegalStateException.class, () -> restored.graphics(null));
        assertArrayEquals(first.encode(), restored.encode());
    }

    @Test
    void exactUnicodeAndLongSourcesArePreserved() throws IOException {
        String text = "// \ud83c\udf0d\r\n".repeat(15000) + COMPUTE.source;
        RGIShaderProgram.Stage stage = new RGIShaderProgram.Stage(ShaderType.Compute, "GLSL450", text, "#define X 1\r\n");
        RGIPSODescriptor descriptor = RGIPSODescriptor.compute(
                RGIPSODescriptor.program(new RGIShaderProgram.Descriptor(stage), ProgramMode.EXPLICIT));
        RGIShaderProgram.Stage restored = RGIPSODescriptor.decode(descriptor.encode()).shader().RGIStages()[0];
        assertEquals(stage.source, restored.source);
        assertEquals(stage.language, restored.language);
        assertEquals(stage.defines, restored.defines);
        assertNotEquals(descriptor.shaderKey(), RGIPSODescriptor.shaderKey(
                new RGIShaderProgram.Descriptor(COMPUTE), ProgramMode.EXPLICIT));
    }

    @Test
    void incompatibleStagesAndInvalidDeclarationsFailAtCapture() {
        RGIPSODescriptor.Program program = RGIPSODescriptor.program(SHADERS, ProgramMode.EXPLICIT);
        assertThrows(IllegalArgumentException.class, () -> RGIPSODescriptor.compute(program));
        assertThrows(IllegalArgumentException.class, () -> RGIPSODescriptor.graphics(
                new RGIShaderProgram.Descriptor(COMPUTE), ProgramMode.IMPORTED,
                graphics(new RGIVertexLayout()), false, false));
        for (RGIShaderProgram.Descriptor shader : new RGIShaderProgram.Descriptor[]{
                new RGIShaderProgram.Descriptor(FRAGMENT),
                new RGIShaderProgram.Descriptor(VERTEX, COMPUTE),
                new RGIShaderProgram.Descriptor(VERTEX, VERTEX),
                new RGIShaderProgram.Descriptor(new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", "\ud800", ""))}) {
            assertThrows(IllegalArgumentException.class, () -> RGIPSODescriptor.program(shader, ProgramMode.EXPLICIT));
        }
        for (RGIGraphicsPipeline.Descriptor invalid : new RGIGraphicsPipeline.Descriptor[]{
                graphics(null), graphics(new RGIVertexLayout(POSITION, POSITION)),
                graphics(new RGIVertexLayout(), Format.Depth), graphics(new RGIVertexLayout(), new Format[33])}) {
            assertThrows(IllegalArgumentException.class, () -> RGIPSODescriptor.graphics(program, invalid, false, false));
        }
    }

    @Test
    void invalidHeadersCountsTextAndBooleansFailClosed() {
        byte[] valid = RGIPSODescriptor.compute(new RGIShaderProgram.Descriptor(COMPUTE), ProgramMode.EXPLICIT).encode();
        for (int length = 0; length < valid.length; length++) {
            byte[] truncated = Arrays.copyOf(valid, length);
            assertThrows(IOException.class, () -> RGIPSODescriptor.decode(truncated));
        }
        // V1 header, mode length, stage count, shader type, language, source and defines lengths.
        for (int offset : new int[]{0, 4, 8, 12, 24, 28, 39, 50, 67}) {
            for (int bad : new int[]{-1, Integer.MAX_VALUE}) {
                byte[] bytes = ByteBuffer.wrap(valid.clone()).putInt(offset, bad).array();
                assertThrows(IOException.class, () -> RGIPSODescriptor.decode(bytes));
            }
        }
        for (int offset : new int[]{16, 32, 43, 54, valid.length - 1}) {
            byte[] bytes = valid.clone();
            bytes[offset] = (byte) 0xff;
            assertThrows(IOException.class, () -> RGIPSODescriptor.decode(bytes));
        }
        assertThrows(IOException.class, () -> RGIPSODescriptor.decode(Arrays.copyOf(valid, valid.length + 1)));
        assertThrows(IOException.class, () -> RGIPSODescriptor.decode(new byte[RGIPSODescriptor.MAX_ENCODED_BYTES + 1]));
    }

    @Test
    void malformedGraphicsFlagsAndSizesAreRejected() throws IOException {
        byte[] valid = RGIPSODescriptor.graphics(SHADERS, ProgramMode.EXPLICIT,
                graphics(new RGIVertexLayout()), false, false).encode();
        ByteArrayOutputStream shader = new ByteArrayOutputStream();
        RGIPipelineKey.writeShaders(new DataOutputStream(shader), SHADERS);
        int flags = 4 * Integer.BYTES + ProgramMode.EXPLICIT.name().length() + shader.size();
        int topology = flags + 3;
        int patchVertices = topology + Integer.BYTES + Topology.TRIANGLES.name().length();
        int samples = patchVertices + Integer.BYTES;
        int colors = samples + Integer.BYTES;
        int attributes = colors + Integer.BYTES + 1;
        for (int offset : new int[]{flags, flags + 1, flags + 2, colors + Integer.BYTES, attributes + Integer.BYTES}) {
            byte[] bytes = valid.clone();
            bytes[offset] = 2;
            assertThrows(IOException.class, () -> RGIPSODescriptor.decode(bytes));
        }
        for (int offset : new int[]{topology, patchVertices, samples, colors, attributes}) {
            byte[] bytes = ByteBuffer.wrap(valid.clone()).putInt(offset, -1).array();
            assertThrows(IOException.class, () -> RGIPSODescriptor.decode(bytes));
        }
        for (int offset : new int[]{colors, attributes}) {
            byte[] bytes = ByteBuffer.wrap(valid.clone()).putInt(offset, Integer.MAX_VALUE).array();
            assertThrows(IOException.class, () -> RGIPSODescriptor.decode(bytes));
        }
    }

    private static RGIGraphicsPipeline.Descriptor graphics(RGIVertexLayout layout, Format... colors) {
        return new RGIGraphicsPipeline.Descriptor(null, layout, new RenderState(),
                Topology.TRIANGLES, 0, colors, null, 1);
    }
}
