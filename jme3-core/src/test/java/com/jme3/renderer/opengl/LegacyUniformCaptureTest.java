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
import com.jme3.math.Matrix3f;
import com.jme3.math.Matrix4f;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RendererException;
import com.jme3.renderer.rgi.RGIGraphicsPipeline;
import com.jme3.renderer.rgi.RGIResourceRetention;
import com.jme3.renderer.rgi.RGIShaderBindings;
import com.jme3.renderer.rgi.RGIVertexInput;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.Shader.ShaderSource;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.shader.Uniform;
import com.jme3.shader.VarType;
import com.jme3.util.BufferUtils;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises mirror ownership and native calls without creating a graphics context. */
class LegacyUniformCaptureTest {
    private Recording recording;
    private GLRenderer renderer;
    private OpenGLDrv driver;
    private VertexBuffer[] attributes;
    private RGIVertexInput input;

    @BeforeEach
    void initialize() {
        recording = new Recording();
        renderer = new GLRenderer(recording.proxy(GL4.class), recording.proxy(GLExt.class),
                recording.proxy(GLFbo.class));
        renderer.initialize();
        renderer.getCaps().add(Caps.OpenGL43);
        driver = (OpenGLDrv) renderer.getRGI();
        VertexBuffer position = new VertexBuffer(VertexBuffer.Type.Position);
        position.setupData(VertexBuffer.Usage.Static, 3, VertexBuffer.Format.Float,
                BufferUtils.createFloatBuffer(new float[]{-1, -1, 0, 1, -1, 0, 0, 1, 0}));
        attributes = new VertexBuffer[]{position};
        input = driver.RGILegacyVertexInput(attributes, null, null, null);
    }

    @AfterEach
    void cleanup() {
        renderer.cleanup();
    }

    @Test
    void sharedSourceSnapshotsReplayABAWithoutTouchingSourceOrCompilingPerDraw() {
        Shader source = shader();
        setValues(source, ColorRGBA.Red, 1);
        driver.RGISetShader(source);
        int originalId = source.getId();
        RGIShaderBindings a = driver.captureLegacyUniforms(source);
        assertSame(source, driver.currentLegacyShader());
        setValues(source, ColorRGBA.Blue, 2);
        driver.RGISetShader(source);
        RGIShaderBindings b = driver.captureLegacyUniforms(source);
        assertEquals(2, recording.createdPrograms.size());
        draw(source, a);
        int mirrorId = recording.lastDrawProgram;
        assertNotEquals(originalId, mirrorId);
        assertArrayEquals(new float[]{1, 0, 0, 1}, recording.value("m_Color"));
        assertEquals(1, recording.value("g_WorldViewProjectionMatrix")[12]);
        draw(source, b);
        assertArrayEquals(new float[]{0, 0, 1, 1}, recording.value("m_Color"));
        assertEquals(2, recording.value("g_WorldViewProjectionMatrix")[12]);
        draw(source, a);
        assertArrayEquals(new float[]{1, 0, 0, 1}, recording.value("m_Color"));
        assertEquals(mirrorId, recording.lastDrawProgram);
        assertEquals(2, recording.createdPrograms.size());
        assertEquals(ColorRGBA.Blue, source.getUniform("m_Color").getValue());
        assertFalse(source.getUniform("m_Color").isUpdateNeeded());
        assertEquals(originalId, source.getId());
        driver.RGISetShader(source);
        assertArrayEquals(new float[]{0, 0, 1, 1}, recording.value("m_Color"));
        driver.RGIDestroyResource(a);
        assertTrue(recording.livePrograms.contains(mirrorId));
        driver.RGIDestroyResource(b);
        assertFalse(recording.livePrograms.contains(mirrorId));
        assertTrue(recording.livePrograms.contains(originalId));
    }

    @Test
    void sourceDeletionAndRecompileNeverReplaceTheCapturedNativeProgram() {
        Shader source = shader();
        setValues(source, ColorRGBA.Red, 1);
        driver.RGISetShader(source);
        RGIShaderBindings captured = driver.captureLegacyUniforms(source);
        draw(source, captured);
        int mirrorId = recording.lastDrawProgram;
        int originalId = source.getId();
        driver.RGIDeleteShader(source);
        draw(source, captured);
        assertEquals(-1, source.getId());
        assertEquals(mirrorId, recording.lastDrawProgram);
        assertFalse(recording.livePrograms.contains(originalId));
        setValues(source, ColorRGBA.Green, 3);
        driver.RGISetShader(source);
        assertNotEquals(originalId, source.getId());
        assertNotEquals(mirrorId, source.getId());
        draw(source, captured);
        assertEquals(mirrorId, recording.lastDrawProgram);
        assertArrayEquals(new float[]{1, 0, 0, 1}, recording.value("m_Color"));
        assertEquals(ColorRGBA.Green, source.getUniform("m_Color").getValue());
        driver.RGIDestroyResource(captured);
    }

