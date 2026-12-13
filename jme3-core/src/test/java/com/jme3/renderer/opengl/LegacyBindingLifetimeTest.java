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
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyBindingLifetimeTest {
    private final LegacyUniformCaptureTest.Recording calls = new LegacyUniformCaptureTest.Recording();
    private final List<RGICommandList> batches = new ArrayList<>();
    private GLRenderer renderer;
    private OpenGLDrv driver;
    private LegacyRecordingPlayback playback;
    private LegacyRecordingSession session;
    private LegacyRecordingBackend backend;
    private Shader shader;
    private Mesh mesh;
    private boolean producerClosed;

    private <T> T proxy(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> {
                    if (method.getName().equals("glClientWaitSync")) {
                        return GL4.GL_ALREADY_SIGNALED;
                    }
                    if (method.getName().equals("glGetUniformfv") || method.getName().equals("glGetUniformiv")) {
                        return null;
                    }
                    return calls.invoke(proxy, method, args);
                }));
    }

    @BeforeEach
    void initialize() {
        renderer = new GLRenderer(proxy(GL4.class), proxy(GLExt.class), proxy(GLFbo.class));
        renderer.initialize();
        renderer.getCaps().add(Caps.OpenGL43);
        driver = (OpenGLDrv) renderer.getRGI();
        playback = new LegacyRecordingPlayback(driver);
        session = playback.createRecordingSession(Thread.currentThread());
        backend = new LegacyRecordingBackend(session, driver.RGIGetCaps(), driver.RGIGetLimits(), false, 4096, 4096);
        backend.setOutputTarget(playback.declareCallerOwnedOutput(null, 40, 30, 1));
        backend.RGISetViewPort(0, 0, 40, 30);
        shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "vertex", "attribute vec3 inPosition; uniform mat4 g_WorldViewProjectionMatrix; void main() {}", "", "GLSL100");
        shader.addSource(Shader.ShaderType.Fragment, "fragment", "uniform vec4 m_Color; uniform sampler2D m_Texture; void main() {}", "", "GLSL100");
        shader.getUniform("m_Color").setValue(VarType.Vector4, ColorRGBA.Red);
        shader.getUniform("g_WorldViewProjectionMatrix").setValue(VarType.Matrix4, new Matrix4f());
        shader.getUniform("m_Texture").setValue(VarType.Int, 0);
        mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0});
    }

    @AfterEach
    void cleanup() {
        if (!producerClosed) {
            backend.cancel();
        }
        for (RGICommandList batch : batches) {
            if (batch.getState() == RGICommandList.State.SEALED || batch.getState() == RGICommandList.State.RECORDING) {
                batch.discard();
            }
        }
        if (!producerClosed) {
            backend.close();
        }
        playback.close();
        renderer.cleanup();
    }

    private Texture2D texture() {
        Texture2D texture = new Texture2D(new Image(Image.Format.RGBA8, 2, 2,
                BufferUtils.createByteBuffer(16), ColorSpace.Linear));
        texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        texture.setMagFilter(Texture.MagFilter.Nearest);
        return texture;
    }

    private RGICommandList begin() {
        RGICommandList batch = backend.newCommandList();
        batches.add(batch);
        backend.begin(batch);
        return batch;
    }

    private LegacyRecordingBackend.Bindings bindings() {
        return (LegacyRecordingBackend.Bindings) backend.RGILegacyShaderBindings(shader);
    }

    private void draw(LegacyRecordingBackend.Bindings bindings) {
        var commands = backend.RGIGetCommandContext();
        commands.RGISetGraphicsPipeline(backend.RGILegacyPipeline(shader, RenderState.DEFAULT, Mesh.Mode.Triangles, 0, null));
        commands.RGISetShaderBindings(bindings);
        commands.RGISetVertexInput(backend.RGILegacyVertexInput(mesh.getBufferList().getArray(), null, null, null));
        commands.RGIDrawPrimitive(0, 3, 1);
    }

    private void executeAndDrain(RGICommandList batch) {
        RGIGpuCompletion completion = batch.tryExecuteTrackedResources(driver, playback);
        assertNotNull(completion);
        assertEquals(RGIGpuCompletion.Status.SUCCEEDED, driver.RGIPollGpuCompletion(completion));
        driver.RGIRetireGpuCompletion(completion);
        playback.drainRetiredResources();
    }

    @Test
    void sharedImageUpdatePreservesBindingOrderExceptForTheExplicitlyReboundSlot() {
        begin();
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        backend.RGISetTexture(1, texture);
        backend.RGISetTexture(2, texture);
        backend.RGISetTexture(0, texture);
        backend.RGISetTexture(1, texture);
        var old = bindings();
        assertEquals(List.of(2, 0, 1), new ArrayList<>(old.textures.keySet()));
        texture.getImage().getData(0).put(0, (byte) 7);
        texture.getImage().setUpdateNeeded();
        backend.RGISetTexture(0, texture);
        var current = bindings();
        assertEquals(List.of(2, 1, 0), new ArrayList<>(current.textures.keySet()));
        assertEquals(List.of(2, 0, 1), new ArrayList<>(old.textures.keySet()));
        assertNotSame(old.textures.get(0).version, current.textures.get(0).version);
        assertSame(current.textures.get(0).version, current.textures.get(2).version);
        backend.end();
    }

    @Test
    void repeatedPendingStateStillRejectsRebindAfterSourceDeletion() {
        begin();
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        var commands = backend.RGIGetCommandContext();
        var pipeline = backend.RGILegacyPipeline(shader, RenderState.DEFAULT, Mesh.Mode.Triangles, 0, null);
        var captured = bindings();
        var input = backend.RGILegacyVertexInput(mesh.getBufferList().getArray(), null, null, null);
        for (int i = 0; i < 2; i++) {
            commands.RGISetGraphicsPipeline(pipeline);
            commands.RGISetShaderBindings(captured);
            commands.RGISetVertexInput(input);
        }
        backend.RGIDeleteImage(texture.getImage());
        assertThrows(IllegalStateException.class, () -> commands.RGISetShaderBindings(captured));
        backend.RGIDeleteBuffer(mesh.getBuffer(VertexBuffer.Type.Position));
        assertThrows(IllegalStateException.class, () -> commands.RGISetVertexInput(input));
        backend.RGIDeleteShader(shader);
        assertThrows(IllegalStateException.class, () -> commands.RGISetGraphicsPipeline(pipeline));
        backend.end();
        assertThrows(IllegalStateException.class, () -> commands.RGISetGraphicsPipeline(pipeline));
    }

    @Test
    void ownedSamplerSlotSurvivesRetirementRequestButDisposalForcesANewVersion() {
        RGICommandList batch = begin();
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        var first = bindings();
        draw(first);
        session.retire(first.textures.get(0));
        backend.RGISetTexture(0, texture);
        assertSame(first.textures.get(0), bindings().textures.get(0));
        assertTrue(session.live(first.textures.get(0)), "The slot still owns its sampler");

        texture.getImage().dispose();
        backend.RGISetTexture(0, texture);
        var replacement = bindings();
        assertNotSame(first.textures.get(0), replacement.textures.get(0));
        assertNotSame(first.textures.get(0).version, replacement.textures.get(0).version);
        assertThrows(IllegalStateException.class,
                () -> backend.RGIGetCommandContext().RGISetShaderBindings(first));
        draw(replacement);
        backend.end();
        executeAndDrain(batch);
    }

    @Test
    void failedNumericPinReplacementLeavesPreviouslyBoundResourcesUsable() {
        begin();
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        var first = bindings();
        draw(first);
        shader.getUniform("m_Color").setValue(VarType.Vector4, ColorRGBA.Blue);
        var rejected = bindings();
        session.retire(rejected.state);
        playback.drainRetiredResources();
        assertThrows(IllegalArgumentException.class,
                () -> backend.RGIGetCommandContext().RGISetShaderBindings(rejected));
        assertTrue(session.live(first.state));
        assertTrue(session.live(first.textures.get(0)));
        assertDoesNotThrow(() -> backend.RGIGetCommandContext().RGIDrawPrimitive(0, 3, 1));
        backend.end();
    }

    @Test
    void filterChangeOnOneUnitKeepsTheOtherUnitsPreviousWrapperRetainable() {
        begin();
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        backend.RGISetTexture(1, texture);
        texture.setMagFilter(Texture.MagFilter.Bilinear);
        backend.RGISetTexture(0, texture);
        var current = bindings();
        assertNotSame(current.textures.get(0), current.textures.get(1));
        assertSame(current.textures.get(0).version, current.textures.get(1).version);
        assertTrue(session.live(current.textures.get(1)), "A currently bound unit must not inherit cache retirement");
        assertDoesNotThrow(() -> draw(current));
        backend.end();
    }

    @Test
    void samplerReuseAcrossUnitsStillDetectsMetadataAndSamplerChanges() {
        begin();
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        var first = bindings();
        backend.RGISetTexture(1, texture);
        var repeated = bindings();
        assertSame(first.textures.get(0), repeated.textures.get(1));
        texture.setMagFilter(Texture.MagFilter.Bilinear);
        backend.RGISetTexture(2, texture);
        var filtered = bindings();
        assertNotSame(first.textures.get(0), filtered.textures.get(2));
        assertSame(first.textures.get(0).version, filtered.textures.get(2).version);
        long revision = texture.getImage().getContentRevision();
        texture.getImage().setColorSpace(ColorSpace.sRGB);
        assertEquals(revision, texture.getImage().getContentRevision());
        backend.RGISetTexture(1, texture);
        var updated = bindings();
        assertNotSame(first.textures.get(0).version, updated.textures.get(1).version);
        assertSame(updated.textures.get(0).version, updated.textures.get(1).version);
        backend.RGIDeleteImage(texture.getImage());
        backend.RGISetTexture(2, texture);
        var recreated = bindings();
        assertNotSame(updated.textures.get(1).version, recreated.textures.get(2).version);
        backend.end();
    }

    @Test
    void retainedSamplerCannotReviveSupersededStorageAfterMetadataReturnsToItsOldValue() {
        begin();
        Texture2D original = texture();
        Texture2D alias = new Texture2D(original.getImage());
        alias.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        backend.RGISetTexture(0, original);
        var first = bindings();
        draw(first);
        // Remove the original wrapper from current slots while its recorded draw
        // retains the old allocation and its weak sampler-cache entry survives.
        backend.RGISetTexture(0, texture());
        long revision = original.getImage().getContentRevision();
        original.getImage().setColorSpace(ColorSpace.sRGB);
        backend.RGISetTexture(1, alias);
        var middle = bindings();
        original.getImage().setColorSpace(ColorSpace.Linear);
        assertEquals(revision, original.getImage().getContentRevision());
        backend.RGISetTexture(1, alias);
        var latest = bindings();
        assertNotSame(first.textures.get(0).version, latest.textures.get(1).version);
        assertNotSame(middle.textures.get(1).version, latest.textures.get(1).version);
        backend.RGISetTexture(2, original);
        var rebound = bindings();
        assertSame(latest.textures.get(1).version, rebound.textures.get(2).version);
        assertNotSame(first.textures.get(0).version, rebound.textures.get(2).version);
        backend.end();
    }

    @Test
    void setImageReplacementAndWeakSweepKeepTheUnchangedBoundUnitsCapturedImageAlive() throws Exception {
        begin();
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        backend.RGISetTexture(1, texture);
        var previous = bindings();
        LegacyTextureStorage oldStorage = previous.textures.get(1).version;
        texture.setImage(texture().getImage());
        backend.RGISetTexture(0, texture);
        // Simulate the weak-source cache's observation of an unloaded old Image,
        // independently of collector timing. Producer pins must protect its use.
        var nodes = LegacyRecordingSession.class.getDeclaredField("nodes");
        nodes.setAccessible(true);
        Object node = ((java.util.Map<?, ?>) nodes.get(session)).get(oldStorage);
        var source = node.getClass().getDeclaredField("source");
        source.setAccessible(true);
        ((java.lang.ref.Reference<?>) source.get(node)).clear();
        session.sweepWeakSources();
        var current = bindings();
        assertSame(oldStorage, current.textures.get(1).version);
        assertNotSame(oldStorage, current.textures.get(0).version);
        assertTrue(session.live(oldStorage));
        assertTrue(session.live(current.textures.get(1)));
        assertDoesNotThrow(() -> draw(current));
        backend.end();
    }

    @Test
    void cpuImageRevisionUpdatesEveryCurrentlyBoundAliasWhileEarlierDrawKeepsOldVersion() {
        begin();
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        backend.RGISetTexture(1, texture);
        var earlier = bindings();
        draw(earlier);
        LegacyTextureStorage oldStorage = earlier.textures.get(0).version;
        texture.getImage().getData(0).put(0, (byte) 7);
        texture.getImage().setUpdateNeeded();
        backend.RGISetTexture(0, texture);
        var current = bindings();
        assertNotSame(oldStorage, current.textures.get(0).version);
        assertSame(current.textures.get(0).version, current.textures.get(1).version,
                "A CPU upload changes the image shared by every still-bound unit");
        assertSame(oldStorage, earlier.textures.get(1).version, "Already captured draws remain immutable");
        assertTrue(session.live(current.textures.get(1)));
        assertDoesNotThrow(() -> draw(current));
        backend.end();
    }

    @Test
    void preparedBindingsKeepSupersededTextureAndImageWrappersUntilPendingStateIsReset() {
        begin();
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        backend.RGISetTextureImage(1, new com.jme3.texture.TextureImage(texture,
                com.jme3.texture.TextureImage.Access.WriteOnly));
        var prepared = bindings();
        draw(prepared);
        LegacyTextureSnapshot<LegacyTextureStorage> sampled = prepared.textures.get(0);
        LegacyTextureSnapshot<LegacyTextureStorage> image = prepared.images.get(1).texture;
        texture.setMagFilter(Texture.MagFilter.Bilinear);
        backend.RGISetTexture(0, texture);
        backend.RGISetTextureImage(1, new com.jme3.texture.TextureImage(texture,
                com.jme3.texture.TextureImage.Access.WriteOnly));
        assertTrue(session.live(sampled));
        assertTrue(session.live(image));
        assertDoesNotThrow(() -> backend.RGIGetCommandContext().RGIDrawPrimitive(0, 3, 1));
        backend.end();
        assertFalse(session.live(sampled));
        assertFalse(session.live(image));
    }

    @Test
    void partialSharedImageMigrationRejectsDrawAndRetryCompletesAllAliasesAfterBudgetDrain() throws Exception {
        begin();
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        texture.setMagFilter(Texture.MagFilter.Bilinear);
        backend.RGISetTexture(1, texture);
        var old = bindings();
        draw(old);
        com.jme3.renderer.rgi.RGIResource filler = new com.jme3.renderer.rgi.RGIResource() { };
        session.register(filler, null, LegacyRecordingSession.Kind.SAMPLER, 0);
        var budgetField = LegacyRecordingSession.class.getDeclaredField("budget");
        budgetField.setAccessible(true);
        Object budget = budgetField.get(session);
        var limitsField = budget.getClass().getDeclaredField("limits");
        limitsField.setAccessible(true);
        int[] limits = (int[]) limitsField.get(budget);
        int index = LegacyRecordingSession.Kind.SAMPLER.ordinal();
        int original = limits[index];
        limits[index] = session.count(LegacyRecordingSession.Kind.SAMPLER) + 1;
        try {
            texture.getImage().getData(0).put(0, (byte) 7);
            texture.getImage().setUpdateNeeded();
            assertThrows(IllegalStateException.class, () -> backend.RGISetTexture(0, texture));
            assertThrows(IllegalStateException.class, this::bindings);
            assertThrows(IllegalStateException.class, () -> backend.RGIGetCommandContext().RGIDrawPrimitive(0, 3, 1));
            session.retire(filler);
            playback.drainRetiredResources();
            backend.RGISetTexture(0, texture);
            var current = bindings();
            assertNotSame(old.textures.get(0).version, current.textures.get(0).version);
            assertSame(current.textures.get(0).version, current.textures.get(1).version);
            draw(current);
            backend.end();
        } finally {
            limits[index] = original;
        }
    }

    @Test
    void failedEndReleasesAllPendingPinsSoCloseCanRetryRetirement() throws Exception {
        verifyPendingPinFailure(false);
    }

    @Test
    void failedPendingReplacementKeepsTheNewPinReachableForCancellation() throws Exception {
        verifyPendingPinFailure(true);
    }

    private void verifyPendingPinFailure(boolean replace) throws Exception {
        RGICommandList batch = begin();
        Texture2D texture = texture();
        backend.RGISetTexture(0, texture);
        var old = bindings();
        draw(old);
        texture.setMagFilter(Texture.MagFilter.Bilinear);
        backend.RGISetTexture(0, texture);
        var next = replace ? bindings() : null;
        var busy = OpenGLResourceRetention.class.getDeclaredField("gpuOperation");
        busy.setAccessible(true);
        busy.setBoolean(session.retention, true);
        try {
            if (replace) {
                assertThrows(IllegalStateException.class,
                        () -> backend.RGIGetCommandContext().RGISetShaderBindings(next));
            } else {
                assertThrows(IllegalStateException.class, backend::end);
            }
        } finally {
            busy.setBoolean(session.retention, false);
        }
        backend.cancel();
        if (batch.getState() == RGICommandList.State.SEALED) {
            batch.discard();
        }
        backend.close();
        producerClosed = true;
        playback.drainRetiredResources();
        for (LegacyRecordingSession.Kind kind : LegacyRecordingSession.Kind.values()) {
            assertEquals(0, session.count(kind), "Cleanup must retry retirement after " + kind + " pin failure");
        }
    }

    @Test
    void repeatedSharedImageRevisionsRetireIntermediateSamplingWrappers() {
        Texture2D texture = texture();
        for (int frame = 0; frame < 32; frame++) {
            RGICommandList batch = begin();
            texture.setMagFilter(Texture.MagFilter.Nearest);
            backend.RGISetTexture(0, texture);
            texture.setMagFilter(Texture.MagFilter.Bilinear);
            backend.RGISetTexture(1, texture);
            texture.getImage().getData(0).put(0, (byte) frame);
            texture.getImage().setUpdateNeeded();
            backend.RGISetTexture(0, texture);
            draw(bindings());
            backend.end();
            executeAndDrain(batch);
            assertTrue(session.count(LegacyRecordingSession.Kind.SAMPLER) <= 2);
            assertEquals(16, session.used(LegacyRecordingSession.Kind.IMAGE));
        }
    }

    @Test
    void repeatedFilterChangesReturnSupersededWrapperBudgetAfterMockGpuRetirement() {
        Texture2D texture = texture();
        for (int frame = 0; frame < 96; frame++) {
            RGICommandList batch = begin();
            if (frame == 0) {
                backend.RGISetTexture(1, texture);
            }
            texture.setMagFilter((frame & 1) == 0 ? Texture.MagFilter.Nearest : Texture.MagFilter.Bilinear);
            backend.RGISetTexture(0, texture);
            draw(bindings());
            backend.end();
            executeAndDrain(batch);
            assertTrue(session.count(LegacyRecordingSession.Kind.SAMPLER) <= 3,
                    "Current units and pending state may retain bounded wrappers, not every past filter version");
            assertEquals(16, session.used(LegacyRecordingSession.Kind.IMAGE));
        }
        backend.close();
        producerClosed = true;
        playback.drainRetiredResources();
        assertEquals(0, session.count(LegacyRecordingSession.Kind.SAMPLER));
        assertEquals(0, session.used(LegacyRecordingSession.Kind.IMAGE));
    }
}
