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
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.shader.Shader;
import com.jme3.shader.ShaderBufferBlock;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.bufferobject.BufferRegion;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture3D;
import com.jme3.texture.TextureImage;
import com.jme3.util.BufferUtils;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyComputeRecordingTest {
    @Test
    void numericSeedIgnoresActiveStorageBuffersAndNewBindingsCaptureTheirOwnStorage() {
        try (Fixture f = new Fixture()) {
            Shader source = new Shader();
            source.addSource(Shader.ShaderType.Compute, "seed", "uniform int m_Number;"
                    + " layout(std430) buffer m_Data { uint value[]; }; void main() {}", "", "GLSL430");
            f.driver.RGISetShader(source);
            BufferObject originalNative = new BufferObject() {
                @Override
                public int getId() {
                    throw new AssertionError("Uniform seed must not inspect buffer native ownership");
                }

                @Override
                public ByteBuffer getData() {
                    throw new AssertionError("Uniform seed must not inspect buffer CPU data");
                }
            };
            source.getBufferBlock("m_Data").setBufferObject(ShaderBufferBlock.BufferType.ShaderStorageBufferObject,
                    originalNative);
            f.gl.initialInteger = 41;
            LegacyRecordingBackend.UniformSeed seed = f.playback.captureUniformSeed(source);
            com.jme3.shader.Uniform[] uniforms = seed.values.createExecutionUniforms();
            try {
                assertEquals(1, uniforms.length);
                assertEquals("m_Number", uniforms[0].getName());
                assertEquals(41, uniforms[0].getValue());
            } finally {
                LegacyUniformSnapshot.releaseExecutionUniforms(uniforms);
            }
            BufferObject fresh = buffer();
            try {
                f.backend.importUniformSeed(source, seed);
                f.backend.begin(f.backend.newCommandList());
                source.getBufferBlock("m_Data").setBufferObject(ShaderBufferBlock.BufferType.ShaderStorageBufferObject, fresh);
                f.backend.RGISetShaderStorageBufferObject(0, fresh);
                LegacyRecordingBackend.Bindings bindings = (LegacyRecordingBackend.Bindings)
                        f.backend.RGILegacyShaderBindings(source);
                assertEquals(1, bindings.storageBuffers.entries().size());
                assertTrue(bindings.storageBuffers.entries().get(0).storage.matches(fresh));
                assertEquals(-1, fresh.getId());
                fresh.setId(123);
                assertThrows(UnsupportedOperationException.class,
                        () -> f.backend.RGISetShaderStorageBufferObject(0, fresh));
                fresh.resetObject();
                f.backend.cancel();
            } finally {
                BufferUtils.destroyDirectBuffer(fresh.getData());
                f.driver.RGIDeleteShader(source);
            }
        }
    }

    @Test
    void rendererNeutralBarriersRecordWithoutProducerNativeCallsAndExecuteOnTheDevice() {
        try (Fixture f = new Fixture()) {
            assertThrows(IllegalStateException.class,
                    () -> f.renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER));
            RGICommandList list = f.backend.newCommandList();
            f.backend.begin(list);
            int callsBeforeRecording = f.gl.nativeCalls;
            f.renderer.resourceBarrier(0);
            f.renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER | RGIBarrier.VERTEX_BUFFER);
            assertThrows(IllegalArgumentException.class, () -> f.renderer.resourceBarrier(1 << 20));
            f.renderer.resourceBarrier(RGIBarrier.SAMPLED_TEXTURE | RGIBarrier.STORAGE_IMAGE);
            f.renderer.resourceBarrier(RGIBarrier.ALL);
            f.backend.end();
            assertEquals(callsBeforeRecording, f.gl.nativeCalls);
            assertEquals(0, f.gl.barriers);
            RGIGpuCompletion completion = list.tryExecuteTrackedResources(f.driver, f.playback);
            assertNotNull(completion);
            assertEquals(RGIGpuCompletion.Status.SUCCEEDED, completion.getStatus());
            assertEquals(Arrays.asList(0x2001, 0x28, -1), f.gl.barrierMasks);
            f.driver.RGIRetireGpuCompletion(completion);
            f.playback.drainRetiredResources();
        }
    }

    @Test
    void computeHasNoGraphicsStateAndPartialUploadPreservesGpuWordsAcrossReadbackBoundaries() {
        try (Fixture f = new Fixture()) {
            BufferObject source = buffer();
            Shader compute = shader();
            compute.getBufferBlock("m_Data").setBufferObject(ShaderBufferBlock.BufferType.ShaderStorageBufferObject, source);
            RGICommandList list = f.backend.newCommandList();
            f.backend.begin(list);
            f.dispatch(compute, source);
            f.dispatch(compute, source);
            ByteBuffer result = BufferUtils.createByteBuffer(24);
            try {
                result.position(4).limit(20);
                result.mark();
                f.backend.RGIReadBufferData(source, 0, result);
                assertEquals(2, result.getInt(4));
                assertEquals(7, result.getInt(8));
                assertEquals(4, result.position());
                assertEquals(20, result.limit());
                result.reset();
                source.getData().putInt(4, 123);
                source.getRegion(1).markDirty();
                source.setUpdateNeeded(false);
                f.dispatch(compute, source);
                f.backend.RGIMemoryBarrier(0x2000 | 0x200);
                f.backend.RGIReadBufferData(source, 0, result);
                assertEquals(3, result.getInt(4));
                assertEquals(123, result.getInt(8));
                assertEquals(9, result.getInt(12));
                assertEquals(13, result.getInt(16));
                assertEquals(0, source.getData().getInt(0));
                assertEquals(1, f.gl.fullUploads);
                assertEquals(1, f.gl.partialUploads);
                assertEquals(3, f.gl.dispatches);
                assertTrue(f.gl.barriers > 0);
                assertEquals(0, f.gl.draws);
                f.backend.cancel();
            } finally {
                BufferUtils.destroyDirectBuffer(result);
                BufferUtils.destroyDirectBuffer(source.getData());
            }
        }
    }

    @Test
    void uniformAndStorageBufferCrossUseIsRejectedInBothOrders() {
        try (Fixture f = new Fixture()) {
            BufferObject first = buffer();
            BufferObject second = buffer();
            try {
                f.backend.begin(f.backend.newCommandList());
                f.backend.RGISetUniformBufferObject(0, first);
                assertThrows(UnsupportedOperationException.class, () -> f.backend.RGISetShaderStorageBufferObject(0, first));
                f.backend.RGISetShaderStorageBufferObject(0, second);
                assertThrows(UnsupportedOperationException.class, () -> f.backend.RGISetUniformBufferObject(0, second));
                f.backend.cancel();
            } finally {
                BufferUtils.destroyDirectBuffer(first.getData());
                BufferUtils.destroyDirectBuffer(second.getData());
            }
        }
    }

    @Test
    void cachedStorageRejectsSourceReenteringTheNativeDirectPath() {
        try (Fixture f = new Fixture()) {
            BufferObject source = buffer();
            try {
                f.backend.begin(f.backend.newCommandList());
                f.backend.RGISetShaderStorageBufferObject(0, source);
                source.setId(123);
                assertThrows(UnsupportedOperationException.class,
                        () -> f.backend.RGISetShaderStorageBufferObject(0, source));
                assertThrows(UnsupportedOperationException.class,
                        () -> f.backend.RGIUpdateShaderStorageBufferObjectData(source));
                f.backend.cancel();
            } finally {
                source.resetObject();
                BufferUtils.destroyDirectBuffer(source.getData());
            }
        }
    }

    @Test
    void coldLocalHistoryBindingDoesNotInitializeContentsAndExternalNativeHistoryIsRejected() {
        try (Fixture f = new Fixture()) {
            Texture3D history = new Texture3D(4, 4, 4, Image.Format.RGBA16F);
            history.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
            assertDoesNotThrow(() -> f.backend.RGISetTexture(0, history));
            LegacyRenderTargets.Storage storage = new LegacyRenderTargets.Storage(history.getImage(), history.getType(), 65536);
            assertTrue(storage.localUndefinedAllocation);
            assertThrows(IllegalStateException.class, () -> storage.requireSampled(false));
            assertThrows(IllegalStateException.class, () -> storage.require(0, 0, -1, -1));
            Texture3D external = new Texture3D(4, 4, 4, Image.Format.RGBA16F);
            external.getImage().setId(123);
            assertThrows(UnsupportedOperationException.class, () -> f.backend.RGISetTexture(1, external));
        }
    }

    @Test
    void imageDispatchProducesSamplingStorageWithoutDefiningCopyLoadPixels() {
        try (Fixture f = new Fixture()) {
            Texture3D output = new Texture3D(4, 4, 4, Image.Format.RGBA16F);
            output.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
            f.backend.begin(f.backend.newCommandList());
            f.backend.RGISetTextureImage(0, new TextureImage(output, TextureImage.Access.WriteOnly));
            Shader compute = new Shader();
            compute.addSource(Shader.ShaderType.Compute, "image", "uniform image3D m_Output; void main() {}", "", "GLSL430");
            compute.getUniform("m_Output").setValue(VarType.Int, 0);
            f.renderer.prepareShader(compute);
            f.renderer.dispatchCompute(1, 1, 1);
            assertDoesNotThrow(() -> f.backend.RGISetTextureImage(0,
                    new TextureImage(output, TextureImage.Access.ReadOnly)));
            assertDoesNotThrow(() -> f.backend.RGISetTexture(0, output));
            f.backend.cancel();
        }
    }

    private static BufferObject buffer() {
        BufferObject buffer = new BufferObject();
        ByteBuffer bytes = BufferUtils.createByteBuffer(16);
        bytes.putInt(0, 0).putInt(4, 7).putInt(8, 9).putInt(12, 13);
        buffer.setData(bytes);
        buffer.setRegions(Arrays.asList(new BufferRegion(0, 3), new BufferRegion(4, 7),
                new BufferRegion(8, 11), new BufferRegion(12, 15)));
        return buffer;
    }

    private static Shader shader() {
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Compute, "compute", "layout(std430) buffer m_Data { uint value[]; }; void main() {}", "", "GLSL430");
        return shader;
    }

    private static final class Fixture implements AutoCloseable {
        final Mock gl = new Mock();
        final GLRenderer deviceRenderer = new GLRenderer(gl.proxy(GL4.class), gl.proxy(GLExt.class), gl.proxy(GLFbo.class));
        final OpenGLDrv driver;
        final LegacyRecordingPlayback playback;
        final LegacyRecordingBackend backend;
        final RGIRenderer renderer;

        Fixture() {
            deviceRenderer.initialize();
            deviceRenderer.getCaps().add(Caps.OpenGL43);
            deviceRenderer.getCaps().add(Caps.OpenGL31);
            deviceRenderer.getCaps().add(Caps.UniformBufferObject);
            deviceRenderer.getCaps().add(Caps.ShaderStorageBufferObject);
            driver = (OpenGLDrv) deviceRenderer.getRGI();
            playback = new LegacyRecordingPlayback(driver);
            LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
            backend = new LegacyRecordingBackend(session, driver.RGIGetCaps(), driver.RGIGetLimits(),
                    driver.RGIIsLinearizeSrgbImages(), 1024, 1024 * 1024);
            renderer = new RGIRenderer(backend);
            backend.setReadbackHost(prefix -> {
                RGIGpuCompletion completion = prefix.tryExecuteTrackedResources(driver, playback);
                assertNotNull(completion);
                assertEquals(RGIGpuCompletion.Status.SUCCEEDED, completion.getStatus());
                driver.RGIRetireGpuCompletion(completion);
                playback.drainRetiredResources();
            });
        }

        void dispatch(Shader shader, BufferObject buffer) {
            backend.RGISetShaderStorageBufferObject(0, buffer);
            renderer.prepareShader(shader);
            renderer.dispatchCompute(1, 1, 1);
        }

        @Override
        public void close() {
            backend.close();
            playback.close();
            deviceRenderer.cleanup();
        }
    }

    private static final class Mock implements InvocationHandler {
        final LegacyUniformCaptureTest.Recording legacy = new LegacyUniformCaptureTest.Recording();
        final Map<Integer, Integer> bound = new HashMap<>();
        final Map<Integer, ByteBuffer> gpu = new HashMap<>();
        int storage;
        int dispatches;
        int draws;
        int barriers;
        int fullUploads;
        int partialUploads;
        int nativeCalls;
        int initialInteger;
        final java.util.List<Integer> barrierMasks = new java.util.ArrayList<>();

        <T> T proxy(Class<T> type) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, this));
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            nativeCalls++;
            switch (method.getName()) {
                case "glBindBuffer":
                    bound.put((Integer) args[0], (Integer) args[1]);
                    break;
                case "glBindBufferBase":
                    if ((Integer) args[0] == GL4.GL_SHADER_STORAGE_BUFFER) {
                        storage = (Integer) args[2];
                    }
                    break;
                case "glBufferData":
                    if (args[1] instanceof ByteBuffer) {
                        ByteBuffer source = ((ByteBuffer) args[1]).duplicate();
                        ByteBuffer bytes = ByteBuffer.allocate(source.remaining()).order(java.nio.ByteOrder.nativeOrder());
                        bytes.put(source).clear();
                        gpu.put(bound.get((Integer) args[0]), bytes);
                        fullUploads++;
                    }
                    break;
                case "glBufferSubData":
                    ByteBuffer destination = gpu.get(bound.get((Integer) args[0])).duplicate();
                    destination.position(((Number) args[1]).intValue());
                    destination.put(((ByteBuffer) args[2]).duplicate());
                    partialUploads++;
                    break;
                case "glDispatchCompute":
                    ByteBuffer written = gpu.get(storage);
                    written.putInt(0, written.getInt(0) + 1);
                    dispatches++;
                    break;
                case "glGetBufferSubData":
                    ByteBuffer read = gpu.get(bound.get((Integer) args[0])).duplicate();
                    ByteBuffer result = (ByteBuffer) args[2];
                    read.position(((Number) args[1]).intValue());
                    read.limit(read.position() + result.remaining());
                    result.put(read);
                    break;
                case "glGetBufferParameter":
                    return gpu.get(bound.get((Integer) args[0])).capacity();
                case "glMemoryBarrier":
                    barriers++;
                    barrierMasks.add((Integer) args[0]);
                    break;
                case "glDrawArrays":
                    draws++;
                    break;
                case "glClientWaitSync":
                    return GL4.GL_ALREADY_SIGNALED;
                case "glGetUniformiv":
                    ((int[]) args[2])[0] = initialInteger;
                    return null;
                case "glGetUniformfv":
                    return null;
                default:
                    break;
            }
            return legacy.invoke(proxy, method, args);
        }
    }
}