    @Test
    void sourceVersionsRetainSeparateProgramsAndReuseStillLiveEarlierVersions() {
        Shader source = shader();
        setValues(source, ColorRGBA.Red, 1);
        RGIShaderBindings first = driver.captureLegacyUniforms(source);
        draw(source, first);
        int firstId = recording.lastDrawProgram;
        ShaderSource stage = source.getSources().iterator().next();
        String originalText = stage.getSource();
        stage.setSource(originalText + "\n// changed source version\n");
        RGIShaderBindings second = driver.captureLegacyUniforms(source);
        draw(source, second);
        int secondId = recording.lastDrawProgram;
        assertNotEquals(firstId, secondId);
        stage.setSource(originalText);
        RGIShaderBindings again = driver.captureLegacyUniforms(source);
        draw(source, again);
        assertEquals(firstId, recording.lastDrawProgram);
        assertEquals(2, recording.createdPrograms.size());
        driver.RGIDestroyResource(first);
        assertTrue(recording.livePrograms.contains(firstId));
        driver.RGIDestroyResource(second);
        assertFalse(recording.livePrograms.contains(secondId));
        driver.RGIDestroyResource(again);
        assertTrue(recording.livePrograms.isEmpty());
    }

    @Test
    void retainedBindingKeepsItsMirrorAliveUntilReleaseAndRejectsEarlyClose() {
        Shader source = shader();
        setValues(source, ColorRGBA.Red, 1);
        RGIShaderBindings first = driver.captureLegacyUniforms(source);
        RGIShaderBindings second = driver.captureLegacyUniforms(source);
        RGIResourceRetention retention = driver.RGIGetResourceRetention();
        retention.retain(first);
        try {
            assertThrows(IllegalStateException.class, driver::RGICloseResourceCommands);
            driver.RGIDestroyResource(first);
            driver.RGIDestroyResource(second);
            draw(source, first);
            assertEquals(1, recording.livePrograms.size());
        } finally {
            retention.release(first);
        }
        driver.RGIPostFrame();
        assertTrue(recording.livePrograms.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> driver.RGISetShaderBindings(first));
    }

    @Test
    void unrelatedPipelineCannotUseFrozenBindings() {
        Shader first = shader();
        setValues(first, ColorRGBA.Red, 1);
        RGIShaderBindings bindings = driver.captureLegacyUniforms(first);
        Shader second = shader();
        setValues(second, ColorRGBA.Blue, 2);
        assertThrows(IllegalStateException.class, () -> draw(second, bindings));
        assertEquals(0, recording.draws);
        driver.RGIDestroyResource(bindings);
    }

    @Test
    void unknownActiveUniformRejectsCaptureAndCleansUpOnlyTheNewMirror() {
        Shader source = shader();
        setValues(source, ColorRGBA.Red, 1);
        source.addSource(ShaderType.Geometry, "unknown", "uniform float m_Missing; void main() {}", "", "GLSL430");
        driver.RGISetShader(source);
        int originalId = source.getId();
        assertThrows(IllegalArgumentException.class, () -> driver.captureLegacyUniforms(source));
        assertEquals(Set.of(originalId), recording.livePrograms);
        assertEquals(3, recording.liveShaders.size());
        assertSame(source, driver.currentLegacyShader());
    }

    @Test
    void activeStorageBlocksRejectCaptureEvenIfNoLegacyBlockWasRegistered() {
        Shader source = shader();
        setValues(source, ColorRGBA.Red, 1);
        source.addSource(ShaderType.Compute, "storage", "layout(std430) buffer Data { float values[]; };"
                + " void main() {}", "", "GLSL430");
        assertThrows(UnsupportedOperationException.class, () -> driver.captureLegacyUniforms(source));
        assertTrue(recording.livePrograms.isEmpty());
        assertTrue(recording.liveShaders.isEmpty());
    }

