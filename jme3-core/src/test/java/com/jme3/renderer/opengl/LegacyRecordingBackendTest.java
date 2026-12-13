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
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.renderer.rgi.RGIResourceRetention;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.ShaderBufferBlock;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.shader.VarType;
import com.jme3.texture.Texture2D;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Texture;
import com.jme3.texture.Image;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyRecordingBackendTest {
    @Test
    void weakCacheQueriesUseIdentityAndNeverKeepTheLookupSource() throws ReflectiveOperationException {
        LegacyRecordingBackend.WeakIdentityMap<Object, String> cache = new LegacyRecordingBackend.WeakIdentityMap<>();
        java.util.function.Supplier<Object> key = () -> new Object() {
            @Override
            public int hashCode() {
                throw new AssertionError("Source hashCode must not run");
            }

            @Override
            public boolean equals(Object other) {
                throw new AssertionError("Source equals must not run");
            }
        };
        Object first = key.get();
        Object second = key.get();
        cache.put(first, "first");
        cache.put(second, "second");
        assertEquals("first", cache.get(first));
        assertEquals("second", cache.get(second));
        assertNull(cache.get(key.get()));
        assertEquals("first", cache.remove(first));
        assertNull(cache.get(first));
        assertEquals("second", cache.get(second));
        var lookupField = cache.getClass().getDeclaredField("lookup");
        lookupField.setAccessible(true);
        Object lookup = lookupField.get(cache);
        var sourceField = lookup.getClass().getDeclaredField("source");
        sourceField.setAccessible(true);
        assertNull(sourceField.get(lookup));
    }

    private Recording nativeCalls;
    private GLRenderer deviceRenderer;
    private OpenGLDrv driver;
    private LegacyRecordingPlayback playback;
    private LegacyRenderTargets.Output output;

    @BeforeEach
    void initialize() {
        nativeCalls = new Recording();
        deviceRenderer = new GLRenderer(nativeCalls.proxy(GL4.class), nativeCalls.proxy(GLExt.class),
                nativeCalls.proxy(GLFbo.class));
        deviceRenderer.initialize();
        deviceRenderer.getCaps().add(Caps.OpenGL43);
        deviceRenderer.getCaps().add(Caps.TextureArray);
        deviceRenderer.getCaps().add(Caps.UniformBufferObject);
        driver = (OpenGLDrv) deviceRenderer.getRGI();
        playback = new LegacyRecordingPlayback(driver);
        output = playback.declareCallerOwnedOutput(null, 80, 60, 1);
    }

    @AfterEach
    void cleanup() {
        playback.close();
        deviceRenderer.cleanup();
    }

    @Test
    void rendererSubmissionRecordsStableValuesAndReusesMeshBytesAcrossAba() {
        Shader source = shader();
        Mesh mesh = mesh();
        RGICommandList list = list();
        LegacyRecordingBackend backend = backend();
        RGIRenderer renderer = new RGIRenderer(backend);
        renderer.setViewPort(0, 0, 80, 60);
        backend.begin(list);
        draw(renderer, source, mesh, ColorRGBA.Red, -2);
        draw(renderer, source, mesh, ColorRGBA.Blue, 3);
        draw(renderer, source, mesh, ColorRGBA.Red, -2);
        backend.end();
        assertEquals(1, backend.capturedVertexVersions());
        assertEquals(36, backend.capturedVertexBytes());
        assertTrue(mesh.getBuffer(VertexBuffer.Type.Position).isUpdateNeeded());
        backend.close();
        source.getUniform("m_Color").setValue(VarType.Vector4, ColorRGBA.Green);
        ((FloatBuffer) mesh.getBuffer(VertexBuffer.Type.Position).getData()).put(0, 99);
        mesh.getBuffer(VertexBuffer.Type.Position).setUpdateNeeded();
        list.execute(playback);
        assertEquals(3, nativeCalls.colors.size());
        assertArrayEquals(new float[]{1, 0, 0, 1}, nativeCalls.colors.get(0));
        assertArrayEquals(new float[]{0, 0, 1, 1}, nativeCalls.colors.get(1));
        assertArrayEquals(nativeCalls.colors.get(0), nativeCalls.colors.get(2));
        assertEquals(-2, nativeCalls.matrices.get(0)[12]);
        assertEquals(3, nativeCalls.matrices.get(1)[12]);
        assertEquals(-2, nativeCalls.matrices.get(2)[12]);
        assertEquals(1, nativeCalls.uploads.size());
        assertEquals(0, nativeCalls.uploads.get(0)[0]);
        assertEquals(-1, source.getId());
        assertEquals(-1, mesh.getBuffer(VertexBuffer.Type.Position).getId());
        assertEquals(-2, source.getUniform("m_Color").getLocation());
        assertEquals(1, nativeCalls.legacy.livePrograms.size());
    }

    @Test
    void unchangedPrivateUniformsDoNotUploadAgainAndAbaStillRestoresBothValues() {
        try (LegacyRecordingBackend backend = backend()) {
            Shader source = shader();
            Mesh mesh = mesh();
            RGIRenderer renderer = new RGIRenderer(backend);
            renderer.setViewPort(0, 0, 40, 30);
            RGICommandList commands = list();
            backend.begin(commands);
            draw(renderer, source, mesh, ColorRGBA.Red, 0);
            draw(renderer, source, mesh, ColorRGBA.Red, 0);
            draw(renderer, source, mesh, ColorRGBA.Red, 1);
            draw(renderer, source, mesh, ColorRGBA.Blue, 1);
            draw(renderer, source, mesh, ColorRGBA.Red, 0);
            backend.end();
            commands.execute(playback);
            assertEquals(5, nativeCalls.colors.size());
            assertEquals(3, nativeCalls.colorUploads);
            assertEquals(3, nativeCalls.matrixUploads);
            assertArrayEquals(new float[]{1, 0, 0, 1}, nativeCalls.colors.get(4));
            assertEquals(1, nativeCalls.matrices.get(2)[12]);
            assertEquals(1, nativeCalls.matrices.get(3)[12]);
            assertEquals(0, nativeCalls.matrices.get(4)[12]);
        }
    }

    @Test
    void dynamicMeshVersionsRemainIndependentAndDeviceMirrorsAreReused() {
        Shader source = shader();
        Mesh mesh = mesh();
        LegacyRecordingBackend backend = backend();
        RGIRenderer renderer = new RGIRenderer(backend);
        renderer.setViewPort(0, 0, 40, 30);
        RGICommandList first = list();
        backend.begin(first);
        draw(renderer, source, mesh, ColorRGBA.Red, 0);
        backend.end();
        FloatBuffer positions = (FloatBuffer) mesh.getBuffer(VertexBuffer.Type.Position).getData();
        positions.put(0, 7);
        mesh.getBuffer(VertexBuffer.Type.Position).setUpdateNeeded();
        RGICommandList second = list();
        backend.begin(second);
        draw(renderer, source, mesh, ColorRGBA.Blue, 0);
        draw(renderer, source, mesh, ColorRGBA.Blue, 0);
        backend.end();
        assertEquals(2, backend.capturedVertexVersions());
        backend.close();
        first.execute(playback);
        second.execute(playback);
        assertEquals(2, nativeCalls.uploads.size());
        assertEquals(0, nativeCalls.uploads.get(0)[0]);
        assertEquals(7, nativeCalls.uploads.get(1)[0]);
        assertEquals(1, nativeCalls.legacy.livePrograms.size());
        playback.close();
        assertTrue(nativeCalls.legacy.livePrograms.isEmpty());
        assertTrue(nativeCalls.legacy.liveBuffers.isEmpty());
    }

    @Test
    void producerThreadPublishesOnlyFrozenHandlesAndCanCloseBeforeConsumption() throws InterruptedException {
        var caps = driver.RGIGetCaps().clone();
        var limits = new java.util.EnumMap<>(driver.RGIGetLimits());
        boolean linear = driver.RGIIsLinearizeSrgbImages();
        AtomicReference<RGICommandList> published = new AtomicReference<>();
        AtomicReference<Throwable> failed = new AtomicReference<>();
        Thread producer = new Thread(() -> {
            try (LegacyRecordingBackend backend = new LegacyRecordingBackend(caps, limits, linear, 1024)) {
                backend.setOutputTarget(output);
                RGIRenderer renderer = new RGIRenderer(backend);
                renderer.setViewPort(0, 0, 80, 60);
                RGICommandList list = list();
                backend.begin(list);
                Shader source = shader();
                Mesh mesh = mesh();
                draw(renderer, source, mesh, ColorRGBA.Blue, 5);
                backend.end();
                source.getUniform("m_Color").setValue(VarType.Vector4, ColorRGBA.Green);
                published.set(list);
            } catch (Throwable failure) {
                failed.set(failure);
            }
        });
        producer.start();
        producer.join();
        assertNull(failed.get());
        published.get().execute(playback);
        assertArrayEquals(new float[]{0, 0, 1, 1}, nativeCalls.colors.get(0));
        assertEquals(5, nativeCalls.matrices.get(0)[12]);
    }

    @Test
    void unsupportedResourcesAndArrayBindingsFailInsteadOfUsingLegacyState() {
        LegacyRecordingBackend backend = backend();
        Texture2D external = new Texture2D(1, 1, Image.Format.RGBA8);
        external.getImage().setId(123);
        assertThrows(UnsupportedOperationException.class, () -> backend.RGISetTexture(0, external));
        backend.RGISetFrameBuffer(null);
        Shader source = shader();
        source.getUniform("m_Array").setValue(VarType.Texture2D, new Texture2D());
        assertThrows(UnsupportedOperationException.class, () -> backend.RGILegacyShaderBindings(source));
        backend.close();
        assertThrows(IllegalStateException.class, () -> backend.begin(list()));
    }

    @Test
    void activeSamplerCannotBeDisguisedAsAnIntegerUniform() {
        Shader source = shader();
        source.addSource(ShaderType.Fragment, "bad", "uniform sampler2D m_Sampled;", "", "GLSL430");
        source.getUniform("m_Sampled").setValue(VarType.Int, 0);
        LegacyRecordingBackend backend = backend();
        RGIRenderer renderer = new RGIRenderer(backend);
        renderer.setViewPort(0, 0, 40, 30);
        RGICommandList list = list();
        backend.begin(list);
        draw(renderer, source, mesh(), ColorRGBA.Red, 0);
        backend.end();
        backend.close();
        assertThrows(IllegalArgumentException.class, () -> list.execute(playback));
        assertTrue(nativeCalls.colors.isEmpty());
    }

    @Test
    void playbackBudgetFailureDoesNotUploadAnUnownedMesh() {
        playback.close();
        playback = new LegacyRecordingPlayback(driver, 35);
        output = playback.declareCallerOwnedOutput(null, 80, 60, 1);
        LegacyRecordingBackend backend = backend();
        RGIRenderer renderer = new RGIRenderer(backend);
        renderer.setViewPort(0, 0, 40, 30);
        RGICommandList list = list();
        backend.begin(list);
        draw(renderer, shader(), mesh(), ColorRGBA.Red, 0);
        backend.end();
        backend.close();
        assertThrows(IllegalStateException.class, () -> list.execute(playback));
        assertTrue(nativeCalls.uploads.isEmpty());
        assertTrue(nativeCalls.colors.isEmpty());
    }

    @Test
    void partialCompileFailureDeletesUnattachedStageWithoutLeakingOrDetachingIt() {
        RGICommandList commands = recorded(shader());
        nativeCalls.legacy.failNextCompile = true;
        assertThrows(com.jme3.renderer.RendererException.class, () -> commands.execute(playback));
        assertTrue(nativeCalls.legacy.livePrograms.isEmpty());
        assertTrue(nativeCalls.legacy.liveShaders.isEmpty());
        assertEquals(0, nativeCalls.detachCalls);
        assertEquals(RGICommandList.State.FAILED, commands.getState());
        recorded(shader()).execute(playback);
        assertEquals(1, nativeCalls.colors.size());
    }

    @Test
    void failedPartialCompileCleanupRemainsOwnedAndCloseRetriesIt() {
        RGICommandList commands = recorded(shader());
        nativeCalls.legacy.failNextCompile = true;
        nativeCalls.deleteShaderFailures = 1;
        var failure = assertThrows(com.jme3.renderer.RendererException.class, () -> commands.execute(playback));
        assertEquals(1, failure.getSuppressed().length);
        assertEquals(1, nativeCalls.legacy.livePrograms.size());
        assertEquals(1, nativeCalls.legacy.liveShaders.size());
        assertEquals(0, nativeCalls.detachCalls);
        playback.close();
        assertTrue(nativeCalls.legacy.livePrograms.isEmpty());
        assertTrue(nativeCalls.legacy.liveShaders.isEmpty());
    }

    @Test
    void failedProgramDeletionIsRetryableAndPartialCloseRejectsFurtherPlayback() {
        recorded(shader()).execute(playback);
        nativeCalls.deleteProgramFailures = 1;
        assertThrows(IllegalStateException.class, playback::close);
        assertTrue(nativeCalls.legacy.liveShaders.isEmpty());
        assertEquals(1, nativeCalls.legacy.livePrograms.size());
        int stageDeletes = nativeCalls.deletedShaderIds.size();
        RGICommandList later = recorded(shader());
        assertThrows(IllegalStateException.class, () -> later.execute(playback));
        playback.close();
        assertTrue(nativeCalls.legacy.livePrograms.isEmpty());
        assertEquals(stageDeletes, nativeCalls.deletedShaderIds.size());
        assertEquals(0, nativeCalls.detachCalls);
    }

    @Test
    void linkedButUnsupportedProgramKeepsCleanupOwnershipWhenStageDeletionFails() {
        Shader source = shader();
        source.addSource(ShaderType.Fragment, "sampler", "uniform sampler2D m_Sampled[2];", "", "GLSL430");
        source.getUniform("m_Sampled").setValue(VarType.Int, 0);
        RGICommandList commands = recorded(source);
        nativeCalls.deleteShaderFailures = 1;
        var failure = assertThrows(UnsupportedOperationException.class, () -> commands.execute(playback));
        assertEquals(1, failure.getSuppressed().length);
        assertEquals(1, nativeCalls.legacy.livePrograms.size());
        assertEquals(1, nativeCalls.legacy.liveShaders.size(), "Other stage deletions should still finish");
        playback.close();
        assertTrue(nativeCalls.legacy.livePrograms.isEmpty());
        assertTrue(nativeCalls.legacy.liveShaders.isEmpty());
    }

    @Test
    void failedProgramCleanupCountsAgainstTheFiniteProgramBudget() {
        nativeCalls.deleteShaderFailures = 64;
        for (int i = 0; i < 64; i++) {
            nativeCalls.legacy.failNextCompile = true;
            RGICommandList commands = recorded(shader());
            assertThrows(com.jme3.renderer.RendererException.class, () -> commands.execute(playback));
        }
        assertEquals(64, nativeCalls.legacy.livePrograms.size());
        assertEquals(64, nativeCalls.legacy.liveShaders.size());
        int allocated = nativeCalls.legacy.createdPrograms.size();
        RGICommandList extra = recorded(shader());
        assertThrows(IllegalStateException.class, () -> extra.execute(playback));
        assertEquals(allocated, nativeCalls.legacy.createdPrograms.size());
        playback.close();
        assertTrue(nativeCalls.legacy.livePrograms.isEmpty());
        assertTrue(nativeCalls.legacy.liveShaders.isEmpty());
    }

    @Test
    void cpuTextureAbaFreezesStorageAndSamplingAndCopiesStaticBytesOnlyOnce() {
        Texture2D a = texture(19);
        Texture2D b = texture(87);
        Shader shader = sampledShader();
        LegacyRecordingBackend backend = backend();
        RGIRenderer renderer = new RGIRenderer(backend);
        renderer.setViewPort(0, 0, 40, 30);
        RGICommandList commands = list();
        backend.begin(commands);
        for (Texture2D texture : new Texture2D[]{a, b, a}) {
            backend.RGISetTexture(0, texture);
            draw(renderer, shader, mesh(), ColorRGBA.Red, 0);
        }
        backend.end();
        assertEquals(2, backend.capturedImageVersions());
        assertEquals(8, backend.capturedImageBytes());
        a.getImage().getData(0).put(0, (byte) 99);
        a.getImage().setUpdateNeeded();
        a.setWrap(Texture.WrapMode.Repeat);
        backend.close();
        commands.execute(playback);
        assertEquals(2, nativeCalls.textureUploads.size());
        assertEquals(19, nativeCalls.textureUploads.get(0)[0]);
        assertEquals(87, nativeCalls.textureUploads.get(1)[0]);
        assertEquals(-1, a.getImage().getId());
        playback.close();
        assertEquals(2, nativeCalls.textureDeletes);
    }

    @Test
    void textureBudgetRejectsBeforeUploadAndCloseRetriesNativeDeletion() {
        playback.close();
        playback = new LegacyRecordingPlayback(driver, 1024, 3, 128);
        output = playback.declareCallerOwnedOutput(null, 80, 60, 1);
        assertThrows(IllegalStateException.class, () -> recordedTexture(texture(12)).execute(playback));
        assertTrue(nativeCalls.textureUploads.isEmpty());
        playback.close();
        playback = new LegacyRecordingPlayback(driver, 1024, 64, 1);
        output = playback.declareCallerOwnedOutput(null, 80, 60, 1);
        recordedTexture(texture(13)).execute(playback);
        assertThrows(IllegalStateException.class, () -> recordedTexture(texture(14)).execute(playback));
        assertEquals(1, nativeCalls.textureUploads.size());
        nativeCalls.deleteTextureFailures = 1;
        assertThrows(IllegalStateException.class, playback::close);
        playback.close();
        assertEquals(1, nativeCalls.textureDeletes);
    }

    @Test
    void textureWrappersReuseSnapshotsAndKeepMostRecentBindingOrder() {
        try (LegacyRecordingBackend backend = backend()) {
            Texture2D first = texture(3);
            Texture2D second = (Texture2D) first.clone();
            second.setWrap(Texture.WrapMode.Repeat);
            backend.RGISetTexture(0, first);
            var a = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(sampledShader());
            backend.RGISetTexture(2, second);
            backend.RGISetTexture(0, first);
            var b = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(sampledShader());
            assertEquals(List.of(2, 0), new ArrayList<>(b.textures.keySet()));
            assertSame(a.textures.get(0), b.textures.get(0));
            assertSame(b.textures.get(0).version, b.textures.get(2).version);
            assertNotSame(b.textures.get(0), b.textures.get(2));
            first.getImage().getData(0).position(1);
            backend.RGISetTexture(0, first);
            assertEquals(1, backend.capturedImageVersions(), "Buffer cursor changes are not pixel revisions");
            assertEquals(4, backend.capturedImageBytes());
        }
    }

    @Test
    void failedTextureUploadIsStillOwnedUntilClose() {
        nativeCalls.uploadTextureFailures = 1;
        RGICommandList commands = recordedTexture(texture(12));
        assertThrows(IllegalStateException.class, () -> commands.execute(playback));
        assertEquals(RGICommandList.State.FAILED, commands.getState());
        assertTrue(nativeCalls.colors.isEmpty());
        playback.close();
        assertEquals(1, nativeCalls.textureDeletes);
    }

    @Test
    void samplerReflectionRejectsMissingWrongUnitShapeAndComparison() {
        Texture2D texture = texture(1);
        LegacyTextureSnapshot<LegacyImageVersion> frozen = LegacyTextureSnapshot.capture(texture,
                (image, type) -> LegacyImageVersion.capture(image, type, 64));
        assertThrows(IllegalArgumentException.class, () -> LegacyRecordingPlayback.validateSampler(0x8B5E, 1, Map.of(0, frozen)));
        assertThrows(IllegalArgumentException.class, () -> LegacyRecordingPlayback.validateSampler(0x8B62, 0, Map.of(0, frozen)));
        assertThrows(IllegalArgumentException.class, () -> LegacyRecordingPlayback.validateSampler(0x8B5F, 0, Map.of(0, frozen)));
        assertThrows(IllegalArgumentException.class, () -> LegacyRecordingPlayback.validateSampler(0x8B5E, -1, Map.of(0, frozen)));
    }

    @Test
    void numericalArraysTrimOnlyExecutionStorageAndRestoreAba() {
        Shader source = arrayShader();
        LegacyRecordingBackend backend = backend();
        RGIRenderer renderer = new RGIRenderer(backend);
        renderer.setViewPort(0, 0, 40, 30);
        RGICommandList commands = list();
        backend.begin(commands);
        for (int value : new int[]{3, 7, 3}) {
            setArrays(source, value, 3);
            draw(renderer, source, mesh(), ColorRGBA.Red, 0);
        }
        backend.end();
        assertEquals(12, source.getUniform("m_Vectors").getMultiData().remaining());
        setArrays(source, 99, 1);
        backend.close();
        commands.execute(playback);
        assertEquals(3, nativeCalls.arrayVectors.size());
        assertArrayEquals(new float[]{3, 0, 0, 1, 3, 0, 0, 1}, nativeCalls.arrayVectors.get(0));
        assertArrayEquals(new float[]{7, 0, 0, 1, 7, 0, 0, 1}, nativeCalls.arrayVectors.get(1));
        assertArrayEquals(nativeCalls.arrayVectors.get(0), nativeCalls.arrayVectors.get(2));
        assertArrayEquals(new int[]{3, 3}, nativeCalls.arrayIntegers.get(0));
        assertArrayEquals(new int[]{7, 7}, nativeCalls.arrayIntegers.get(1));
        assertEquals(32, nativeCalls.arrayMatrices.get(0).length);
        assertEquals(3, nativeCalls.arrayMatrices.get(0)[12]);
        assertEquals(7, nativeCalls.arrayMatrices.get(1)[12]);
    }

    @Test
    void shortPrefixesRetainEarlierTailsAndAliasCannotOverrideBase() {
        Shader source = arrayShader();
        try (LegacyRecordingBackend backend = backend()) {
            RGIRenderer renderer = new RGIRenderer(backend);
            renderer.setViewPort(0, 0, 40, 30);
            RGICommandList commands = list();
            backend.begin(commands);
            setArrays(source, 2, 2);
            draw(renderer, source, mesh(), ColorRGBA.Red, 0);
            setArrays(source, 9, 1);
            draw(renderer, source, mesh(), ColorRGBA.Red, 0);
            backend.end();
            commands.execute(playback);
            assertEquals(2, nativeCalls.colors.size());
            assertArrayEquals(new float[]{9, 0, 0, 1, 2, 0, 0, 1}, nativeCalls.arrayVectors.get(1));
            assertArrayEquals(new int[]{9, 2}, nativeCalls.arrayIntegers.get(1));
        }
        setArrays(source, 4, 2);
        source.getUniform("m_Vectors[0]").setValue(VarType.Vector4Array,
                new com.jme3.math.Vector4f[]{new com.jme3.math.Vector4f(), new com.jme3.math.Vector4f()});
        assertThrows(IllegalArgumentException.class, () -> recorded(source));
        assertEquals(2, nativeCalls.colors.size());
    }

    @Test
    void arrayZeroAliasWorksAndResourceArraysRemainUnsupported() {
        Shader source = arrayShader();
        setArrays(source, 5, 2);
        var vectors = source.getUniformMap().remove("m_Vectors");
        vectors.setName("m_Vectors[0]");
        source.getUniformMap().put("m_Vectors[0]", vectors);
        recorded(source).execute(playback);
        assertEquals(1, nativeCalls.colors.size());
        assertEquals(8, nativeCalls.arrayVectors.get(0).length);
        Shader samplerArray = shader();
        samplerArray.addSource(ShaderType.Fragment, "badArray", "uniform sampler2D m_Sampled[2];", "", "GLSL430");
        samplerArray.getUniform("m_Sampled").setValue(VarType.IntArray, new int[]{0, 1});
        assertThrows(UnsupportedOperationException.class, () -> recorded(samplerArray).execute(playback));
        assertEquals(1, nativeCalls.colors.size());
    }

    @Test
    void coldShortPrefixesUseKnownLinkInitialTails() {
        Shader matrices = arrayShader();
        setArrays(matrices, 4, 2);
        matrices.getUniform("m_Matrices").setValue(VarType.Matrix4Array, new Matrix4f[]{new Matrix4f()});
        matrices.getUniform("m_Matrices").getMultiData().limit(16);
        recorded(matrices).execute(playback);
        assertEquals(0, nativeCalls.arrayMatrices.get(0)[28]);
        Shader integers = arrayShader();
        setArrays(integers, 4, 2);
        integers.getUniform("m_Integers").setValue(VarType.IntArray, new int[]{1});
        recorded(integers).execute(playback);
        assertArrayEquals(new int[]{1, 0}, nativeCalls.arrayIntegers.get(1));
        assertEquals(2, nativeCalls.colors.size());
    }

    @Test
    void linkedNonzeroDefaultsAreCapturedOnceAndRestoreAfterExplicitOverrides() {
        nativeCalls.initialFloats.put("m_Initial", new float[]{0.25f, 0.5f, 0.75f, 1});
        Shader source = shader();
        source.addSource(ShaderType.Fragment, "initial", "uniform vec4 m_Initial;", "", "GLSL430");
        try (LegacyRecordingBackend backend = backend()) {
            RGIRenderer renderer = new RGIRenderer(backend);
            renderer.setViewPort(0, 0, 40, 30);
            RGICommandList commands = list();
            backend.begin(commands);
            draw(renderer, source, mesh(), ColorRGBA.Red, 0);
            source.getUniform("m_Initial").setValue(VarType.Vector4, ColorRGBA.Green);
            draw(renderer, source, mesh(), ColorRGBA.Red, 0);
            source.getUniformMap().remove("m_Initial");
            draw(renderer, source, mesh(), ColorRGBA.Red, 0);
            backend.end();
            commands.execute(playback);
            assertEquals(3, nativeCalls.initialQueries, "One query per scalar active uniform, once per program");
            assertArrayEquals(new float[]{0.25f, 0.5f, 0.75f, 1}, nativeCalls.initialDrawValues.get(0));
            assertArrayEquals(new float[]{0, 1, 0, 1}, nativeCalls.initialDrawValues.get(1));
            assertArrayEquals(nativeCalls.initialDrawValues.get(1), nativeCalls.initialDrawValues.get(2), "Omitting an upload retains producer history");
        }
    }

    @Test
    void defaultArraysUseEachElementLocationAndExplicitBaseOverridesWithoutAliases() {
        nativeCalls.initialFloats.put("m_Vectors[0]", new float[]{1, 2, 3, 4});
        nativeCalls.initialFloats.put("m_Vectors[1]", new float[]{5, 6, 7, 8});
        nativeCalls.initialIntegers.put("m_Integers[0]", new int[]{9});
        nativeCalls.initialIntegers.put("m_Integers[1]", new int[]{10});
        Shader source = arrayShader();
        recorded(source).execute(playback);
        assertArrayEquals(new float[]{1, 2, 3, 4, 5, 6, 7, 8}, nativeCalls.arrayVectors.get(0));
        assertArrayEquals(new int[]{9, 10}, nativeCalls.arrayIntegers.get(0));
        setArrays(source, 11, 2);
        recorded(source).execute(playback);
        assertArrayEquals(new float[]{11, 0, 0, 1, 11, 0, 0, 1}, nativeCalls.arrayVectors.get(1));
    }

    @Test
    void initialValueBudgetRejectsBeforeAllocatingAnOversizedArray() {
        Shader source = shader();
        source.addSource(ShaderType.Fragment, "huge", "uniform vec4 m_Huge[65537];", "", "GLSL430");
        assertThrows(IllegalStateException.class, () -> recorded(source).execute(playback));
        assertTrue(nativeCalls.colors.isEmpty());
        assertTrue(nativeCalls.legacy.livePrograms.isEmpty());
        assertTrue(nativeCalls.initialQueries <= 2);
    }

    @Test
    void initialSamplerUnitDoesNotInventMissingStorage() {
        nativeCalls.initialIntegers.put("m_Sampled", new int[]{2});
        Shader source = shader();
        source.addSource(ShaderType.Fragment, "samplerDefault", "uniform sampler2D m_Sampled;", "", "GLSL430");
        assertThrows(IllegalArgumentException.class, () -> recorded(source).execute(playback));
        assertTrue(nativeCalls.colors.isEmpty());
    }

    @Test
    void accumulatedPrefixesReplayAbaWithoutDependingOnPreviousDeviceValues() {
        Shader source = arrayShader();
        try (LegacyRecordingBackend backend = backend()) {
            RGIRenderer renderer = new RGIRenderer(backend);
            renderer.setViewPort(0, 0, 40, 30);
            List<RGICommandList> recorded = new ArrayList<>();
            for (int count : new int[]{2, 2, 1}) {
                setArrays(source, count == 2 ? 3 : 9, count);
                RGICommandList commands = list();
                backend.begin(commands);
                draw(renderer, source, mesh(), ColorRGBA.Red, 0);
                backend.end();
                recorded.add(commands);
            }
            recorded.get(0).execute(playback);
            recorded.get(2).execute(playback);
            recorded.get(1).execute(playback);
            assertArrayEquals(new int[]{3, 3}, nativeCalls.arrayIntegers.get(0));
            assertArrayEquals(new int[]{9, 3}, nativeCalls.arrayIntegers.get(1));
            assertArrayEquals(new int[]{3, 3}, nativeCalls.arrayIntegers.get(2));
        }
    }

    @Test
    void existingNativeProgramRequiresAnExplicitMatchingSeedForUnknownTails() {
        Shader source = arrayShader();
        driver.RGISetShader(source);
        nativeCalls.initialFloats.put("m_Vectors[0]", new float[]{11, 0, 0, 1});
        nativeCalls.initialFloats.put("m_Vectors[1]", new float[]{22, 0, 0, 1});
        nativeCalls.initialIntegers.put("m_Integers[0]", new int[]{11});
        nativeCalls.initialIntegers.put("m_Integers[1]", new int[]{22});
        LegacyRecordingBackend.UniformSeed seed = playback.captureUniformSeed(source);
        try (LegacyRecordingBackend backend = backend()) {
            assertThrows(IllegalStateException.class, () -> backend.RGILegacyShader(source));
            assertThrows(IllegalArgumentException.class, () -> backend.importUniformSeed(shader(), seed));
            backend.importUniformSeed(source, seed);
            RGIRenderer renderer = new RGIRenderer(backend);
            renderer.setViewPort(0, 0, 40, 30);
            setArrays(source, 9, 1);
            RGICommandList commands = list();
            backend.begin(commands);
            draw(renderer, source, mesh(), ColorRGBA.Red, 0);
            backend.end();
            commands.execute(playback);
            assertArrayEquals(new float[]{9, 0, 0, 1, 22, 0, 0, 1}, nativeCalls.arrayVectors.get(0));
            assertArrayEquals(new int[]{9, 22}, nativeCalls.arrayIntegers.get(0));
        } finally {
            driver.RGIDeleteShader(source);
        }
    }

    @Test
    void discardedHistoryRejectsDependentPlaybackAndRequiresNewProducer() {
        try (LegacyRecordingBackend backend = backend()) {
            Shader source = arrayShader();
            RGIRenderer renderer = new RGIRenderer(backend);
            renderer.setViewPort(0, 0, 40, 30);
            List<RGICommandList> batches = new ArrayList<>();
            for (int count : new int[]{2, 1}) {
                setArrays(source, count == 2 ? 3 : 9, count);
                RGICommandList commands = list();
                backend.begin(commands);
                draw(renderer, source, mesh(), ColorRGBA.Red, 0);
                backend.end();
                batches.add(commands);
            }
            batches.get(0).discard();
            assertThrows(IllegalStateException.class, () -> batches.get(1).execute(playback));
            assertThrows(IllegalStateException.class, () -> backend.begin(list()));
            assertTrue(nativeCalls.colors.isEmpty());
        }
        recorded(shader()).execute(playback);
        assertEquals(1, nativeCalls.colors.size());
    }

    @Test
    void cancelledActiveRecordingPoisonsItsHistoryButEarlierBatchesRemainUsable() {
        try (LegacyRecordingBackend backend = backend()) {
            RGIRenderer renderer = new RGIRenderer(backend);
            renderer.setViewPort(0, 0, 40, 30);
            Shader source = shader();
            RGICommandList earlier = list();
            backend.begin(earlier);
            draw(renderer, source, mesh(), ColorRGBA.Red, 0);
            backend.end();
            backend.begin(list());
            draw(renderer, source, mesh(), ColorRGBA.Blue, 0);
            backend.cancel();
            assertThrows(IllegalStateException.class, () -> backend.begin(list()));
            earlier.execute(playback);
            assertArrayEquals(new float[]{1, 0, 0, 1}, nativeCalls.colors.get(0));
        }
    }

    @Test
    void producerProgramVersionsAreBoundedEvenWhenUniformPayloadIsEmpty() {
        try (LegacyRecordingBackend backend = backend()) {
            for (int version = 0; version < 64; version++) {
                backend.RGILegacyShader(shader());
            }
            assertThrows(IllegalStateException.class, () -> backend.RGILegacyShader(shader()));
        }
    }

    @Test
    void failedExecutionInvalidatesAlreadySealedDependentHistory() {
        try (LegacyRecordingBackend backend = backend()) {
            RGIRenderer renderer = new RGIRenderer(backend);
            renderer.setViewPort(0, 0, 40, 30);
            RGICommandList first = list();
            backend.begin(first);
            draw(renderer, shader(), mesh(), ColorRGBA.Red, 0);
            backend.end();
            RGICommandList successor = list();
            backend.begin(successor);
            draw(renderer, shader(), mesh(), ColorRGBA.Blue, 0);
            backend.end();
            nativeCalls.drawFailures = 1;
            assertThrows(IllegalStateException.class, () -> first.execute(playback));
            assertThrows(IllegalStateException.class, () -> successor.execute(playback));
            assertThrows(IllegalStateException.class, () -> backend.begin(list()));
            assertTrue(nativeCalls.colors.isEmpty());
        }
    }

    @Test
    void cubeVolumeAndArrayUploadsFreezeEveryPlaneAndShareStaticVersions() {
        for (Texture.Type type : new Texture.Type[]{Texture.Type.CubeMap,
                Texture.Type.ThreeDimensional, Texture.Type.TwoDimensionalArray}) {
            Texture texture = shapedTexture(type, Image.Format.RGBA8);
            Shader source = shader();
            String sampler = type == Texture.Type.CubeMap ? "samplerCube"
                    : type == Texture.Type.ThreeDimensional ? "sampler3D" : "sampler2DArray";
            source.addSource(ShaderType.Fragment, sampler, "uniform " + sampler + " m_Sampled;", "", "GLSL430");
            source.getUniform("m_Sampled").setValue(VarType.Int, 0);
            try (LegacyRecordingBackend backend = backend()) {
                RGIRenderer renderer = new RGIRenderer(backend);
                renderer.setViewPort(0, 0, 40, 30);
                RGICommandList commands = list();
                backend.begin(commands);
                for (int repeat = 0; repeat < 2; repeat++) {
                    backend.RGISetTexture(0, texture);
                    draw(renderer, source, mesh(), ColorRGBA.Red, 0);
                }
                backend.end();
                assertEquals(1, backend.capturedImageVersions());
                long expected = type == Texture.Type.CubeMap ? 96 : 32;
                assertEquals(expected, backend.capturedImageBytes());
                for (ByteBuffer data : texture.getImage().getData()) {
                    data.put(0, (byte) 99);
                }
                texture.getImage().setUpdateNeeded();
                int uploaded = nativeCalls.textureUploads.size();
                commands.execute(playback);
                int planes = type == Texture.Type.CubeMap ? 6 : type == Texture.Type.TwoDimensionalArray ? 2 : 1;
                assertEquals(planes, nativeCalls.textureUploads.size() - uploaded);
                for (int plane = 0; plane < planes; plane++) {
                    assertEquals(plane + 1, nativeCalls.textureUploads.get(uploaded + plane)[0]);
                }
                assertEquals(-1, texture.getImage().getId());
            }
        }
        playback.close();
        assertEquals(3, nativeCalls.textureDeletes);
    }

    @Test
    void everyFaceAndLayerMustContainCompleteCpuMipPayload() {
        try (LegacyRecordingBackend backend = backend()) {
            for (Texture.Type type : new Texture.Type[]{Texture.Type.CubeMap,
                    Texture.Type.ThreeDimensional, Texture.Type.TwoDimensionalArray}) {
                Texture texture = shapedTexture(type, Image.Format.RGBA8);
                texture.getImage().getData().set(texture.getImage().getData().size() - 1, null);
                if (type == Texture.Type.ThreeDimensional) {
                    // This is a wholly empty local allocation, not an incomplete CPU upload.
                    assertDoesNotThrow(() -> backend.RGISetTexture(0, texture));
                } else {
                    assertThrows(UnsupportedOperationException.class, () -> backend.RGISetTexture(0, texture));
                }
                Texture shortMip = shapedTexture(type, Image.Format.RGBA8);
                shortMip.getImage().setMipMapSizes(new int[]{16, 4});
                assertThrows(IllegalArgumentException.class, () -> backend.RGISetTexture(0, shortMip));
            }
            assertEquals(0, backend.capturedImageVersions());
        }
    }

    @Test
    void dimensionalSamplersAndShadowModesMatchTheirCapturedStorage() {
        int[] types = {0x8B60, 0x8B5F, 0x8DC1, 0x8DC5, 0x8DC4};
        for (int nativeType : types) {
            Texture.Type shape = LegacyUniformSnapshot.samplerType(nativeType);
            boolean shadow = LegacyUniformSnapshot.shadowSampler(nativeType);
            Texture texture = shapedTexture(shape, shadow ? Image.Format.Depth32 : Image.Format.RGBA8);
            texture.setShadowCompareMode(shadow ? Texture.ShadowCompareMode.LessOrEqual : Texture.ShadowCompareMode.Off);
            var frozen = LegacyTextureSnapshot.capture(texture, (image, type) -> LegacyImageVersion.capture(image, type, 1024));
            assertDoesNotThrow(() -> LegacyRecordingPlayback.validateSampler(nativeType, 0, Map.of(0, frozen)));
            assertThrows(IllegalArgumentException.class, () -> LegacyRecordingPlayback.validateSampler(0x8B5E, 0, Map.of(0, frozen)));
            if (shadow) {
                texture.setShadowCompareMode(Texture.ShadowCompareMode.Off);
                var wrong = LegacyTextureSnapshot.capture(texture, (image, type) -> LegacyImageVersion.capture(image, type, 1024));
                assertThrows(IllegalArgumentException.class, () -> LegacyRecordingPlayback.validateSampler(nativeType, 0, Map.of(0, wrong)));
            }
        }
    }

    @Test
    void dimensionalMipChainsCopyAllPlanesAndRespectTheCombinedByteBudget() {
        Texture cube = shapedTexture(Texture.Type.CubeMap, Image.Format.RGBA8);
        for (int plane = 0; plane < 6; plane++) {
            cube.getImage().getData().set(plane, BufferUtils.createByteBuffer(20));
        }
        cube.getImage().setMipMapSizes(new int[]{16, 4});
        try (LegacyRecordingBackend limited = new LegacyRecordingBackend(driver.RGIGetCaps(), driver.RGIGetLimits(),
                driver.RGIIsLinearizeSrgbImages(), 1024, 119)) {
            assertThrows(IllegalArgumentException.class, () -> limited.RGISetTexture(0, cube));
            assertEquals(0, limited.capturedImageBytes());
        }
        try (LegacyRecordingBackend backend = backend()) {
            for (Texture.Type type : new Texture.Type[]{Texture.Type.CubeMap,
                    Texture.Type.ThreeDimensional, Texture.Type.TwoDimensionalArray}) {
                Texture texture = shapedTexture(type, Image.Format.RGBA8);
                int baseBytes = type == Texture.Type.ThreeDimensional ? 32 : 16;
                for (int plane = 0; plane < texture.getImage().getData().size(); plane++) {
                    ByteBuffer payload = BufferUtils.createByteBuffer(baseBytes + 4);
                    payload.put(baseBytes, (byte) 71);
                    texture.getImage().getData().set(plane, payload);
                }
                texture.getImage().setMipMapSizes(new int[]{baseBytes, 4});
                texture.setMinFilter(Texture.MinFilter.BilinearNearestMipMap);
                RGIRenderer renderer = new RGIRenderer(backend);
                renderer.setViewPort(0, 0, 40, 30);
                RGICommandList commands = list();
                backend.begin(commands);
                backend.RGISetTexture(0, texture);
                draw(renderer, shader(), mesh(), ColorRGBA.Red, 0);
                backend.end();
                int previous = nativeCalls.textureUploads.size();
                commands.execute(playback);
                int planes = texture.getImage().getData().size();
                assertEquals(planes * 2, nativeCalls.textureUploads.size() - previous);
                long mipUploads = nativeCalls.textureUploads.subList(previous, nativeCalls.textureUploads.size())
                        .stream().filter(bytes -> bytes.length == 4 && bytes[0] == 71).count();
                assertEquals(planes, mipUploads);
            }
            assertEquals(196, backend.capturedImageBytes());
        }
    }

    private static Texture shapedTexture(Texture.Type type, Image.Format format) {
        int planes = type == Texture.Type.CubeMap ? 6 : type == Texture.Type.TwoDimensionalArray ? 2 : 1;
        ArrayList<ByteBuffer> data = new ArrayList<>();
        for (int plane = 0; plane < planes; plane++) {
            ByteBuffer bytes = BufferUtils.createByteBuffer(type == Texture.Type.ThreeDimensional ? 32 : 16);
            bytes.put(0, (byte) (plane + 1));
            data.add(bytes);
        }
        Image image = new Image(format, 2, 2, type == Texture.Type.ThreeDimensional ? 2 : 0, data, ColorSpace.Linear);
        Texture texture;
        if (type == Texture.Type.CubeMap) {
            texture = new com.jme3.texture.TextureCubeMap(image);
        } else if (type == Texture.Type.ThreeDimensional) {
            texture = new com.jme3.texture.Texture3D(image);
        } else {
            texture = new com.jme3.texture.TextureArray();
            texture.setImage(image);
        }
        texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        return texture;
    }

    @Test
    void cpuUniformBuffersFreezeVersionsAndReuseStaticStorageAcrossAba() {
        nativeCalls.captureUboDraws = true;
        Shader source = uboShader(false);
        BufferObject buffer = ubo(31);
        try (LegacyRecordingBackend backend = backend()) {
            RGIRenderer renderer = new RGIRenderer(backend);
            renderer.setViewPort(0, 0, 40, 30);
            List<RGICommandList> recorded = new ArrayList<>();
            for (int value : new int[]{31, 31, 77}) {
                if (value != 31) {
                    buffer.getData().putInt(0, value);
                    buffer.setUpdateNeeded();
                }
                backend.RGISetUniformBufferObject(0, buffer);
                source.getBufferBlock("m_Block").setBufferObject(ShaderBufferBlock.BufferType.UniformBufferObject, buffer);
                RGICommandList commands = list();
                backend.begin(commands);
                draw(renderer, source, mesh(), ColorRGBA.Red, 0);
                backend.end();
                recorded.add(commands);
            }
            assertEquals(2, backend.capturedBufferVersions());
            assertEquals(32, backend.capturedBufferBytes());
            source.getBufferBlockMap().clear();
            buffer.setData(BufferUtils.createByteBuffer(16));
            recorded.get(0).execute(playback);
            recorded.get(2).execute(playback);
            recorded.get(1).execute(playback);
            assertEquals(List.of(31, 77, 31), nativeCalls.uboDrawValues);
            assertEquals(2, nativeCalls.uboUploads.size());
            assertEquals(-1, buffer.getId());
        }
        playback.close();
        assertTrue(nativeCalls.legacy.liveBuffers.isEmpty());
    }

    @Test
    void activeUniformBlocksRequireRecordedFullStorageAndRejectMismatchedSsboDeclarations() {
        assertThrows(IllegalArgumentException.class, () -> recorded(uboShader(false)).execute(playback));
        Shader source = uboShader(false);
        BufferObject shortBuffer = new BufferObject();
        shortBuffer.setData(BufferUtils.createByteBuffer(4));
        shortBuffer.setBinding(0);
        source.getBufferBlock("m_Block").setBufferObject(ShaderBufferBlock.BufferType.UniformBufferObject, shortBuffer);
        assertThrows(IllegalArgumentException.class, () -> recorded(source).execute(playback));
        source.getBufferBlock("m_Block").setBufferObject(ShaderBufferBlock.BufferType.ShaderStorageBufferObject, ubo(1));
        assertThrows(IllegalArgumentException.class, () -> recorded(source).execute(playback));
        assertTrue(nativeCalls.uboUploads.isEmpty());
    }

    @Test
    void sharedUniformSlotPreservesLastBlockTraversalAndSameBufferFinalBinding() {
        nativeCalls.captureUboDraws = true;
        Shader source = uboShader(true);
        BufferObject first = ubo(3);
        BufferObject last = ubo(9);
        source.getBufferBlock("m_Block").setBufferObject(ShaderBufferBlock.BufferType.UniformBufferObject, first);
        source.getBufferBlock("m_Second").setBufferObject(ShaderBufferBlock.BufferType.UniformBufferObject, last);
        first.setBinding(0);
        last.setBinding(0);
        recorded(source).execute(playback);
        assertEquals(List.of(9), nativeCalls.uboDrawValues);
        Shader same = uboShader(true);
        BufferObject shared = ubo(17);
        same.getBufferBlock("m_Block").setBufferObject(ShaderBufferBlock.BufferType.UniformBufferObject, shared);
        same.getBufferBlock("m_Second").setBufferObject(ShaderBufferBlock.BufferType.UniformBufferObject, shared);
        try (LegacyRecordingBackend backend = backend()) {
            backend.RGISetUniformBufferObject(0, shared);
            backend.RGISetUniformBufferObject(1, shared);
            var bindings = (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(same);
            assertEquals(1, bindings.uniformBuffers.entries().get(0).binding);
            assertEquals(1, bindings.uniformBuffers.entries().get(1).binding);
            assertSame(bindings.uniformBuffers.entries().get(0).storage, bindings.uniformBuffers.entries().get(1).storage);
            RGIRenderer renderer = new RGIRenderer(backend);
            renderer.setViewPort(0, 0, 40, 30);
            RGICommandList commands = list();
            backend.begin(commands);
            draw(renderer, same, mesh(), ColorRGBA.Red, 0);
            backend.end();
            nativeCalls.uboCaptureSlot = 1;
            commands.execute(playback);
            assertEquals(17, nativeCalls.uboDrawValues.get(1));
            assertEquals(List.of(0, 0, 1, 1), nativeCalls.uniformBlockSlots);
        }
    }

    @Test
    void failedUniformBufferUploadAndDeletionRetainOwnershipForCloseRetry() {
        Shader source = uboShader(false);
        source.getBufferBlock("m_Block").setBufferObject(ShaderBufferBlock.BufferType.UniformBufferObject, ubo(7));
        nativeCalls.uboUploadFailures = 1;
        assertThrows(IllegalStateException.class, () -> recorded(source).execute(playback));
        assertTrue(nativeCalls.colors.isEmpty());
        nativeCalls.deleteBufferFailures = 1;
        assertThrows(IllegalStateException.class, playback::close);
        playback.close();
        assertTrue(nativeCalls.legacy.liveBuffers.isEmpty());
    }

    @Test
    void uniformBufferCaptureEnforcesByteAndVersionBudgetsBeforeCopy() {
        BufferObject oversized = new BufferObject() {
            @Override
            public int getDataSize() {
                return 64 * 1024 * 1024 + 1;
            }

            @Override
            public ByteBuffer getData() {
                throw new AssertionError("Over-budget storage must not be allocated or copied");
            }
        };
        oversized.setBinding(0);
        Shader source = uboShader(false);
        source.getBufferBlock("m_Block").setBufferObject(ShaderBufferBlock.BufferType.UniformBufferObject, oversized);
        assertThrows(IllegalArgumentException.class, () -> recorded(source));
        BufferObject changing = ubo(5);
        source.getBufferBlock("m_Block").setBufferObject(ShaderBufferBlock.BufferType.UniformBufferObject, changing);
        try (LegacyRecordingBackend backend = backend()) {
            for (int version = 0; version < 1024; version++) {
                changing.setUpdateNeeded();
                backend.RGILegacyShaderBindings(source);
            }
            changing.setUpdateNeeded();
            assertThrows(IllegalStateException.class, () -> backend.RGILegacyShaderBindings(source));
            assertEquals(1024, backend.capturedBufferVersions());
            assertEquals(16384, backend.capturedBufferBytes());
        }
    }

    private static Shader uboShader(boolean second) {
        Shader source = shader();
        source.addSource(ShaderType.Fragment, "ubo", "layout(std140) uniform m_Block { vec4 value; };"
                + (second ? "layout(std140) uniform m_Second { vec4 other; };" : ""), "", "GLSL430");
        return source;
    }

    private static BufferObject ubo(int value) {
        BufferObject buffer = new BufferObject();
        ByteBuffer data = BufferUtils.createByteBuffer(16);
        data.putInt(0, value);
        buffer.setData(data);
        buffer.setBinding(0);
        return buffer;
    }

    @Test
    void repeatedGpuTextureSlotBindingRevalidatesSamplerAndAllocationChanges() {
        Texture2D rendered = new Texture2D(4, 4, Image.Format.RGBA8);
        rendered.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        try (LegacyRecordingBackend backend = backend()) {
            Shader source = sampledShader();
            backend.RGISetTexture(0, rendered);
            var first = ((LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source)).textures.get(0);
            backend.RGISetTexture(0, rendered);
            var repeated = ((LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source)).textures.get(0);
            assertSame(first, repeated);
            rendered.setWrap(Texture.WrapMode.Repeat);
            backend.RGISetTexture(0, rendered);
            var sampled = ((LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source)).textures.get(0);
            assertNotSame(first, sampled);
            assertSame(first.version, sampled.version);
            rendered.getImage().setWidth(8);
            backend.RGISetTexture(0, rendered);
            var resized = ((LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(source)).textures.get(0);
            assertNotSame(sampled.version, resized.version);
            assertEquals(4, sampled.version.imageSnapshot().width());
            assertEquals(8, resized.version.imageSnapshot().width());
        }
    }

    @Test
    void clearThenSampleSharesExecutionStorageAndNeverCopiesOldCpuPixels() {
        Texture2D rendered = new Texture2D(4, 4, Image.Format.RGBA8);
        rendered.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        Image original = rendered.getImage();
        com.jme3.texture.FrameBuffer target = new com.jme3.texture.FrameBuffer(4, 4, 1);
        target.addColorTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(rendered));
        target.setDepthTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
        try (LegacyRecordingBackend backend = backend()) {
            RGIRenderer renderer = new RGIRenderer(backend);
            RGICommandList commands = list();
            backend.begin(commands);
            backend.RGISetFrameBuffer(target);
            backend.RGISetBackgroundColor(ColorRGBA.Green);
            backend.RGIClearBuffers(true, true, false);
            backend.RGISetFrameBuffer(null);
            backend.RGISetTexture(0, rendered);
            draw(renderer, sampledShader(), mesh(), ColorRGBA.Red, 0);
            backend.end();
            rendered.setImage(new Texture2D(8, 8, Image.Format.RGBA8).getImage());
            target.clearColorTargets();
            commands.execute(playback);
            assertEquals(1, nativeCalls.colors.size());
            assertEquals(nativeCalls.lastAttachmentTexture, nativeCalls.texturesDuringDraw.get(0));
            assertTrue(nativeCalls.textureUploads.isEmpty(), "GPU render results must not upload stale CPU pixel bytes");
            assertEquals(-1, original.getId());
            assertEquals(-1, target.getId());
            assertTrue(nativeCalls.renderOps.indexOf("clear:" + GL.GL_COLOR_BUFFER_BIT + ":" + GL.GL_DEPTH_BUFFER_BIT) >= 0);
        }
    }

    @Test
    void imageBindingCannotOverwriteLaterSamplerAtTheSameTextureUnit() {
        Texture2D image = new Texture2D(4, 4, Image.Format.RGBA8);
        Texture2D sampled = texture(37);
        try (LegacyRecordingBackend backend = backend()) {
            RGICommandList commands = list();
            backend.begin(commands);
            backend.RGISetViewPort(0, 0, 80, 60);
            backend.RGISetTextureImage(0, new com.jme3.texture.TextureImage(image,
                    com.jme3.texture.TextureImage.Access.WriteOnly));
            backend.RGISetTexture(0, sampled);
            draw(new RGIRenderer(backend), sampledShader(), mesh(), ColorRGBA.Red, 0);
            backend.end();
            commands.execute(playback);
            assertTrue(nativeCalls.lastImageTexture > 0);
            assertNotEquals(nativeCalls.lastImageTexture, nativeCalls.texturesDuringDraw.get(0));
            assertEquals(37, nativeCalls.textureUploads.get(0)[0]);
        }
    }

    @Test
    void partialAtlasDrawThenSamplerUsesOneAllocationWithoutInventingAClear() {
        Texture2D atlas = new Texture2D(8, 8, Image.Format.RGBA8);
        atlas.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        try (LegacyRecordingBackend backend = backend()) {
            RGICommandList producer = recordAtlasWrite(backend, atlas);
            RGICommandList consumer = recordAtlasSample(backend, atlas);
            producer.execute(playback);
            consumer.execute(playback);
            assertEquals(2, nativeCalls.colors.size());
            assertEquals(nativeCalls.lastAttachmentTexture, nativeCalls.texturesDuringDraw.get(1));
            assertTrue(nativeCalls.renderOps.stream().noneMatch(operation -> operation.startsWith("clear:")));
            assertTrue(nativeCalls.textureUploads.isEmpty());
            assertEquals(-1, atlas.getImage().getId());
        }
    }

    @Test
    void atlasSamplingCannotExecuteBeforeItsRasterProducingBatch() {
        Texture2D atlas = new Texture2D(8, 8, Image.Format.RGBA8);
        atlas.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        try (LegacyRecordingBackend backend = backend()) {
            RGICommandList producer = recordAtlasWrite(backend, atlas);
            RGICommandList consumer = recordAtlasSample(backend, atlas);
            assertThrows(IllegalStateException.class, () -> consumer.execute(playback));
            assertTrue(nativeCalls.colors.isEmpty());
            producer.execute(playback);
            assertEquals(1, nativeCalls.colors.size());
        }
    }

    @Test
    void discardedAtlasProducerCannotAuthorizeASuccessorSampler() {
        Texture2D atlas = new Texture2D(8, 8, Image.Format.RGBA8);
        atlas.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        try (LegacyRecordingBackend backend = backend()) {
            RGICommandList producer = recordAtlasWrite(backend, atlas);
            RGICommandList consumer = recordAtlasSample(backend, atlas);
            producer.discard();
            assertThrows(IllegalStateException.class, () -> consumer.execute(playback));
            assertTrue(nativeCalls.colors.isEmpty());
        }
    }

    @Test
    void rasterSamplingPermissionCannotPromotePartialCpuPatchOrCopyLoadToDefinedContents() {
        Texture2D atlas = new Texture2D(8, 8, Image.Format.RGBA8);
        atlas.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        Texture2D patch = texture(9);
        try (LegacyRecordingBackend backend = backend()) {
            RGICommandList producer = recordAtlasWrite(backend, atlas);
            RGICommandList next = list();
            backend.begin(next);
            assertDoesNotThrow(() -> backend.RGISetTexture(0, atlas));
            assertThrows(IllegalStateException.class, () -> backend.RGIModifyTexture(atlas, patch.getImage(),
                    0, 0, 0, 0, 1, 1));
            FrameBuffer source = new FrameBuffer(8, 8, 1);
            source.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(atlas));
            FrameBuffer destination = new FrameBuffer(8, 8, 1);
            destination.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(new Texture2D(8, 8, Image.Format.RGBA8)));
            assertThrows(IllegalStateException.class, () -> backend.RGICopyFrameBuffer(source, destination, true, false));
            backend.cancel();
            producer.execute(playback);
            assertEquals(1, nativeCalls.colors.size());
        }
    }

    private RGICommandList recordAtlasWrite(LegacyRecordingBackend backend, Texture2D atlas) {
        FrameBuffer target = new FrameBuffer(8, 8, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(atlas));
        target.setMipMapsGenerationHint(false);
        RGICommandList commands = list();
        backend.begin(commands);
        backend.RGISetFrameBuffer(target);
        backend.RGISetViewPort(1, 1, 4, 5);
        backend.RGISetClipRect(2, 2, 2, 3);
        draw(new RGIRenderer(backend), shader(), mesh(), ColorRGBA.Red, 0);
        backend.end();
        return commands;
    }

    private RGICommandList recordAtlasSample(LegacyRecordingBackend backend, Texture2D atlas) {
        RGICommandList commands = list();
        backend.begin(commands);
        backend.RGISetFrameBuffer(null);
        backend.RGIClearClipRect();
        backend.RGISetViewPort(0, 0, 80, 60);
        backend.RGISetTexture(0, atlas);
        draw(new RGIRenderer(backend), sampledShader(), mesh(), ColorRGBA.Blue, 0);
        backend.end();
        return commands;
    }

    @Test
    void copyRecordsScissorWithoutAnInterveningDrawAndRejectsUndefinedLoads() {
        Texture2D a = new Texture2D(4, 4, Image.Format.RGBA8);
        Texture2D b = new Texture2D(4, 4, Image.Format.RGBA8);
        a.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        b.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        com.jme3.texture.FrameBuffer src = new com.jme3.texture.FrameBuffer(4, 4, 1);
        com.jme3.texture.FrameBuffer dst = new com.jme3.texture.FrameBuffer(4, 4, 1);
        src.addColorTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(a));
        dst.addColorTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(b));
        try (LegacyRecordingBackend backend = backend()) {
            RGICommandList commands = list();
            backend.begin(commands);
            backend.RGISetFrameBuffer(src);
            // Binding a cold local allocation does not assert that its texels are defined.
            assertDoesNotThrow(() -> backend.RGISetTexture(0, a));
            assertThrows(IllegalStateException.class, () -> backend.RGICopyFrameBuffer(src, dst, true, false));
            backend.RGIClearBuffers(true, false, false);
            backend.RGISetClipRect(1, 1, 1, 2);
            backend.RGICopyFrameBuffer(src, dst, true, false);
            backend.end();
            commands.execute(playback);
            int scissor = nativeCalls.renderOps.lastIndexOf("scissor:1:1:1:2");
            int copy = nativeCalls.renderOps.lastIndexOf("copy");
            assertTrue(scissor >= 0 && copy > scissor);
            assertTrue(nativeCalls.colors.isEmpty());
        }
    }

    @Test
    void outputEpochRetirementRejectsQueuedDrawsBeforeNativeExecution() {
        LegacyRecordingBackend backend = backend();
        RGICommandList commands = list();
        RGIRenderer renderer = new RGIRenderer(backend);
        renderer.setViewPort(0, 0, 40, 30);
        backend.begin(commands);
        draw(renderer, shader(), mesh(), ColorRGBA.Red, 0);
        backend.end();
        playback.retireCallerOwnedOutput(output);
        assertThrows(IllegalStateException.class, () -> commands.execute(playback));
        assertTrue(nativeCalls.colors.isEmpty());
        backend.close();
    }

    @Test
    void retiredAlreadyBoundOutputRejectsClearAndDraw() {
        try (LegacyRecordingBackend backend = backend()) {
            LegacyRenderTargets.Target target = new LegacyRenderTargets.Target(null, output, backend.uniformChain, 0);
            playback.RGISetRenderTarget(target);
            playback.retireCallerOwnedOutput(output);
            assertThrows(IllegalStateException.class, () -> playback.RGIClearAttachments(1, 0, 0, 0, 1, false, 0, 0, 0, 0));
        }
        output = playback.declareCallerOwnedOutput(null, 80, 60, 2);
        RGICommandList commands = recorded(shader());
        com.jme3.renderer.rgi.RGICommandContext intercept = (com.jme3.renderer.rgi.RGICommandContext) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{com.jme3.renderer.rgi.RGICommandContext.class},
                (proxy, method, args) -> {
                    try {
                        Object result = method.invoke(playback, args);
                        if (method.getName().equals("RGISetRenderTarget")) {
                            playback.retireCallerOwnedOutput(output);
                        }
                        return result;
                    } catch (java.lang.reflect.InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
        assertThrows(IllegalStateException.class, () -> commands.execute(intercept));
        assertTrue(nativeCalls.colors.isEmpty());
    }

    @Test
    void mrtClearDefinesBothAttachmentsAndScissoredFirstClearDoesNotDefineUnknownPixels() {
        Texture2D a = new Texture2D(4, 4, Image.Format.RGBA8);
        Texture2D b = new Texture2D(4, 4, Image.Format.RGBA8);
        a.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        b.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        var first = new LegacyRenderTargets.Storage(a.getImage(), Texture.Type.TwoDimensional, 4096);
        var second = new LegacyRenderTargets.Storage(b.getImage(), Texture.Type.TwoDimensional, 4096);
        com.jme3.texture.FrameBuffer fb = new com.jme3.texture.FrameBuffer(4, 4, 1);
        fb.addColorTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(a));
        fb.addColorTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(b));
        fb.setMultiTarget(true);
        var snapshot = LegacyFrameBufferSnapshot.<LegacyTextureStorage>capture(fb, (image, type) -> image == a.getImage() ? first : second);
        var layout = new LegacyRenderTargets.Layout(snapshot, true);
        layout.clear(1, true, 1, 1, 1, 1);
        assertThrows(IllegalStateException.class, () -> first.requireSampled(false));
        assertThrows(IllegalStateException.class, () -> second.requireSampled(false));
        layout.clear(1, false, 0, 0, 0, 0);
        assertDoesNotThrow(() -> first.requireSampled(false));
        assertDoesNotThrow(() -> second.requireSampled(false));
    }

    @Test
    void gpuViewInitializationTracksArrayLayerCubeFaceAndMipIndependently() {
        ArrayList<ByteBuffer> layers = new ArrayList<>();
        layers.add(null);
        layers.add(null);
        com.jme3.texture.TextureArray array = new com.jme3.texture.TextureArray();
        array.setImage(new Image(Image.Format.RGBA8, 4, 4, 0, layers, ColorSpace.Linear));
        var storage = new LegacyRenderTargets.Storage(array.getImage(), Texture.Type.TwoDimensionalArray, 4096);
        com.jme3.texture.FrameBuffer fb = new com.jme3.texture.FrameBuffer(4, 4, 1);
        fb.addColorTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(array).layer(1));
        var layout = new LegacyRenderTargets.Layout(LegacyFrameBufferSnapshot.capture(fb, (image, type) -> storage), false);
        layout.clear(1, false, 0, 0, 0, 0);
        assertDoesNotThrow(() -> storage.require(0, 0, -1, 1));
        assertThrows(IllegalStateException.class, () -> storage.requireSampled(false));
        ArrayList<ByteBuffer> faces = new ArrayList<>(java.util.Collections.nCopies(6, null));
        Image cubeImage = new Image(Image.Format.RGBA8, 4, 4, 0, faces, ColorSpace.Linear);
        cubeImage.setMipMapSizes(new int[]{64, 16, 4});
        com.jme3.texture.TextureCubeMap cube = new com.jme3.texture.TextureCubeMap(cubeImage);
        var cubeStorage = new LegacyRenderTargets.Storage(cubeImage, Texture.Type.CubeMap, 4096);
        com.jme3.texture.FrameBuffer face = new com.jme3.texture.FrameBuffer(2, 2, 1);
        face.addColorTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(cube).face(2).level(1));
        var faceLayout = new LegacyRenderTargets.Layout(LegacyFrameBufferSnapshot.capture(face, (image, type) -> cubeStorage), false);
        faceLayout.clear(1, false, 0, 0, 0, 0);
        assertDoesNotThrow(() -> cubeStorage.require(0, 1, 2, -1));
        assertThrows(IllegalStateException.class, () -> cubeStorage.require(0, 0, 2, -1));
        assertThrows(IllegalStateException.class, () -> cubeStorage.require(0, 1, 1, -1));
    }

    private static Shader arrayShader() {
        Shader source = shader();
        source.addSource(ShaderType.Fragment, "arrays", "uniform vec4 m_Vectors[2]; uniform mat4 m_Matrices[2]; uniform int m_Integers[2];", "", "GLSL430");
        return source;
    }

    private static void setArrays(Shader source, int value, int count) {
        com.jme3.math.Vector4f[] vectors = new com.jme3.math.Vector4f[count];
        Matrix4f[] matrices = new Matrix4f[count];
        int[] integers = new int[count];
        for (int i = 0; i < count; i++) {
            vectors[i] = new com.jme3.math.Vector4f(value, 0, 0, 1);
            matrices[i] = new Matrix4f();
            matrices[i].setTranslation(value, 0, 0);
            integers[i] = value;
        }
        source.getUniform("m_Vectors").setValue(VarType.Vector4Array, vectors);
        source.getUniform("m_Matrices").setValue(VarType.Matrix4Array, matrices);
        source.getUniform("m_Integers").setValue(VarType.IntArray, integers);
    }

    private RGICommandList recordedTexture(Texture2D texture) {
        try (LegacyRecordingBackend backend = backend()) {
            RGIRenderer renderer = new RGIRenderer(backend);
            renderer.setViewPort(0, 0, 40, 30);
            RGICommandList commands = list();
            backend.begin(commands);
            backend.RGISetTexture(0, texture);
            draw(renderer, sampledShader(), mesh(), ColorRGBA.Red, 0);
            backend.end();
            return commands;
        }
    }

    private static Shader sampledShader() {
        Shader source = shader();
        source.addSource(ShaderType.Fragment, "sampled", "uniform sampler2D m_Sampled;", "", "GLSL430");
        source.getUniform("m_Sampled").setValue(VarType.Int, 0);
        return source;
    }

    private static Texture2D texture(int value) {
        ByteBuffer data = BufferUtils.createByteBuffer(4);
        data.put(new byte[]{(byte) value, 0, 0, (byte) 255}).flip();
        Texture2D texture = new Texture2D(new Image(Image.Format.RGBA8, 1, 1, data, ColorSpace.Linear));
        texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        return texture;
    }

    private RGICommandList recorded(Shader source) {
        try (LegacyRecordingBackend backend = backend()) {
            RGIRenderer renderer = new RGIRenderer(backend);
            renderer.setViewPort(0, 0, 40, 30);
            RGICommandList commands = list();
            backend.begin(commands);
            draw(renderer, source, mesh(), ColorRGBA.Red, 0);
            backend.end();
            return commands;
        }
    }

    private LegacyRecordingBackend backend() {
        LegacyRecordingBackend result = new LegacyRecordingBackend(driver.RGIGetCaps(), driver.RGIGetLimits(),
                driver.RGIIsLinearizeSrgbImages(), 1024);
        result.setOutputTarget(output);
        return result;
    }

    private static RGICommandList list() {
        return new RGICommandList(RGIResourceRetention.callerOwned());
    }

    private static void draw(RGIRenderer renderer, Shader shader, Mesh mesh, ColorRGBA color, float x) {
        shader.getUniform("m_Color").setValue(VarType.Vector4, color);
        Matrix4f matrix = new Matrix4f();
        matrix.setTranslation(x, 0, 0);
        shader.getUniform("g_WorldViewProjectionMatrix").setValue(VarType.Matrix4, matrix);
        renderer.prepareRenderState(RenderState.DEFAULT);
        renderer.prepareShader(shader);
        renderer.renderMesh(mesh, 0, 1, null);
    }

    private static Mesh mesh() {
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0});
        return mesh;
    }

    private static Shader shader() {
        Shader shader = new Shader();
        shader.addSource(ShaderType.Vertex, "vertex", "attribute vec3 inPosition;"
                + " uniform mat4 g_WorldViewProjectionMatrix; void main() {}", "", "GLSL100");
        shader.addSource(ShaderType.Fragment, "fragment", "uniform vec4 m_Color; void main() {}", "", "GLSL100");
        return shader;
    }

    private static final class Recording implements InvocationHandler {
        int colorUploads;
        int matrixUploads;
        final LegacyUniformCaptureTest.Recording legacy = new LegacyUniformCaptureTest.Recording();
        final List<float[]> colors = new ArrayList<>();
        final List<float[]> matrices = new ArrayList<>();
        final List<float[]> uploads = new ArrayList<>();
        final Map<Integer, Set<Integer>> attachedShaders = new HashMap<>();
        final Set<Integer> deletedShaderIds = new HashSet<>();
        int deleteShaderFailures;
        int deleteProgramFailures;
        int detachCalls;
        int textureDeletes;
        int deleteTextureFailures;
        int uploadTextureFailures;
        int nextTexture = 1000;
        int lastAttachmentTexture;
        int lastImageTexture;
        final Map<Integer, Integer> texturesByUnit = new HashMap<>();
        final List<Integer> texturesDuringDraw = new ArrayList<>();
        final List<String> renderOps = new ArrayList<>();
        int activeUnit;
        int initialQueries;
        int drawFailures;
        boolean captureUboDraws;
        int uboCaptureSlot;
        final List<Integer> uniformBlockSlots = new ArrayList<>();
        int uboUploadFailures;
        int deleteBufferFailures;
        final Set<Integer> uniformBufferIds = new HashSet<>();
        final Map<Integer, byte[]> uboUploads = new HashMap<>();
        final Map<Integer, Integer> uniformBases = new HashMap<>();
        final List<Integer> uboDrawValues = new ArrayList<>();
        final Map<String, float[]> initialFloats = new HashMap<>();
        final Map<String, int[]> initialIntegers = new HashMap<>();
        final Map<String, String> queryNames = new HashMap<>();
        final List<float[]> initialDrawValues = new ArrayList<>();
        final List<float[]> arrayVectors = new ArrayList<>();
        final List<float[]> arrayMatrices = new ArrayList<>();
        final List<int[]> arrayIntegers = new ArrayList<>();
        final List<byte[]> textureUploads = new ArrayList<>();

        <T> T proxy(Class<T> type) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, this));
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getName().equals("glBindImageTexture")) {
                lastImageTexture = (Integer) args[1];
            } else if (method.getName().equals("glGetInteger") && (Integer) args[0] == 0x8F38) {
                ((java.nio.IntBuffer) args[1]).put(0, 8);
                return null;
            }
            if (method.getName().equals("glActiveTexture")) {
                activeUnit = (Integer) args[0] - GL.GL_TEXTURE0;
            } else if (method.getName().equals("glBindTexture")) {
                texturesByUnit.put(activeUnit, (Integer) args[1]);
            } else if (method.getName().equals("glFramebufferTexture2DEXT")) {
                lastAttachmentTexture = (Integer) args[3];
            } else if (method.getName().equals("glClear")) {
                int mask = (Integer) args[0];
                renderOps.add("clear:" + (mask & GL.GL_COLOR_BUFFER_BIT) + ":" + (mask & GL.GL_DEPTH_BUFFER_BIT));
            } else if (method.getName().equals("glScissor")) {
                renderOps.add("scissor:" + args[0] + ":" + args[1] + ":" + args[2] + ":" + args[3]);
            } else if (method.getName().equals("glBlitFramebufferEXT")) {
                renderOps.add("copy");
            }
            if (method.getName().equals("glUniformBlockBinding")) {
                uniformBlockSlots.add((Integer) args[2]);
            }
            if (method.getName().equals("glBindBufferBase") && (Integer) args[0] == GL4.GL_UNIFORM_BUFFER) {
                uniformBases.put((Integer) args[1], (Integer) args[2]);
            } else if (method.getName().equals("glBufferData") && (Integer) args[0] == GL4.GL_UNIFORM_BUFFER) {
                uniformBufferIds.add(legacy.genericBuffers.get(GL4.GL_UNIFORM_BUFFER));
                if (uboUploadFailures-- > 0) {
                    throw new IllegalStateException("Injected UBO upload failure");
                }
                ByteBuffer data = ((ByteBuffer) args[1]).duplicate();
                byte[] copy = new byte[data.remaining()];
                data.get(copy);
                uboUploads.put(legacy.genericBuffers.get(GL4.GL_UNIFORM_BUFFER), copy);
            } else if (method.getName().equals("glDeleteBuffers")
                    && uniformBufferIds.contains(((java.nio.IntBuffer) args[0]).get(0)) && deleteBufferFailures-- > 0) {
                throw new IllegalStateException("Injected buffer deletion failure");
            }
            if (method.getName().equals("glGetUniformLocation")) {
                String name = (String) args[1];
                int bracket = name.lastIndexOf('[');
                int element = bracket >= 0 ? Integer.parseInt(name.substring(bracket + 1, name.length() - 1)) : 0;
                Object[] query = args.clone();
                query[1] = bracket >= 0 ? name.substring(0, bracket) + "[0]" : name;
                int base = (Integer) legacy.invoke(proxy, method, query);
                int location = base < 0 ? base : base + element * 10000;
                queryNames.put(args[0] + ":" + location, name);
                return location;
            } else if (method.getName().equals("glGetUniformfv")) {
                initialQueries++;
                float[] target = (float[]) args[2];
                float[] value = initialFloats.get(queryNames.get(args[0] + ":" + args[1]));
                if (value != null) {
                    System.arraycopy(value, 0, target, 0, target.length);
                }
                return null;
            } else if (method.getName().equals("glGetUniformiv")) {
                initialQueries++;
                int[] target = (int[]) args[2];
                int[] value = initialIntegers.get(queryNames.get(args[0] + ":" + args[1]));
                if (value != null) {
                    System.arraycopy(value, 0, target, 0, target.length);
                }
                return null;
            }
            if (method.getName().equals("glUniform4f")) {
                colorUploads++;
            } else if (method.getName().equals("glUniformMatrix4")) {
                matrixUploads++;
            }
            if (method.getName().equals("glUniform4") && args[1] instanceof FloatBuffer) {
                FloatBuffer data = ((FloatBuffer) args[1]).duplicate();
                float[] copy = new float[data.remaining()];
                data.get(copy);
                arrayVectors.add(copy);
            } else if (method.getName().equals("glUniformMatrix4") && ((FloatBuffer) args[2]).remaining() == 32) {
                FloatBuffer data = ((FloatBuffer) args[2]).duplicate();
                float[] copy = new float[data.remaining()];
                data.get(copy);
                arrayMatrices.add(copy);
            } else if (method.getName().equals("glUniform1") && args[1] instanceof java.nio.IntBuffer) {
                java.nio.IntBuffer data = ((java.nio.IntBuffer) args[1]).duplicate();
                int[] copy = new int[data.remaining()];
                data.get(copy);
                arrayIntegers.add(copy);
            }
            if (method.getName().equals("glGenTextures")) {
                return legacy.invoke(proxy, method, args);
            } else if (method.getName().equals("glDeleteTextures")) {
                if (deleteTextureFailures-- > 0) {
                    throw new IllegalStateException("Injected image deletion failure");
                }
                textureDeletes++;
            } else if ((method.getName().equals("glTexImage3D") || method.getName().equals("glTexSubImage3D"))) {
                Object payload = args[args.length - 1];
                if (payload instanceof ByteBuffer) {
                    ByteBuffer data = ((ByteBuffer) payload).duplicate();
                    byte[] bytes = new byte[data.remaining()];
                    data.get(bytes);
                    textureUploads.add(bytes);
                }
            } else if (method.getName().equals("glTexImage2D")) {
                if (uploadTextureFailures-- > 0) {
                    throw new IllegalStateException("Injected upload failure");
                }
                if (args[8] == null) {
                    return legacy.invoke(proxy, method, args);
                }
                ByteBuffer data = ((ByteBuffer) args[8]).duplicate();
                byte[] bytes = new byte[data.remaining()];
                data.get(bytes);
                textureUploads.add(bytes);
            }
            if (method.getName().equals("glAttachShader")) {
                attachedShaders.computeIfAbsent((Integer) args[0], ignored -> new HashSet<>()).add((Integer) args[1]);
            } else if (method.getName().equals("glDetachShader")) {
                detachCalls++;
                Set<Integer> attached = attachedShaders.get(args[0]);
                if (attached == null || !attached.remove(args[1])) {
                    throw new IllegalStateException("GL_INVALID_OPERATION: source was never attached");
                }
            } else if (method.getName().equals("glDeleteShader")) {
                if (deleteShaderFailures > 0) {
                    deleteShaderFailures--;
                    throw new IllegalStateException("Injected stage deletion failure");
                }
                assertTrue(deletedShaderIds.add((Integer) args[0]), "Stage deleted twice");
            } else if (method.getName().equals("glDeleteProgram")) {
                if (deleteProgramFailures > 0) {
                    deleteProgramFailures--;
                    throw new IllegalStateException("Injected program deletion failure");
                }
                attachedShaders.remove(args[0]);
            }
            if (method.getName().equals("glDrawArrays")) {
                if (drawFailures-- > 0) {
                    throw new IllegalStateException("Injected draw failure");
                }
                if (captureUboDraws) {
                    byte[] data = uboUploads.get(uniformBases.get(uboCaptureSlot));
                    uboDrawValues.add(ByteBuffer.wrap(data).order(java.nio.ByteOrder.nativeOrder()).getInt(0));
                }
                texturesDuringDraw.add(texturesByUnit.getOrDefault(0, -1));
                colors.add(legacy.value("m_Color").clone());
                if (initialFloats.containsKey("m_Initial")) {
                    initialDrawValues.add(legacy.value("m_Initial").clone());
                }
                matrices.add(legacy.value("g_WorldViewProjectionMatrix").clone());
            } else if (method.getName().equals("glBufferData") && args[1] instanceof FloatBuffer) {
                FloatBuffer data = ((FloatBuffer) args[1]).duplicate();
                float[] copy = new float[data.remaining()];
                data.get(copy);
                uploads.add(copy);
            }
            return legacy.invoke(proxy, method, args);
        }
    }
}
