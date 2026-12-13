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
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import com.jme3.util.NativeObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class LegacyRecordedDeletionTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletedCpuVertexSourceRecreatesItsTokenWhileSealedAndGpuBatchesKeepOldStorage(boolean dispose) {
        var f = new LegacyIndirectRecordingTest.Fixture(true);
        try (f) {
            Mesh mesh = mesh();
            VertexBuffer positions = mesh.getBuffer(VertexBuffer.Type.Position);
            BufferObject transforms = f.buffer(64);
            BufferObject commands = f.buffer(40);
            VertexBuffer alias = f.matrixView();
            RGICommandList first = recordIndirect(f, mesh, transforms, commands, alias);
            assertEquals(-1, positions.getId());
            int callsBefore = f.gl.nativeCalls;
            delete(f, positions, dispose);
            delete(f, positions, dispose);
            assertEquals(callsBefore, f.gl.nativeCalls, "Deletion only changes producer metadata");
            assertEquals(-1, positions.getId());
            assertEquals(42, f.session.used(LegacyRecordingSession.Kind.VERTEX_BUFFER));
            RGICommandList second = recordIndirect(f, mesh, transforms, commands, alias);
            assertEquals(3, f.backend.capturedVertexBufferVersions());
            assertEquals(78, f.session.used(LegacyRecordingSession.Kind.VERTEX_BUFFER));
            f.gl.completionReady = false;
            for (RGICommandList list : new RGICommandList[]{first, second}) {
                RGIGpuCompletion completion = list.tryExecuteTrackedResources(f.driver, f.playback);
                assertNotNull(completion);
                assertEquals(RGIGpuCompletion.Status.PENDING, completion.getStatus());
                f.pendingCompletions.add(completion);
            }
            assertEquals(3, f.gl.cpuVertexUploads.size());
            f.backend.close();
            f.producerClosed = true;
            f.playback.drainRetiredResources();
            assertEquals(78, f.session.used(LegacyRecordingSession.Kind.VERTEX_BUFFER));
            for (int id : f.gl.cpuVertexUploads.keySet()) {
                assertEquals(0, f.gl.deletes.getOrDefault(id, 0));
            }
            f.gl.completionReady = true;
            for (RGIGpuCompletion completion : f.pendingCompletions) {
                assertEquals(RGIGpuCompletion.Status.SUCCEEDED, f.driver.RGIPollGpuCompletion(completion));
                f.driver.RGIRetireGpuCompletion(completion);
            }
            f.pendingCompletions.clear();
            f.playback.drainRetiredResources();
            assertEquals(0, f.session.used(LegacyRecordingSession.Kind.VERTEX_BUFFER));
            for (int id : f.gl.cpuVertexUploads.keySet()) {
                assertEquals(1, f.gl.deletes.get(id));
            }
        }
        for (int id : f.gl.cpuVertexUploads.keySet()) {
            assertEquals(1, f.gl.deletes.get(id), "NativeObjectManager cleanup must not delete retired execution storage again");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletingAliasViewLeavesItsCanonicalBufferAllocationAndGpuHistoryAlive(boolean dispose) {
        var f = new LegacyIndirectRecordingTest.Fixture(true);
        try (f) {
            BufferObject transforms = f.buffer(64);
            BufferObject commands = f.buffer(40);
            VertexBuffer alias = f.matrixView();
            RGICommandList recorded = recordIndirect(f, mesh(), transforms, commands, alias);
            f.begin();
            var storage = f.backend.RGILegacyBuffer(transforms);
            int callsBefore = f.gl.nativeCalls;
            delete(f, alias, dispose);
            delete(f, alias, dispose);
            assertEquals(callsBefore, f.gl.nativeCalls);
            assertTrue(f.session.live(storage));
            assertSame(storage, f.backend.RGILegacyBuffer(transforms));
            f.graphics();
            assertThrows(IllegalStateException.class,
                    () -> f.renderer.renderMeshIndirect(mesh(), 0, commands, 0, new VertexBuffer[]{alias}));
            f.backend.end();
            f.execute(recorded);
            assertEquals(42f, f.gl.drawTranslation);
            assertEquals(1, f.gl.fullUploads.get(f.gl.computeTransforms));
            assertEquals(0, f.gl.deletes.getOrDefault(f.gl.computeTransforms, 0));
        }
        assertEquals(1, f.gl.deletes.get(f.gl.computeTransforms));
        assertEquals(1, f.gl.deletes.get(f.gl.computeCommands));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletedBufferObjectRecreatesCanonicalStorageWithoutChangingSourceOrSealedUpload(boolean dispose) {
        try (var f = new LegacyIndirectRecordingTest.Fixture(true)) {
            BufferObject transforms = f.buffer(64);
            BufferObject commands = f.buffer(40);
            f.begin();
            f.compute(transforms, commands);
            var previous = f.backend.RGILegacyBuffer(transforms);
            f.backend.end();
            assertEquals(-1, transforms.getId());
            long revision = transforms.getDataRevision();
            int callsBefore = f.gl.nativeCalls;
            delete(f, transforms, dispose);
            delete(f, transforms, dispose);
            assertEquals(callsBefore, f.gl.nativeCalls);
            assertEquals(-1, transforms.getId());
            assertEquals(revision, transforms.getDataRevision());
            assertEquals(104, f.session.used(LegacyRecordingSession.Kind.STORAGE_BUFFER));
            f.begin();
            var replacement = f.backend.RGILegacyBuffer(transforms);
            assertNotSame(previous, replacement);
            f.compute(transforms, commands);
            f.backend.end();
            assertEquals(168, f.session.used(LegacyRecordingSession.Kind.STORAGE_BUFFER));
            for (RGICommandList list : f.lists) {
                f.execute(list);
            }
            assertEquals(2, f.gl.dispatches);
            assertEquals(3, f.gl.fullUploads.size());
            assertTrue(f.gl.fullUploads.values().stream().allMatch(count -> count == 1));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletedImageUnbindsEveryWrapperAndRecreatesOnlyThatSourceAllocation(boolean dispose) {
        try (var f = new LegacyIndirectRecordingTest.Fixture(true)) {
            Texture2D texture = texture();
            Texture2D independent = texture();
            f.begin();
            f.backend.RGISetTexture(0, texture);
            texture.setMagFilter(Texture.MagFilter.Bilinear);
            f.backend.RGISetTexture(1, texture);
            f.backend.RGISetTexture(2, independent);
            var previous = bindings(f);
            var oldStorage = previous.textures.get(0).version;
            var independentStorage = previous.textures.get(2).version;
            assertEquals(-1, texture.getImage().getId());
            int callsBefore = f.gl.nativeCalls;
            delete(f, texture.getImage(), dispose);
            delete(f, texture.getImage(), dispose);
            assertEquals(callsBefore, f.gl.nativeCalls);
            var cleared = bindings(f);
            assertFalse(cleared.textures.containsKey(0));
            assertFalse(cleared.textures.containsKey(1));
            assertSame(independentStorage, cleared.textures.get(2).version);
            assertTrue(f.session.live(independentStorage));
            f.backend.RGISetTexture(0, texture);
            assertNotSame(oldStorage, bindings(f).textures.get(0).version);
            assertEquals(-1, texture.getImage().getId());
            f.backend.end();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletedFramebufferRecreatesOnlyItsLayoutAndPreservesAttachmentStorage(boolean dispose) throws ReflectiveOperationException {
        try (var f = new LegacyIndirectRecordingTest.Fixture(true)) {
            Texture2D texture = texture();
            FrameBuffer target = new FrameBuffer(2, 2, 1);
            target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(texture));
            target.setMipMapsGenerationHint(false);
            RGICommandList list = f.begin();
            f.backend.RGISetTexture(0, texture);
            var storage = bindings(f).textures.get(0).version;
            f.backend.RGISetFrameBuffer(target);
            var field = LegacyRecordingBackend.class.getDeclaredField("boundTarget");
            field.setAccessible(true);
            var oldLayout = ((LegacyRenderTargets.Target) field.get(f.backend)).layout;
            f.backend.RGIClearBuffers(true, false, false);
            f.backend.end();
            int callsBefore = f.gl.nativeCalls;
            delete(f, target, dispose);
            delete(f, target, dispose);
            assertEquals(callsBefore, f.gl.nativeCalls);
            assertEquals(-1, target.getId());
            assertTrue(f.session.live(storage), "Framebuffer deletion does not own its independent texture attachment");
            f.begin();
            f.backend.RGISetFrameBuffer(target);
            assertNotSame(oldLayout, ((LegacyRenderTargets.Target) field.get(f.backend)).layout);
            f.backend.RGISetTexture(0, texture);
            assertSame(storage, bindings(f).textures.get(0).version);
            f.backend.RGIClearBuffers(true, false, false);
            f.backend.end();
            f.execute(list);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletedShaderRecreatesProgramWhileItsSealedDrawRemainsExecutable(boolean dispose) {
        try (var f = new LegacyIndirectRecordingTest.Fixture(true)) {
            Shader source = shader();
            Mesh mesh = mesh();
            RGICommandList first = recordDirect(f, source, mesh);
            var previous = f.backend.RGILegacyShader(source);
            int callsBefore = f.gl.nativeCalls;
            delete(f, source, dispose);
            delete(f, source, dispose);
            assertEquals(callsBefore, f.gl.nativeCalls);
            assertEquals(-1, source.getId());
            RGICommandList second = recordDirect(f, source, mesh);
            assertNotSame(previous, f.backend.RGILegacyShader(source));
            f.execute(first);
            f.execute(second);
            assertEquals(2, f.gl.legacy.createdPrograms.size());
            assertEquals(1, f.gl.legacy.livePrograms.size());
            assertEquals(-1, source.getId());
        }
    }

    @Test
    void unknownUnuploadedDestructionClonesDoNotRetireKnownSourcesWithTheSameMinusOneId() {
        try (var f = new LegacyIndirectRecordingTest.Fixture(true)) {
            f.begin();
            Texture2D texture = texture();
            f.backend.RGISetTexture(0, texture);
            var oldImage = bindings(f).textures.get(0).version;
            BufferObject buffer = f.buffer(64);
            var oldBuffer = f.backend.RGILegacyBuffer(buffer);
            Shader source = shader();
            var oldProgram = f.backend.RGILegacyShader(source);
            Mesh mesh = mesh();
            var attributes = mesh.getBufferList().getArray();
            var oldInput = f.backend.RGILegacyVertexInput(attributes, null, null, mesh.getBuffer(VertexBuffer.Type.Index));
            int callsBefore = f.gl.nativeCalls;
            f.backend.RGIDeleteImage((Image) texture.getImage().createDestructableClone());
            f.backend.RGIDeleteBuffer((BufferObject) buffer.createDestructableClone());
            f.backend.RGIDeleteShader((Shader) source.createDestructableClone());
            f.backend.RGIDeleteBuffer((VertexBuffer) mesh.getBuffer(VertexBuffer.Type.Position).createDestructableClone());
            f.backend.RGIDeleteFrameBuffer((FrameBuffer) new FrameBuffer(2, 2, 1).createDestructableClone());
            assertEquals(callsBefore, f.gl.nativeCalls);
            assertSame(oldImage, bindings(f).textures.get(0).version);
            assertSame(oldBuffer, f.backend.RGILegacyBuffer(buffer));
            assertSame(oldProgram, f.backend.RGILegacyShader(source));
            assertSame(oldInput, f.backend.RGILegacyVertexInput(attributes, null, null, mesh.getBuffer(VertexBuffer.Type.Index)));
            assertTrue(f.session.live(oldImage));
            assertTrue(f.session.live(oldBuffer));
            assertTrue(f.session.live(oldProgram));
            f.backend.end();
        }
    }

    @Test
    void unknownNativeDestructionClonesAreRejectedBeforeAnyGlCall() {
        try (var f = new LegacyIndirectRecordingTest.Fixture(true)) {
            NativeObject[] sources = {texture().getImage(), new BufferObject(), shader(),
                mesh().getBuffer(VertexBuffer.Type.Position), new FrameBuffer(2, 2, 1)};
            int callsBefore = f.gl.nativeCalls;
            for (int i = 0; i < sources.length; i++) {
                sources[i].setId(200 + i);
                NativeObject clone = sources[i].createDestructableClone();
                if (clone instanceof Image) {
                    assertThrows(UnsupportedOperationException.class, () -> f.backend.RGIDeleteImage((Image) clone));
                } else if (clone instanceof BufferObject) {
                    assertThrows(UnsupportedOperationException.class, () -> f.backend.RGIDeleteBuffer((BufferObject) clone));
                } else if (clone instanceof Shader) {
                    assertThrows(UnsupportedOperationException.class, () -> f.backend.RGIDeleteShader((Shader) clone));
                } else if (clone instanceof VertexBuffer) {
                    assertThrows(UnsupportedOperationException.class, () -> f.backend.RGIDeleteBuffer((VertexBuffer) clone));
                } else {
                    assertThrows(UnsupportedOperationException.class, () -> f.backend.RGIDeleteFrameBuffer((FrameBuffer) clone));
                }
                assertEquals(200 + i, sources[i].getId());
            }
            assertEquals(callsBefore, f.gl.nativeCalls);
        }
    }

    @Test
    void disposalOnAnotherThreadQueuesMetadataUntilTheProducerRuns() throws InterruptedException {
        try (var f = new LegacyIndirectRecordingTest.Fixture(true)) {
            f.begin();
            BufferObject source = f.buffer(64);
            var previous = f.backend.RGILegacyBuffer(source);
            int nativeCalls = f.gl.nativeCalls;
            Thread disposer = new Thread(() -> {
                source.dispose();
                source.dispose();
            });
            disposer.start();
            disposer.join();
            assertEquals(nativeCalls, f.gl.nativeCalls);
            assertTrue(f.session.live(previous));
            assertTrue(f.session.hasDisposedSources());
            var replacement = f.backend.RGILegacyBuffer(source);
            assertNotSame(previous, replacement);
            assertFalse(f.session.live(previous));
            assertFalse(f.session.hasDisposedSources());
            source.dispose();
            f.backend.RGIGetCommandContext();
            assertFalse(f.session.live(replacement), "Recapturing a disposed source restores observation");
            f.backend.end();
            for (RGICommandList list : f.lists) {
                list.discard();
            }
            f.backend.close();
            f.producerClosed = true;
            source.dispose();
            assertFalse(f.session.hasDisposedSources());
        }
    }

    @Test
    void disposedMeshesReturnByteCreditsEvenWhileSourcesRemainStronglyReachable() {
        try (var f = new LegacyIndirectRecordingTest.Fixture(true)) {
            Shader source = shader();
            java.util.List<Mesh> heldSources = new java.util.ArrayList<>();
            for (int i = 0; i < 32; i++) {
                Mesh mesh = mesh();
                heldSources.add(mesh);
                RGICommandList list = recordDirect(f, source, mesh);
                for (VertexBuffer buffer : mesh.getBufferList()) {
                    buffer.dispose();
                }
                f.backend.RGIGetCommandContext();
                assertEquals(42, f.session.used(LegacyRecordingSession.Kind.VERTEX_BUFFER),
                        "Sealed work still holds the disposed mesh");
                f.execute(list);
                assertEquals(0, f.session.used(LegacyRecordingSession.Kind.VERTEX_BUFFER),
                        "Completed work returns credits without waiting for source GC");
            }
            assertEquals(32, heldSources.size());
            assertEquals(3, heldSources.get(0).getVertexCount());
        }
    }

    private static void delete(LegacyIndirectRecordingTest.Fixture f, NativeObject source, boolean dispose) {
        if (dispose) {
            source.dispose();
            f.backend.RGIGetCommandContext();
        } else if (source instanceof VertexBuffer) {
            f.backend.RGIDeleteBuffer((VertexBuffer) source);
        } else if (source instanceof BufferObject) {
            f.backend.RGIDeleteBuffer((BufferObject) source);
        } else if (source instanceof Image) {
            f.backend.RGIDeleteImage((Image) source);
        } else if (source instanceof Shader) {
            f.backend.RGIDeleteShader((Shader) source);
        } else {
            f.backend.RGIDeleteFrameBuffer((FrameBuffer) source);
        }
    }

    private static RGICommandList recordIndirect(LegacyIndirectRecordingTest.Fixture f, Mesh mesh,
            BufferObject transforms, BufferObject commands, VertexBuffer alias) {
        RGICommandList list = f.begin();
        f.compute(transforms, commands);
        f.renderer.shareVertexBufferStorage(alias, transforms);
        f.graphics();
        f.renderer.renderMeshIndirect(mesh, 0, commands, 0, new VertexBuffer[]{alias});
        f.backend.end();
        return list;
    }

    private static RGICommandList recordDirect(LegacyIndirectRecordingTest.Fixture f, Shader shader, Mesh mesh) {
        RGICommandList list = f.begin();
        f.renderer.prepareRenderState(RenderState.DEFAULT);
        f.renderer.prepareShader(shader);
        f.renderer.renderMesh(mesh, 0, 1, null);
        f.backend.end();
        return list;
    }

    private static LegacyRecordingBackend.Bindings bindings(LegacyIndirectRecordingTest.Fixture f) {
        return (LegacyRecordingBackend.Bindings) f.backend.RGILegacyShaderBindings(shader());
    }

    private static Shader shader() {
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "vertex", "in vec3 inPosition; void main() {}", "", "GLSL430");
        shader.addSource(Shader.ShaderType.Fragment, "fragment", "void main() {}", "", "GLSL430");
        return shader;
    }

    private static Mesh mesh() {
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0});
        mesh.setBuffer(VertexBuffer.Type.Index, 3, new short[]{0, 1, 2});
        return mesh;
    }

    private static Texture2D texture() {
        Texture2D texture = new Texture2D(new Image(Image.Format.RGBA8, 2, 2,
                BufferUtils.createByteBuffer(16), ColorSpace.Linear));
        texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        texture.setMagFilter(Texture.MagFilter.Nearest);
        return texture;
    }
}
