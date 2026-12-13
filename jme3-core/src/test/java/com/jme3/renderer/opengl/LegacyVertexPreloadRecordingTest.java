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

import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.util.BufferUtils;
import java.lang.reflect.Method;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LegacyVertexPreloadRecordingTest {
    @Test
    void preloadWithoutADrawUploadsFrozenBytesAndPreservesSourceCursors() {
        PreloadMock gl = new PreloadMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            VertexBuffer source = mesh().getBuffer(VertexBuffer.Type.Position);
            FloatBuffer data = (FloatBuffer) source.getData();
            data.position(2).mark().position(4);
            RGICommandList list = f.begin();
            int before = gl.nativeCalls;
            f.renderer.updateBufferData(source);
            assertEquals(before, gl.nativeCalls);
            assertEquals(4, data.position());
            data.reset();
            assertEquals(2, data.position());
            assertEquals(9, data.limit());
            f.backend.end();
            data.put(0, 99f);
            f.execute(list);
            assertEquals(1, gl.floatUploads.size());
            assertArrayEquals(new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0}, gl.floatUploads.get(0));
            assertTrue(gl.drawValues.isEmpty());
            assertEquals(-1, source.getId(), "Producer never receives the execution buffer's native name");
        }
    }

    @Test
    void explicitUpdateNotifiesUnmarkedNioWritesAndOldSealedDrawKeepsOldSnapshot() {
        PreloadMock gl = new PreloadMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            Mesh mesh = mesh();
            VertexBuffer source = mesh.getBuffer(VertexBuffer.Type.Position);
            RGICommandList first = f.begin();
            f.graphics();
            f.renderer.renderMesh(mesh, 0, 1, null);
            f.backend.end();
            FloatBuffer data = (FloatBuffer) source.getData();
            long previousRevision = source.getDataRevision();
            data.put(0, 42f);
            RGICommandList second = f.begin();
            f.renderer.updateBufferData(source);
            assertTrue(source.getDataRevision() > previousRevision);
            f.graphics();
            f.renderer.renderMesh(mesh, 0, 1, null);
            f.backend.end();
            data.put(0, 99f);
            f.execute(first);
            f.execute(second);
            assertEquals(List.of(0f, 42f), gl.drawValues);
            assertEquals(2, gl.floatUploads.size());
            assertEquals(3, f.backend.capturedVertexBufferVersions(),
                    "Position changes once; unchanged indices retain their single snapshot");
            assertEquals(3, gl.cpuVertexUploads.size(),
                    "Preload and the following draw reuse the same new native position buffer");
        }
    }

    @Test
    void preloadDoesNotForceIndependentSnapshotBatchesIntoProducerOrder() {
        PreloadMock gl = new PreloadMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            Mesh mesh = mesh();
            VertexBuffer source = mesh.getBuffer(VertexBuffer.Type.Position);
            FloatBuffer data = (FloatBuffer) source.getData();
            RGICommandList preload = f.begin();
            f.renderer.updateBufferData(source);
            f.backend.end();
            f.execute(preload);

            RGICommandList first = f.begin();
            f.graphics();
            f.renderer.renderMesh(mesh, 0, 1, null);
            f.backend.end();

            data.put(0, 42f);
            RGICommandList second = f.begin();
            f.renderer.updateBufferData(source);
            f.graphics();
            f.renderer.renderMesh(mesh, 0, 1, null);
            f.backend.end();

            data.put(0, 7f);
            source.setUpdateNeeded();
            RGICommandList third = f.begin();
            f.graphics();
            f.renderer.renderMesh(mesh, 0, 1, null);
            f.backend.end();

            f.execute(third);
            f.execute(second);
            f.execute(first);
            assertEquals(List.of(7f, 42f, 0f), gl.drawValues);
            assertEquals(3, gl.floatUploads.size());
        }
    }

    @Test
    void preloadAndFollowingDrawReuseTheSameUploadedMirror() {
        PreloadMock gl = new PreloadMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            Mesh mesh = mesh();
            RGICommandList list = f.begin();
            f.renderer.updateBufferData(mesh.getBuffer(VertexBuffer.Type.Position));
            f.renderer.updateBufferData(mesh.getBuffer(VertexBuffer.Type.Index));
            f.graphics();
            f.renderer.renderMesh(mesh, 0, 1, null);
            f.backend.end();
            f.execute(list);
            assertEquals(List.of(0f), gl.drawValues);
            assertEquals(1, gl.floatUploads.size());
            assertEquals(1, gl.shortUploads.size());
            assertArrayEquals(new short[]{0, 1, 2}, gl.shortUploads.get(0));
            assertEquals(2, gl.cpuVertexUploads.size());
            assertTrue(gl.cpuVertexUploads.values().stream().allMatch(count -> count == 1));
        }
    }

    @Test
    void pendingGpuPreloadKeepsSnapshotBudgetAndNativeAllocationUntilRetired() {
        PreloadMock gl = new PreloadMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            VertexBuffer source = mesh().getBuffer(VertexBuffer.Type.Position);
            RGICommandList list = f.begin();
            f.renderer.updateBufferData(source);
            f.backend.end();
            f.backend.close();
            f.producerClosed = true;
            gl.completionReady = false;
            RGIGpuCompletion completion = list.tryExecuteTrackedResources(f.driver, f.playback);
            assertNotNull(completion);
            f.pendingCompletions.add(completion);
            assertEquals(RGIGpuCompletion.Status.PENDING, f.driver.RGIPollGpuCompletion(completion));
            f.playback.drainRetiredResources();
            assertEquals(36, f.session.used(LegacyRecordingSession.Kind.VERTEX_BUFFER));
            int id = gl.cpuVertexUploads.keySet().iterator().next();
            assertEquals(0, gl.deletes.getOrDefault(id, 0));
            gl.completionReady = true;
            assertEquals(RGIGpuCompletion.Status.SUCCEEDED, f.driver.RGIPollGpuCompletion(completion));
            assertEquals(36, f.session.used(LegacyRecordingSession.Kind.VERTEX_BUFFER));
            f.driver.RGIRetireGpuCompletion(completion);
            f.pendingCompletions.remove(completion);
            f.playback.drainRetiredResources();
            assertEquals(0, f.session.used(LegacyRecordingSession.Kind.VERTEX_BUFFER));
            assertEquals(1, gl.deletes.get(id));
        }
    }

    @Test
    void discardedPreloadDoesNotUploadAndItsBudgetReturnsOnOwnerCleanup() {
        PreloadMock gl = new PreloadMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            RGICommandList list = f.begin();
            f.renderer.updateBufferData(mesh().getBuffer(VertexBuffer.Type.Position));
            f.backend.end();
            list.discard();
            f.backend.close();
            f.producerClosed = true;
            f.playback.drainRetiredResources();
            assertTrue(gl.cpuVertexUploads.isEmpty());
            assertEquals(0, f.session.used(LegacyRecordingSession.Kind.VERTEX_BUFFER));
            assertEquals(0, f.session.count(LegacyRecordingSession.Kind.TRANSIENT));
        }
    }

    @Test
    void byteBudgetFailurePrecedesNotificationAndCanBeRetried() throws ReflectiveOperationException {
        PreloadMock gl = new PreloadMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            var budgetField = LegacyRecordingSession.class.getDeclaredField("budget");
            budgetField.setAccessible(true);
            Object budget = budgetField.get(f.session);
            var maximumField = budget.getClass().getDeclaredField("maximumBytes");
            maximumField.setAccessible(true);
            long[] maxima = (long[]) maximumField.get(budget);
            maxima[LegacyRecordingSession.Kind.VERTEX_BUFFER.ordinal()] = 35;
            VertexBuffer source = mesh().getBuffer(VertexBuffer.Type.Position);
            long revision = source.getDataRevision();
            RGICommandList list = f.begin();
            assertThrows(IllegalArgumentException.class, () -> f.renderer.updateBufferData(source));
            assertEquals(revision, source.getDataRevision());
            assertEquals(0, list.getCommandCount());
            assertEquals(0, f.backend.capturedVertexBufferVersions());
            maxima[LegacyRecordingSession.Kind.VERTEX_BUFFER.ordinal()] = 36;
            f.renderer.updateBufferData(source);
            f.backend.end();
            f.execute(list);
            assertEquals(1, gl.floatUploads.size());
        }
    }

    @Test
    void captureFailureKeepsTheNotificationAndOldSnapshotThenRetryPublishesNewData() {
        PreloadMock gl = new PreloadMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            FaultBuffer source = new FaultBuffer();
            Mesh mesh = mesh();
            mesh.clearBuffer(VertexBuffer.Type.Position);
            mesh.setBuffer(source);
            RGICommandList list = f.begin();
            f.graphics();
            f.renderer.renderMesh(mesh, 0, 1, null);
            FloatBuffer data = (FloatBuffer) source.getData();
            data.put(0, 17f);
            long revision = source.getDataRevision();
            long versions = f.backend.capturedVertexBufferVersions();
            source.failAtRead = source.reads + 2;
            assertSame(source.failure, assertThrows(IllegalStateException.class,
                    () -> f.renderer.updateBufferData(source)));
            assertTrue(source.getDataRevision() > revision);
            assertTrue(source.isUpdateNeeded());
            assertEquals(versions, f.backend.capturedVertexBufferVersions());
            source.failAtRead = -1;
            f.renderer.updateBufferData(source);
            f.renderer.renderMesh(mesh, 0, 1, null);
            f.backend.end();
            f.execute(list);
            assertEquals(List.of(0f, 17f), gl.drawValues);
        }
    }

    @Test
    void gpuAliasesRejectPreloadWithoutReadingPlaceholderOrRecordingAnUpload() {
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true)) {
            RGICommandList list = f.begin();
            VertexBuffer alias = f.matrixView();
            f.renderer.shareVertexBufferStorage(alias, f.buffer(64));
            long revision = alias.getDataRevision();
            int commands = list.getCommandCount();
            long bytes = f.backend.capturedVertexBytes();
            assertThrows(UnsupportedOperationException.class, () -> f.renderer.updateBufferData(alias));
            assertEquals(revision, alias.getDataRevision());
            assertEquals(commands, list.getCommandCount());
            assertEquals(bytes, f.backend.capturedVertexBytes());
            f.renderer.deleteBuffer(alias);
            assertThrows(UnsupportedOperationException.class, () -> f.renderer.updateBufferData(alias),
                    "Detached GPU layouts must not become CPU uploads after explicit deletion");
            assertEquals(revision, alias.getDataRevision());
        }
    }

    @Test
    void preloadRequiresAnActiveProducerBatchAndRejectsCpuOnlyInputs() throws InterruptedException {
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true)) {
            VertexBuffer source = mesh().getBuffer(VertexBuffer.Type.Position);
            long revision = source.getDataRevision();
            assertThrows(IllegalStateException.class, () -> f.renderer.updateBufferData(source));
            f.begin();
            AtomicReference<Throwable> problem = new AtomicReference<>();
            Thread other = new Thread(() -> {
                try {
                    f.renderer.updateBufferData(source);
                } catch (Throwable failure) {
                    problem.set(failure);
                }
            });
            other.start();
            other.join(5000);
            assertFalse(other.isAlive());
            assertInstanceOf(IllegalStateException.class, problem.get());
            assertEquals(revision, source.getDataRevision());
            source.setUsage(VertexBuffer.Usage.CpuOnly);
            revision = source.getDataRevision();
            assertThrows(IllegalArgumentException.class, () -> f.renderer.updateBufferData(source));
            assertEquals(revision, source.getDataRevision());
        }
    }

    private static Mesh mesh() {
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0});
        mesh.setBuffer(VertexBuffer.Type.Index, 3, new short[]{0, 1, 2});
        return mesh;
    }

    private static final class FaultBuffer extends VertexBuffer {
        final IllegalStateException failure = new IllegalStateException("Injected CPU capture failure");
        int reads;
        int failAtRead = -1;

        FaultBuffer() {
            super(Type.Position);
            setupData(Usage.Dynamic, 3, Format.Float,
                    BufferUtils.createFloatBuffer(new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0}));
        }

        @Override
        public Buffer getData() {
            if (++reads == failAtRead) {
                throw failure;
            }
            return super.getData();
        }
    }

    private static final class PreloadMock extends LegacyIndirectRecordingTest.Mock {
        final List<float[]> floatUploads = new ArrayList<>();
        final List<short[]> shortUploads = new ArrayList<>();
        final java.util.Map<Integer, float[]> positions = new java.util.HashMap<>();
        final List<Float> drawValues = new ArrayList<>();
        int positionBuffer;

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            Object result = super.invoke(proxy, method, args);
            if (method.getName().equals("glBufferData")) {
                if (args[1] instanceof FloatBuffer) {
                    FloatBuffer input = ((FloatBuffer) args[1]).duplicate();
                    float[] values = new float[input.remaining()];
                    input.get(values);
                    floatUploads.add(values);
                    positions.put(bound.get((Integer) args[0]), values);
                } else if (args[1] instanceof ShortBuffer) {
                    ShortBuffer input = ((ShortBuffer) args[1]).duplicate();
                    short[] values = new short[input.remaining()];
                    input.get(values);
                    shortUploads.add(values);
                }
            } else if (method.getName().equals("glVertexAttribPointer") && (Integer) args[0] == 0) {
                positionBuffer = bound.get(GL.GL_ARRAY_BUFFER);
            } else if (method.getName().startsWith("glDraw")) {
                drawValues.add(positions.get(positionBuffer)[0]);
            }
            return result;
        }
    }
}
