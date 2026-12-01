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
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.renderer.rgi.RGILegacyBackend;
import com.jme3.renderer.rgi.RGILegacyBridge;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.util.BufferUtils;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** Checks state observed at native draw/dispatch boundaries without a GPU. */
class RGIExplicitMainPathTest {
    enum DrawCase {
        ARRAY, INDEXED, LOD, HYBRID, MESH_INSTANCES, CALLER_INSTANCES, EXTERNAL_INSTANCES
    }

    @ParameterizedTest
    @EnumSource(DrawCase.class)
    void mainDrawMatchesLegacyConsumedStateAndRanges(DrawCase kind) {
        Recording main = new Recording();
        Recording legacy = new Recording();
        main.renderer.prepareRenderState(state());
        main.renderer.prepareShader(shader(7));
        assertTrue(main.calls.isEmpty(), "Preparing a draw must not issue native calls");
        legacy.backend.RGIApplyRenderState(state());
        legacy.backend.RGISetShader(shader(7));

        int lod = kind == DrawCase.LOD ? 1 : 0;
        int count = kind == DrawCase.CALLER_INSTANCES ? 5 : 1;
        VertexBuffer[] mainInstances = kind == DrawCase.EXTERNAL_INSTANCES
                ? new VertexBuffer[]{instances(4)} : null;
        VertexBuffer[] legacyInstances = kind == DrawCase.EXTERNAL_INSTANCES
                ? new VertexBuffer[]{instances(4)} : null;
        if (kind == DrawCase.EXTERNAL_INSTANCES) {
            count = 4;
        }
        main.renderer.renderMesh(mesh(kind), lod, count, mainInstances);
        legacy.backend.RGIRenderMesh(mesh(kind), lod, count, legacyInstances);

        assertFalse(main.consumed.isEmpty());
        assertEquals(legacy.consumed, main.consumed,
                "The new adapter must preserve the state, resources and ranges seen by GL");
        assertEquals(kind == DrawCase.HYBRID ? 3 : 1, main.consumed.size());
    }

    @Test
    void compatibilitySettersRemainImmediateAndDeprecated() throws Exception {
        Recording recording = new Recording();
        GLRenderer compatibility = new GLRenderer(recording.proxy(GL4.class),
                recording.proxy(GLExt.class), recording.proxy(GLFbo.class));
        compatibility.applyRenderState(state());
        assertFalse(recording.depthWrite);
        compatibility.setShader(shader(19));
        assertEquals(19, recording.program);
        assertTrue(Renderer.class.getMethod("applyRenderState", RenderState.class)
                .isAnnotationPresent(Deprecated.class));
        assertTrue(Renderer.class.getMethod("setShader", Shader.class)
                .isAnnotationPresent(Deprecated.class));
    }

    @Test
    void desktopCompatibilityFacadeAlsoConsumesPreparedStateAtDraw() {
        Recording recording = new Recording();
        Renderer facade = new GLRenderer(recording.proxy(GL4.class),
                recording.proxy(GLExt.class), recording.proxy(GLFbo.class));
        facade.prepareRenderState(state());
        facade.prepareShader(shader(17));
        assertTrue(recording.calls.isEmpty());

        facade.renderMesh(mesh(DrawCase.INDEXED), 0, 1, null);

        assertEquals(1, recording.consumed.size());
        assertEquals(17, recording.program);
        assertFalse(recording.depthWrite);
        assertEquals(32, recording.buffers.get(GL.GL_ELEMENT_ARRAY_BUFFER));
    }

    @Test
    void successiveDrawsConsumeChangedUniformsAndMutableRenderState() {
        Recording recording = new Recording();
        Shader shader = shader(7);
        shader.getUniform("m_Value").setLocation(3);
        shader.getUniform("m_Value").setValue(VarType.Float, 0.25f);
        RenderState state = state();
        Mesh mesh = mesh(DrawCase.INDEXED);
        recording.renderer.prepareRenderState(state);
        recording.renderer.prepareShader(shader);
        assertTrue(recording.calls.isEmpty());
        recording.renderer.renderMesh(mesh, 0, 1, null);
        assertEquals(0.25f, recording.uniforms.get("7:3"));
        assertFalse(recording.depthWrite);

        shader.getUniform("m_Value").setValue(VarType.Float, 0.75f);
        state.setDepthWrite(true);
        recording.renderer.prepareRenderState(state);
        recording.renderer.prepareShader(shader);
        assertEquals(0.25f, recording.uniforms.get("7:3"));
        recording.renderer.renderMesh(mesh, 0, 1, null);
        assertEquals(0.75f, recording.uniforms.get("7:3"));
        assertTrue(recording.depthWrite);
        assertEquals(2, recording.count("glUniform1f"));
        assertEquals(1, recording.count("glUseProgram"), "Unchanged program binding stays cached");
        assertNotEquals(recording.consumed.get(0), recording.consumed.get(1));
    }

