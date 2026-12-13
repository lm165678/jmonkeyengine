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
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacySynchronousReadbackTest {
    private final Mock nativeCalls = new Mock();
    private GLRenderer renderer;
    private OpenGLDrv driver;
    private LegacyRecordingPlayback playback;
    private LegacyRecordingSession session;
    private LegacyRecordingBackend backend;
    private LegacyRenderTargets.Output output;
    private RGICommandList list;

    @BeforeEach
    void initialize() {
        renderer = new GLRenderer(nativeCalls.proxy(GL4.class), nativeCalls.proxy(GLExt.class), nativeCalls.proxy(GLFbo.class));
        renderer.initialize();
        renderer.getCaps().add(Caps.OpenGL43);
        driver = (OpenGLDrv) renderer.getRGI();
        playback = new LegacyRecordingPlayback(driver);
        output = playback.declareCallerOwnedOutput(null, 4, 4, 1);
        session = playback.createRecordingSession(Thread.currentThread());
        backend = producer(session);
        list = backend.newCommandList();
    }

    private LegacyRecordingBackend producer(LegacyRecordingSession owner) {
        LegacyRecordingBackend result = new LegacyRecordingBackend(owner, driver.RGIGetCaps(), driver.RGIGetLimits(),
                driver.RGIIsLinearizeSrgbImages(), 1024, 1024 * 1024);
        result.setOutputTarget(output);
        result.RGISetViewPort(0, 0, 4, 4);
        return result;
    }

    @AfterEach
    void cleanup() {
        backend.close();
        playback.close();
        renderer.cleanup();
    }

    private void execute(RGICommandList prefix) {
        RGIGpuCompletion completion = prefix.tryExecuteTrackedResources(driver, playback);
        assertNotNull(completion);
        assertEquals(RGIGpuCompletion.Status.SUCCEEDED, completion.getStatus());
        driver.RGIRetireGpuCompletion(completion);
        playback.drainRetiredResources();
    }

    private void prepareDraw() {
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "vertex", "attribute vec3 inPosition; uniform mat4 g_WorldViewProjectionMatrix; void main() {}", "", "GLSL100");
        shader.addSource(Shader.ShaderType.Fragment, "fragment", "uniform vec4 m_Color; void main() {}", "", "GLSL100");
        shader.getUniform("m_Color").setValue(VarType.Vector4, ColorRGBA.Red);
        shader.getUniform("g_WorldViewProjectionMatrix").setValue(VarType.Matrix4, new Matrix4f());
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0});
        RGIRenderer frontend = new RGIRenderer(backend);
        frontend.prepareRenderState(RenderState.DEFAULT);
        frontend.prepareShader(shader);
        frontend.renderMesh(mesh, 0, 1, null);
    }

    @Test
    void prefixReadPreservesPendingDrawAndCallerPositionLimitAndMark() {
        backend.setReadbackHost(this::execute);
        backend.begin(list);
        prepareDraw();
        ByteBuffer result = BufferUtils.createByteBuffer(72);
        result.position(4).limit(68).mark();
        nativeCalls.callerBuffer = result;
        backend.RGIReadFrameBuffer(null, result);
        assertEquals(RGICommandList.State.RECORDING, list.getState());
        assertEquals(4, result.position());
        assertEquals(68, result.limit());
        result.reset();
        assertEquals(4, result.position());
        assertEquals(11, result.get(4));
        assertEquals(List.of("draw", "read"), nativeCalls.operations);
        backend.RGIGetCommandContext().RGIDrawPrimitive(0, 3, 1);
        backend.end();
        execute(list);
        assertEquals(List.of("draw", "read", "draw"), nativeCalls.operations);
        assertEquals(1, nativeCalls.vertexUploads);
        assertEquals(0, session.used(LegacyRecordingSession.Kind.READBACK));
        BufferUtils.destroyDirectBuffer(result);
    }

    @Test
    void sixBoundariesReuseOneListWithoutPoisoningUniformHistory() {
        backend.setReadbackHost(this::execute);
        backend.begin(list);
        ByteBuffer result = BufferUtils.createByteBuffer(64);
        for (int face = 0; face < 6; face++) {
            backend.RGIClearBuffers(true, false, false);
            backend.RGIReadFrameBufferWithFormat(null, result, Image.Format.RGBA8);
            assertEquals(11 + face, result.get(0));
        }
        backend.end();
        execute(list);
        assertEquals(6, nativeCalls.reads);
        assertEquals(12, nativeCalls.operations.size());
        assertEquals(0, session.used(LegacyRecordingSession.Kind.READBACK));
        BufferUtils.destroyDirectBuffer(result);
    }

    @Test
    void frozenAttachmentAndViewportIgnoreSourceMutationInsideHost() {
        FrameBuffer target = new FrameBuffer(4, 4, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(new Texture2D(4, 4, Image.Format.RGBA8)));
        target.setMipMapsGenerationHint(false);
        backend.begin(list);
        backend.RGISetFrameBuffer(target);
        backend.RGIClearBuffers(true, false, false);
        backend.RGISetViewPort(1, 1, 2, 2);
        backend.setReadbackHost(prefix -> {
            target.clearColorTargets();
            target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(new Texture2D(4, 4, Image.Format.RGBA8)));
            execute(prefix);
        });
        ByteBuffer result = BufferUtils.createByteBuffer(16);
        backend.RGIReadFrameBufferWithFormat(target, result, Image.Format.RGBA8);
        assertArrayEquals(new int[]{1, 1, 2, 2}, nativeCalls.readRectangle);
        assertEquals(-1, target.getId());
        backend.end();
        execute(list);
        BufferUtils.destroyDirectBuffer(result);
    }

    @Test
    void missingHostAndInvalidDestinationLeavePrefixUnexecuted() {
        backend.begin(list);
        ByteBuffer small = BufferUtils.createByteBuffer(4);
        assertThrows(UnsupportedOperationException.class, () -> backend.RGIReadFrameBuffer(null, small));
        backend.setReadbackHost(prefix -> fail("Invalid destination must fail before host"));
        assertThrows(IllegalArgumentException.class, () -> backend.RGIReadFrameBuffer(null, small));
        assertThrows(IllegalArgumentException.class, () -> backend.RGIReadFrameBuffer(null, ByteBuffer.allocate(64)));
        assertThrows(IllegalArgumentException.class,
                () -> backend.RGIReadFrameBuffer(null, BufferUtils.createByteBuffer(64).asReadOnlyBuffer()));
        assertEquals(RGICommandList.State.RECORDING, list.getState());
        backend.setReadbackHost(null);
        assertThrows(UnsupportedOperationException.class, () -> backend.RGIReadFrameBuffer(null, small));
        assertEquals(0, nativeCalls.reads);
        BufferUtils.destroyDirectBuffer(small);
    }

    @Test
    void hostCannotReturnUnexecutedPrefixOrPublishPartialResult() {
        backend.begin(list);
        backend.RGIClearBuffers(true, false, false);
        backend.setReadbackHost(prefix -> { });
        ByteBuffer result = BufferUtils.createByteBuffer(64);
        result.put(0, (byte) 99);
        assertThrows(IllegalStateException.class, () -> backend.RGIReadFrameBuffer(null, result));
        assertEquals(99, result.get(0));
        assertEquals(RGICommandList.State.EMPTY, list.getState());
        assertThrows(IllegalStateException.class, () -> backend.begin(list));
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.READBACK));
        BufferUtils.destroyDirectBuffer(result);
    }

    @Test
    void hostFailureAfterExecutionDoesNotCopyResultOrResumeRecording() {
        backend.begin(list);
        backend.setReadbackHost(prefix -> {
            execute(prefix);
            throw new IllegalStateException("Host result delivery failed");
        });
        ByteBuffer result = BufferUtils.createByteBuffer(64);
        result.put(0, (byte) 99);
        assertThrows(IllegalStateException.class, () -> backend.RGIReadFrameBuffer(null, result));
        assertEquals(99, result.get(0));
        assertEquals(1, nativeCalls.reads);
        assertThrows(IllegalStateException.class, () -> backend.begin(list));
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.READBACK));
        BufferUtils.destroyDirectBuffer(result);
    }

    @Test
    void contextLossDuringBoundaryReleasesRequestCpuHoldAndAllowsResetRetry() {
        backend.begin(list);
        backend.setReadbackHost(prefix -> driver.RGIResetGLObjects());
        ByteBuffer result = BufferUtils.createByteBuffer(64);
        assertThrows(IllegalStateException.class, () -> backend.RGIReadFrameBuffer(null, result));
        assertEquals(0, nativeCalls.reads);
        assertEquals(0, session.used(LegacyRecordingSession.Kind.READBACK));
        backend.close();
        driver.RGIResetGLObjects();
        BufferUtils.destroyDirectBuffer(result);
    }

    @Test
    void nativeReadFailureQuarantinesSubmittedWorkUntilContextRecovery() {
        backend.begin(list);
        backend.RGIClearBuffers(true, false, false);
        backend.setReadbackHost(this::execute);
        nativeCalls.failRead = true;
        ByteBuffer result = BufferUtils.createByteBuffer(64);
        result.put(0, (byte) 99);
        assertThrows(IllegalStateException.class, () -> backend.RGIReadFrameBuffer(null, result));
        assertEquals(99, result.get(0));
        assertEquals(RGICommandList.State.FAILED, list.getState());
        assertEquals(1, session.retention.gpuUseCount());
        assertThrows(IllegalStateException.class, playback::close);
        driver.RGIResetGLObjects();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.READBACK));
        BufferUtils.destroyDirectBuffer(result);
    }

    @Test
    void hostReentryCannotCancelOrReplacePendingState() {
        backend.begin(list);
        backend.setReadbackHost(prefix -> {
            assertThrows(IllegalStateException.class, backend::cancel);
            assertThrows(IllegalStateException.class, backend::close);
            assertThrows(IllegalStateException.class, () -> backend.setReadbackHost(null));
            execute(prefix);
        });
        ByteBuffer result = BufferUtils.createByteBuffer(64);
        backend.RGIReadFrameBuffer(null, result);
        backend.end();
        execute(list);
        BufferUtils.destroyDirectBuffer(result);
    }

    @Test
    void producerCanBlockWhileDeviceExecutesPrivateRequestAndPublishesResult() throws Exception {
        ArrayBlockingQueue<RGICommandList> queue = new ArrayBlockingQueue<>(1);
        CountDownLatch completed = new CountDownLatch(1);
        AtomicReference<LegacyRecordingSession> assigned = new AtomicReference<>();
        AtomicReference<Throwable> failed = new AtomicReference<>();
        var caps = driver.RGIGetCaps().clone();
        var limits = new java.util.EnumMap<>(driver.RGIGetLimits());
        boolean linear = driver.RGIIsLinearizeSrgbImages();
        Thread worker = new Thread(() -> {
            ByteBuffer destination = BufferUtils.createByteBuffer(64);
            nativeCalls.callerBuffer = destination;
            try (LegacyRecordingBackend producer = new LegacyRecordingBackend(assigned.get(), caps, limits, linear, 1024, 1024)) {
                producer.setOutputTarget(output);
                producer.RGISetViewPort(0, 0, 4, 4);
                producer.setReadbackHost(prefix -> {
                    queue.add(prefix);
                    try {
                        if (!completed.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Device did not acknowledge readback");
                        }
                    } catch (InterruptedException interrupted) {
                        throw new IllegalStateException(interrupted);
                    }
                });
                producer.begin(producer.newCommandList());
                producer.RGIReadFrameBuffer(null, destination);
                assertEquals(11, destination.get(0));
                // Discard the empty continuation, not the already executed prefix.
                producer.cancel();
            } catch (Throwable problem) {
                failed.set(problem);
            } finally {
                BufferUtils.destroyDirectBuffer(destination);
            }
        }, "readback-producer");
        LegacyRecordingSession other = playback.createRecordingSession(worker);
        assigned.set(other);
        worker.start();
        try {
            RGICommandList prefix = queue.poll(5, TimeUnit.SECONDS);
            assertNotNull(prefix);
            execute(prefix);
        } finally {
            completed.countDown();
            worker.join(5000);
        }
        assertFalse(worker.isAlive());
        if (failed.get() != null) {
            throw new AssertionError(failed.get());
        }
        playback.drainRetiredResources();
        other.closeOnDevice();
    }

    @Test
    void byteSizingRejectsOverflowUnsupportedPackingAndBoundsTemporaryMemory() {
        var caps = driver.RGIGetCaps();
        assertEquals(64, LegacyReadbackRequest.byteSize(caps, Image.Format.RGBA8, 4, 4));
        assertThrows(IllegalArgumentException.class,
                () -> LegacyReadbackRequest.byteSize(caps, Image.Format.RGBA8, 4096, 4096));
        assertThrows(UnsupportedOperationException.class,
                () -> LegacyReadbackRequest.byteSize(caps, Image.Format.RGB8, 1, 4));
        assertThrows(UnsupportedOperationException.class,
                () -> LegacyReadbackRequest.byteSize(caps, Image.Format.DXT1, 4, 4));
    }

    private static final class Mock implements InvocationHandler {
        final LegacyUniformCaptureTest.Recording legacy = new LegacyUniformCaptureTest.Recording();
        final List<String> operations = new ArrayList<>();
        volatile ByteBuffer callerBuffer;
        int reads;
        int vertexUploads;
        int[] readRectangle;
        boolean failRead;

        <T> T proxy(Class<T> type) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, this));
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "glClientWaitSync":
                    return GL4.GL_ALREADY_SIGNALED;
                case "glGetUniformfv":
                case "glGetUniformiv":
                    return null;
                case "glDrawArrays":
                    operations.add("draw");
                    break;
                case "glClear":
                    operations.add("clear");
                    break;
                case "glBufferData":
                    if ((Integer) args[0] == GL.GL_ARRAY_BUFFER) {
                        vertexUploads++;
                    }
                    break;
                case "glReadPixels":
                    operations.add("read");
                    if (failRead) {
                        throw new IllegalStateException("Injected readback failure");
                    }
                    ByteBuffer result = (ByteBuffer) args[6];
                    assertNotSame(callerBuffer, result);
                    readRectangle = new int[]{(Integer) args[0], (Integer) args[1], (Integer) args[2], (Integer) args[3]};
                    int value = 11 + reads++;
                    for (int i = result.position(); i < result.limit(); i++) {
                        result.put(i, (byte) value);
                    }
                    return null;
                default:
                    break;
            }
            return legacy.invoke(proxy, method, args);
        }
    }
}
