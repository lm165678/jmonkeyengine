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

import com.jme3.renderer.Caps;
import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.renderer.rgi.RGIResourceRetention;
import com.jme3.renderer.rgi.RGISampler;
import com.jme3.renderer.rgi.RGIShaderBindings;
import com.jme3.renderer.rgi.RGIShaderProgram;
import com.jme3.renderer.rgi.RGITexture;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.shader.VarType;
import com.jme3.util.BufferUtils;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class OpenGLSamplerCompletionIntegrationTest {
    private Recording recording;
    private GLRenderer renderer;
    private OpenGLDrv driver;

    @BeforeEach
    void initialize() {
        recording = new Recording();
        renderer = new GLRenderer(recording.proxy(GL4.class), recording.proxy(GLExt.class),
                recording.proxy(GLFbo.class));
        renderer.initialize();
        renderer.getCaps().add(Caps.OpenGL43);
        driver = (OpenGLDrv) renderer.getRGI();
    }

    @AfterEach
    void cleanup() {
        renderer.cleanup();
    }

    @Test
    void independentSamplersReachDispatchAndRestoreTextureDefaultsWithoutReflectionPerDispatch() {
        Resources resources = new Resources();
        int reflected = recording.legacy.reflectedUniforms;
        dispatch(resources.bindings);
        dispatch(resources.bindings);
        assertEquals(2, recording.dispatchSamplers.size());
        assertNotEquals(0, recording.dispatchSamplers.get(0).get(0));
        assertEquals(recording.dispatchSamplers.get(0), recording.dispatchSamplers.get(1));
        assertEquals(0, recording.boundSamplers.get(0));
        assertEquals(reflected, recording.legacy.reflectedUniforms);
        assertArrayEquals(new int[]{0}, recording.legacy.integerValue("source"));
    }

    @Test
    void dispatchFailureStillClearsSamplerOverrides() {
        Resources resources = new Resources();
        recording.failDispatch = true;
        assertThrows(IllegalStateException.class, () -> dispatch(resources.bindings));
        assertEquals(0, recording.boundSamplers.get(0));
        recording.failDispatch = false;
        dispatch(resources.bindings);
        assertEquals(0, recording.boundSamplers.get(0));
    }

    @Test
    void cleanupFailurePreservesTheOriginalDispatchErrorAndCanRecover() {
        Resources resources = new Resources();
        recording.failDispatch = true;
        recording.failClear = true;
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> dispatch(resources.bindings));
        assertEquals("injected dispatch failure", failure.getMessage());
        assertEquals(1, failure.getSuppressed().length);
        assertEquals("injected sampler cleanup failure", failure.getSuppressed()[0].getMessage());
        recording.failDispatch = false;
        recording.failClear = false;
        dispatch(resources.bindings);
        assertEquals(0, recording.boundSamplers.get(0));
    }

    @Test
    void failedNativeClearIsRetriedBeforeAnOrdinaryBindingCanExecute() {
        Resources resources = new Resources();
        recording.failClear = true;
        assertThrows(IllegalStateException.class, () -> dispatch(resources.bindings));
        assertNotEquals(0, recording.boundSamplers.get(0));
        RGIShaderBindings ordinary = driver.RGICreateShaderBindings(
                new RGIShaderBindings.Descriptor(program("")));
        assertThrows(IllegalStateException.class, () -> dispatch(ordinary));
        assertEquals(1, recording.dispatchSamplers.size());
        recording.failClear = false;
        dispatch(ordinary);
        assertEquals(0, recording.dispatchSamplers.get(1).get(0));
    }

    @Test
    void retainingBindingsAlsoRetainsBothTextureAndSampler() {
        Resources resources = new Resources();
        RGIResourceRetention retention = driver.RGIGetResourceRetention();
        retention.retain(resources.bindings);
        driver.RGIDestroyResource(resources.texture);
        driver.RGIDestroyResource(resources.sampler);
        try {
            dispatch(resources.bindings);
            assertEquals(1, recording.liveSamplers.size());
        } finally {
            retention.release(resources.bindings);
        }
        driver.RGIPostFrame();
        assertTrue(recording.liveSamplers.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> dispatch(resources.bindings));
    }

    @Test
    void imageBindingsRetainStorageUntilCommandOwnershipIsReleased() {
        RGITexture texture = driver.RGICreateTextureResource(new RGITexture.Descriptor(1, 1),
                BufferUtils.createByteBuffer(new byte[]{1, 2, 3, 4}));
        RGIShaderBindings imageBindings = driver.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(
                program("layout(rgba8) uniform image2D image;"), new RGIShaderBindings.Value[0],
                new RGIShaderBindings.BufferBinding[0], new RGIShaderBindings.SampledTextureBinding[0],
                new RGIShaderBindings.StorageImageBinding[]{new RGIShaderBindings.StorageImageBinding(
                    "image", texture, 0, -1, com.jme3.texture.TextureImage.Access.ReadWrite)}));
        RGIResourceRetention retention = driver.RGIGetResourceRetention();
        retention.retain(imageBindings);
        driver.RGIDestroyResource(texture);
        try {
            dispatch(imageBindings);
            assertEquals(1, recording.imageBindCount);
        } finally {
            retention.release(imageBindings);
        }
        driver.RGIPostFrame();
        assertThrows(IllegalArgumentException.class, () -> dispatch(imageBindings));
        assertEquals(1, recording.imageBindCount);
    }

    @Test
    void unretainedDestructionAndForeignSamplersFailBeforeNativeBinding() {
        Resources resources = new Resources();
        assertThrows(IllegalArgumentException.class, () -> bindings(resources.program, resources.texture,
                new RGISampler() { }, "source"));
        driver.RGIDestroyResource(resources.sampler);
        assertThrows(IllegalArgumentException.class, () -> dispatch(resources.bindings));
        assertTrue(recording.dispatchSamplers.isEmpty());
    }

    @Test
    void activeTypeAndCompleteSamplerCoverageAreValidatedAtCreation() {
        Resources resources = new Resources();
        assertThrows(IllegalArgumentException.class, () -> bindings(resources.program, resources.texture,
                resources.sampler, "inactive"));
        assertThrows(IllegalArgumentException.class, () -> bindings(program("uniform int source;"),
                resources.texture, resources.sampler, "source"));
        assertThrows(IllegalArgumentException.class, () -> bindings(program("uniform sampler2D source[1];"),
                resources.texture, resources.sampler, "source[0]"));
        RGIShaderProgram two = program("uniform sampler2D source; uniform sampler2D other;");
        assertThrows(IllegalArgumentException.class, () -> bindings(two, resources.texture,
                resources.sampler, "source"));
        assertThrows(IllegalArgumentException.class, () -> driver.RGICreateShaderBindings(
                new RGIShaderBindings.Descriptor(two,
                        new RGIShaderBindings.Value[]{new RGIShaderBindings.Value("other", VarType.Int, 0)},
                        new RGIShaderBindings.BufferBinding[0],
                        new RGIShaderBindings.SampledTextureBinding[]{
                            new RGIShaderBindings.SampledTextureBinding("source", resources.texture, resources.sampler)
                        })));
        assertTrue(recording.dispatchSamplers.isEmpty());
    }

    @Test
    void secondSamplerFailureRestoresTheFirstBoundUnit() {
        Resources resources = new Resources();
        RGISampler second = driver.RGICreateSamplerResource(new RGISampler.Descriptor());
        RGIShaderBindings bindings = driver.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(
                program("uniform sampler2D source; uniform sampler2D other;"),
                new RGIShaderBindings.Value[0], new RGIShaderBindings.BufferBinding[0],
                new RGIShaderBindings.SampledTextureBinding[]{
                    new RGIShaderBindings.SampledTextureBinding("source", resources.texture, resources.sampler),
                    new RGIShaderBindings.SampledTextureBinding("other", resources.texture, second)
                }));
        driver.RGIDestroyResource(second);
        assertThrows(IllegalArgumentException.class, () -> dispatch(bindings));
        assertEquals(0, recording.boundSamplers.get(0));
        assertTrue(recording.dispatchSamplers.isEmpty());
    }

    @Test
    void pendingGpuCompletionRejectsCleanupBeforeResourcesAreRetired() {
        Resources resources = new Resources();
        recording.waitResult = GL4.GL_TIMEOUT_EXPIRED;
        RGIGpuCompletion token = driver.RGISubmitGpuCompletion();
        assertEquals(RGIGpuCompletion.Status.PENDING, token.getStatus());
        assertThrows(IllegalStateException.class, driver::RGICloseResourceCommands);
        dispatch(resources.bindings);
        assertEquals(1, recording.liveSamplers.size());
        recording.waitResult = GL4.GL_ALREADY_SIGNALED;
        assertEquals(RGIGpuCompletion.Status.SUCCEEDED, driver.RGIPollGpuCompletion(token));
        driver.RGIRetireGpuCompletion(token);
        driver.RGICloseResourceCommands();
        assertTrue(recording.liveSamplers.isEmpty());
        assertTrue(recording.liveFences.isEmpty());
    }

    @Test
    void trackedUploadKeepsGpuOwnershipAfterListReuseUntilNativeRetirement() {
        RGIBuffer buffer = driver.RGICreateBufferResource(
                new RGIBuffer.Descriptor(16, RGIBuffer.Descriptor.Usage.VERTEX), null);
        var bytes = BufferUtils.createByteBuffer(new byte[16]);
        RGICommandList list = new RGICommandList(driver.RGIGetResourceRetention());
        list.begin();
        list.RGIUpdateBufferResource(buffer, 0, bytes);
        list.seal();
        recording.waitResult = GL4.GL_TIMEOUT_EXPIRED;
        RGIGpuCompletion completion = list.tryExecuteTrackedResources(driver);
        assertNotNull(completion);
        assertEquals(RGIGpuCompletion.Status.PENDING, completion.getStatus());
        list.begin();
        list.discard();
        assertThrows(IllegalStateException.class, () -> driver.RGIUpdateBufferResource(buffer, 0, bytes));
        assertThrows(IllegalStateException.class, driver::RGICloseResourceCommands);
        recording.waitResult = GL4.GL_ALREADY_SIGNALED;
        assertEquals(RGIGpuCompletion.Status.SUCCEEDED, driver.RGIPollGpuCompletion(completion));
        assertThrows(IllegalStateException.class, () -> driver.RGIUpdateBufferResource(buffer, 0, bytes));
        driver.RGIRetireGpuCompletion(completion);
        driver.RGIRetireGpuCompletion(completion);
        driver.RGIUpdateBufferResource(buffer, 0, bytes);
        driver.RGIDestroyResource(buffer);
    }

    @Test
    void contextResetAbandonsOldGpuNamesAndRejectsOldGenerationTokens() {
        recording.waitResult = GL4.GL_TIMEOUT_EXPIRED;
        RGIGpuCompletion old = driver.RGISubmitGpuCompletion();
        int calls = recording.deletedFences;
        driver.RGIResetGLObjects();
        assertEquals(RGIGpuCompletion.Status.FAILED, old.getStatus());
        assertEquals(calls, recording.deletedFences);
        assertThrows(IllegalStateException.class, () -> driver.RGIPollGpuCompletion(old));
        recording.waitResult = GL4.GL_ALREADY_SIGNALED;
        RGIGpuCompletion current = driver.RGISubmitGpuCompletion();
        assertThrows(IllegalArgumentException.class, () -> driver.RGIPollGpuCompletion(old));
        driver.RGIRetireGpuCompletion(current);
    }

    @Test
    void contextLossStillInvalidatesGpuTokensWhenCpuHoldsPreventTheRemainingReset() {
        Resources resources = new Resources();
        RGIResourceRetention retention = driver.RGIGetResourceRetention();
        retention.retain(resources.bindings);
        recording.waitResult = GL4.GL_TIMEOUT_EXPIRED;
        RGIGpuCompletion token = driver.RGISubmitGpuCompletion();
        try {
            assertThrows(IllegalStateException.class, driver::RGIResetGLObjects);
            assertEquals(RGIGpuCompletion.Status.FAILED, token.getStatus());
            assertEquals(0, recording.deletedFences);
            assertThrows(IllegalArgumentException.class, () -> dispatch(resources.bindings));
        } finally {
            retention.release(resources.bindings);
        }
        driver.RGIResetGLObjects();
    }

    @ParameterizedTest
    @ValueSource(strings = {"submit", "tracked-submit", "poll", "wait", "retire"})
    void nativeCompletionReentryCannotPartiallyAbandonResourceOwnership(String operation) {
        Resources resources = new Resources();
        RGIResourceRetention retention = driver.RGIGetResourceRetention();
        recording.waitResult = GL4.GL_TIMEOUT_EXPIRED;
        RGIGpuCompletion completion = operation.endsWith("submit") ? null : driver.RGISubmitGpuCompletion();
        recording.callbackMethod = operation.endsWith("submit") ? "glFenceSync"
                : operation.equals("retire") ? "glDeleteSync" : "glClientWaitSync";
        if (operation.equals("retire")) {
            recording.waitResult = GL4.GL_ALREADY_SIGNALED;
            driver.RGIPollGpuCompletion(completion);
        }
        recording.callback = () -> {
            int calls = recording.nativeCalls;
            assertThrows(IllegalStateException.class, driver::RGIResetGLObjects);
            assertEquals(calls, recording.nativeCalls);
            retention.retain(resources.bindings);
            retention.release(resources.bindings);
            driver.RGISetShaderBindings(resources.bindings);
        };
        try {
            switch (operation) {
                case "submit":
                    completion = driver.RGISubmitGpuCompletion();
                    break;
                case "tracked-submit":
                    RGICommandList list = new RGICommandList(retention);
                    list.begin();
                    list.RGISetShaderBindings(resources.bindings);
                    list.RGIDispatch(1, 1, 1);
                    list.seal();
                    completion = list.tryExecuteTrackedResources(driver);
                    break;
                case "poll":
                    driver.RGIPollGpuCompletion(completion);
                    break;
                case "wait":
                    driver.RGIWaitGpuCompletion(completion, 1);
                    break;
                default:
                    driver.RGIRetireGpuCompletion(completion);
                    break;
            }
            assertEquals(1, recording.callbackCount);
        } finally {
            recording.callback = null;
        }
        dispatch(resources.bindings);
        recording.waitResult = GL4.GL_ALREADY_SIGNALED;
        driver.RGIPollGpuCompletion(completion);
        driver.RGIRetireGpuCompletion(completion);
    }

    private void dispatch(RGIShaderBindings bindings) {
        driver.RGISetShaderBindings(bindings);
        driver.RGIDispatch(1, 1, 1);
    }

    private RGIShaderProgram program(String declarations) {
        return driver.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Compute, "GLSL430",
                        "layout(local_size_x=1) in; " + declarations + " void main() {}", "")));
    }

    private RGIShaderBindings bindings(RGIShaderProgram program, RGITexture texture, RGISampler sampler,
            String name) {
        return driver.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(program,
                new RGIShaderBindings.Value[0], new RGIShaderBindings.BufferBinding[0],
                new RGIShaderBindings.SampledTextureBinding[]{
                    new RGIShaderBindings.SampledTextureBinding(name, texture, sampler)
                }));
    }

    private final class Resources {
        final RGIShaderProgram program = program("uniform sampler2D source;");
        final RGITexture texture = driver.RGICreateTextureResource(new RGITexture.Descriptor(1, 1),
                BufferUtils.createByteBuffer(new byte[]{1, 2, 3, 4}));
        final RGISampler sampler = driver.RGICreateSamplerResource(new RGISampler.Descriptor(
                RGISampler.Filter.LINEAR, RGISampler.Filter.NEAREST,
                RGISampler.Wrap.REPEAT, RGISampler.Wrap.MIRRORED_REPEAT));
        final RGIShaderBindings bindings = bindings(program, texture, sampler, "source");
    }

    private static final class Recording implements InvocationHandler {
        final LegacyUniformCaptureTest.Recording legacy = new LegacyUniformCaptureTest.Recording();
        final Set<Integer> liveSamplers = new HashSet<>();
        final Set<GLFence> liveFences = new HashSet<>();
        final Map<Integer, Integer> boundSamplers = new HashMap<>();
        final List<Map<Integer, Integer>> dispatchSamplers = new ArrayList<>();
        int nextId = 30000;
        int imageBindCount;
        int waitResult = GL4.GL_ALREADY_SIGNALED;
        int deletedFences;
        boolean failDispatch;
        boolean failClear;
        int nativeCalls;
        int callbackCount;
        String callbackMethod;
        Runnable callback;

        <T> T proxy(Class<T> type) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, this));
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            nativeCalls++;
            if (callback != null && method.getName().equals(callbackMethod)) {
                callbackCount++;
                callback.run();
            }
            switch (method.getName()) {
                case "glGetInteger":
                    if ((Integer) args[0] == 0x8F38) {
                        ((IntBuffer) args[1]).put(0, 8);
                        return null;
                    }
                    return legacy.invoke(proxy, method, args);
                case "glBindImageTexture":
                    assertTrue((Integer) args[1] > 0);
                    imageBindCount++;
                    return null;
                case "glGenSamplers":
                    int sampler = nextId++;
                    ((IntBuffer) args[0]).put(0, sampler);
                    liveSamplers.add(sampler);
                    return null;
                case "glDeleteSamplers":
                    assertTrue(liveSamplers.remove(((IntBuffer) args[0]).get(0)));
                    return null;
                case "glBindSampler":
                    if (failClear && (Integer) args[1] == 0) {
                        throw new IllegalStateException("injected sampler cleanup failure");
                    }
                    boundSamplers.put((Integer) args[0], (Integer) args[1]);
                    return null;
                case "glDispatchCompute":
                    dispatchSamplers.add(new HashMap<>(boundSamplers));
                    if (failDispatch) {
                        throw new IllegalStateException("injected dispatch failure");
                    }
                    return null;
                case "glFenceSync":
                    GLFence fence = new GLFence(nextId++, null);
                    liveFences.add(fence);
                    return fence;
                case "glClientWaitSync":
                    assertTrue(liveFences.contains(args[0]));
                    return waitResult;
                case "glDeleteSync":
                    assertTrue(liveFences.remove(args[0]));
                    deletedFences++;
                    return null;
                default:
                    return legacy.invoke(proxy, method, args);
            }
        }
    }
}
