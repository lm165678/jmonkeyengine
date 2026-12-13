/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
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
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyRecordingSessionTest {
    private final Mock nativeCalls = new Mock();
    private GLRenderer renderer;
    private OpenGLDrv driver;
    private LegacyRecordingPlayback playback;
    private LegacyRenderTargets.Output output;
    private final List<LegacyRecordingBackend> producers = new ArrayList<>();
    private final List<RGICommandList> batches = new ArrayList<>();

    @BeforeEach
    void initialize() {
        renderer = new GLRenderer(nativeCalls.proxy(GL4.class), nativeCalls.proxy(GLExt.class), nativeCalls.proxy(GLFbo.class));
        renderer.initialize();
        renderer.getCaps().add(Caps.OpenGL43);
        renderer.getCaps().add(Caps.UniformBufferObject);
        driver = (OpenGLDrv) renderer.getRGI();
        playback = new LegacyRecordingPlayback(driver);
        output = playback.declareCallerOwnedOutput(null, 40, 30, 1);
    }

    private LegacyRecordingBackend producer(LegacyRecordingSession session) {
        LegacyRecordingBackend backend = new LegacyRecordingBackend(session, driver.RGIGetCaps(), driver.RGIGetLimits(),
                driver.RGIIsLinearizeSrgbImages(), 1024, 1024);
        backend.setOutputTarget(output);
        producers.add(backend);
        return backend;
    }

    @AfterEach
    void cleanup() {
        for (RGICommandList batch : batches) {
            if (batch.getState() == RGICommandList.State.SEALED || batch.getState() == RGICommandList.State.RECORDING) {
                batch.discard();
            }
        }
        for (LegacyRecordingBackend backend : producers) {
            backend.close();
        }
        nativeCalls.signaled = true;
        for (RGIGpuCompletion completion : nativeCalls.submitted) {
            if (completion.getStatus() == RGIGpuCompletion.Status.PENDING) {
                driver.RGIPollGpuCompletion(completion);
            }
        }
        playback.close();
        renderer.cleanup();
    }

    private Shader shader() {
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "vertex", "attribute vec3 inPosition; uniform mat4 g_WorldViewProjectionMatrix; void main() {}", "", "GLSL100");
        shader.addSource(Shader.ShaderType.Fragment, "fragment", "uniform vec4 m_Color; uniform sampler2D m_Texture; void main() {}", "", "GLSL100");
        shader.getUniform("m_Color").setValue(VarType.Vector4, ColorRGBA.Red);
        shader.getUniform("g_WorldViewProjectionMatrix").setValue(VarType.Matrix4, new Matrix4f());
        shader.getUniform("m_Texture").setValue(VarType.Int, 0);
        return shader;
    }

    private Texture2D texture() {
        ByteBuffer data = BufferUtils.createByteBuffer(16);
        data.putInt(0, 7);
        Texture2D texture = new Texture2D(new Image(Image.Format.RGBA8, 2, 2, data, ColorSpace.Linear));
        texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        return texture;
    }

    private Mesh mesh() {
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0});
        return mesh;
    }

    private RGICommandList record(LegacyRecordingBackend backend, Shader shader, Mesh mesh, Texture2D texture) {
        RGIRenderer frontend = new RGIRenderer(backend);
        frontend.setViewPort(0, 0, 40, 30);
        RGICommandList batch = backend.newCommandList();
        batches.add(batch);
        backend.begin(batch);
        backend.RGISetTexture(0, texture);
        frontend.prepareRenderState(RenderState.DEFAULT);
        frontend.prepareShader(shader);
        frontend.renderMesh(mesh, 0, 1, null);
        backend.end();
        return batch;
    }

    private RGIGpuCompletion submit(RGICommandList batch) {
        RGIGpuCompletion completion = batch.tryExecuteTrackedResources(driver, playback);
        assertNotNull(completion);
        nativeCalls.submitted.add(completion);
        return completion;
    }

    @Test
    void pipelineCacheFreezesStateChangesAndSeparatesProgramVersionsAndTopology() {
        LegacyRecordingBackend backend = producer(playback.createRecordingSession(Thread.currentThread()));
        Shader source = shader();
        RenderState state = RenderState.DEFAULT.clone();
        var first = (LegacyRecordingBackend.Pipeline) backend.RGILegacyPipeline(source, state, Mesh.Mode.Triangles, 0, null);
        assertSame(first, backend.RGILegacyPipeline(source, state.clone(), Mesh.Mode.Triangles, 0, null));
        state.setWireframe(true);
        var changed = (LegacyRecordingBackend.Pipeline) backend.RGILegacyPipeline(source, state, Mesh.Mode.Triangles, 0, null);
        assertNotSame(first, changed);
        assertFalse(first.state.isWireframe());
        assertTrue(changed.state.isWireframe());
        assertNotSame(changed, backend.RGILegacyPipeline(source, state, Mesh.Mode.Lines, 0, null));
        assertNotSame(changed, backend.RGILegacyPipeline(source, state, Mesh.Mode.Triangles, 3, null));
        Shader.ShaderSource stage = source.getSources().iterator().next();
        stage.setSource(stage.getSource() + "\n// new program definition\n");
        var recompiled = (LegacyRecordingBackend.Pipeline) backend.RGILegacyPipeline(source, state, Mesh.Mode.Triangles, 0, null);
        assertNotSame(first.program, recompiled.program);
    }

    @Test
    void numericPayloadWaitsForAllCpuReplaysButNativeResourcesWaitForGpuCompletion() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        Mesh mesh = mesh();
        Texture2D texture = texture();
        RGICommandList first = record(backend, source, mesh, texture);
        RGICommandList second = record(backend, source, mesh, texture);
        backend.close();
        assertEquals(1, session.count(LegacyRecordingSession.Kind.UNIFORM));

        RGIGpuCompletion firstToken = submit(first);
        session.retention.drain();
        assertEquals(RGIGpuCompletion.Status.PENDING, firstToken.getStatus());
        assertEquals(1, session.count(LegacyRecordingSession.Kind.UNIFORM),
                "The second sealed batch still needs its numeric CPU payload");

        RGIGpuCompletion secondToken = submit(second);
        session.retention.drain();
        assertEquals(RGIGpuCompletion.Status.PENDING, secondToken.getStatus());
        assertEquals(0, session.count(LegacyRecordingSession.Kind.UNIFORM),
                "GL has consumed the CPU values even though both draws are still in flight");
        assertTrue(session.count(LegacyRecordingSession.Kind.PROGRAM) > 0);
        assertTrue(session.count(LegacyRecordingSession.Kind.VERTEX_BUFFER) > 0);
        assertTrue(session.count(LegacyRecordingSession.Kind.IMAGE) > 0);
        assertTrue(session.retention.gpuReferenceCount() > 0);

        nativeCalls.signaled = true;
        for (RGIGpuCompletion token : List.of(firstToken, secondToken)) {
            driver.RGIPollGpuCompletion(token);
            driver.RGIRetireGpuCompletion(token);
        }
        session.retention.drain();
        assertEquals(0, session.count(LegacyRecordingSession.Kind.PROGRAM));
        assertEquals(0, session.count(LegacyRecordingSession.Kind.VERTEX_BUFFER));
        assertEquals(0, session.count(LegacyRecordingSession.Kind.IMAGE));
    }

    @Test
    void cachedSamplerBindingsPreserveOrderAndOldVersionsWhenTheSourceChanges() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        backend.RGISetTexture(1, texture);
        LegacyRecordingBackend.Bindings first = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.RGISetTexture(0, texture);
        backend.RGISetTexture(1, texture);
        LegacyRecordingBackend.Bindings same = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertSame(first.textures.get(0), same.textures.get(0));
        backend.RGISetTexture(0, texture);
        LegacyRecordingBackend.Bindings reordered = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertEquals(List.of(0, 1), new ArrayList<>(first.textures.keySet()));
        assertEquals(List.of(1, 0), new ArrayList<>(reordered.textures.keySet()));
        texture.setMagFilter(Texture.MagFilter.Nearest);
        backend.RGISetTexture(0, texture);
        LegacyRecordingBackend.Bindings changed = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertNotSame(first.textures.get(0), changed.textures.get(0));
        assertSame(first.textures.get(1), changed.textures.get(1));
        assertThrows(UnsupportedOperationException.class, () -> first.textures.clear());
    }

    @Test
    void unchangedNumericStateIsSharedButChangedValuesKeepTheirOwnLifetime() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        LegacyRecordingBackend.Bindings first = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        LegacyRecordingBackend.Bindings same = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertSame(first.state, same.state);
        assertEquals(1, session.count(LegacyRecordingSession.Kind.UNIFORM));
        com.jme3.renderer.rgi.RGIGpuResourceRetention scope = session.retention.openRecordingScope();
        LegacyRecordingBackend.DrawBindings frozen = new LegacyRecordingBackend.DrawBindings(first);
        scope.retain(frozen);
        try {
            source.getUniform("m_Color").setValue(VarType.Vector4, ColorRGBA.Blue);
            LegacyRecordingBackend.Bindings changed = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
            assertNotSame(first.state, changed.state);
            session.retention.drain();
            assertEquals(2, session.count(LegacyRecordingSession.Kind.UNIFORM));
        } finally {
            scope.release(frozen);
        }
        session.retention.drain();
        assertEquals(1, session.count(LegacyRecordingSession.Kind.UNIFORM));
    }

    private RGICommandList beginBatch(LegacyRecordingBackend backend) {
        RGICommandList list = backend.newCommandList();
        batches.add(list);
        backend.begin(list);
        return list;
    }

    @Test
    void previousBatchUniformReuseRevalidatesCleanEditsAndKeepsInFlightValues() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        LegacyRecordingBackend.Program program = (LegacyRecordingBackend.Program) backend.RGILegacyShader(source);
        program.activeUniformNames = java.util.Set.of("m_Color", "g_WorldViewProjectionMatrix", "m_Texture");
        beginBatch(backend);
        source.getUniform("m_Color").setValue(VarType.Vector4, ColorRGBA.Red.clone());
        var red = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        source.getUniform("m_Color").setValue(VarType.Vector4, ColorRGBA.Blue.clone());
        var blue = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        var firstDraw = new LegacyRecordingBackend.DrawBindings(red);
        backend.end();
        beginBatch(backend);
        source.getUniform("m_Color").setValue(VarType.Vector4, ColorRGBA.Red.clone());
        assertSame(red, backend.RGILegacyShaderBindings(source));
        var nextDraw = new LegacyRecordingBackend.DrawBindings(red);
        assertSame(firstDraw.snapshot, nextDraw.snapshot);
        assertTrue(nextDraw.sequence > firstDraw.sequence,
                "A cached payload must not carry an earlier batch's ordering ticket");
        source.getUniform("m_Color").setValue(VarType.Vector4, ColorRGBA.Blue.clone());
        assertSame(blue, backend.RGILegacyShaderBindings(source));
        backend.end();
        assertEquals(2, session.count(LegacyRecordingSession.Kind.UNIFORM));

        var retained = session.retention.openRecordingScope();
        var inFlight = new LegacyRecordingBackend.DrawBindings(red);
        retained.retain(inFlight);
        try {
            beginBatch(backend);
            source.getUniform("m_Color").setValue(VarType.Vector4, ColorRGBA.Red.clone());
            source.getUniform("m_Color").clearUpdateNeeded();
            ((ColorRGBA) source.getUniform("m_Color").getValue()).r = .75f;
            var edited = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
            assertNotSame(red.state, edited.state);
            backend.end();
            playback.drainRetiredResources();
            assertFalse(session.live(red.state));
            assertTrue(session.retention.contains(red.state), "An in-flight version remains owned after retirement");
            assertFalse(session.live(blue.state));
            var before = red.uniforms.createExecutionUniforms();
            var after = edited.uniforms.createExecutionUniforms();
            try {
                assertEquals(1f, ((ColorRGBA) before[0].getValue()).r);
                assertEquals(.75f, ((ColorRGBA) after[0].getValue()).r);
                assertFalse(source.getUniform("m_Color").isUpdateNeeded());
            } finally {
                LegacyUniformSnapshot.releaseExecutionUniforms(before);
                LegacyUniformSnapshot.releaseExecutionUniforms(after);
            }
        } finally {
            retained.release(inFlight);
        }
        playback.drainRetiredResources();
        assertEquals(1, session.count(LegacyRecordingSession.Kind.UNIFORM));
    }

    @Test
    void previousBatchCacheCannotReplaceTheCurrentLogicalArrayTail() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        source.getUniform("m_array").setValue(VarType.FloatArray, new float[]{1, 2, 3});
        LegacyRecordingBackend.Program program = (LegacyRecordingBackend.Program) backend.RGILegacyShader(source);
        program.activeUniformNames = java.util.Set.of("m_array");
        beginBatch(backend);
        backend.RGILegacyShaderBindings(source);
        source.getUniform("m_array").setValue(VarType.FloatArray, new float[]{5, 6, 7});
        backend.RGILegacyShaderBindings(source);
        backend.end();
        beginBatch(backend);
        source.getUniform("m_array").setValue(VarType.FloatArray, new float[]{1});
        var updated = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        var values = updated.uniforms.createExecutionUniforms();
        try {
            float[] array = new float[values[0].getMultiData().remaining()];
            values[0].getMultiData().get(array);
            assertArrayEquals(new float[]{1, 6, 7}, array);
        } finally {
            LegacyUniformSnapshot.releaseExecutionUniforms(values);
        }
    }

    @Test
    void bindingCacheRevalidatesSamplingChangesAndRebuildsCollectedDescriptors() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        LegacyRecordingBackend.Program program = (LegacyRecordingBackend.Program) backend.RGILegacyShader(source);
        program.activeUniformNames = java.util.Set.of("m_Color", "g_WorldViewProjectionMatrix", "m_Texture");
        Texture2D texture = texture();
        beginBatch(backend);
        backend.RGISetTexture(0, texture);
        var first = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        beginBatch(backend);
        texture.setMagFilter(Texture.MagFilter.Nearest);
        backend.RGISetTexture(0, texture);
        var changed = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertNotSame(first, changed);
        assertNotSame(first.textures.get(0), changed.textures.get(0));
        assertSame(first.state, changed.state);
        backend.end();
        program.bindingCache.get(0).clear();
        beginBatch(backend);
        backend.RGISetTexture(0, texture);
        var rebuilt = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertNotSame(changed, rebuilt);
        assertSame(changed.textures.get(0), rebuilt.textures.get(0));
        assertSame(changed.state, rebuilt.state);
        backend.end();
    }

    @Test
    void failedBufferCaptureCanLeaveAnEmptyDescriptorCachePosition() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        beginBatch(backend);
        com.jme3.shader.bufferobject.BufferObject invalid = new com.jme3.shader.bufferobject.BufferObject();
        source.getBufferBlock("m_invalid").setBufferObject(
                com.jme3.shader.ShaderBufferBlock.BufferType.UniformBufferObject, invalid);
        assertThrows(IllegalArgumentException.class, () -> backend.RGILegacyShaderBindings(source));
        source.getBufferBlockMap().clear();
        assertDoesNotThrow(() -> backend.RGILegacyShaderBindings(source));
        backend.end();
    }

    @Test
    void uniformCacheRemainsBoundedAndDropsUnusedPositionsInTheNextBatch() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        LegacyRecordingBackend.Program program = (LegacyRecordingBackend.Program) backend.RGILegacyShader(source);
        program.activeUniformNames = java.util.Set.of("m_value");
        beginBatch(backend);
        for (int i = 0; i < 4200; i++) {
            source.getUniform("m_value").setValue(VarType.Float, (float) i);
            backend.RGILegacyShaderBindings(source);
        }
        backend.end();
        playback.drainRetiredResources();
        assertTrue(session.count(LegacyRecordingSession.Kind.UNIFORM) <= 4097);
        beginBatch(backend);
        backend.end();
        playback.drainRetiredResources();
        assertEquals(1, session.count(LegacyRecordingSession.Kind.UNIFORM));
        backend.close();
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.UNIFORM));
        assertEquals(0, session.count(LegacyRecordingSession.Kind.UNIFORM));
    }

    @Test
    void largeDrawBatchReusesStableValuesAndReplacesOnlyTheEditedPosition() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        var program = (LegacyRecordingBackend.Program) backend.RGILegacyShader(source);
        program.activeUniformNames = java.util.Set.of("m_value");
        var previous = new LegacyRecordingBackend.Bindings[3200];
        beginBatch(backend);
        for (int i = 0; i < previous.length; i++) {
            source.getUniform("m_value").setValue(VarType.Float, (float) i);
            previous[i] = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        }
        backend.end();
        beginBatch(backend);
        for (int i = 0; i < previous.length; i++) {
            source.getUniform("m_value").setValue(VarType.Float, (float) i);
            assertSame(previous[i], backend.RGILegacyShaderBindings(source));
        }
        backend.end();
        beginBatch(backend);
        for (int i = 0; i < previous.length; i++) {
            source.getUniform("m_value").setValue(VarType.Float, i == 3100 ? -1f : (float) i);
            var current = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
            if (i == 3100) {
                assertNotSame(previous[i].state, current.state);
            } else {
                assertSame(previous[i], current);
            }
        }
        backend.end();
        playback.drainRetiredResources();
        assertEquals(3200, session.count(LegacyRecordingSession.Kind.UNIFORM));
        backend.close();
        playback.drainRetiredResources();
        assertEquals(0, session.count(LegacyRecordingSession.Kind.UNIFORM));
        assertEquals(0, session.used(LegacyRecordingSession.Kind.UNIFORM));
    }

    @Test
    void aggregateCacheLimitAllowsUncachedDrawsAndReturnsCreditsWhenProgramsDisappear() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader[] sources = {shader(), shader(), shader()};
        for (Shader source : sources) {
            var program = (LegacyRecordingBackend.Program) backend.RGILegacyShader(source);
            program.activeUniformNames = java.util.Set.of("m_value");
        }
        beginBatch(backend);
        for (Shader source : sources) {
            for (int i = 0; i < 3200; i++) {
                source.getUniform("m_value").setValue(VarType.Float, (float) i);
                backend.RGILegacyShaderBindings(source);
            }
        }
        backend.end();
        playback.drainRetiredResources();
        assertTrue(session.count(LegacyRecordingSession.Kind.UNIFORM) <= 8195);
        beginBatch(backend);
        backend.end();
        playback.drainRetiredResources();
        assertEquals(3, session.count(LegacyRecordingSession.Kind.UNIFORM));
        Shader remaining = sources[2];
        var previous = new LegacyRecordingBackend.Bindings[3200];
        beginBatch(backend);
        for (int i = 0; i < previous.length; i++) {
            remaining.getUniform("m_value").setValue(VarType.Float, (float) i);
            previous[i] = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(remaining);
        }
        backend.end();
        beginBatch(backend);
        for (int i = 0; i < previous.length; i++) {
            remaining.getUniform("m_value").setValue(VarType.Float, (float) i);
            assertSame(previous[i], backend.RGILegacyShaderBindings(remaining));
        }
        backend.end();
        backend.close();
        playback.drainRetiredResources();
        assertEquals(0, session.count(LegacyRecordingSession.Kind.UNIFORM));
    }

    @Test
    void inlineBindingsRetainAliasedTexturesAndRejectReleasingTheirNativeRoots() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        backend.RGISetTexture(1, texture);
        LegacyRecordingBackend.Bindings prepared = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(shader());
        LegacyRecordingBackend.DrawBindings draw = new LegacyRecordingBackend.DrawBindings(prepared);
        var scope = session.retention.openRecordingScope();
        scope.retain(draw);
        try {
            assertThrows(IllegalStateException.class, () -> scope.release(draw.snapshot.program));
            assertThrows(IllegalStateException.class, () -> scope.release(draw.snapshot.state));
            assertThrows(IllegalStateException.class,
                    () -> scope.release(new LegacyRecordingBackend.DrawBindings(prepared)));
            LegacyRecordingSession foreign = playback.createRecordingSession(Thread.currentThread());
            producer(foreign);
            assertThrows(IllegalArgumentException.class, () -> foreign.retention.openRecordingScope().retain(draw));
            backend.close();
            playback.drainRetiredResources();
            assertEquals(16, session.used(LegacyRecordingSession.Kind.IMAGE));
        } finally {
            scope.release(draw);
        }
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
        assertEquals(0, session.count(LegacyRecordingSession.Kind.PROGRAM));
        assertEquals(0, session.count(LegacyRecordingSession.Kind.UNIFORM));
    }

    @Test
    void linkedSamplerSelectionKeepsActiveStorageAliasesInTheirOriginalBindingOrder() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        source.getUniform("m_Sampler").setValue(VarType.Int, 0);
        Texture2D active = texture();
        Texture2D unused = texture();
        Texture2D alias = new Texture2D(active.getImage());
        alias.setWrap(Texture.WrapMode.Repeat);
        backend.RGISetTexture(0, active);
        backend.RGISetTexture(1, unused);
        backend.RGISetTexture(3, alias);
        var program = (LegacyRecordingBackend.Program) backend.RGILegacyShader(source);
        program.samplerSelection = new LegacyTextureUnitSelection(new String[]{"m_Sampler"}, new int[]{0});
        var first = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertEquals(List.of(0, 3), new ArrayList<>(first.textures.keySet()));
        assertEquals(List.of(0, 3), new ArrayList<>(first.playbackTextures.keySet()));
        assertFalse(first.textures.containsKey(1));
        assertTrue(java.util.Arrays.asList(first.dependencies).contains(first.textures.get(3)));
        source.getUniform("m_Sampler").setValue(VarType.Int, 1);
        var second = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertEquals(List.of(1), new ArrayList<>(second.playbackTextures.keySet()));
        assertEquals(List.of(0, 3), new ArrayList<>(first.playbackTextures.keySet()));
        source.getUniform("m_Sampler").setValue(VarType.Int, 0);
        backend.RGISetTexture(0, active);
        var reordered = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertEquals(List.of(3, 0), new ArrayList<>(reordered.playbackTextures.keySet()));
    }

    @Test
    void imageSelectionKeepsActiveAccessStateAndIgnoresUnrelatedPassBindings() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        source.getUniform("m_Image").setValue(VarType.Int, 0);
        Texture2D active = texture();
        backend.RGISetTextureImage(0,
                new com.jme3.texture.TextureImage(active, com.jme3.texture.TextureImage.Access.ReadWrite));
        backend.RGISetTextureImage(2,
                new com.jme3.texture.TextureImage(texture(), com.jme3.texture.TextureImage.Access.ReadWrite));
        var program = (LegacyRecordingBackend.Program) backend.RGILegacyShader(source);
        program.activeUniformNames = java.util.Set.of("m_value", "m_Image");
        program.samplerSelection = new LegacyTextureUnitSelection(new String[0], new int[0]);
        program.imageSelection = new LegacyTextureUnitSelection(new String[]{"m_Image"}, new int[]{2});
        beginBatch(backend);
        var first = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        assertEquals(List.of(0), new ArrayList<>(first.images.keySet()));
        assertTrue(first.textures.isEmpty());
        backend.RGISetTextureImage(2,
                new com.jme3.texture.TextureImage(texture(), com.jme3.texture.TextureImage.Access.ReadWrite));
        beginBatch(backend);
        var unchanged = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        assertSame(first, unchanged);
        backend.RGISetTextureImage(0,
                new com.jme3.texture.TextureImage(active, com.jme3.texture.TextureImage.Access.ReadOnly));
        beginBatch(backend);
        var changed = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        assertNotSame(first, changed);
        assertTrue(first.images.get(0).view.writes());
        assertFalse(changed.images.get(0).view.writes());
        source.getUniform("m_Image").setValue(VarType.Int, 2);
        beginBatch(backend);
        var otherUnit = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        assertEquals(List.of(2), new ArrayList<>(otherUnit.images.keySet()));
        source.getUniform("m_Image").setValue(VarType.Int, -1);
        beginBatch(backend);
        var invalid = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        assertEquals(List.of(0, 2), new ArrayList<>(invalid.images.keySet()));
    }

    @Test
    void identicalCpuTextureUpdatesKeepBindingsStableUntilStorageIsExposedToGpuViews() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        var first = ((LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source)).textures.get(0);
        texture.getImage().setUpdateNeeded();
        backend.RGISetTexture(0, texture);
        var unchanged = ((LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source)).textures.get(0);
        assertSame(first, unchanged);
        assertEquals(1, backend.capturedImageVersions());
        backend.RGISetTextureImage(0,
                new com.jme3.texture.TextureImage(texture, com.jme3.texture.TextureImage.Access.ReadOnly));
        texture.getImage().setUpdateNeeded();
        backend.RGISetTexture(0, texture);
        var exposed = ((LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source)).textures.get(0);
        assertNotSame(first.version, exposed.version);
        assertTrue(texture.getImage().isUpdateNeeded());
    }

    @Test
    void unchangedImageBindingsReuseTheirRetainedSamplerAndRevalidateAccessAndSamplingChanges() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        Texture2D texture = texture();
        var image = new com.jme3.texture.TextureImage(texture, com.jme3.texture.TextureImage.Access.ReadWrite);
        backend.RGISetTextureImage(0, image);
        var first = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.RGISetTextureImage(0,
                new com.jme3.texture.TextureImage(texture, com.jme3.texture.TextureImage.Access.ReadWrite));
        var repeated = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertSame(first.images.get(0), repeated.images.get(0));
        assertSame(first.textures.get(0), repeated.textures.get(0));
        assertEquals(1, session.count(LegacyRecordingSession.Kind.SAMPLER));
        image.setAccess(com.jme3.texture.TextureImage.Access.ReadOnly);
        backend.RGISetTextureImage(0, image);
        var readOnly = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertNotSame(first.images.get(0), readOnly.images.get(0));
        assertSame(first.images.get(0).texture, readOnly.images.get(0).texture);
        assertTrue(first.images.get(0).view.writes());
        assertFalse(readOnly.images.get(0).view.writes());
        texture.setWrap(Texture.WrapMode.Repeat);
        backend.RGISetTextureImage(0, image);
        var changed = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertNotSame(readOnly.images.get(0).texture, changed.images.get(0).texture);
        assertSame(readOnly.images.get(0).view.storage(), changed.images.get(0).view.storage());
    }

    @Test
    void bindingCacheIgnoresUnrelatedTextureChangesButTracksSharedSamplingStateAndOrder() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        source.getUniform("m_Sampler").setValue(VarType.Int, 0);
        Texture2D active = texture();
        backend.RGISetTexture(0, active);
        backend.RGISetTexture(1, texture());
        var program = (LegacyRecordingBackend.Program) backend.RGILegacyShader(source);
        program.activeUniformNames = java.util.Set.of("m_value", "m_Sampler");
        program.samplerSelection = new LegacyTextureUnitSelection(new String[]{"m_Sampler"}, new int[]{0});
        beginBatch(backend);
        var first = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        backend.RGISetTexture(1, texture());
        beginBatch(backend);
        var unchanged = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        assertSame(first, unchanged);
        assertEquals(List.of(0), new ArrayList<>(unchanged.textures.keySet()));
        Texture2D alias = new Texture2D(active.getImage());
        alias.setWrap(Texture.WrapMode.Repeat);
        backend.RGISetTexture(3, alias);
        beginBatch(backend);
        var shared = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        assertNotSame(first, shared);
        assertEquals(List.of(0, 3), new ArrayList<>(shared.textures.keySet()));
        backend.RGISetTexture(0, active);
        beginBatch(backend);
        var reordered = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        assertNotSame(shared, reordered);
        assertEquals(List.of(3, 0), new ArrayList<>(reordered.textures.keySet()));
        alias.setWrap(Texture.WrapMode.Clamp);
        backend.RGISetTexture(3, alias);
        beginBatch(backend);
        var changed = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        assertNotSame(reordered, changed);
        assertEquals(List.of(0, 3), new ArrayList<>(changed.textures.keySet()));
    }

    @Test
    void bindingCacheRevalidatesMissingUnitsAndSamplerChangesWithSharedStorage() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        source.getUniform("m_Sampler").setValue(VarType.Int, 2);
        var program = (LegacyRecordingBackend.Program) backend.RGILegacyShader(source);
        program.activeUniformNames = java.util.Set.of("m_value", "m_Sampler");
        program.samplerSelection = new LegacyTextureUnitSelection(new String[]{"m_Sampler"}, new int[]{0});
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        beginBatch(backend);
        var missing = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        assertTrue(missing.textures.isEmpty());
        backend.RGISetTexture(2, texture);
        beginBatch(backend);
        var bound = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        assertNotSame(missing, bound);
        assertEquals(List.of(0, 2), new ArrayList<>(bound.textures.keySet()));
        source.getUniform("m_Sampler").setValue(VarType.Int, 0);
        beginBatch(backend);
        var reassigned = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        assertNotSame(bound, reassigned);
        assertEquals(2, bound.uniforms.samplerUnit("m_Sampler", -1));
        assertEquals(0, reassigned.uniforms.samplerUnit("m_Sampler", -1));
        backend.RGISetTexture(0, texture());
        beginBatch(backend);
        var replaced = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        assertNotSame(reassigned, replaced);
        assertEquals(List.of(0), new ArrayList<>(replaced.textures.keySet()));
        assertNotSame(reassigned.textures.get(0).version, replaced.textures.get(0).version);
    }

    @Test
    void linkedSamplerSelectionPreservesDefaultsAndLeavesInvalidUnitsForPlaybackValidation() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        backend.RGISetTexture(0, texture());
        backend.RGISetTexture(2, texture());
        var program = (LegacyRecordingBackend.Program) backend.RGILegacyShader(source);
        program.samplerSelection = new LegacyTextureUnitSelection(new String[]{"m_Sampler"}, new int[]{2});
        var initial = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertEquals(List.of(2), new ArrayList<>(initial.playbackTextures.keySet()));
        source.getUniform("m_Sampler").setValue(VarType.Int, 0);
        var explicit = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertEquals(List.of(0), new ArrayList<>(explicit.playbackTextures.keySet()));
        source.getUniform("m_Sampler").setValue(VarType.Int, -1);
        var invalid = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertSame(invalid.textures, invalid.playbackTextures);
        source.getUniform("m_Sampler").setValue(VarType.Int, 1);
        var missing = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        assertTrue(missing.playbackTextures.isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> LegacyRecordingPlayback.validateSampler(0x8B5E, 1, missing.textures));
    }

    @Test
    void linkingInvalidatesColdBindingCacheEvenWhenUniformValuesAndTextureSlotsStayUnchanged() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        backend.RGISetTexture(0, texture());
        var program = (LegacyRecordingBackend.Program) backend.RGILegacyShader(source);
        program.activeUniformNames = java.util.Set.of("m_value");
        beginBatch(backend);
        var cold = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        program.samplerSelection = new LegacyTextureUnitSelection(new String[0], new int[0]);
        beginBatch(backend);
        var linked = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        backend.end();
        assertNotSame(cold, linked);
        assertSame(cold.uniforms, linked.uniforms);
        assertFalse(cold.playbackTextures.isEmpty());
        assertTrue(linked.playbackTextures.isEmpty());
        assertEquals(2, linked.dependencies.length);
    }

    @Test
    void cachedBindingRootsRevalidateRetirementAcrossScopesAndKeepExistingHolds() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        backend.RGISetTexture(1, texture);
        LegacyRecordingBackend.Bindings prepared = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(shader());
        LegacyRecordingBackend.DrawBindings first = new LegacyRecordingBackend.DrawBindings(prepared);
        LegacyRecordingBackend.DrawBindings second = new LegacyRecordingBackend.DrawBindings(prepared);
        var firstScope = session.retention.openRecordingScope();
        var secondScope = session.retention.openRecordingScope();
        firstScope.retain(first);
        secondScope.retain(second);
        firstScope.release(first);
        backend.close();
        playback.drainRetiredResources();
        assertEquals(16, session.used(LegacyRecordingSession.Kind.IMAGE));
        assertThrows(IllegalArgumentException.class,
                () -> firstScope.retain(new LegacyRecordingBackend.DrawBindings(prepared)));
        assertThrows(IllegalArgumentException.class, () -> secondScope.retain(second));
        assertThrows(IllegalStateException.class, () -> secondScope.release(second.snapshot.program));
        secondScope.release(second);
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
        assertEquals(0, session.count(LegacyRecordingSession.Kind.PROGRAM));
        assertEquals(0, session.count(LegacyRecordingSession.Kind.UNIFORM));
    }

    @Test
    void cachedBindingRootsCannotReviveAfterRegistryInvalidationAndReregistration() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        LegacyRecordingBackend.Bindings prepared = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(shader());
        var scope = session.retention.openRecordingScope();
        var first = new LegacyRecordingBackend.DrawBindings(prepared);
        scope.retain(first);
        scope.release(first);
        session.retention.invalidate();
        session.retention.registerSnapshotVersion(prepared.program);
        session.retention.registerSnapshotVersion(prepared.state);
        assertThrows(IllegalArgumentException.class,
                () -> scope.retain(new LegacyRecordingBackend.DrawBindings(prepared)));
        backend.close();
        playback.drainRetiredResources();
        assertEquals(0, session.count(LegacyRecordingSession.Kind.PROGRAM));
        assertEquals(0, session.count(LegacyRecordingSession.Kind.UNIFORM));
    }

    @Test
    void boundExecutionEpochExpiresOnSubmissionAndChangesWhenTheSameScopeIsReused() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        var prepared = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(shader());
        var draw = new LegacyRecordingBackend.DrawBindings(prepared);
        var scope = session.retention.openRecordingScope();
        scope.retain(draw);
        assertTrue(scope.tryBeginGpuUse(driver));
        Object first = session.retention.requireTrackedExecution(draw);
        assertEquals(Object.class, first.getClass(), "A cached epoch must not retain the GPU dependency array");
        assertDoesNotThrow(() -> session.retention.requireExecutionEpoch(first));
        assertThrows(IllegalStateException.class, () -> scope.release(draw));
        RGIGpuCompletion firstCompletion = scope.submitGpuUse();
        assertThrows(IllegalStateException.class, () -> session.retention.requireExecutionEpoch(first));
        assertTrue(scope.tryBeginGpuUse(driver));
        Object second = session.retention.requireTrackedExecution(draw);
        assertNotSame(first, second);
        assertThrows(IllegalStateException.class, () -> session.retention.requireExecutionEpoch(first));
        assertDoesNotThrow(() -> session.retention.requireExecutionEpoch(second));
        RGIGpuCompletion secondCompletion = scope.submitGpuUse();
        scope.release(draw);
        nativeCalls.signaled = true;
        for (RGIGpuCompletion completion : List.of(firstCompletion, secondCompletion)) {
            driver.RGIPollGpuCompletion(completion);
            driver.RGIRetireGpuCompletion(completion);
        }
        backend.close();
        playback.drainRetiredResources();
        assertEquals(0, session.count(LegacyRecordingSession.Kind.PROGRAM));
        assertEquals(0, session.count(LegacyRecordingSession.Kind.UNIFORM));
    }

    @Test
    void frozenDrawOwnershipRemainsPrivateWhenOtherScopesReleaseAndSourcesRetire() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader source = shader();
        var prepared = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source);
        var draw = new LegacyRecordingBackend.DrawBindings(prepared);
        var foreign = new LegacyRecordingBackend.DrawBindings(prepared);
        var first = session.retention.openRecordingScope();
        var second = session.retention.openRecordingScope();
        first.retain(draw);
        second.retain(draw);
        second.retain(foreign);
        backend.RGIDeleteShader(source);
        assertTrue(first.tryBeginGpuUse(driver));
        try {
            Object epoch = session.retention.requireTrackedExecution(draw);
            assertThrows(IllegalStateException.class, () -> session.retention.requireTrackedExecution(foreign));
            second.tryReleaseRecordingScope();
            assertSame(epoch, session.retention.requireTrackedExecution(draw));
            assertThrows(IllegalStateException.class, first::tryReleaseRecordingScope);
            assertThrows(IllegalStateException.class, () -> first.release(draw));
        } finally {
            RGIGpuCompletion completion = first.submitGpuUse();
            first.tryReleaseRecordingScope();
            nativeCalls.signaled = true;
            driver.RGIPollGpuCompletion(completion);
            driver.RGIRetireGpuCompletion(completion);
        }
        assertThrows(IllegalStateException.class, () -> session.retention.requireTrackedExecution(draw));
        playback.drainRetiredResources();
        assertEquals(0, session.count(LegacyRecordingSession.Kind.PROGRAM));
        assertEquals(0, session.count(LegacyRecordingSession.Kind.UNIFORM));
    }

    @Test
    void inlineTargetsRequireTheirExactScopeAndCannotReleaseTheUnderlyingOutputLease() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        var target = new LegacyRenderTargets.Target(null, output, backend.uniformChain, 0, session, true);
        var unrecorded = new LegacyRenderTargets.Target(null, output, backend.uniformChain, 0, session, true);
        var first = session.retention.openRecordingScope();
        var second = session.retention.openRecordingScope();
        first.retain(target);
        second.retain(target);
        assertThrows(IllegalStateException.class, () -> first.release(target.inlineRoot));
        assertThrows(IllegalStateException.class, () -> first.release(unrecorded));
        assertTrue(first.tryBeginGpuUse(driver));
        assertNotNull(session.retention.requireTrackedExecution(target));
        assertThrows(IllegalStateException.class, () -> session.retention.requireTrackedExecution(unrecorded));
        RGIGpuCompletion completion = first.submitGpuUse();
        first.release(target);
        assertTrue(second.tryBeginGpuUse(driver));
        assertNotNull(session.retention.requireTrackedExecution(target));
        RGIGpuCompletion nextCompletion = second.submitGpuUse();
        second.release(target);
        assertThrows(IllegalStateException.class, () -> second.release(target));
        nativeCalls.signaled = true;
        for (RGIGpuCompletion token : List.of(completion, nextCompletion)) {
            driver.RGIPollGpuCompletion(token);
            driver.RGIRetireGpuCompletion(token);
        }
        playback.retireCallerOwnedOutput(output);
        playback.drainRetiredResources();
        assertThrows(IllegalArgumentException.class, () -> first.retain(target));
        assertEquals(0, session.count(LegacyRecordingSession.Kind.TRANSIENT));
    }

    @Test
    void inlineTargetFromAnotherSessionCannotBorrowItsOutputOwnership() {
        LegacyRecordingSession first = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(first);
        LegacyRecordingSession second = playback.createRecordingSession(Thread.currentThread());
        producer(second);
        var target = new LegacyRenderTargets.Target(null, output, backend.uniformChain, 0, first, true);
        var scope = second.retention.openRecordingScope();
        int before = second.count(LegacyRecordingSession.Kind.TRANSIENT);
        assertThrows(IllegalArgumentException.class, () -> scope.retain(target));
        assertEquals(before, second.count(LegacyRecordingSession.Kind.TRANSIENT));
    }

    @Test
    void repeatedTargetCommandsKeepOnlyTheLayoutAndOutputLeaseInTheNativeRegistry() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        var framebuffer = new com.jme3.texture.FrameBuffer(4, 4, 1);
        framebuffer.addColorTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        RGICommandList batch = backend.newCommandList();
        batches.add(batch);
        backend.begin(batch);
        for (int i = 0; i < 100; i++) {
            backend.RGISetFrameBuffer(framebuffer);
            backend.RGIClearBuffers(true, false, false);
            backend.RGISetFrameBuffer(null);
        }
        backend.end();
        assertEquals(1, session.count(LegacyRecordingSession.Kind.TRANSIENT),
                "Repeated target commands must not register per-command native versions");
        assertEquals(1, session.count(LegacyRecordingSession.Kind.LAYOUT));
        backend.RGIDeleteFrameBuffer(framebuffer);
        nativeCalls.signaled = false;
        RGIGpuCompletion completion = submit(batch);
        playback.drainRetiredResources();
        assertEquals(1, session.count(LegacyRecordingSession.Kind.LAYOUT));
        nativeCalls.signaled = true;
        driver.RGIPollGpuCompletion(completion);
        driver.RGIRetireGpuCompletion(completion);
        playback.drainRetiredResources();
        assertEquals(0, session.count(LegacyRecordingSession.Kind.LAYOUT));
    }

    @Test
    void inlineBindingPreflightFailureDoesNotLeakEarlierNativeRoots() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        LegacyRecordingSession foreign = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend other = producer(foreign);
        LegacyRecordingBackend.Bindings first = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(shader());
        LegacyRecordingBackend.Bindings second = (LegacyRecordingBackend.Bindings) other.RGILegacyShaderBindings(shader());
        LegacyRecordingBackend.Bindings invalid = new LegacyRecordingBackend.Bindings(backend, first.program,
                first.uniforms, second.state, java.util.Collections.emptyMap(), first.uniformBuffers);
        var scope = session.retention.openRecordingScope();
        assertThrows(IllegalArgumentException.class,
                () -> scope.retain(new LegacyRecordingBackend.DrawBindings(invalid)));
        backend.close();
        other.close();
        playback.drainRetiredResources();
        assertEquals(0, session.count(LegacyRecordingSession.Kind.PROGRAM));
        assertEquals(0, session.count(LegacyRecordingSession.Kind.UNIFORM));
    }

    @Test
    void inlinePipelineHoldsItsProgramWithoutExposingAnUnownedRelease() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        LegacyRecordingBackend.Pipeline template = (LegacyRecordingBackend.Pipeline) backend.RGILegacyPipeline(
                shader(), com.jme3.material.RenderState.DEFAULT, Mesh.Mode.Triangles, 0, null);
        LegacyRecordingBackend.DrawPipeline draw = new LegacyRecordingBackend.DrawPipeline(template);
        var scope = session.retention.openRecordingScope();
        scope.retain(draw);
        scope.retain(draw);
        int remaining = 2;
        try {
            assertThrows(IllegalStateException.class, () -> scope.release(template.program));
            assertThrows(IllegalStateException.class,
                    () -> scope.release(new LegacyRecordingBackend.DrawPipeline(template)));
            scope.retain(template.program);
            scope.release(template.program);
            LegacyRecordingSession foreign = playback.createRecordingSession(Thread.currentThread());
            producer(foreign);
            assertThrows(IllegalArgumentException.class, () -> foreign.retention.openRecordingScope().retain(draw));
            backend.close();
            playback.drainRetiredResources();
            assertTrue(session.count(LegacyRecordingSession.Kind.PROGRAM) > 0);
            scope.release(draw);
            remaining--;
            playback.drainRetiredResources();
            assertTrue(session.count(LegacyRecordingSession.Kind.PROGRAM) > 0);
        } finally {
            while (remaining > 0) {
                scope.release(draw);
                remaining--;
            }
        }
        playback.drainRetiredResources();
        assertEquals(0, session.count(LegacyRecordingSession.Kind.PROGRAM));
    }

    @Test
    void reusedMetadataDoesNotReviveRetiredHandlesOrInheritTheirDependencies() throws ReflectiveOperationException {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        producer(session);
        com.jme3.renderer.rgi.RGIResource root = new com.jme3.renderer.rgi.RGIResource() { };
        com.jme3.renderer.rgi.RGIResource old = new com.jme3.renderer.rgi.RGIResource() { };
        com.jme3.renderer.rgi.RGIResource next = new com.jme3.renderer.rgi.RGIResource() { };
        session.register(root, null, LegacyRecordingSession.Kind.IMAGE, 16);
        session.register(old, null, LegacyRecordingSession.Kind.SAMPLER, 0, root);
        session.pin(old).close();
        var nodesField = session.getClass().getDeclaredField("nodes");
        nodesField.setAccessible(true);
        Object metadata = ((java.util.Map<?, ?>) nodesField.get(session)).get(old);
        var resourceField = metadata.getClass().getDeclaredField("resource");
        resourceField.setAccessible(true);
        session.retire(old);
        playback.drainRetiredResources();
        // Device retirement must not clear a producer's local traversal view.
        assertSame(old, resourceField.get(metadata));
        session.register(next, null, LegacyRecordingSession.Kind.IMAGE, 32);
        assertThrows(IllegalArgumentException.class, () -> session.pin(old));
        LegacyRecordingSession.ProducerPin pin = session.pin(next);
        session.retire(root);
        playback.drainRetiredResources();
        assertFalse(session.live(root));
        assertEquals(32, session.used(LegacyRecordingSession.Kind.IMAGE));
        session.retire(next);
        pin.close();
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
    }

    @Test
    void closedPinCannotReleaseResourcesOwnedByAReusedBuffer() throws Exception {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        producer(session);
        com.jme3.renderer.rgi.RGIResource first = new com.jme3.renderer.rgi.RGIResource() { };
        com.jme3.renderer.rgi.RGIResource second = new com.jme3.renderer.rgi.RGIResource() { };
        session.register(first, new Object(), LegacyRecordingSession.Kind.IMAGE, 16);
        session.register(second, new Object(), LegacyRecordingSession.Kind.IMAGE, 16);
        LegacyRecordingSession.ProducerPin closed = session.pin(first);
        closed.close();
        LegacyRecordingSession.ProducerPin active = session.pin(second);
        session.retire(second);
        closed.close();
        playback.drainRetiredResources();
        assertTrue(session.live(second));
        for (String name : new String[]{"leaf", "members"}) {
            var field = closed.getClass().getDeclaredField(name);
            field.setAccessible(true);
            assertNull(field.get(closed), "A closed pin must release its metadata");
        }
        assertNull(producerSource(session, first));
        active.close();
        playback.drainRetiredResources();
        assertFalse(session.live(second));
        session.retire(first);
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
    }

    @Test
    void collectedSourceRetiresItsDependentsOnlyAfterProducerAndCommandHoldsEnd() throws Exception {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        producer(session);
        var storage = new com.jme3.renderer.rgi.RGIResource() { };
        var wrapper = new com.jme3.renderer.rgi.RGIResource() { };
        Object source = new Object();
        session.register(storage, source, LegacyRecordingSession.Kind.IMAGE, 16);
        session.register(wrapper, null, LegacyRecordingSession.Kind.SAMPLER, 0, storage);
        var pin = session.pin(wrapper);
        var scope = session.retention.openRecordingScope();
        scope.retain(wrapper);
        java.lang.ref.Reference<?> notification = sourceReference(session, storage);
        notification.clear();
        assertTrue(notification.enqueue());
        session.sweepWeakSources();
        assertTrue(session.live(storage));
        pin.close();
        assertFalse(session.live(storage));
        assertFalse(session.live(wrapper));
        playback.drainRetiredResources();
        assertEquals(16, session.used(LegacyRecordingSession.Kind.IMAGE));
        scope.release(wrapper);
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
        assertEquals(0, session.count(LegacyRecordingSession.Kind.SAMPLER));
        java.lang.ref.Reference.reachabilityFence(source);
    }

    @Test
    void oldSourceNotificationCannotRetireReregisteredResourceIdentity() throws Exception {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        producer(session);
        var resource = new com.jme3.renderer.rgi.RGIResource() { };
        Object oldSource = new Object();
        Object newSource = new Object();
        session.register(resource, oldSource, LegacyRecordingSession.Kind.IMAGE, 16);
        java.lang.ref.Reference<?> oldNotification = sourceReference(session, resource);
        session.retire(resource);
        playback.drainRetiredResources();
        session.register(resource, newSource, LegacyRecordingSession.Kind.IMAGE, 32);
        assertTrue(oldNotification.enqueue());
        session.sweepWeakSources();
        playback.drainRetiredResources();
        assertTrue(session.live(resource));
        assertEquals(32, session.used(LegacyRecordingSession.Kind.IMAGE));
        session.retire(resource);
        playback.drainRetiredResources();
        java.lang.ref.Reference.reachabilityFence(oldSource);
        java.lang.ref.Reference.reachabilityFence(newSource);
    }

    @Test
    void failedCollectedSourceRetirementRetriesAfterItsNotificationHasBeenConsumed() throws Exception {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        producer(session);
        var resource = new com.jme3.renderer.rgi.RGIResource() { };
        Object source = new Object();
        session.register(resource, source, LegacyRecordingSession.Kind.IMAGE, 16);
        java.lang.ref.Reference<?> notification = sourceReference(session, resource);
        notification.clear();
        assertTrue(notification.enqueue());
        var busy = OpenGLResourceRetention.class.getDeclaredField("gpuOperation");
        busy.setAccessible(true);
        busy.setBoolean(session.retention, true);
        try {
            assertThrows(IllegalStateException.class, session::sweepWeakSources);
            assertTrue(session.live(resource));
        } finally {
            busy.setBoolean(session.retention, false);
        }
        session.sweepWeakSources();
        playback.drainRetiredResources();
        assertFalse(session.live(resource));
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
        java.lang.ref.Reference.reachabilityFence(source);
    }

    private java.lang.ref.Reference<?> sourceReference(LegacyRecordingSession session,
            com.jme3.renderer.rgi.RGIResource resource) throws ReflectiveOperationException {
        var nodesField = LegacyRecordingSession.class.getDeclaredField("nodes");
        nodesField.setAccessible(true);
        Object node = ((java.util.Map<?, ?>) nodesField.get(session)).get(resource);
        var sourceField = node.getClass().getDeclaredField("source");
        sourceField.setAccessible(true);
        return (java.lang.ref.Reference<?>) sourceField.get(node);
    }

    private Object producerSource(LegacyRecordingSession session,
            com.jme3.renderer.rgi.RGIResource resource) throws ReflectiveOperationException {
        var nodesField = LegacyRecordingSession.class.getDeclaredField("nodes");
        nodesField.setAccessible(true);
        Object node = ((java.util.Map<?, ?>) nodesField.get(session)).get(resource);
        var sourceField = node.getClass().getDeclaredField("producerSource");
        sourceField.setAccessible(true);
        return sourceField.get(node);
    }

    @Test
    void failedProducerPinRetirementDropsEveryPinAndSourceBeforeRetryingMetadata() throws Exception {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        producer(session);
        com.jme3.renderer.rgi.RGIResource resource = new com.jme3.renderer.rgi.RGIResource() { };
        session.register(resource, new Object(), LegacyRecordingSession.Kind.IMAGE, 16);
        LegacyRecordingSession.ProducerPin pin = session.pin(resource);
        session.retire(resource);
        var busy = OpenGLResourceRetention.class.getDeclaredField("gpuOperation");
        busy.setAccessible(true);
        busy.setBoolean(session.retention, true);
        try {
            assertThrows(IllegalStateException.class, pin::close);
            assertDoesNotThrow(pin::close);
            for (String name : new String[]{"leaf", "members"}) {
                var field = pin.getClass().getDeclaredField(name);
                field.setAccessible(true);
                assertNull(field.get(pin), "Failed retirement must still release the pin's source");
            }
            assertNull(producerSource(session, resource));
        } finally {
            busy.setBoolean(session.retention, false);
        }
        session.sweepWeakSources();
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
    }

    @Test
    void producerPinsDelayRetirementOfSharedDependenciesUntilTheLastSlotReleases() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        producer(session);
        com.jme3.renderer.rgi.RGIResource storage = new com.jme3.renderer.rgi.RGIResource() { };
        com.jme3.renderer.rgi.RGIResource wrapper = new com.jme3.renderer.rgi.RGIResource() { };
        session.register(storage, null, LegacyRecordingSession.Kind.IMAGE, 16);
        session.register(wrapper, null, LegacyRecordingSession.Kind.SAMPLER, 0, storage);
        LegacyRecordingSession.ProducerPin first = session.pin(wrapper);
        LegacyRecordingSession.ProducerPin second = session.pin(wrapper, storage);
        session.retire(storage);
        session.retire(wrapper);
        assertTrue(session.live(storage));
        assertTrue(session.live(wrapper));
        first.close();
        first.close();
        playback.drainRetiredResources();
        assertTrue(session.live(wrapper));
        assertEquals(16, session.used(LegacyRecordingSession.Kind.IMAGE));
        second.close();
        assertFalse(session.live(wrapper));
        assertFalse(session.live(storage));
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
        assertEquals(0, session.count(LegacyRecordingSession.Kind.SAMPLER));
    }

    @Test
    void cachedPlansShareSourceOwnershipOnlyWhileTicketsAreLive() throws Exception {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        producer(session);
        var storage = new com.jme3.renderer.rgi.RGIResource() { };
        var wrapper = new com.jme3.renderer.rgi.RGIResource() { };
        Object source = new Object();
        session.register(storage, source, LegacyRecordingSession.Kind.IMAGE, 16);
        session.register(wrapper, null, LegacyRecordingSession.Kind.SAMPLER, 0, storage);
        var plan = session.planPins(new com.jme3.renderer.rgi.RGIResource[]{wrapper, storage, wrapper});
        assertNull(producerSource(session, storage), "An idle plan must not prevent source collection");
        var first = plan.acquire();
        var second = session.pin(storage);
        var third = session.pin(wrapper);
        assertSame(source, producerSource(session, storage));
        first.close();
        second.close();
        assertSame(source, producerSource(session, storage), "The remaining dependency pin still owns the source");
        third.close();
        assertNull(producerSource(session, storage));
        try (var next = plan.acquire()) {
            assertSame(source, producerSource(session, storage), "Reacquisition must restore source ownership");
        }
        assertNull(producerSource(session, storage));
        session.retire(wrapper);
        session.retire(storage);
        playback.drainRetiredResources();
        assertThrows(IllegalArgumentException.class, plan::acquire);
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
        java.lang.ref.Reference.reachabilityFence(source);
    }

    @Test
    void failedGroupRetirementDropsEverySourceEvenWhenOneMemberFails() throws Exception {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        producer(session);
        var first = new com.jme3.renderer.rgi.RGIResource() { };
        var second = new com.jme3.renderer.rgi.RGIResource() { };
        session.register(first, new Object(), LegacyRecordingSession.Kind.IMAGE, 16);
        session.register(second, new Object(), LegacyRecordingSession.Kind.IMAGE, 16);
        var pin = session.pin(first, second);
        session.retire(first);
        session.retire(second);
        var busy = OpenGLResourceRetention.class.getDeclaredField("gpuOperation");
        busy.setAccessible(true);
        busy.setBoolean(session.retention, true);
        try {
            assertThrows(IllegalStateException.class, pin::close);
            assertDoesNotThrow(pin::close);
            assertNull(producerSource(session, first));
            assertNull(producerSource(session, second));
        } finally {
            busy.setBoolean(session.retention, false);
        }
        session.sweepWeakSources();
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
    }

    @Test
    void cachedProducerPinPlanRechecksRetirementAndCannotReviveReRegisteredHandles() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        producer(session);
        com.jme3.renderer.rgi.RGIResource storage = new com.jme3.renderer.rgi.RGIResource() { };
        com.jme3.renderer.rgi.RGIResource wrapper = new com.jme3.renderer.rgi.RGIResource() { };
        session.register(storage, null, LegacyRecordingSession.Kind.IMAGE, 16);
        session.register(wrapper, null, LegacyRecordingSession.Kind.SAMPLER, 0, storage);
        var plan = session.planPins(new com.jme3.renderer.rgi.RGIResource[]{wrapper, storage, wrapper});
        var first = plan.acquire();
        var second = plan.acquire();
        session.retire(wrapper);
        session.retire(storage);
        first.close();
        playback.drainRetiredResources();
        assertTrue(session.live(wrapper));
        second.close();
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
        assertThrows(IllegalArgumentException.class, plan::acquire);
        session.register(storage, null, LegacyRecordingSession.Kind.IMAGE, 32);
        session.register(wrapper, null, LegacyRecordingSession.Kind.SAMPLER, 0, storage);
        assertThrows(IllegalArgumentException.class, plan::acquire);
        session.planPins(new com.jme3.renderer.rgi.RGIResource[]{wrapper}).acquire().close();
        session.retire(wrapper);
        session.retire(storage);
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
    }

    @Test
    void failedCachedPinAcquisitionDoesNotKeepEarlierLiveMembersPinned() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        producer(session);
        com.jme3.renderer.rgi.RGIResource first = new com.jme3.renderer.rgi.RGIResource() { };
        com.jme3.renderer.rgi.RGIResource second = new com.jme3.renderer.rgi.RGIResource() { };
        session.register(first, null, LegacyRecordingSession.Kind.IMAGE, 16);
        session.register(second, null, LegacyRecordingSession.Kind.IMAGE, 32);
        var plan = session.planPins(new com.jme3.renderer.rgi.RGIResource[]{first, second});
        session.retire(second);
        playback.drainRetiredResources();
        assertThrows(IllegalArgumentException.class, plan::acquire);
        session.retire(first);
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
    }

    @Test
    void failedPinPreflightDoesNotHoldEarlierValidDependencies() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        producer(session);
        com.jme3.renderer.rgi.RGIResource valid = new com.jme3.renderer.rgi.RGIResource() { };
        com.jme3.renderer.rgi.RGIResource missing = new com.jme3.renderer.rgi.RGIResource() { };
        session.register(valid, null, LegacyRecordingSession.Kind.IMAGE, 16);
        assertThrows(IllegalArgumentException.class, () -> session.pin(valid, missing));
        LegacyRecordingSession.ProducerPin recovered = session.pin(valid);
        session.retire(valid);
        playback.drainRetiredResources();
        assertEquals(16, session.used(LegacyRecordingSession.Kind.IMAGE));
        recovered.close();
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
    }

    @Test
    void repeatedOverlappingPinPlansKeepSharedSourcesAliveAndRollbackFailedAcquisition() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        producer(session);
        com.jme3.renderer.rgi.RGIResource storage = new com.jme3.renderer.rgi.RGIResource() { };
        com.jme3.renderer.rgi.RGIResource first = new com.jme3.renderer.rgi.RGIResource() { };
        com.jme3.renderer.rgi.RGIResource second = new com.jme3.renderer.rgi.RGIResource() { };
        com.jme3.renderer.rgi.RGIResource missing = new com.jme3.renderer.rgi.RGIResource() { };
        session.register(storage, null, LegacyRecordingSession.Kind.IMAGE, 16);
        session.register(first, null, LegacyRecordingSession.Kind.SAMPLER, 0, storage);
        session.register(second, null, LegacyRecordingSession.Kind.SAMPLER, 0, storage);
        for (int i = 0; i < 10; i++) {
            session.pin(first, second, first, storage).close();
        }
        assertThrows(IllegalArgumentException.class, () -> session.pin(first, second, missing));
        LegacyRecordingSession.ProducerPin a = session.pin(first, second, first, storage);
        LegacyRecordingSession.ProducerPin b = session.pin(second, storage);
        session.retire(storage);
        session.retire(first);
        session.retire(second);
        a.close();
        playback.drainRetiredResources();
        assertFalse(session.live(first));
        assertTrue(session.live(second));
        assertTrue(session.live(storage));
        b.close();
        playback.drainRetiredResources();
        assertEquals(0, session.count(LegacyRecordingSession.Kind.SAMPLER));
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
        assertThrows(IllegalArgumentException.class, () -> session.pin(first, second));
    }

    @Test
    void stoppedProducerSealedBatchSurvivesUnloadAndGpuHoldsDelayDeletionAndBudgetRefund() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Texture2D texture = texture();
        Mesh mesh = mesh();
        RGICommandList batch = record(backend, shader(), mesh, texture);
        backend.close();
        texture.setImage(new Texture2D(8, 8, Image.Format.RGBA8).getImage());
        ((FloatBuffer) mesh.getBuffer(VertexBuffer.Type.Position).getData()).put(0, 99);
        assertThrows(IllegalStateException.class, playback::close);
        RGIGpuCompletion completion = submit(batch);
        assertEquals(1, nativeCalls.draws);
        playback.drainRetiredResources();
        assertEquals(0, nativeCalls.textureDeletes);
        assertEquals(16, session.used(LegacyRecordingSession.Kind.IMAGE));
        nativeCalls.signaled = true;
        assertEquals(RGIGpuCompletion.Status.SUCCEEDED, driver.RGIPollGpuCompletion(completion));
        driver.RGIRetireGpuCompletion(completion);
        playback.drainRetiredResources();
        assertEquals(1, nativeCalls.textureDeletes);
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
        assertEquals(0, session.used(LegacyRecordingSession.Kind.INPUT));
        session.closeOnDevice();
    }

    @Test
    void plainReplayCannotBypassGpuOwnershipAndSessionFactoryRejectsForeignLists() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        assertThrows(IllegalArgumentException.class, () -> backend.begin(new RGICommandList(com.jme3.renderer.rgi.RGIResourceRetention.callerOwned())));
        RGICommandList batch = record(backend, shader(), mesh(), texture());
        assertThrows(IllegalStateException.class, () -> batch.execute(playback));
        assertEquals(0, nativeCalls.draws);
        assertEquals(0, nativeCalls.legacy.createdPrograms.size());
    }

    @Test
    void dynamicImagesAndTransientDrawMetadataReturnLiveBudgetAfterGpuRetirement() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader shader = shader();
        Mesh mesh = mesh();
        Texture2D texture = texture();
        nativeCalls.signaled = true;
        for (int frame = 0; frame < 128; frame++) {
            texture.getImage().getData(0).put(0, (byte) frame);
            texture.getImage().setUpdateNeeded();
            RGIGpuCompletion completion = submit(record(backend, shader, mesh, texture));
            driver.RGIPollGpuCompletion(completion);
            driver.RGIRetireGpuCompletion(completion);
            playback.drainRetiredResources();
            assertEquals(16, session.used(LegacyRecordingSession.Kind.IMAGE));
        }
        assertEquals(128, nativeCalls.draws);
        assertEquals(127, nativeCalls.textureDeletes);
        backend.close();
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
        session.closeOnDevice();
    }

    @Test
    void retiredOutputEpochMetadataWaitsForGpuThenReturnsItsBudgetWithoutClosingProducer() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Shader shader = shader();
        Mesh mesh = mesh();
        Texture2D texture = texture();
        for (int epoch = 0; epoch < 300; epoch++) {
            if (epoch != 0) {
                output = playback.declareCallerOwnedOutput(null, 40, 30, epoch + 1);
                backend.setOutputTarget(output);
            }
            nativeCalls.signaled = false;
            RGIGpuCompletion completion = submit(record(backend, shader, mesh, texture));
            playback.retireCallerOwnedOutput(output);
            playback.drainRetiredResources();
            assertTrue(session.count(LegacyRecordingSession.Kind.TRANSIENT) > 0);
            nativeCalls.signaled = true;
            driver.RGIPollGpuCompletion(completion);
            driver.RGIRetireGpuCompletion(completion);
            playback.drainRetiredResources();
            assertEquals(0, session.count(LegacyRecordingSession.Kind.TRANSIENT));
        }
        assertEquals(300, nativeCalls.draws);
        assertEquals(0, nativeCalls.textureDeletes);
    }

    @Test
    void duplicateRegistrationPreservesOriginalOwnershipAndCharge() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        producer(session);
        com.jme3.renderer.rgi.RGIResource resource = new com.jme3.renderer.rgi.RGIResource() { };
        session.register(resource, null, LegacyRecordingSession.Kind.TRANSIENT, 19);
        assertThrows(IllegalArgumentException.class, () -> session.register(resource, null,
                LegacyRecordingSession.Kind.TRANSIENT, 37));
        assertTrue(session.live(resource));
        assertEquals(19, session.used(LegacyRecordingSession.Kind.TRANSIENT));
        assertEquals(1, session.count(LegacyRecordingSession.Kind.TRANSIENT));
        session.retire(resource);
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.TRANSIENT));
    }

    @Test
    void configuredImageBudgetIsSharedByCpuAndGpuVersionsAcrossSessions() {
        playback.close();
        long bytes = 65 * 1024 * 1024L;
        playback = new LegacyRecordingPlayback(driver, 1024, bytes, 2);
        output = playback.declareCallerOwnedOutput(null, 40, 30, 2);
        LegacyRecordingSession firstSession = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingSession secondSession = playback.createRecordingSession(Thread.currentThread());
        producer(firstSession);
        producer(secondSession);
        com.jme3.renderer.rgi.RGIResource first = new com.jme3.renderer.rgi.RGIResource() { };
        firstSession.register(first, null, LegacyRecordingSession.Kind.IMAGE, bytes);
        assertEquals(0, secondSession.remaining(LegacyRecordingSession.Kind.GPU_IMAGE));
        assertThrows(IllegalStateException.class, () -> secondSession.register(
                new com.jme3.renderer.rgi.RGIResource() { }, null, LegacyRecordingSession.Kind.GPU_IMAGE, 1));
        firstSession.retire(first);
        playback.drainRetiredResources();
        assertEquals(bytes, secondSession.remaining(LegacyRecordingSession.Kind.GPU_IMAGE));
        secondSession.register(new com.jme3.renderer.rgi.RGIResource() { }, null, LegacyRecordingSession.Kind.GPU_IMAGE, bytes);
    }

    @Test
    void nativeImageDeletionFailureKeepsChargeUntilRetrySucceeds() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        nativeCalls.signaled = true;
        RGIGpuCompletion completion = submit(record(backend, shader(), mesh(), texture()));
        driver.RGIPollGpuCompletion(completion);
        driver.RGIRetireGpuCompletion(completion);
        backend.close();
        nativeCalls.deleteTextureFailures = 1;
        assertThrows(IllegalStateException.class, playback::drainRetiredResources);
        assertEquals(16, session.used(LegacyRecordingSession.Kind.IMAGE));
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
    }

    @Test
    void sampledCpuVersionPatchAndLaterFramebufferAliasOneAllocationAndFreezePatchBytes() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Texture2D texture = texture();
        Shader shader = shader();
        Mesh mesh = mesh();
        RGIRenderer frontend = new RGIRenderer(backend);
        frontend.setViewPort(0, 0, 40, 30);
        RGICommandList batch = backend.newCommandList();
        batches.add(batch);
        backend.begin(batch);
        backend.RGISetTexture(0, texture);
        frontend.prepareRenderState(RenderState.DEFAULT);
        frontend.prepareShader(shader);
        frontend.renderMesh(mesh, 0, 1, null);
        Texture2D source = texture();
        source.getImage().getData(0).put(0, (byte) 83);
        backend.RGIModifyTexture(texture, source.getImage(), 1, 0, 0, 0, 1, 1);
        source.getImage().getData(0).put(0, (byte) 11);
        com.jme3.texture.FrameBuffer fb = new com.jme3.texture.FrameBuffer(2, 2, 1);
        fb.addColorTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(texture));
        backend.RGISetFrameBuffer(fb);
        backend.RGISetFrameBuffer(null);
        backend.RGISetViewPort(0, 0, 40, 30);
        frontend.prepareShader(shader);
        frontend.renderMesh(mesh, 0, 1, null);
        backend.end();
        RGIGpuCompletion completion = submit(batch);
        assertEquals(2, nativeCalls.draws);
        assertEquals(List.of(40, 40), nativeCalls.drawViewportWidths);
        assertEquals(1, nativeCalls.textureInitializations);
        assertEquals(1, nativeCalls.patches.size());
        assertEquals(83, nativeCalls.patches.get(0)[0]);
        assertEquals(nativeCalls.patchTexture, nativeCalls.attachedTexture);
        assertEquals(nativeCalls.patchTexture, nativeCalls.currentTexture);
        assertEquals(4, session.used(LegacyRecordingSession.Kind.TRANSIENT));
        nativeCalls.signaled = true;
        driver.RGIPollGpuCompletion(completion);
        driver.RGIRetireGpuCompletion(completion);
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.TRANSIENT));
    }

    @Test
    void oddRgbPatchUsesTightSingleRowsAndRejectsUndefinedDestinationRemainder() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        ByteBuffer pixels = BufferUtils.createByteBuffer(6);
        pixels.put(new byte[]{1, 2, 3, 4, 5, 6}).flip();
        Image source = new Image(Image.Format.RGB8, 1, 2, pixels, ColorSpace.Linear);
        Texture2D texture = texture();
        RGICommandList batch = backend.newCommandList();
        batches.add(batch);
        backend.begin(batch);
        backend.RGIModifyTexture(texture, source, 1, 0, 0, 0, 1, 2);
        backend.end();
        RGIGpuCompletion completion = submit(batch);
        assertEquals(2, nativeCalls.patches.size());
        assertEquals(List.of(1, 1), nativeCalls.patchHeights);
        assertEquals(1, nativeCalls.textureInitializations);
        nativeCalls.signaled = true;
        driver.RGIPollGpuCompletion(completion);
        driver.RGIRetireGpuCompletion(completion);
        playback.drainRetiredResources();
        Texture2D unknown = new Texture2D(4, 4, Image.Format.RGBA8);
        RGICommandList invalid = backend.newCommandList();
        batches.add(invalid);
        backend.begin(invalid);
        assertThrows(IllegalStateException.class, () -> backend.RGIModifyTexture(unknown, source, 0, 0, 0, 0, 1, 2));
        backend.cancel();
    }

    @Test
    void consecutiveDrawsShareStateButViewportAndInterveningCommandsRestoreIt() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        RGIRenderer frontend = new RGIRenderer(backend);
        Shader source = shader();
        Mesh mesh = mesh();
        RGICommandList batch = beginBatch(backend);
        backend.RGISetTexture(0, texture());
        backend.RGISetViewPort(0, 0, 40, 30);
        frontend.prepareRenderState(RenderState.DEFAULT);
        frontend.prepareShader(source);
        frontend.renderMesh(mesh, 0, 1, null);
        int first = batch.getCommandCount();
        frontend.renderMesh(mesh, 0, 1, null);
        assertEquals(first + 2, batch.getCommandCount(), "Only bindings and draw change");
        backend.RGISetViewPort(1, 1, 20, 15);
        frontend.renderMesh(mesh, 0, 1, null);
        assertEquals(first + 5, batch.getCommandCount(), "Viewport change publishes a new pipeline");
        frontend.renderMesh(mesh, 0, 1, null);
        assertEquals(first + 7, batch.getCommandCount());
        batch.RGISetScissor(false, 0, 0, 0, 0);
        int interrupted = batch.getCommandCount();
        frontend.renderMesh(mesh, 0, 1, null);
        assertEquals(interrupted + 4, batch.getCommandCount(), "An intervening command forces all draw state");
        backend.end();
        submit(batch);
        assertEquals(List.of(40, 40, 20, 20, 20), nativeCalls.drawViewportWidths);

        RGICommandList next = beginBatch(backend);
        backend.RGISetViewPort(0, 0, 40, 30);
        frontend.prepareRenderState(RenderState.DEFAULT);
        frontend.prepareShader(source);
        frontend.renderMesh(mesh, 0, 1, null);
        backend.end();
        submit(next);
        assertEquals(List.of(40, 40, 20, 20, 20, 40), nativeCalls.drawViewportWidths);
    }

    @Test
    void repeatedFramebufferBindPreservesCustomViewportButChangedLayoutResetsIt() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        Texture2D texture = texture();
        Shader shader = shader();
        Mesh mesh = mesh();
        com.jme3.texture.FrameBuffer fb = new com.jme3.texture.FrameBuffer(8, 6, 1);
        fb.addColorTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        RGIRenderer frontend = new RGIRenderer(backend);
        RGICommandList batch = backend.newCommandList();
        batches.add(batch);
        backend.begin(batch);
        backend.RGISetTexture(0, texture);
        backend.RGISetFrameBuffer(fb);
        backend.RGISetViewPort(1, 1, 3, 2);
        backend.RGISetFrameBuffer(fb);
        frontend.prepareRenderState(RenderState.DEFAULT);
        frontend.prepareShader(shader);
        frontend.renderMesh(mesh, 0, 1, null);
        fb.setSrgb(true);
        backend.RGISetFrameBuffer(fb);
        frontend.renderMesh(mesh, 0, 1, null);
        backend.end();
        submit(batch);
        assertEquals(List.of(3, 8), nativeCalls.drawViewportWidths);
    }

    @Test
    void failedNativeFenceRetirementKeepsVersionsAndBudgetUntilSuccessfulRetry() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        RGICommandList batch = record(backend, shader(), mesh(), texture());
        backend.close();
        RGIGpuCompletion completion = submit(batch);
        nativeCalls.signaled = true;
        driver.RGIPollGpuCompletion(completion);
        nativeCalls.deleteSyncFailures = 1;
        assertThrows(IllegalStateException.class, () -> driver.RGIRetireGpuCompletion(completion));
        assertEquals(0, nativeCalls.textureDeletes);
        assertEquals(16, session.used(LegacyRecordingSession.Kind.IMAGE));
        driver.RGIRetireGpuCompletion(completion);
        playback.drainRetiredResources();
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
        session.closeOnDevice();
    }

    @Test
    void lostContextStopsActiveProducerWithoutNativeDeletesAndAllowsCancellationThenResetRetry() {
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = producer(session);
        record(backend, shader(), mesh(), texture());
        Shader cached = shader();
        beginBatch(backend);
        backend.RGILegacyShaderBindings(cached);
        cached.getUniform("m_Color").setValue(VarType.Vector4, ColorRGBA.Blue);
        backend.RGILegacyShaderBindings(cached);
        backend.end();
        assertThrows(IllegalStateException.class, driver::RGIResetGLObjects);
        assertThrows(IllegalStateException.class, backend::newCommandList);
        for (RGICommandList batch : batches) {
            batch.discard();
        }
        backend.close();
        driver.RGIResetGLObjects();
        assertEquals(0, nativeCalls.textureDeletes);
        assertEquals(0, nativeCalls.draws);
    }

    private static final class Mock implements InvocationHandler {
        final LegacyUniformCaptureTest.Recording legacy = new LegacyUniformCaptureTest.Recording();
        final List<RGIGpuCompletion> submitted = new ArrayList<>();
        boolean signaled;
        int draws;
        int textureDeletes;
        int deleteSyncFailures;
        int deleteTextureFailures;
        int currentTexture;
        int attachedTexture;
        int patchTexture;
        int textureInitializations;
        int viewportWidth;
        final List<Integer> drawViewportWidths = new ArrayList<>();
        final List<byte[]> patches = new ArrayList<>();
        final List<Integer> patchHeights = new ArrayList<>();

        <T> T proxy(Class<T> type) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, this));
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "glClientWaitSync":
                    return signaled ? GL4.GL_ALREADY_SIGNALED : GL4.GL_TIMEOUT_EXPIRED;
                case "glDeleteSync":
                    if (deleteSyncFailures-- > 0) {
                        throw new IllegalStateException("Injected native sync retirement failure");
                    }
                    break;
                case "glGetUniformfv":
                case "glGetUniformiv":
                    return null;
                case "glDrawArrays":
                    draws++;
                    drawViewportWidths.add(viewportWidth);
                    break;
                case "glViewport":
                    viewportWidth = (Integer) args[2];
                    break;
                case "glDeleteTextures":
                    if (deleteTextureFailures-- > 0) {
                        throw new IllegalStateException("Injected native texture deletion failure");
                    }
                    textureDeletes++;
                    break;
                case "glBindTexture":
                    currentTexture = (Integer) args[1];
                    break;
                case "glFramebufferTexture2DEXT":
                    attachedTexture = (Integer) args[3];
                    break;
                case "glTexImage2D":
                    textureInitializations++;
                    break;
                case "glTexSubImage2D":
                    ByteBuffer data = ((ByteBuffer) args[8]).duplicate();
                    byte[] copy = new byte[data.remaining()];
                    data.get(copy);
                    patches.add(copy);
                    patchHeights.add((Integer) args[5]);
                    patchTexture = currentTexture;
                    break;
                default:
                    break;
            }
            return legacy.invoke(proxy, method, args);
        }
    }
}
