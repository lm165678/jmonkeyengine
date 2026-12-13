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
package com.jme3.renderer.opengl;

import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Matrix4f;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RendererException;
import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.renderer.rgi.RGICommandContext;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIGraphicsPipeline;
import com.jme3.renderer.rgi.RGIIndexType;
import com.jme3.renderer.rgi.RGIRenderTarget;
import com.jme3.renderer.rgi.RGIShaderBindings;
import com.jme3.renderer.rgi.RGIShaderProgram;
import com.jme3.renderer.rgi.RGIVertexInput;
import com.jme3.renderer.rgi.RGIVertexLayout;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.shader.VarType;
import com.jme3.texture.Image;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.IntBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises public resource contracts with recording GL, without a native context. */
class RGIExplicitResourceValidationTest {
    private Recording recording;
    private GLRenderer renderer;
    private OpenGLDrv device;
    private RGICommandContext context;

    @BeforeEach
    void initialize() {
        recording = new Recording();
        renderer = new GLRenderer(recording.proxy(GL4.class), recording.proxy(GLExt.class),
                recording.proxy(GLFbo.class));
        renderer.initialize();
        renderer.getCaps().add(Caps.OpenGL43);
        renderer.getCaps().add(Caps.IntegerIndexBuffer);
        renderer.getCaps().add(Caps.MeshInstancing);
        device = (OpenGLDrv) renderer.getRGI();
        context = device.RGIGetCommandContext();
    }

    @AfterEach
    void cleanup() {
        renderer.cleanup();
    }