    @Test
    void inactiveUniformsAndBlocksAreIgnoredWhileActiveIntegerValuesAreCaptured() {
        Shader source = shader();
        setValues(source, ColorRGBA.Red, 1);
        source.getUniform("m_BoundDrawBuffer").setValue(VarType.Int, 0);
        source.getUniform("m_inactiveArray").setValue(VarType.FloatArray, new float[]{1, 2});
        source.getUniform("m_inactiveHandle").setTextureHandle(1234L);
        source.getBufferBlock("m_inactiveBlock");
        addUniform(source, "int", "m_Mode", 0);
        source.getUniform("m_Mode").setValue(VarType.Int, 7);
        RGIShaderBindings captured = driver.captureLegacyUniforms(source);
        int reflected = recording.reflectedUniforms;
        draw(source, captured);
        assertArrayEquals(new int[]{7}, recording.integerValue("m_Mode"));
        source.getUniform("m_Mode").setValue(VarType.Int, 11);
        RGIShaderBindings second = driver.captureLegacyUniforms(source);
        draw(source, second);
        assertArrayEquals(new int[]{11}, recording.integerValue("m_Mode"));
        draw(source, captured);
        assertArrayEquals(new int[]{7}, recording.integerValue("m_Mode"));
        assertEquals(reflected, recording.reflectedUniforms, "Cached versions must not reflect per draw/capture");
        driver.RGIDestroyResource(captured);
        driver.RGIDestroyResource(second);
    }

    @Test
    void samplerAndImageIntegerUploadsAreNeverMistakenForNumericalIntegers() {
        for (String type : new String[]{"sampler2D", "image2D"}) {
            Shader source = shader();
            setValues(source, ColorRGBA.Red, 1);
            addUniform(source, type, "m_Texture", 0);
            source.getUniform("m_Texture").setValue(VarType.Int, 0);
            assertThrows(UnsupportedOperationException.class, () -> driver.captureLegacyUniforms(source));
        }
        Shader handle = shader();
        setValues(handle, ColorRGBA.Red, 1);
        addUniform(handle, "sampler2D", "m_Texture", 0);
        handle.getUniform("m_Texture").setTextureHandle(0xfedcba9876543210L);
        assertThrows(UnsupportedOperationException.class, () -> driver.captureLegacyUniforms(handle));
        Shader blocks = shader();
        setValues(blocks, ColorRGBA.Red, 1);
        blocks.addSource(ShaderType.Fragment, "uniform block", "uniform Data { float values; };", "", "GLSL430");
        assertThrows(UnsupportedOperationException.class, () -> driver.captureLegacyUniforms(blocks));
        assertTrue(recording.livePrograms.isEmpty());
        assertTrue(recording.liveShaders.isEmpty());
    }

    @Test
    void completeArraysCaptureActiveSpanWhileShortGpuTailsAreRejected() {
        Shader source = shader();
        setValues(source, ColorRGBA.Red, 1);
        addUniform(source, "float", "m_Weights", 3);
        source.getUniform("m_Weights").setValue(VarType.FloatArray, new float[]{1, 2, 3, 99});
        RGIShaderBindings first = driver.captureLegacyUniforms(source);
        draw(source, first);
        assertArrayEquals(new float[]{1, 2, 3}, recording.value("m_Weights[0]"));
        source.getUniform("m_Weights").setValue(VarType.FloatArray, new float[]{4});
        assertThrows(IllegalArgumentException.class, () -> driver.captureLegacyUniforms(source));
        draw(source, first);
        assertArrayEquals(new float[]{1, 2, 3}, recording.value("m_Weights[0]"));
        source.getUniform("m_Weights").setValue(VarType.FloatArray, new float[]{4, 5, 6});
        RGIShaderBindings second = driver.captureLegacyUniforms(source);
        draw(source, second);
        assertArrayEquals(new float[]{4, 5, 6}, recording.value("m_Weights[0]"));
        draw(source, first);
        assertArrayEquals(new float[]{1, 2, 3}, recording.value("m_Weights[0]"));
        driver.RGIDestroyResource(first);
        driver.RGIDestroyResource(second);
    }

