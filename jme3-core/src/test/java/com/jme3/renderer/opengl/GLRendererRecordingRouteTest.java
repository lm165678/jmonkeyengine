/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 *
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
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.renderer.rgi.RecordingRouteTestBackend;
import com.jme3.scene.Mesh;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.Shader;
import com.jme3.shader.bufferobject.BufferObject;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GLRendererRecordingRouteTest {
    private static final Set<String> NATIVE_HELPERS = new HashSet<>(Arrays.asList(
            "setGenerateMipmapsForFrameBuffer", "setDebugEnabled", "bindProgram",
            "updateUniformLocation", "updateUniform", "updateShaderBufferBlock",
            "updateShaderUniforms", "updateShaderBufferBlocks", "resetUniformLocations",
            "convertShaderType", "updateShaderSourceData", "updateShaderData",
            "updateRenderTexture", "updateFrameBufferAttachment", "updateFrameBuffer",
            "getFrameBufferSamplePositions", "setReadDrawBuffers", "updateTexImageData",
            "clearVertexAttribs", "setVertexAttrib", "drawTriangleArray", "drawTriangleList",
            "convertElementMode", "updateVertexArray", "getGl4"));
    private static final Set<String> LIFECYCLE = new HashSet<>(Arrays.asList(
            "initialize", "resetGLObjects", "cleanup"));
    private static final Set<String> SUBMISSION = new HashSet<>(Arrays.asList(
            "renderMesh", "renderMeshIndirect", "renderMeshCompactedIndirect",
            "renderMeshMultiDrawIndirect", "dispatchCompute"));

    @Test
    void allCommonCompatibilityForwardersReachTheActiveBackend() throws Exception {
        GLRenderer renderer = rendererWithForbiddenNativeCalls();
        RGIInterface original = renderer.getRGI();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        int tested = 0;
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend);
                RGIRenderer.RecordingScope ignored = route.open()) {
            for (Method method : GLRenderer.class.getDeclaredMethods()) {
                if (Modifier.isStatic(method.getModifiers()) || Modifier.isPrivate(method.getModifiers())
                        || NATIVE_HELPERS.contains(method.getName()) || LIFECYCLE.contains(method.getName())
                        || SUBMISSION.contains(method.getName())) {
                    continue;
                }
                Object[] args = defaultArguments(method);
                target.clear();
                method.invoke(renderer, args);
                String expected = "RGI" + Character.toUpperCase(method.getName().charAt(0))
                        + method.getName().substring(1);
                assertEquals(Arrays.asList(expected), target.calls, method.toString());
                Object[] forwarded = target.arguments.get(0);
                if (method.getName().equals("copyFrameBuffer") && args.length == 2) {
                    assertArrayEquals(new Object[]{null, null, true, true}, forwarded);
                } else {
                    assertArrayEquals(args.length == 0 ? null : args, forwarded, method.toString());
                }
                tested++;
            }
        }
        assertTrue(tested > 50, "Cover the full existing compatibility forwarding surface");
        assertSame(original, renderer.getRGI());
        assertSame(((OpenGLDrv) original).RGIGetCaps(), renderer.getCaps());
        assertSame(((OpenGLDrv) original).RGIGetStatistics(), renderer.getStatistics());
    }

    @Test
    void everyNativeHelperRejectsRecordingInsteadOfLeakingToOriginalDriver() throws Exception {
        GLRenderer renderer = rendererWithForbiddenNativeCalls();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        Set<String> tested = new HashSet<>();
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend);
                RGIRenderer.RecordingScope ignored = route.open()) {
            target.clear();
            for (Method method : GLRenderer.class.getDeclaredMethods()) {
                if (!NATIVE_HELPERS.contains(method.getName())) {
                    continue;
                }
                method.setAccessible(true);
                InvocationTargetException failure = assertThrows(InvocationTargetException.class,
                        () -> method.invoke(renderer, defaultArguments(method)), method.toString());
                assertInstanceOf(UnsupportedOperationException.class, failure.getCause(), method.toString());
                tested.add(method.getName());
            }
            assertTrue(target.calls.isEmpty(), "Native-only helpers cannot manufacture recording commands");
        }
        assertEquals(NATIVE_HELPERS, tested);
        assertNotNull(renderer.getGl4());
        renderer.setGenerateMipmapsForFrameBuffer(false);
        renderer.setDebugEnabled(false);
    }

    @Test
    void lifecycleOverridesHonorFacadeBoundaryGuards() {
        GLRenderer renderer = rendererWithForbiddenNativeCalls();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend);
                RGIRenderer.RecordingScope ignored = route.open()) {
            target.clear();
            assertThrows(IllegalStateException.class, renderer::initialize);
            assertThrows(IllegalStateException.class, renderer::resetGLObjects);
            assertThrows(IllegalStateException.class, renderer::cleanup);
            assertTrue(target.calls.isEmpty());
            assertSame(target.backend, renderer.getRGI());
        }
    }

    @Test
    void drawAndDispatchOverridesUseActiveSubmissionAdapter() {
        GLRenderer renderer = rendererWithForbiddenNativeCalls();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        Mesh mesh = new Quad(1, 1);
        BufferObject commands = new BufferObject();
        Shader shader = new Shader();
        RenderState state = new RenderState();
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend);
                RGIRenderer.RecordingScope ignored = route.open()) {
            renderer.prepareShader(shader);
            renderer.prepareRenderState(state);
            target.clear();
            renderer.renderMesh(mesh, 0, 1, null);
            renderer.renderMeshIndirect(mesh, 0, commands, 0);
            renderer.renderMeshIndirect(mesh, 0, commands, 0, null);
            renderer.renderMeshCompactedIndirect(mesh, commands, commands, commands, 1, null, new int[]{4});
            renderer.renderMeshMultiDrawIndirect(mesh, commands, 0, 1, null);
            renderer.renderMeshMultiDrawIndirect(mesh, commands, 0, 1, null, new int[]{4});
            renderer.dispatchCompute(1, 2, 3);
            assertSame(shader, target.consumedShader);
            assertSame(state, target.consumedState);
            assertEquals(1, target.calls.stream().filter("RGIDrawIndexedPrimitive"::equals).count());
            assertEquals(5, target.calls.stream().filter("RGIDrawIndexedIndirect"::equals).count());
            assertEquals(1, target.calls.stream().filter("RGIDispatch"::equals).count());
            assertFalse(target.calls.contains("RGIRenderMesh"), "Do not bypass explicit submission");
        }
    }

    @Test
    void suspensionMakesNativeFacadeHelpersAvailableOnlyInsideDeviceBoundary() {
        GLRenderer renderer = rendererWithForbiddenNativeCalls();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        GL4 original = renderer.getGl4();
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend);
                RGIRenderer.RecordingScope scope = route.open()) {
            assertThrows(UnsupportedOperationException.class, renderer::getGl4);
            try (RGIRenderer.RecordingSuspension ignored = scope.suspend()) {
                assertSame(original, renderer.getGl4());
                renderer.setGenerateMipmapsForFrameBuffer(false);
            }
            assertThrows(UnsupportedOperationException.class, renderer::getGl4);
            assertSame(target.backend, renderer.getRGI());
        }
        assertSame(original, renderer.getGl4());
    }

    private static GLRenderer rendererWithForbiddenNativeCalls() {
        return new GLRenderer(forbidden(GL4.class), forbidden(GLExt.class), forbidden(GLFbo.class));
    }

    private static <T> T forbidden(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> {
                    throw new AssertionError("Unexpected native GL call: " + method.getName());
                }));
    }

    private static Object[] defaultArguments(Method method) {
        Class<?>[] types = method.getParameterTypes();
        Object[] args = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            if (types[i] == Shader.class) {
                args[i] = new Shader();
            } else if (types[i] == RenderState.class) {
                args[i] = new RenderState();
            } else {
                args[i] = RecordingRouteTestBackend.defaultValue(types[i]);
            }
        }
        return args;
    }
}
