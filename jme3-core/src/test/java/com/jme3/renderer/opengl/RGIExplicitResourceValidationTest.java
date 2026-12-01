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
import com.jme3.renderer.Caps;
import com.jme3.renderer.RendererException;
import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.renderer.rgi.RGICommandContext;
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
        private static final Pattern UNIFORM = Pattern.compile("\\buniform\\s+\\w+\\s+(\\w+)\\s*;");
        private final FrameBufferTestSupport.RecordingGL framebuffer = new FrameBufferTestSupport.RecordingGL(0);
        private final Map<Integer, Set<String>> shaderUniforms = new HashMap<>();
        private final Map<Integer, Set<String>> programUniforms = new HashMap<>();
        final Set<Integer> livePrograms = new HashSet<>();
        final Set<Integer> liveShaders = new HashSet<>();
        final Set<Integer> createdPrograms = new HashSet<>();
        final Set<Integer> deletedPrograms = new HashSet<>();
        final Set<Integer> createdShaders = new HashSet<>();
        final Set<Integer> deletedShaders = new HashSet<>();
        final List<Integer> compiled = new ArrayList<>();
        int nextId = 1000;
        int program;
        int lastDrawProgram;
        int drawCalls;
        int dispatchCalls;
        float lastUniformFloat;
        int lastUniformInt;
        int failCompileOrdinal = -1;
        boolean failLink;

        <T> T proxy(Class<T> type) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, this));
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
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
                case "glUniform1i":
                    lastUniformInt = (Integer) args[1];
                    return null;
                case "glFenceSync":
                    return new GLFence(nextId++, null);
                case "glClientWaitSync":
                    return GL4.GL_ALREADY_SIGNALED;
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
    }
}