    @Test
    void integerAndMatrixArraysUseTheirNativeTypesAndExactActiveSpans() {
        Shader source = shader();
        setValues(source, ColorRGBA.Red, 1);
        addUniform(source, "int", "m_Indices", 2);
        addUniform(source, "mat3", "m_Bases", 1);
        source.getUniform("m_Indices").setValue(VarType.IntArray, new int[]{Integer.MIN_VALUE, 19, 99});
        source.getUniform("m_Bases").setValue(VarType.Matrix3Array,
                new Matrix3f[]{new Matrix3f(1, 2, 3, 4, 5, 6, 7, 8, 9)});
        RGIShaderBindings bindings = driver.captureLegacyUniforms(source);
        source.getUniform("m_Indices").setValue(VarType.IntArray, new int[]{0});
        source.getUniform("m_Bases").clearValue();
        draw(source, bindings);
        assertArrayEquals(new int[]{Integer.MIN_VALUE, 19}, recording.integerValue("m_Indices[0]"));
        assertArrayEquals(new float[]{1, 4, 7, 2, 5, 8, 3, 6, 9}, recording.value("m_Bases[0]"));
        assertThrows(IllegalArgumentException.class, () -> driver.captureLegacyUniforms(source));
        driver.RGIDestroyResource(bindings);
    }

    @Test
    void duplicateCpuArrayAliasesCannotSilentlyChooseOneValue() {
        Shader source = shader();
        setValues(source, ColorRGBA.Red, 1);
        addUniform(source, "float", "m_Weights", 2);
        source.getUniform("m_Weights").setValue(VarType.FloatArray, new float[]{1, 2});
        source.getUniform("m_Weights[0]").setValue(VarType.FloatArray, new float[]{3, 4});
        assertThrows(IllegalArgumentException.class, () -> driver.captureLegacyUniforms(source));
        assertTrue(recording.livePrograms.isEmpty());
    }

    @Test
    void compileFailureDoesNotLeakMirrorProgramsOrStages() {
        Shader source = shader();
        setValues(source, ColorRGBA.Red, 1);
        driver.RGISetShader(source);
        int originalId = source.getId();
        recording.failNextCompile = true;
        assertThrows(RendererException.class, () -> driver.captureLegacyUniforms(source));
        assertEquals(Set.of(originalId), recording.livePrograms);
        assertEquals(2, recording.liveShaders.size());
        RGIShaderBindings retry = driver.captureLegacyUniforms(source);
        draw(source, retry);
        assertArrayEquals(new float[]{1, 0, 0, 1}, recording.value("m_Color"));
        driver.RGIDestroyResource(retry);
    }