    @Test
    void computeConsumesPreparedProgramAfterGraphicsAndPublishesStorageWrites() {
        Recording recording = new Recording();
        recording.renderer.prepareShader(shader(7));
        recording.renderer.renderMesh(mesh(DrawCase.INDEXED), 0, 1, null);
        Shader compute = shader(23);
        compute.getUniform("m_Value").setLocation(3);
        compute.getUniform("m_Value").setValue(VarType.Float, 2f);
        recording.calls.clear();
        recording.renderer.prepareShader(compute);
        assertTrue(recording.calls.isEmpty());
        recording.renderer.dispatchCompute(2, 3, 1);

        assertEquals(23, recording.program);
        assertEquals(2f, recording.uniforms.get("23:3"));
        int dispatch = recording.calls.indexOf("glDispatchCompute");
        assertTrue(recording.calls.indexOf("glUseProgram") < dispatch);
        assertTrue(recording.calls.indexOf("glUniform1f") < dispatch);
        assertTrue(recording.calls.indexOf("glMemoryBarrier") > dispatch);
        assertEquals(GL4.GL_SHADER_STORAGE_BARRIER_BIT, recording.lastBarrier);
        assertTrue(recording.consumed.get(1).startsWith("glDispatchCompute[2, 3, 1]"));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3})
    void indexedIndirectUsesPreparedStateAndRestoresIndirectBinding(int drawCount) {
        Recording main = new Recording();
        Recording legacy = new Recording();
        main.renderer.prepareRenderState(state());
        main.renderer.prepareShader(shader(7));
        legacy.backend.RGIApplyRenderState(state());
        legacy.backend.RGISetShader(shader(7));
        if (drawCount == 1) {
            main.renderer.renderMeshIndirect(mesh(DrawCase.LOD), 1, buffer(51), 20);
            legacy.backend.RGIRenderMeshIndirect(mesh(DrawCase.LOD), 1, buffer(51), 20);
        } else {
            main.renderer.renderMeshMultiDrawIndirect(mesh(DrawCase.INDEXED), buffer(51), 20,
                    drawCount, null);
            legacy.backend.RGIRenderMeshMultiDrawIndirect(mesh(DrawCase.INDEXED), buffer(51), 20,
                    drawCount, null);
        }
        assertEquals(legacy.consumed, main.consumed);
        assertEquals(1, main.consumed.size());
        assertEquals(0, main.buffers.get(0x8F3F));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void compactedIndirectPreservesCountCapabilityAndFallback(boolean countSupported) {
        Recording main = new Recording();
        Recording legacy = new Recording();
        if (countSupported) {
            main.renderer.getCaps().add(Caps.IndirectDrawCount);
            legacy.renderer.getCaps().add(Caps.IndirectDrawCount);
        }
        main.renderer.prepareRenderState(state());
        main.renderer.prepareShader(shader(7));
        legacy.backend.RGIApplyRenderState(state());
        legacy.backend.RGISetShader(shader(7));
        main.renderer.renderMeshCompactedIndirect(mesh(DrawCase.INDEXED), buffer(51),
                buffer(52), buffer(53), 3, null, new int[]{3, 3, 3});
        legacy.backend.RGIRenderMeshCompactedIndirect(mesh(DrawCase.INDEXED), buffer(51),
                buffer(52), buffer(53), 3, null, new int[]{3, 3, 3});
        assertEquals(legacy.consumed, main.consumed);
        assertEquals(1, main.consumed.size());
        assertTrue(main.consumed.get(0).startsWith(countSupported
                ? "glMultiDrawElementsIndirectCount" : "glMultiDrawElementsIndirect"));
        assertEquals(0, main.buffers.get(0x8F3F));
        if (countSupported) {
            assertEquals(0, main.buffers.get(0x80EE));
        }
    }

    @Test
    void emptyDrawDoesNotConsumePreparedStateOrAllocateNativeBuffers() {
        Recording recording = new Recording();
        recording.renderer.prepareRenderState(state());
        recording.renderer.prepareShader(shader(7));
        recording.renderer.renderMesh(mesh(DrawCase.INDEXED), 0, 0, null);
        Mesh empty = new Mesh();
        empty.setBuffer(VertexBuffer.Type.Position, 3, new float[0]);
        recording.renderer.renderMesh(empty, 0, 1, null);
        recording.renderer.renderMeshMultiDrawIndirect(mesh(DrawCase.INDEXED), buffer(51), 0, 0, null);
        assertTrue(recording.calls.isEmpty());
        recording.renderer.renderMesh(mesh(DrawCase.INDEXED), 0, 1, null);
        assertEquals(1, recording.consumed.size());
        assertEquals(7, recording.program);
        assertFalse(recording.depthWrite);
    }

    @Test
    void invalidationRestoresNativeDefaultsAndRejectsStaleExplicitBindings() {
        Recording recording = new Recording();
        recording.renderer.prepareRenderState(state());
        recording.renderer.prepareShader(shader(7));
        recording.renderer.renderMesh(mesh(DrawCase.INDEXED), 0, 1, null);
        assertFalse(recording.depthWrite);
        recording.renderer.invalidateState();
        assertTrue(recording.depthWrite, "Invalidation retains its immediate native-state contract");
        int draws = recording.consumed.size();
        assertThrows(IllegalStateException.class,
                () -> recording.backend.RGIGetCommandContext().RGIDrawPrimitive(0, 3, 1));
        assertEquals(draws, recording.consumed.size());
        recording.renderer.prepareRenderState(state());
        recording.renderer.prepareShader(shader(29));
        recording.renderer.renderMesh(mesh(DrawCase.ARRAY), 0, 1, null);
        assertEquals(29, recording.program);
        assertFalse(recording.depthWrite);
        assertEquals(draws + 1, recording.consumed.size());
    }

    private static RenderState state() {
        RenderState state = new RenderState();
        state.setDepthWrite(false);
        state.setBlendMode(RenderState.BlendMode.Alpha);
        state.setFaceCullMode(RenderState.FaceCullMode.Front);
        return state;
    }

    private static Shader shader(int id) {
        Shader shader = new Shader();
        shader.setId(id);
        shader.clearUpdateNeeded();
        shader.getAttribute(VertexBuffer.Type.Position).setLocation(0);
        shader.getAttribute(VertexBuffer.Type.InstanceData).setLocation(1);
        return shader;
    }

    private static Mesh mesh(DrawCase kind) {
        // Imported Hybrid meshes carry precomputed counts; current setMode(Hybrid)
        // cannot compute those counts. Override the mode without changing that API.
        Mesh mesh = kind == DrawCase.HYBRID ? new Mesh() {
            @Override
            public Mode getMode() {
                return Mode.Hybrid;
            }
        } : new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3,
                new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0});
        uploaded(mesh.getBuffer(VertexBuffer.Type.Position), 31);
        if (kind != DrawCase.ARRAY && kind != DrawCase.CALLER_INSTANCES) {
            mesh.setBuffer(indices(32, kind == DrawCase.HYBRID ? 9 : 6));
        }
        if (kind == DrawCase.LOD) {
            mesh.setLodLevels(new VertexBuffer[]{mesh.getBuffer(VertexBuffer.Type.Index), indices(33, 3)});
        } else if (kind == DrawCase.HYBRID) {
            mesh.setModeStart(new int[]{0, 1, 2});
            mesh.setElementLengths(new int[]{3, 3, 3});
        } else if (kind == DrawCase.MESH_INSTANCES) {
            mesh.setBuffer(instances(4));
        }
        return mesh;
    }

    private static VertexBuffer indices(int id, int count) {
        short[] data = new short[count];
        for (int i = 0; i < count; i++) {
            data[i] = (short) (i % 3);
        }
        VertexBuffer buffer = new VertexBuffer(VertexBuffer.Type.Index);
        buffer.setupData(VertexBuffer.Usage.Static, 3, VertexBuffer.Format.UnsignedShort,
                BufferUtils.createShortBuffer(data));
        uploaded(buffer, id);
        return buffer;
    }

    private static VertexBuffer instances(int count) {
        VertexBuffer buffer = new VertexBuffer(VertexBuffer.Type.InstanceData);
        buffer.setupData(VertexBuffer.Usage.Static, 1, VertexBuffer.Format.Float,
                BufferUtils.createFloatBuffer(count));
        buffer.setInstanceSpan(1);
        uploaded(buffer, 34);
        return buffer;
    }

    private static void uploaded(VertexBuffer buffer, int id) {
        buffer.setId(id);
        buffer.clearUpdateNeeded();
    }

    private static BufferObject buffer(int id) {
        BufferObject buffer = new BufferObject();
        buffer.setId(id);
        buffer.clearUpdateNeeded();
        return buffer;
    }

    private static final class Recording implements InvocationHandler {
        final List<String> calls = new ArrayList<>();
        final List<String> consumed = new ArrayList<>();
        final Map<Integer, Integer> buffers = new HashMap<>();
        final Map<Integer, String> attributes = new TreeMap<>();
        final Map<Integer, Integer> divisors = new TreeMap<>();
        final Map<String, Float> uniforms = new TreeMap<>();
        final Set<Integer> enabled = new HashSet<>();
        final OpenGLDrv backend;
        final RGIRenderer renderer;
        int program;
        int cullFace = GL.GL_BACK;
        int lastBarrier;
        boolean depthWrite = true;

        Recording() {
            backend = new OpenGLDrv(proxy(GL4.class), proxy(GLExt.class), proxy(GLFbo.class));
            RGIInterface device = (RGIInterface) Proxy.newProxyInstance(RGIInterface.class.getClassLoader(),
                    new Class<?>[]{RGILegacyBackend.class, RGILegacyBridge.class},
                    (proxy, method, arguments) -> {
                        if (method.getName().startsWith("RGIRenderMesh")) {
                            throw new AssertionError("The main renderer called a legacy Mesh draw: " + method);
                        }
                        try {
                            return method.invoke(backend, arguments);
                        } catch (InvocationTargetException exception) {
                            throw exception.getCause();
                        }
                    });
            renderer = new RGIRenderer(device);
            renderer.getCaps().addAll(Arrays.asList(Caps.OpenGL43, Caps.MeshInstancing,
                    Caps.IntegerIndexBuffer, Caps.UniformBufferObject, Caps.ShaderStorageBufferObject));
        }

        <T> T proxy(Class<T> api) {
            return api.cast(Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api}, this));
        }

        long count(String call) {
            return calls.stream().filter(call::equals).count();
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] arguments) {
            String name = method.getName();
            calls.add(name);
            switch (name) {
                case "glUseProgram":
                    program = (Integer) arguments[0];
                    break;
                case "glUniform1f":
                    uniforms.put(program + ":" + arguments[0], (Float) arguments[1]);
                    break;
                case "glBindBuffer":
                    buffers.put((Integer) arguments[0], (Integer) arguments[1]);
                    break;
                case "glVertexAttribPointer":
                    attributes.put((Integer) arguments[0], buffers.get(GL.GL_ARRAY_BUFFER)
                            + ":" + Arrays.toString(arguments));
                    break;
                case "glVertexAttribDivisorARB":
                    divisors.put((Integer) arguments[0], (Integer) arguments[1]);
                    break;
                case "glDepthMask":
                    depthWrite = (Boolean) arguments[0];
                    break;
                case "glCullFace":
                    cullFace = (Integer) arguments[0];
                    break;
                case "glEnable":
                    enabled.add((Integer) arguments[0]);
                    break;
                case "glDisable":
                    enabled.remove((Integer) arguments[0]);
                    break;
                case "glMemoryBarrier":
                    lastBarrier = (Integer) arguments[0];
                    break;
                case "glGetInteger":
                    ((IntBuffer) arguments[1]).put(0, 0);
                    break;
                default:
                    break;
            }
            if (name.startsWith("glDraw") || name.startsWith("glMultiDraw")
                    || name.equals("glDispatchCompute")) {
                consumed.add(name + Arrays.toString(arguments) + ";program=" + program
                        + ";depthWrite=" + depthWrite + ";blend=" + enabled.contains(GL.GL_BLEND)
                        + ";cull=" + cullFace + ";attributes=" + attributes + ";divisors=" + divisors
                        + ";indices=" + buffers.getOrDefault(GL.GL_ELEMENT_ARRAY_BUFFER, 0)
                        + ";indirect=" + buffers.getOrDefault(0x8F3F, 0)
                        + ";count=" + buffers.getOrDefault(0x80EE, 0) + ";uniforms=" + uniforms);
            }
            if (method.getReturnType() == boolean.class) {
                return false;
            }
            if (method.getReturnType() == int.class) {
                return 0;
            }
            if (method.getReturnType() == long.class) {
                return 0L;
            }
            return null;
        }
    }
}