    @Test
    void matchingDescriptionsReachAnIndexedNativeDraw() {
        DrawResources resources = new DrawResources();
        resources.begin(resources.pipeline, resources.input);
        context.RGISetShaderBindings(device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(
                resources.program, new RGIShaderBindings.Value("u_Intensity", VarType.Float, 0.75f))));
        context.RGIDrawIndexedPrimitive(0, 3, 0, 1, 7, 3);
        assertEquals(1, recording.drawCalls);
        assertTrue(recording.lastDrawProgram > 0);
        assertTrue(recording.livePrograms.contains(recording.lastDrawProgram));
        assertEquals(0.75f, recording.lastUniformFloat);
        assertEquals(7, recording.lastUniformInt, "First-instance parameter must name a declared shader uniform");
        device.RGIEndResourcePass();
    }

    @Test
    void retainedDependenciesSurviveDestructionUntilThePassFinishes() {
        DrawResources resources = new DrawResources();
        com.jme3.renderer.rgi.RGIResourceRetention retention = device.RGIGetResourceRetention();
        retention.retain(resources.pipeline);
        retention.retain(resources.bindings);
        retention.retain(resources.input);
        device.RGIDestroyResource(resources.program);
        device.RGIDestroyResource(resources.vertex);
        device.RGIDestroyResource(resources.index);
        assertThrows(IllegalArgumentException.class, () -> retention.retain(resources.pipeline));

        resources.begin(resources.pipeline, resources.input);
        context.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
        assertEquals(1, recording.drawCalls);
        int program = recording.lastDrawProgram;
        retention.release(resources.pipeline);
        retention.release(resources.bindings);
        retention.release(resources.input);
        assertTrue(recording.livePrograms.contains(program), "Release must defer destruction inside a pass");
        device.RGIEndResourcePass();
        assertFalse(recording.livePrograms.contains(program));
        assertThrows(IllegalArgumentException.class, () -> retention.retain(resources.bindings));
        assertThrows(IllegalArgumentException.class, () -> retention.retain(resources.input));
    }

    @Test
    void closeAndCleanupRejectRetainedCommandsBeforeChangingResourceState() {
        DrawResources resources = new DrawResources();
        com.jme3.renderer.rgi.RGIResourceRetention retention = device.RGIGetResourceRetention();
        retention.retain(resources.pipeline);
        assertThrows(IllegalStateException.class, device::RGICloseResourceCommands);
        assertThrows(IllegalStateException.class, device::RGICleanup);
        resources.begin(resources.pipeline, resources.input);
        context.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
        device.RGIEndResourcePass();
        assertEquals(1, recording.drawCalls);
        retention.release(resources.pipeline);
        device.RGICloseResourceCommands();
        assertTrue(recording.livePrograms.isEmpty());
    }

    @Test
    void cpuOnlyContextLossFreezesOldDrawsAndCommandsUntilProducerCancellation() throws Exception {
        DrawResources resources = new DrawResources();
        RGICommandList tracked = recordedDraw(resources);
        RGICommandList ordinary = recordedDraw(resources);
        RGICommandList cancelled = recordedDraw(resources);
        java.lang.reflect.Field field = OpenGLDrv.class.getDeclaredField("resourceCommands");
        field.setAccessible(true);
        OpenGLResourceCommands oldCommands = (OpenGLResourceCommands) field.get(device);
        OpenGLResourceCommands separateCommands = new OpenGLResourceCommands(device);
        Shader importedShader = new Shader();
        RGIGraphicsPipeline imported = device.RGILegacyPipeline(importedShader, RenderState.DEFAULT,
                com.jme3.scene.Mesh.Mode.Triangles, 0, null);
        resources.begin(resources.pipeline, resources.input);
        int calls = recording.nativeCalls;
        try {
            assertThrows(IllegalStateException.class, device::RGIResetGLObjects);
            assertEquals(calls, recording.nativeCalls, "A retained lost generation must not issue GL calls");
            assertThrows(IllegalStateException.class, () -> tracked.tryExecuteTrackedResources(device));
            assertEquals(RGICommandList.State.SEALED, tracked.getState());
            assertThrows(IllegalArgumentException.class, () -> ordinary.executeResources(device));
            assertEquals(RGICommandList.State.FAILED, ordinary.getState());
            assertThrows(IllegalArgumentException.class, () -> context.RGISetGraphicsPipeline(imported));
            assertThrows(IllegalArgumentException.class, () -> context.RGISetShaderBindings(resources.bindings));
            assertThrows(IllegalArgumentException.class, () -> context.RGISetVertexInput(resources.input));
            assertThrows(IllegalStateException.class, () -> context.RGIDrawPrimitive(0, 3, 1));
            assertThrows(IllegalStateException.class, () -> device.RGICreateBufferResource(
                    new RGIBuffer.Descriptor(16, RGIBuffer.Descriptor.Usage.VERTEX), null));
            assertFalse(oldCommands.RGISupportsResourceCommands());
            assertThrows(IllegalStateException.class, () -> oldCommands.RGICreateBufferResource(
                    new RGIBuffer.Descriptor(16, RGIBuffer.Descriptor.Usage.VERTEX), null));
            assertThrows(IllegalStateException.class, oldCommands::RGICloseResourceCommands);
            assertFalse(separateCommands.RGISupportsResourceCommands());
            assertThrows(IllegalStateException.class, () -> separateCommands.RGICreateBufferResource(
                    new RGIBuffer.Descriptor(16, RGIBuffer.Descriptor.Usage.VERTEX), null));
            assertEquals(calls, recording.nativeCalls);

            java.util.concurrent.FutureTask<Void> discard = new java.util.concurrent.FutureTask<>(() -> {
                tracked.discard();
                ordinary.discard();
                cancelled.discard();
                return null;
            });
            Thread producer = new Thread(discard, "Discard lost CPU draw lists");
            producer.start();
            discard.get(5, java.util.concurrent.TimeUnit.SECONDS);
            producer.join(5000);
            assertFalse(producer.isAlive());
            assertEquals(calls, recording.nativeCalls, "Producer cancellation must not touch stale native names");
        } finally {
            tracked.discard();
            ordinary.discard();
            cancelled.discard();
            device.RGIResetGLObjects();
        }
        assertThrows(IllegalArgumentException.class, () -> context.RGISetGraphicsPipeline(imported));
        assertThrows(IllegalStateException.class, oldCommands::RGICloseResourceCommands);
        assertThrows(IllegalStateException.class, separateCommands::RGICloseResourceCommands);
        DrawResources fresh = new DrawResources();
        fresh.begin(fresh.pipeline, fresh.input);
        context.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
        device.RGIEndResourcePass();
        assertEquals(1, recording.drawCalls);
    }

    private RGICommandList recordedDraw(DrawResources resources) {
        RGICommandList list = new RGICommandList(device.RGIGetResourceRetention());
        list.begin();
        list.RGISetGraphicsPipeline(resources.pipeline);
        list.RGISetShaderBindings(resources.bindings);
        list.RGISetVertexInput(resources.input);
        list.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
        list.seal();
        return list;
    }

    @Test
    void producerReleaseDefersNativeDeletionToTheOwner() throws Exception {
        RGIShaderProgram program = createProgram();
        com.jme3.renderer.rgi.RGIResourceRetention retention = device.RGIGetResourceRetention();
        retention.retain(program);
        retention.retain(program);
        device.RGIDestroyResource(program);
        java.util.concurrent.FutureTask<Void> release = new java.util.concurrent.FutureTask<>(() -> {
            retention.release(program);
            retention.release(program);
            return null;
        });
        Thread producer = new Thread(release, "RGI retention producer");
        producer.start();
        release.get(5, java.util.concurrent.TimeUnit.SECONDS);
        producer.join();
        assertFalse(recording.livePrograms.isEmpty());
        device.RGIPostFrame();
        assertTrue(recording.livePrograms.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> retention.retain(program));
    }

    @Test
    void legacyImportsCannotAcquireRecordedOwnership() {
        Shader legacy = new Shader();
        com.jme3.renderer.rgi.RGIResource imported = device.RGILegacyShaderBindings(legacy);
        assertThrows(IllegalArgumentException.class, () -> device.RGIGetResourceRetention().retain(imported));
    }

    @Test
    void retainedVertexInputRejectsBufferUpdatesUntilItsLastRelease() {
        DrawResources resources = new DrawResources();
        com.jme3.renderer.rgi.RGIResourceRetention retention = device.RGIGetResourceRetention();
        java.nio.ByteBuffer data = com.jme3.util.BufferUtils.createByteBuffer(4);
        retention.retain(resources.input);
        retention.retain(resources.input);
        assertThrows(IllegalStateException.class, () -> device.RGIUpdateBufferResource(resources.vertex, 0, data));
        assertThrows(IllegalStateException.class, () -> device.RGIUpdateBufferResource(resources.index, 0, data));
        assertEquals(0, recording.bufferUploads);
        retention.release(resources.input);
        assertThrows(IllegalStateException.class, () -> device.RGIUpdateBufferResource(resources.vertex, 0, data));
        retention.release(resources.input);
        device.RGIUpdateBufferResource(resources.vertex, 0, data);
        assertEquals(1, recording.bufferUploads);
        retention.retain(resources.input);
        device.RGIDestroyResource(resources.vertex);
        assertThrows(IllegalArgumentException.class, () -> device.RGIUpdateBufferResource(resources.vertex, 0, data));
        retention.release(resources.input);
    }

    @Test
    void failedSubmissionWaitCanBeRetriedByPostFrameOrClose() {
        RGIBuffer buffer = device.RGICreateBufferResource(
                new RGIBuffer.Descriptor(16, RGIBuffer.Descriptor.Usage.VERTEX), null);
        recording.failWait = true;
        assertThrows(IllegalStateException.class, () -> device.RGIDestroyResource(buffer));
        assertEquals(1, recording.liveBuffers.size());
        assertThrows(IllegalArgumentException.class, () -> device.RGIGetResourceRetention().retain(buffer));
        recording.failWait = false;
        device.RGIPostFrame();
        assertTrue(recording.liveBuffers.isEmpty());

        device.RGICreateBufferResource(new RGIBuffer.Descriptor(16, RGIBuffer.Descriptor.Usage.VERTEX), null);
        recording.failWait = true;
        assertThrows(IllegalStateException.class, device::RGICloseResourceCommands);
        assertEquals(1, recording.liveBuffers.size());
        recording.failWait = false;
        device.RGICloseResourceCommands();
        assertTrue(recording.liveBuffers.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3})
    void failedLifetimeRegistrationRollsBackNativeAllocation(int kind) throws Exception {
        java.lang.reflect.Field field = OpenGLDrv.class.getDeclaredField("resourceRetention");
        field.setAccessible(true);
        Object previous = field.get(device);
        field.set(device, new OpenGLResourceRetention(new Thread("Wrong resource owner"), ignored -> { }));
        try {
            assertThrows(IllegalStateException.class, () -> {
                switch (kind) {
                    case 0:
                        device.RGICreateBufferResource(
                                new RGIBuffer.Descriptor(16, RGIBuffer.Descriptor.Usage.VERTEX), null);
                        break;
                    case 1:
                        device.RGICreateTextureResource(new com.jme3.renderer.rgi.RGITexture.Descriptor(1, 1),
                                com.jme3.util.BufferUtils.createByteBuffer(4));
                        break;
                    case 2:
                        device.RGICreatePipelineResource(new com.jme3.renderer.rgi.RGIPipeline.Descriptor(
                                "layout(location=0) in vec2 position; void main(){gl_Position=vec4(position,0,1);}",
                                "layout(location=0) out vec4 color; void main(){color=vec4(1);}", 8,
                                new com.jme3.renderer.rgi.RGIPipeline.Attribute(0, 2, 0)));
                        break;
                    default:
                        createProgram();
                        break;
                }
            });
        } finally {
            field.set(device, previous);
        }
        assertTrue(recording.liveBuffers.isEmpty());
        assertTrue(recording.framebuffer.liveTextures.isEmpty());
        assertTrue(recording.livePrograms.isEmpty());
        assertTrue(recording.liveShaders.isEmpty());
        device.RGICloseResourceCommands();
    }

    @Test
    void explicitBindingsCaptureMutableInputsAndRestoreEarlierDrawValues() {
        DrawResources resources = new DrawResources();
        RGIShaderProgram program = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430",
                        "layout(location=0) in vec2 inPosition; uniform mat4 u_Transform;"
                        + " void main() { gl_Position=u_Transform*vec4(inPosition,0,1); }", ""),
                new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430",
                        "uniform vec4 u_Tint; uniform float u_Weights[2];"
                        + " layout(location=0) out vec4 color;"
                        + " void main() { color=u_Tint*u_Weights[0]+u_Weights[1]; }", "")));
        ColorRGBA tint = new ColorRGBA(0.1f, 0.2f, 0.3f, 0.4f);
        Matrix4f transform = new Matrix4f();
        transform.set(0, 3, 5);
        FloatBuffer weights = FloatBuffer.wrap(new float[]{-1, 0.25f, 0.75f, -1});
        weights.position(1);
        weights.limit(3);
        RGIShaderBindings.Value tintValue = new RGIShaderBindings.Value("u_Tint", VarType.Vector4, tint);
        RGIShaderBindings.Descriptor descriptor = new RGIShaderBindings.Descriptor(program, tintValue,
                new RGIShaderBindings.Value("u_Transform", VarType.Matrix4, transform),
                new RGIShaderBindings.Value("u_Weights", VarType.FloatArray, weights));
        RGIShaderBindings captured = device.RGICreateShaderBindings(descriptor);
        tint.set(1, 0, 0, 1);
        ((ColorRGBA) tintValue.value).set(1, 1, 1, 1);
        ((ColorRGBA) descriptor.RGIValues()[0].value).set(0, 0, 0, 0);
        transform.set(0, 3, 99);
        weights.put(1, 99);
        weights.clear();

        RGIShaderBindings changed = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(program,
                new RGIShaderBindings.Value("u_Tint", VarType.Vector4, tint),
                new RGIShaderBindings.Value("u_Transform", VarType.Matrix4, transform),
                new RGIShaderBindings.Value("u_Weights", VarType.FloatArray, new float[]{0.5f, 0.5f})));
        resources.begin(pipeline(program, Image.Format.RGBA8, null, 1), resources.input);
        context.RGISetShaderBindings(captured);
        context.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
        assertArrayEquals(new float[]{0.1f, 0.2f, 0.3f, 0.4f}, recording.lastUniformVector4);
        assertArrayEquals(new float[]{0.25f, 0.75f}, recording.lastUniformFloatArray);
        assertEquals(5, recording.lastUniformMatrix4[12]);

        context.RGISetShaderBindings(changed);
        context.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
        assertArrayEquals(new float[]{1, 0, 0, 1}, recording.lastUniformVector4);
        assertArrayEquals(new float[]{0.5f, 0.5f}, recording.lastUniformFloatArray);
        assertEquals(99, recording.lastUniformMatrix4[12]);

        context.RGISetShaderBindings(captured);
        context.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
        assertArrayEquals(new float[]{0.1f, 0.2f, 0.3f, 0.4f}, recording.lastUniformVector4);
        assertArrayEquals(new float[]{0.25f, 0.75f}, recording.lastUniformFloatArray);
        assertEquals(5, recording.lastUniformMatrix4[12]);
        assertEquals(3, recording.drawCalls);
        device.RGIEndResourcePass();
    }

    @Test
    void closeReleasesOwnedProgramsAndInvalidatesBoundAndUnboundHandles() {
        DrawResources resources = new DrawResources();
        RGIShaderProgram unboundProgram = createProgram();
        RGIGraphicsPipeline unboundPipeline = pipeline(unboundProgram, Image.Format.RGBA8, null, 1);
        RGIShaderBindings unboundBindings = device.RGICreateShaderBindings(
                new RGIShaderBindings.Descriptor(unboundProgram));
        RGIVertexInput unboundInput = resources.input(resources.vertex, resources.index, 0,
                VertexBuffer.Type.Position, 2, 8);
        resources.begin(resources.pipeline, resources.input);
        context.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
        device.RGIEndResourcePass();

        device.RGICloseResourceCommands();

        assertTrue(recording.livePrograms.isEmpty(), "Close must release even unbound owned programs");
        assertTrue(recording.liveShaders.isEmpty(), "Close must release owned shader stages");
        assertEquals(0, recording.program, "Deleting a bound GL program must unbind it");
        assertEquals(recording.createdPrograms, recording.deletedPrograms);
        assertEquals(recording.createdShaders, recording.deletedShaders);
        assertRejected(() -> context.RGISetGraphicsPipeline(resources.pipeline));
        assertRejected(() -> context.RGISetGraphicsPipeline(unboundPipeline));
        assertRejected(() -> context.RGISetShaderBindings(resources.bindings));
        assertRejected(() -> context.RGISetShaderBindings(unboundBindings));
        assertRejected(() -> context.RGISetVertexInput(resources.input));
        assertRejected(() -> context.RGISetVertexInput(unboundInput));
        assertRejected(() -> device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(unboundProgram)));
        assertEquals(1, recording.drawCalls);
    }

    @Test
    void closingNeutralResourcesPreservesTheLegacyShaderProgram() {
        Shader legacy = new Shader();
        legacy.addSource(ShaderType.Vertex, "legacy.vert",
                "void main() { gl_Position=vec4(0); }", "", "GLSL430");
        legacy.addSource(ShaderType.Fragment, "legacy.frag",
                "layout(location=0) out vec4 color; void main() { color=vec4(1); }", "", "GLSL430");
        renderer.setShader(legacy);
        int legacyProgram = legacy.getId();
        createProgram();

        device.RGICloseResourceCommands();

        assertEquals(Set.of(legacyProgram), recording.livePrograms);
        assertFalse(recording.deletedPrograms.contains(legacyProgram));
        renderer.setShader(legacy);
        assertEquals(legacyProgram, recording.program);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedCompilationOrLinkingReleasesEveryAllocatedNativeName(boolean failLink) {
        recording.failLink = failLink;
        recording.failCompileOrdinal = failLink ? -1 : 2;

        assertThrows(RendererException.class, this::createProgram);

        assertEquals(1, recording.createdPrograms.size());
        assertEquals(2, recording.createdShaders.size());
        assertEquals(recording.createdPrograms, recording.deletedPrograms);
        assertEquals(recording.createdShaders, recording.deletedShaders);
        assertTrue(recording.livePrograms.isEmpty());
        assertTrue(recording.liveShaders.isEmpty());
        assertEquals(0, recording.drawCalls);
    }

    enum InputMismatch {
        COMPONENTS, STRIDE, SEMANTIC
    }

    @ParameterizedTest
    @EnumSource(InputMismatch.class)
    void inputMismatchIsRejectedBeforeAnyNativeDraw(InputMismatch mismatch) {
        DrawResources resources = new DrawResources();
        assertRejected(() -> {
            VertexBuffer.Type semantic = mismatch == InputMismatch.SEMANTIC
                    ? VertexBuffer.Type.TexCoord : VertexBuffer.Type.Position;
            int components = mismatch == InputMismatch.COMPONENTS ? 3 : 2;
            int stride = mismatch == InputMismatch.STRIDE || components == 3 ? 12 : 8;
            RGIVertexInput invalid = resources.input(resources.vertex, resources.index, 0,
                    semantic, components, stride);
            resources.begin(resources.pipeline, invalid);
            context.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
        });
        assertEquals(0, recording.drawCalls);
    }

    enum TargetMismatch {
        COLOR_FORMAT, DEPTH_FORMAT, SAMPLES
    }

    @ParameterizedTest
    @EnumSource(TargetMismatch.class)
    void renderTargetMismatchIsRejectedBeforeAnyNativeDraw(TargetMismatch mismatch) {
        DrawResources resources = new DrawResources();
        assertRejected(() -> {
            RGIGraphicsPipeline invalid = pipeline(resources.program,
                    mismatch == TargetMismatch.COLOR_FORMAT ? Image.Format.RGB8 : Image.Format.RGBA8,
                    mismatch == TargetMismatch.DEPTH_FORMAT ? Image.Format.Depth : null,
                    mismatch == TargetMismatch.SAMPLES ? 2 : 1);
            resources.begin(invalid, resources.input);
            context.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
        });
        assertEquals(0, recording.drawCalls);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void vertexAndIndexBufferUsagesCannotBeSwapped(boolean invalidVertex) {
        DrawResources resources = new DrawResources();
        RGIBuffer wrong = device.RGICreateBufferResource(new RGIBuffer.Descriptor(24,
                invalidVertex ? RGIBuffer.Descriptor.Usage.INDEX : RGIBuffer.Descriptor.Usage.VERTEX), null);
        assertRejected(() -> {
            RGIVertexInput invalid = resources.input(invalidVertex ? wrong : resources.vertex,
                    invalidVertex ? resources.index : wrong, 0, VertexBuffer.Type.Position, 2, 8);
            resources.begin(resources.pipeline, invalid);
            context.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
        });
        assertEquals(0, recording.drawCalls);
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 6, 8})
    void misalignedOrOutsideIndexBindingIsRejected(long byteOffset) {
        DrawResources resources = new DrawResources();
        assertRejected(() -> {
            RGIVertexInput invalid = resources.input(resources.vertex, resources.index, byteOffset,
                    VertexBuffer.Type.Position, 2, 8);
            resources.begin(resources.pipeline, invalid);
            context.RGIDrawIndexedPrimitive(0, 1, 0, 1, 0, 3);
        });
        assertEquals(0, recording.drawCalls);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 2})
    void indexRangeIncludesBindingOffsetAndRejectsOverflow(long byteOffset) {
        DrawResources resources = new DrawResources();
        RGIVertexInput input = resources.input(resources.vertex, resources.index, byteOffset,
                VertexBuffer.Type.Position, 2, 8);
        resources.begin(resources.pipeline, input);
        assertThrows(IllegalArgumentException.class,
                () -> context.RGIDrawIndexedPrimitive(byteOffset == 0 ? 2 : 0, 3, 0, 1, 0, 3));
        assertThrows(IllegalArgumentException.class,
                () -> context.RGIDrawIndexedPrimitive(Integer.MAX_VALUE, Integer.MAX_VALUE, 0, 1, 0, 3));
        assertEquals(0, recording.drawCalls);
    }

    @Test
    void invalidatedComputeCannotDispatchThePreviouslyBoundProgram() {
        RGIShaderProgram program = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Compute, "GLSL430",
                        "layout(local_size_x=1) in; void main() {}", "")));
        RGIShaderBindings bindings = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(program));
        context.RGISetShaderBindings(bindings);
        context.RGIDispatch(1, 1, 1);
        assertEquals(1, recording.dispatchCalls);

        renderer.invalidateState();

        assertThrows(IllegalStateException.class, () -> context.RGIDispatch(1, 1, 1));
        assertEquals(1, recording.dispatchCalls, "A stale native program must not bypass cleared pending bindings");
        context.RGISetShaderBindings(bindings);
        context.RGIDispatch(1, 1, 1);
        assertEquals(2, recording.dispatchCalls);
        renderer.invalidateState();
        device.RGICloseResourceCommands();
        assertEquals(0, recording.program, "Close must unbind owned programs even after cache invalidation");
        assertTrue(recording.livePrograms.isEmpty());
    }

    @Test
    void negativeRangesFailBeforeMissingStateAndZeroRangesIssueNoNativeDraw() {
        assertThrows(IllegalArgumentException.class, () -> context.RGIDrawPrimitive(-1, 3, 1));
        assertThrows(IllegalArgumentException.class, () -> context.RGIDrawPrimitive(0, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> context.RGIDrawPrimitive(0, 3, -1));
        assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedPrimitive(-1, 3, 0, 1, 0, 3));
        assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedPrimitive(0, -1, 0, 1, 0, 3));
        assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedPrimitive(0, 3, 0, -1, 0, 3));
        assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedPrimitive(0, 3, 0, 1, -1, 3));
        assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, -1));
        context.RGIDrawPrimitive(0, 0, 1);
        context.RGIDrawIndexedPrimitive(0, 3, 0, 0, 0, 3);
        assertEquals(0, recording.drawCalls);
    }

    private static void assertRejected(Executable operation) {
        RuntimeException failure = assertThrows(RuntimeException.class, operation);
        assertTrue(failure instanceof IllegalArgumentException || failure instanceof IllegalStateException
                || failure instanceof UnsupportedOperationException, "Unexpected failure: " + failure);
    }

    private RGIShaderProgram createProgram() {
        return device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430",
                        "layout(location=0) in vec2 inPosition; void main() {"
                        + " gl_Position=vec4(inPosition.x + float(RGI_INSTANCE_INDEX),inPosition.y,0,1); }", ""),
                new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430",
                        "uniform float u_Intensity; layout(location=0) out vec4 color;"
                        + " void main() { color=vec4(u_Intensity); }", "")));
    }

    private RGIGraphicsPipeline pipeline(RGIShaderProgram program, Image.Format color,
            Image.Format depth, int samples) {
        RenderState state = new RenderState();
        state.setDepthTest(false);
        state.setDepthWrite(false);
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        RGIVertexLayout layout = new RGIVertexLayout(new RGIVertexLayout.Attribute(
                0, 0, VertexBuffer.Type.Position, VertexBuffer.Format.Float, 2, 8, 0, 0, false));
        return device.RGICreateGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(
                program, layout, state, RGIGraphicsPipeline.Topology.TRIANGLES, 0,
                new Image.Format[]{color}, depth, samples));
    }

    private final class DrawResources {
        final RGIBuffer vertex = device.RGICreateBufferResource(
                new RGIBuffer.Descriptor(36, RGIBuffer.Descriptor.Usage.VERTEX), null);
        final RGIBuffer index = device.RGICreateBufferResource(
                new RGIBuffer.Descriptor(6, RGIBuffer.Descriptor.Usage.INDEX), null);
        final RGIShaderProgram program = createProgram();
        final RGIGraphicsPipeline pipeline = pipeline(program, Image.Format.RGBA8, null, 1);
        final RGIShaderBindings bindings = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(program));
        final RGIVertexInput input = input(vertex, index, 0, VertexBuffer.Type.Position, 2, 8);
        final RGIRenderTarget target = device.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(8, 8));

        RGIVertexInput input(RGIBuffer vertices, RGIBuffer indices, long indexOffset,
                VertexBuffer.Type semantic, int components, int stride) {
            return device.RGICreateVertexInput(new RGIVertexInput.Descriptor(indices, RGIIndexType.UINT16,
                    indexOffset, new RGIVertexInput.Attribute(vertices, semantic, VertexBuffer.Format.Float,
                            components, stride, 0, 0, false)));
        }

        void begin(RGIGraphicsPipeline pipeline, RGIVertexInput input) {
            device.RGIBeginResourcePass(target, 0, 0, 0, 1);
            context.RGISetGraphicsPipeline(pipeline);
            context.RGISetShaderBindings(bindings);
            context.RGISetVertexInput(input);
        }
    }

    private static final class Recording implements InvocationHandler {
        int nativeCalls;
        private static final Pattern UNIFORM = Pattern.compile("\\buniform\\s+\\w+\\s+(\\w+)(?:\\[[0-9]+\\])?\\s*;");
        private final FrameBufferTestSupport.RecordingGL framebuffer = new FrameBufferTestSupport.RecordingGL(0);
        private final Map<Integer, Set<String>> shaderUniforms = new HashMap<>();
        private final Map<Integer, Set<String>> programUniforms = new HashMap<>();
        final Set<Integer> livePrograms = new HashSet<>();
        final Set<Integer> liveShaders = new HashSet<>();
        final Set<Integer> createdPrograms = new HashSet<>();
        final Set<Integer> deletedPrograms = new HashSet<>();
        final Set<Integer> createdShaders = new HashSet<>();
        final Set<Integer> deletedShaders = new HashSet<>();
        final Set<Integer> liveBuffers = new HashSet<>();
        final List<Integer> compiled = new ArrayList<>();
        int nextId = 1000;
        int program;
        int lastDrawProgram;
        int drawCalls;
        int dispatchCalls;
        int bufferUploads;
        float lastUniformFloat;
        float[] lastUniformVector4;
        float[] lastUniformMatrix4;
        float[] lastUniformFloatArray;
        int lastUniformInt;
        int failCompileOrdinal = -1;
        boolean failLink;
        boolean failWait;

        <T> T proxy(Class<T> type) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, this));
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            nativeCalls++;
            String name = method.getName();
            switch (name) {
                case "glCreateProgram":
                    int createdProgram = nextId++;
                    livePrograms.add(createdProgram);
                    createdPrograms.add(createdProgram);
                    return createdProgram;
                case "glCreateShader":
                    int createdShader = nextId++;
                    liveShaders.add(createdShader);
                    createdShaders.add(createdShader);
                    return createdShader;
                case "glCompileShader":
                    compiled.add((Integer) args[0]);
                    return null;
                case "glShaderSource":
                    Set<String> names = new HashSet<>();
                    for (String source : (String[]) args[1]) {
                        Matcher uniforms = UNIFORM.matcher(source);
                        while (uniforms.find()) {
                            names.add(uniforms.group(1));
                        }
                    }
                    shaderUniforms.put((Integer) args[0], names);
                    return null;
                case "glAttachShader":
                    programUniforms.computeIfAbsent((Integer) args[0], ignored -> new HashSet<>())
                            .addAll(shaderUniforms.get((Integer) args[1]));
                    return null;
                case "glGetShader":
                    boolean failedCompile = failCompileOrdinal > 0 && compiled.size() == failCompileOrdinal;
                    ((IntBuffer) args[2]).put(0,
                            (Integer) args[1] == GL.GL_COMPILE_STATUS && !failedCompile ? GL.GL_TRUE : 0);
                    return null;
                case "glGetProgram":
                    ((IntBuffer) args[2]).put(0,
                            (Integer) args[1] == GL.GL_LINK_STATUS && !failLink ? GL.GL_TRUE : 0);
                    return null;
                case "glGetProgramInterface":
                    // These public-resource fixtures declare no UBO/SSBO blocks.
                    ((IntBuffer) args[3]).put(0, 0);
                    return null;
                case "glDeleteProgram":
                    assertTrue(livePrograms.remove((Integer) args[0]), "Program deleted more than once");
                    deletedPrograms.add((Integer) args[0]);
                    return null;
                case "glDeleteShader":
                    assertTrue(liveShaders.remove((Integer) args[0]), "Shader stage deleted more than once");
                    deletedShaders.add((Integer) args[0]);
                    return null;
                case "glUseProgram":
                    program = (Integer) args[0];
                    return null;
                case "glGetInteger":
                    if ((Integer) args[0] == 0x8B8D) { // GL_CURRENT_PROGRAM
                        ((IntBuffer) args[1]).put(0, program);
                        return null;
                    }
                    return framebuffer.invoke(proxy, method, args);
                case "glGenBuffers":
                    int buffer = nextId++;
                    liveBuffers.add(buffer);
                    ((IntBuffer) args[0]).put(0, buffer);
                    return null;
                case "glDeleteBuffers":
                    assertTrue(liveBuffers.remove(((IntBuffer) args[0]).get(0)), "Buffer deleted more than once");
                    return null;
                case "glBufferSubData":
                    bufferUploads++;
                    return null;
                case "glGenVertexArrays":
                    ((IntBuffer) args[0]).put(0, nextId++);
                    return null;
                case "glGetAttribLocation":
                    return "inPosition".equals(args[1]) ? 0 : "inTexCoord".equals(args[1]) ? 1 : -1;
                case "glGetUniformLocation":
                    return programUniforms.getOrDefault((Integer) args[0], Set.of()).contains(args[1]) ? 2 : -1;
                case "glUniform1f":
                    lastUniformFloat = (Float) args[1];
                    return null;
                case "glUniform4f":
                    lastUniformVector4 = new float[]{(Float) args[1], (Float) args[2],
                            (Float) args[3], (Float) args[4]};
                    return null;
                case "glUniformMatrix4":
                    lastUniformMatrix4 = copyFloats((FloatBuffer) args[2]);
                    return null;
                case "glUniform1":
                    if (args[1] instanceof FloatBuffer) {
                        lastUniformFloatArray = copyFloats((FloatBuffer) args[1]);
                    }
                    return null;
                case "glUniform1i":
                    lastUniformInt = (Integer) args[1];
                    return null;
                case "glFenceSync":
                    return new GLFence(nextId++, null);
                case "glClientWaitSync":
                    return failWait ? GL4.GL_WAIT_FAILED : GL4.GL_ALREADY_SIGNALED;
                case "glDispatchCompute":
                    dispatchCalls++;
                    return null;
                default:
                    if (name.startsWith("glDraw") || name.startsWith("glMultiDraw")) {
                        if (!name.equals("glDrawBuffer") && !name.equals("glDrawBuffers")) {
                            drawCalls++;
                            lastDrawProgram = program;
                            return null;
                        }
                    }
                    return framebuffer.invoke(proxy, method, args);
            }
        }

        private static float[] copyFloats(FloatBuffer values) {
            float[] result = new float[values.remaining()];
            values.duplicate().get(result);
            return result;
        }
    }
}