    @Test
    void packedMatrix3ArrayUsesTheExistingNativeMatrix3Upload() {
        Shader source = new Shader();
        source.addSource(ShaderType.Vertex, "matrix array", "uniform mat3 m_Packed[2]; void main() {}", "", "GLSL100");
        source.addSource(ShaderType.Fragment, "fragment", "void main() {}", "", "GLSL100");
        Uniform uniform = source.getUniform("m_Packed");
        uniform.setValue(VarType.Matrix3Array, new Matrix3f[]{new Matrix3f(), new Matrix3f()});
        float[] expected = new float[18];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = i + 0.25f;
            uniform.getMultiData().put(i, expected[i]);
        }
        Uniform copied = LegacyUniformSnapshot.capture(source).createExecutionUniforms()[0];
        source.getUniformMap().put("m_Packed", copied);
        driver.RGISetShader(source);
        assertArrayEquals(expected, recording.value("m_Packed"));
        assertEquals(1, recording.matrix3Uploads);
        assertNull(copied.getValue());
    }

    private void draw(Shader source, RGIShaderBindings bindings) {
        RGIGraphicsPipeline pipeline = driver.RGILegacyPipeline(source, RenderState.DEFAULT,
                Mesh.Mode.Triangles, 0, null);
        driver.RGISetGraphicsPipeline(pipeline);
        driver.RGISetShaderBindings(bindings);
        driver.RGISetVertexInput(input);
        driver.RGIDrawPrimitive(0, 3, 1);
    }

    private static Shader shader() {
        Shader shader = new Shader();
        shader.addSource(ShaderType.Vertex, "vertex", "attribute vec3 inPosition;"
                + " uniform mat4 g_WorldViewProjectionMatrix;"
                + " void main() { gl_Position=g_WorldViewProjectionMatrix*vec4(inPosition,1); }", "", "GLSL100");
        shader.addSource(ShaderType.Fragment, "fragment", "uniform vec4 m_Color;"
                + " void main() { gl_FragColor=m_Color; }", "", "GLSL100");
        return shader;
    }

    private static void setValues(Shader shader, ColorRGBA color, float translation) {
        shader.getUniform("m_Color").setValue(VarType.Vector4, color);
        Matrix4f matrix = new Matrix4f();
        matrix.setTranslation(translation, 0, 0);
        shader.getUniform("g_WorldViewProjectionMatrix").setValue(VarType.Matrix4, matrix);
    }

    private static void addUniform(Shader shader, String type, String name, int size) {
        shader.addSource(ShaderType.Fragment, name, "uniform " + type + " " + name
                + (size == 0 ? "" : "[" + size + "]") + ";", "", "GLSL430");
    }

    static final class Recording implements InvocationHandler {
        private static final Pattern UNIFORM = Pattern.compile("\\buniform\\s+(\\w+)\\s+(\\w+)(?:\\[([0-9]+)\\])?\\s*;");
        private static final Pattern STORAGE = Pattern.compile("\\bbuffer\\s+(\\w+)\\s*\\{");
        private static final Pattern UNIFORM_BLOCK = Pattern.compile("\\buniform\\s+(\\w+)\\s*\\{");
        private final FrameBufferTestSupport.RecordingGL fallback = new FrameBufferTestSupport.RecordingGL(0);
        private final Map<Integer, Set<String>> shaderUniforms = new HashMap<>();
        private final Map<Integer, Set<String>> shaderBlocks = new HashMap<>();
        private final Map<Integer, Set<String>> shaderUniformBlocks = new HashMap<>();
        private final Map<Integer, Map<String, int[]>> shaderTypes = new HashMap<>();
        private final Map<Integer, Map<String, int[]>> types = new HashMap<>();
        private final Map<Integer, Map<String, Integer>> uniforms = new HashMap<>();
        private final Map<Integer, Set<String>> blocks = new HashMap<>();
        private final Map<Integer, Set<String>> uniformBlocks = new HashMap<>();
        private final Map<Integer, Map<Integer, float[]>> values = new HashMap<>();
        private final Map<Integer, Map<Integer, int[]>> integerValues = new HashMap<>();
        private final Set<Integer> failedShaders = new HashSet<>();
        final Set<Integer> createdPrograms = new HashSet<>();
        final Set<Integer> livePrograms = new HashSet<>();
        final Set<Integer> liveShaders = new HashSet<>();
        final Set<Integer> liveBuffers = new HashSet<>();
        final List<long[]> ranges = new ArrayList<>();
        final List<int[]> baseBindings = new ArrayList<>();
        final Map<Integer, Integer> genericBuffers = new HashMap<>();
        int nextId = 1000;
        int currentProgram;
        int lastDrawProgram;
        int draws;
        int matrix3Uploads;
        int reflectedUniforms;
        boolean failNextCompile;

        <T> T proxy(Class<T> type) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, this));
        }

        float[] value(String name) {
            return values.get(currentProgram).get(location(name));
        }

        int[] integerValue(String name) {
            return integerValues.get(currentProgram).get(location(name));
        }

        private int location(String name) {
            Map<String, Integer> available = uniforms.get(currentProgram);
            return available.getOrDefault(name, available.getOrDefault(name + "[0]", -1));
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            switch (name) {
                case "glCreateProgram":
                    int program = nextId++;
                    livePrograms.add(program);
                    createdPrograms.add(program);
                    return program;
                case "glCreateShader":
                    int shader = nextId++;
                    liveShaders.add(shader);
                    return shader;
                case "glShaderSource":
                    Set<String> names = new LinkedHashSet<>();
                    Set<String> blockNames = new LinkedHashSet<>();
                    Set<String> uniformBlockNames = new LinkedHashSet<>();
                    Map<String, int[]> uniformTypes = new LinkedHashMap<>();
                    for (String text : (String[]) args[1]) {
                        Matcher uniformsInSource = UNIFORM.matcher(text);
                        while (uniformsInSource.find()) {
                            boolean array = uniformsInSource.group(3) != null;
                            String uniformName = uniformsInSource.group(2) + (array ? "[0]" : "");
                            names.add(uniformName);
                            uniformTypes.put(uniformName, new int[]{nativeType(uniformsInSource.group(1)),
                                    array ? Integer.parseInt(uniformsInSource.group(3)) : 1});
                        }
                        collect(STORAGE, text, blockNames);
                        collect(UNIFORM_BLOCK, text, uniformBlockNames);
                    }
                    shaderUniforms.put((Integer) args[0], names);
                    shaderBlocks.put((Integer) args[0], blockNames);
                    shaderUniformBlocks.put((Integer) args[0], uniformBlockNames);
                    shaderTypes.put((Integer) args[0], uniformTypes);
                    return null;
                case "glCompileShader":
                    if (failNextCompile) {
                        failedShaders.add((Integer) args[0]);
                        failNextCompile = false;
                    }
                    return null;
                case "glAttachShader":
                    Map<String, Integer> locations = uniforms.computeIfAbsent((Integer) args[0],
                            ignored -> new LinkedHashMap<>());
                    for (String variable : shaderUniforms.get((Integer) args[1])) {
                        locations.putIfAbsent(variable, locations.size() + 1);
                    }
                    blocks.computeIfAbsent((Integer) args[0], ignored -> new HashSet<>())
                            .addAll(shaderBlocks.get((Integer) args[1]));
                    uniformBlocks.computeIfAbsent((Integer) args[0], ignored -> new HashSet<>())
                            .addAll(shaderUniformBlocks.get((Integer) args[1]));
                    types.computeIfAbsent((Integer) args[0], ignored -> new LinkedHashMap<>())
                            .putAll(shaderTypes.get((Integer) args[1]));
                    return null;
                case "glGetShader":
                    ((IntBuffer) args[2]).put(0, (Integer) args[1] == GL.GL_COMPILE_STATUS
                            && !failedShaders.contains((Integer) args[0]) ? GL.GL_TRUE : 0);
                    return null;
                case "glGetProgram":
                    int property = (Integer) args[1];
                    ((IntBuffer) args[2]).put(0, property == GL.GL_LINK_STATUS ? GL.GL_TRUE
                            : property == GL.GL_ACTIVE_UNIFORMS ? uniforms.getOrDefault((Integer) args[0], Map.of()).size()
                            : property == GL.GL_ACTIVE_UNIFORM_BLOCKS ? uniformBlocks.getOrDefault((Integer) args[0], Set.of()).size() : 0);
                    return null;
                case "glGetProgramInterface":
                    Map<Integer, Set<String>> interfaceBlocks = (Integer) args[1] == GL4.GL_UNIFORM_BLOCK
                            ? uniformBlocks : blocks;
                    ((IntBuffer) args[3]).put(0, interfaceBlocks.getOrDefault((Integer) args[0], Set.of()).size());
                    return null;
                case "glGetProgramResource":
                    ((IntBuffer) args[4]).put(0, 16);
                    return null;
                case "glGetActiveUniforms":
                    IntBuffer indices = (IntBuffer) args[1];
                    IntBuffer blockIndices = (IntBuffer) args[3];
                    for (int i = 0; i < indices.remaining(); i++) {
                        blockIndices.put(i, -1);
                    }
                    return null;
                case "glGetActiveUniform":
                    reflectedUniforms++;
                    List<String> reflectedNames = new ArrayList<>(uniforms.get((Integer) args[0]).keySet());
                    String reflectedName = reflectedNames.get((Integer) args[1]);
                    int[] reflectedType = types.get((Integer) args[0]).get(reflectedName);
                    ((IntBuffer) args[2]).put(0, reflectedType[1]);
                    ((IntBuffer) args[3]).put(0, reflectedType[0]);
                    return reflectedName;
                case "glGetProgramResourceIndex":
                    Map<Integer, Set<String>> matchingBlocks = (Integer) args[1] == GL4.GL_UNIFORM_BLOCK
                            ? uniformBlocks : blocks;
                    return new ArrayList<>(matchingBlocks.getOrDefault((Integer) args[0], Set.of())).indexOf(args[2]);
                case "glGetUniformLocation":
                    Map<String, Integer> available = uniforms.getOrDefault((Integer) args[0], Map.of());
                    return available.getOrDefault(args[1], available.getOrDefault(args[1] + "[0]", -1));
                case "glUseProgram":
                    currentProgram = (Integer) args[0];
                    return null;
                case "glGetInteger":
                    if ((Integer) args[0] == 0x8B8D) {
                        ((IntBuffer) args[1]).put(0, currentProgram);
                        return null;
                    }
                    if ((Integer) args[0] == GL3.GL_MAX_UNIFORM_BUFFER_BINDINGS
                            || (Integer) args[0] == GL4.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS
                            || (Integer) args[0] == GL3.GL_UNIFORM_BUFFER_OFFSET_ALIGNMENT
                            || (Integer) args[0] == GL4.GL_SHADER_STORAGE_BUFFER_OFFSET_ALIGNMENT) {
                        ((IntBuffer) args[1]).put(0, 16);
                        return null;
                    }
                    return fallback.invoke(proxy, method, args);
                case "glBindBufferRange":
                    ranges.add(new long[]{(Integer) args[0], (Integer) args[1], (Integer) args[2],
                            (Long) args[3], (Long) args[4]});
                    genericBuffers.put((Integer) args[0], (Integer) args[2]);
                    return null;
                case "glBindBufferBase":
                    baseBindings.add(new int[]{(Integer) args[0], (Integer) args[1], (Integer) args[2]});
                    genericBuffers.put((Integer) args[0], (Integer) args[2]);
                    return null;
                case "glBindBuffer":
                    genericBuffers.put((Integer) args[0], (Integer) args[1]);
                    return null;
                case "glUniform4f":
                    values.computeIfAbsent(currentProgram, ignored -> new HashMap<>()).put((Integer) args[0],
                            new float[]{(Float) args[1], (Float) args[2], (Float) args[3], (Float) args[4]});
                    return null;
                case "glUniformMatrix3":
                    matrix3Uploads++;
                    uploadMatrix(args);
                    return null;
                case "glUniformMatrix4":
                    uploadMatrix(args);
                    return null;
                case "glUniform1i":
                    integerValues.computeIfAbsent(currentProgram, ignored -> new HashMap<>())
                            .put((Integer) args[0], new int[]{(Integer) args[1]});
                    return null;
                case "glUniform1":
                    if (args[1] instanceof IntBuffer) {
                        IntBuffer ints = ((IntBuffer) args[1]).duplicate();
                        int[] numbers = new int[ints.remaining()];
                        ints.get(numbers);
                        integerValues.computeIfAbsent(currentProgram, ignored -> new HashMap<>())
                                .put((Integer) args[0], numbers);
                    } else {
                        uploadMatrix(new Object[]{args[0], false, args[1]});
                    }
                    return null;
                case "glDeleteProgram":
                    assertTrue(livePrograms.remove((Integer) args[0]), "Program deleted twice");
                    return null;
                case "glDeleteShader":
                    assertTrue(liveShaders.remove((Integer) args[0]), "Shader deleted twice");
                    return null;
                case "glGenBuffers":
                    int buffer = nextId++;
                    liveBuffers.add(buffer);
                    ((IntBuffer) args[0]).put(0, buffer);
                    return null;
                case "glDeleteBuffers":
                    liveBuffers.remove(((IntBuffer) args[0]).get(0));
                    return null;
                case "glFenceSync":
                    return new GLFence(nextId++, null);
                case "glClientWaitSync":
                    return GL4.GL_ALREADY_SIGNALED;
                case "glGenVertexArrays":
                    ((IntBuffer) args[0]).put(0, nextId++);
                    return null;
                case "glGetAttribLocation":
                    return "inPosition".equals(args[1]) ? 0 : -1;
                case "glDrawArrays":
                    draws++;
                    lastDrawProgram = currentProgram;
                    return null;
                default:
                    return fallback.invoke(proxy, method, args);
            }
        }

        private void uploadMatrix(Object[] args) {
            FloatBuffer source = ((FloatBuffer) args[2]).duplicate();
            float[] data = new float[source.remaining()];
            source.get(data);
            values.computeIfAbsent(currentProgram, ignored -> new HashMap<>()).put((Integer) args[0], data);
        }

        private static void collect(Pattern pattern, String text, Set<String> names) {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                names.add(matcher.group(1));
            }
        }

        private static int nativeType(String type) {
            switch (type) {
                case "float":
                    return GL.GL_FLOAT;
                case "int":
                    return GL.GL_INT;
                case "vec4":
                    return 0x8B52;
                case "mat3":
                    return 0x8B5B;
                case "mat4":
                    return 0x8B5C;
                case "sampler2D":
                    return 0x8B5E;
                case "sampler3D":
                    return 0x8B5F;
                case "samplerCube":
                    return 0x8B60;
                case "sampler2DArray":
                    return 0x8DC1;
                case "sampler2DShadow":
                    return 0x8B62;
                case "samplerCubeShadow":
                    return 0x8DC5;
                case "sampler2DArrayShadow":
                    return 0x8DC4;
                case "image2D":
                    return 0x904D;
                default:
                    throw new AssertionError(type);
            }
        }
    }
}
