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
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGICommandContext;
import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.ShaderBufferBlock.BufferType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.util.BufferUtils;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyIndirectRecordingTest {
    @Test
    void cachedCpuInputStillTracksPayloadChangesAndConversionToSharedStorage() {
        try (Fixture f = new Fixture(true)) {
            f.begin();
            Mesh mesh = mesh();
            VertexBuffer position = mesh.getBuffer(VertexBuffer.Type.Position);
            var attributes = mesh.getBufferList().getArray();
            VertexBuffer indices = mesh.getBuffer(VertexBuffer.Type.Index);
            Object initial = f.backend.RGILegacyVertexInput(attributes, null, null, indices);
            assertSame(initial, f.backend.RGILegacyVertexInput(attributes, null, null, indices));
            position.updateData(BufferUtils.createFloatBuffer(new float[]{2, 0, 0, 0, 2, 0, 0, 0, 2}));
            Object changed = f.backend.RGILegacyVertexInput(attributes, null, null, indices);
            assertNotSame(initial, changed);
            assertSame(changed, f.backend.RGILegacyVertexInput(attributes, null, null, indices));
            BufferObject storage = f.buffer(36);
            f.renderer.shareVertexBufferStorage(position, storage);
            var shared = (LegacyRecordingBackend.Input) f.backend.RGILegacyVertexInput(attributes, null, null, indices);
            assertNotSame(changed, shared);
            assertEquals(1, shared.snapshot.aliasStorages().length);
            f.backend.RGIDeleteBuffer(position);
            assertThrows(IllegalStateException.class,
                    () -> f.backend.RGILegacyVertexInput(attributes, null, null, indices));
            f.renderer.shareVertexBufferStorage(position, storage);
            var rebound = (LegacyRecordingBackend.Input) f.backend.RGILegacyVertexInput(attributes, null, null, indices);
            assertNotSame(shared, rebound);
            assertEquals(1, rebound.snapshot.aliasStorages().length);
        }
    }

    @Test
    void alternatingSharedViewsReuseInputVersionsAndLayoutChangesReplaceOnlyTheirVariant() {
        try (Fixture f = new Fixture(true)) {
            f.begin();
            BufferObject firstStorage = f.buffer(64);
            BufferObject secondStorage = f.buffer(64);
            VertexBuffer first = f.matrixView();
            VertexBuffer second = f.matrixView();
            Mesh mesh = mesh();
            f.renderer.shareVertexBufferStorage(first, firstStorage);
            f.renderer.shareVertexBufferStorage(second, secondStorage);
            var attributes = mesh.getBufferList().getArray();
            VertexBuffer indices = mesh.getBuffer(VertexBuffer.Type.Index);
            Object firstInput = f.backend.RGILegacyVertexInput(attributes, null, new VertexBuffer[]{first}, indices);
            Object secondInput = f.backend.RGILegacyVertexInput(attributes, null, new VertexBuffer[]{second}, indices);
            assertNotSame(firstInput, secondInput);
            for (int i = 0; i < 32; i++) {
                assertSame(firstInput, f.backend.RGILegacyVertexInput(attributes, null, new VertexBuffer[]{first}, indices));
                assertSame(secondInput, f.backend.RGILegacyVertexInput(attributes, null, new VertexBuffer[]{second}, indices));
            }
            assertEquals(2, f.backend.capturedVertexVersions());
            first.setInstanceSpan(2);
            f.renderer.shareVertexBufferStorage(first, firstStorage);
            assertNotSame(firstInput, f.backend.RGILegacyVertexInput(attributes, null, new VertexBuffer[]{first}, indices));
            assertSame(secondInput, f.backend.RGILegacyVertexInput(attributes, null, new VertexBuffer[]{second}, indices));
            assertEquals(3, f.backend.capturedVertexVersions());
        }
    }

    @Test
    void directInstanceFetchRejectsAnAliasCapacityOverflowBeforeNativeWork() {
        try (Fixture f = new Fixture(true)) {
            f.begin();
            VertexBuffer view = f.matrixView();
            f.renderer.shareVertexBufferStorage(view, f.buffer(64));
            f.graphics();
            Mesh mesh = mesh();
            int callsBefore = f.gl.nativeCalls;
            assertThrows(IllegalArgumentException.class,
                    () -> f.renderer.renderMesh(mesh, 0, 2, new VertexBuffer[]{view}));
            assertDoesNotThrow(() -> f.renderer.renderMesh(mesh, 0, 1, new VertexBuffer[]{view}));
            assertEquals(callsBefore, f.gl.nativeCalls);
        }
    }

    @Test
    void computeGeneratedInstanceMatrixAndIndirectCommandsUseTheirCanonicalAllocationsWithoutShadowUploads() {
        try (Fixture f = new Fixture(true)) {
            BufferObject transforms = f.buffer(64);
            BufferObject commands = f.buffer(40);
            commands.getData().putInt(0, 999);
            VertexBuffer view = f.matrixView();
            Mesh mesh = mesh();
            RGICommandList list = f.begin();
            int callsBeforeRecording = f.gl.nativeCalls;
            f.compute(transforms, commands);
            f.renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER | RGIBarrier.VERTEX_BUFFER | RGIBarrier.INDIRECT_COMMAND);
            f.renderer.shareVertexBufferStorage(view, transforms);
            f.graphics();
            f.renderer.renderMeshIndirect(mesh, 0, commands, 0, new VertexBuffer[]{view});
            f.backend.end();
            assertEquals(callsBeforeRecording, f.gl.nativeCalls, "Producer recording must issue no native calls");
            f.execute(list);
            assertEquals(1, f.gl.dispatches);
            assertEquals(1, f.gl.indirectDraws);
            assertEquals(f.gl.computeTransforms, f.gl.matrixBuffer);
            assertEquals(f.gl.computeCommands, f.gl.drawCommands);
            assertEquals(42f, f.gl.drawTranslation);
            assertEquals(3, f.gl.drawIndexCount);
            assertEquals(999, commands.getData().getInt(0), "Compute output must not be read back through the producer shadow");
            assertEquals(0f, transforms.getData().getFloat(48));
            assertEquals(1, f.gl.fullUploads.get(f.gl.computeTransforms));
            assertEquals(1, f.gl.fullUploads.get(f.gl.computeCommands));
            assertEquals(0, f.gl.partialUploads);
            assertEquals(List.of(0L, 16L, 32L, 48L), f.gl.matrixOffsets);
            f.backend.close();
            f.producerClosed = true;
            f.playback.drainRetiredResources();
            assertEquals(1, f.gl.deletes.get(f.gl.computeTransforms), "Alias views must not delete borrowed native storage");
            assertEquals(1, f.gl.deletes.get(f.gl.computeCommands));
        }
    }

    @Test
    void recordedAliasMetadataAndUploadPayloadIgnoreLaterSourceMutation() {
        try (Fixture f = new Fixture(true)) {
            BufferObject transforms = f.buffer(64);
            BufferObject commands = f.buffer(40);
            VertexBuffer view = f.matrixView();
            RGICommandList list = f.begin();
            f.compute(transforms, commands);
            f.renderer.shareVertexBufferStorage(view, transforms);
            f.graphics();
            f.renderer.renderMeshIndirect(mesh(), 0, commands, 0, new VertexBuffer[]{view});
            f.backend.end();
            transforms.getData().putFloat(48, -999f);
            commands.setData(ByteBuffer.allocate(4).putInt(0, 888));
            view.setStride(128);
            view.setOffset(4);
            view.setInstanceSpan(7);
            view.setNormalized(true);
            f.execute(list);
            assertEquals(42f, f.gl.drawTranslation);
            assertEquals(3, f.gl.drawIndexCount);
            assertEquals(List.of(64, 64, 64, 64), f.gl.matrixStrides);
            assertEquals(List.of(0L, 16L, 32L, 48L), f.gl.matrixOffsets);
            assertEquals(List.of(1, 1, 1, 1), f.gl.matrixDivisors);
        }
    }

    @Test
    void commandCounterAndStatisticsRangesValidateBeforeAnyNativeOrPipelineWork() {
        try (Fixture f = new Fixture(true)) {
            f.begin();
            RGIBuffer commands = f.backend.RGILegacyBuffer(f.buffer(64));
            RGIBuffer count = f.backend.RGILegacyBuffer(f.buffer(4));
            RGIBuffer statistics = f.backend.RGILegacyBuffer(f.buffer(20));
            assertNull(f.backend.RGILegacyBuffer(null));
            var context = f.backend.RGIGetCommandContext();
            int callsBeforeRanges = f.gl.nativeCalls;
            for (long offset : new long[]{-4, 2, 60, Long.MAX_VALUE - 3}) {
                assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedIndirect(
                        commands, offset, 1, null, 0, null, null, 3));
            }
            assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedIndirect(commands, 0, -1, null, 0, null, null, 3));
            assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedIndirect(commands, 0, 4, null, 0, null, null, 3));
            for (long offset : new long[]{-4, 2, 4, Long.MAX_VALUE - 3}) {
                assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedIndirect(
                        commands, 0, 1, count, offset, null, null, 3));
            }
            assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedIndirect(commands, 4, 1, null, 0, statistics, null, 3));
            assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedIndirect(commands, 0, 2, null, 0, statistics, null, 3));
            assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedIndirect(commands, 0, 1, null, 0, null, new int[]{3, 3}, 3));
            assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedIndirect(commands, 0, 1, null, 0, null, new int[]{-1}, 3));
            assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedIndirect(commands, 0, 1, null, 0, null, null, -1));
            assertDoesNotThrow(() -> context.RGIDrawIndexedIndirect(commands, 64, 0, null, 0, null, new int[0], 3));
            assertEquals(callsBeforeRanges, f.gl.nativeCalls);
            assertEquals(0, f.gl.indirectDraws);
        }
    }

    @Test
    void countedIndirectRequiresCapabilityAndCanonicalBufferOwnership() {
        try (Fixture f = new Fixture(false)) {
            f.begin();
            RGIBuffer commands = f.backend.RGILegacyBuffer(f.buffer(20));
            RGIBuffer count = f.backend.RGILegacyBuffer(f.buffer(4));
            var context = f.backend.RGIGetCommandContext();
            assertThrows(UnsupportedOperationException.class, () -> context.RGIDrawIndexedIndirect(commands, 0, 1, count, 0, null, null, 3));
            RGIBuffer foreign = new RGIBuffer() { };
            assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedIndirect(foreign, 0, 1, null, 0, null, null, 3));
            assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedIndirect(commands, 0, 1, foreign, 0, null, null, 3));
            assertThrows(IllegalArgumentException.class, () -> context.RGIDrawIndexedIndirect(commands, 0, 1, null, 0, foreign, null, 3));
        }
    }

    @Test
    void multiAndCountedDrawsPreserveCapturedCommandRange() {
        try (Fixture f = new Fixture(true)) {
            BufferObject transforms = f.buffer(64);
            BufferObject commands = f.buffer(40);
            BufferObject count = f.buffer(4);
            count.getData().putInt(0, 1);
            VertexBuffer view = f.matrixView();
            RGICommandList list = f.begin();
            f.compute(transforms, commands);
            f.renderer.shareVertexBufferStorage(view, transforms);
            f.graphics();
            Mesh mesh = mesh();
            int[] vertexCounts = {3, 3};
            f.renderer.renderMeshMultiDrawIndirect(mesh, commands, 0, 2, new VertexBuffer[]{view}, vertexCounts);
            f.renderer.renderMeshCompactedIndirect(mesh, commands, count, commands, 2, new VertexBuffer[]{view}, new int[]{3, 3});
            f.backend.end();
            vertexCounts[0] = 999;
            f.execute(list);
            assertEquals(2, f.gl.indirectDraws);
            assertEquals(2, f.gl.lastMaximumDrawCount);
            assertNotEquals(0, f.gl.drawCounter);
            assertEquals(f.gl.computeCommands, f.gl.drawCommands);
            assertArrayEquals(new int[]{3, 3}, f.recordedVertexCounts.get(0));
        }
    }

    @Test
    void changingAliasEpochsShareOneStaticMeshPayloadAndKeepInFlightInputViewsAlive() {
        try (Fixture f = new Fixture(true)) {
            BufferObject transforms = f.buffer(256);
            BufferObject commands = f.buffer(40);
            VertexBuffer view = f.matrixView();
            Mesh mesh = mesh();
            List<RGICommandList> recorded = new ArrayList<>();
            for (int size : new int[]{64, 128, 192, 64}) {
                transforms.getData().limit(size);
                transforms.setUpdateNeeded();
                view.setStride(recorded.size() % 2 == 0 ? 0 : 64);
                view.setInstanceSpan(recorded.size() % 2 == 0 ? 1 : 2);
                RGICommandList list = f.begin();
                f.compute(transforms, commands);
                f.renderer.shareVertexBufferStorage(view, transforms);
                f.graphics();
                f.renderer.renderMeshIndirect(mesh, 0, commands, 0, new VertexBuffer[]{view});
                f.backend.end();
                recorded.add(list);
            }
            f.gl.completionReady = false;
            List<RGIGpuCompletion> inFlight = new ArrayList<>();
            for (RGICommandList list : recorded) {
                RGIGpuCompletion completion = list.tryExecuteTrackedResources(f.driver, f.playback);
                assertNotNull(completion);
                assertEquals(RGIGpuCompletion.Status.PENDING, completion.getStatus());
                inFlight.add(completion);
                f.pendingCompletions.add(completion);
            }
            System.out.println("LEGACY_INPUT_SHARING_CAPTURE cpuBytes=" + f.backend.capturedVertexBytes()
                    + " uniqueCpuBytes=42 nativeCpuAllocations=" + f.gl.cpuVertexUploads.size());
            assertEquals(42, f.backend.capturedVertexBytes(),
                    "Three static positions and three short indices are one payload across alias epochs/layouts");
            assertEquals(2, f.backend.capturedVertexBufferVersions());
            assertEquals(42, f.session.used(LegacyRecordingSession.Kind.VERTEX_BUFFER));
            assertEquals(2, f.gl.cpuVertexUploads.size(), "All input views share the same position/index native buffers");
            assertTrue(f.gl.cpuVertexUploads.values().stream().allMatch(count -> count == 1));
            f.backend.close();
            f.producerClosed = true;
            f.playback.drainRetiredResources();
            for (int id : f.gl.cpuVertexUploads.keySet()) {
                assertEquals(0, f.gl.deletes.getOrDefault(id, 0), "Pending GPU input views retain shared CPU/native storage");
            }
            f.gl.completionReady = true;
            for (RGIGpuCompletion completion : inFlight) {
                assertEquals(RGIGpuCompletion.Status.SUCCEEDED, f.driver.RGIPollGpuCompletion(completion));
                f.driver.RGIRetireGpuCompletion(completion);
                f.pendingCompletions.remove(completion);
            }
            f.playback.drainRetiredResources();
            for (int id : f.gl.cpuVertexUploads.keySet()) {
                assertEquals(1, f.gl.deletes.get(id), "Shared payload allocation is deleted once after every view retires");
            }
            assertEquals(0, f.session.used(LegacyRecordingSession.Kind.VERTEX_BUFFER));
        }
    }

    @Test
    void lodAndCpuInstanceRevisionsReuseUnchangedPositionAndIndexPayloads() {
        try (Fixture f = new Fixture(true)) {
            Mesh mesh = mesh();
            VertexBuffer secondIndices = new VertexBuffer(VertexBuffer.Type.Index);
            secondIndices.setupData(VertexBuffer.Usage.Static, 3, VertexBuffer.Format.UnsignedShort,
                    BufferUtils.createShortBuffer(new short[]{2, 1, 0}));
            mesh.setLodLevels(new VertexBuffer[]{mesh.getBuffer(VertexBuffer.Type.Index), secondIndices});
            VertexBuffer instance = new VertexBuffer(VertexBuffer.Type.InstanceData);
            instance.setupData(VertexBuffer.Usage.Stream, 16, VertexBuffer.Format.Float, BufferUtils.createFloatBuffer(16));
            instance.setInstanced(true);
            RGICommandList list = f.begin();
            f.graphics();
            f.renderer.renderMesh(mesh, 0, 1, new VertexBuffer[]{instance});
            assertEquals(106, f.backend.capturedVertexBytes());
            f.renderer.renderMesh(mesh, 1, 1, new VertexBuffer[]{instance});
            assertEquals(112, f.backend.capturedVertexBytes(), "Changing LOD adds only the new six-byte index version");
            instance.updateData(BufferUtils.createFloatBuffer(16));
            f.renderer.renderMesh(mesh, 1, 1, new VertexBuffer[]{instance});
            f.renderer.renderMesh(mesh, 0, 1, new VertexBuffer[]{instance});
            f.backend.end();
            assertEquals(176, f.backend.capturedVertexBytes(), "A changed instance stream adds only its own 64-byte version");
            assertEquals(5, f.backend.capturedVertexBufferVersions());
            f.execute(list);
            assertEquals(5, f.gl.cpuVertexUploads.size());
            assertTrue(f.gl.cpuVertexUploads.values().stream().allMatch(count -> count == 1));
        }
    }

    @Test
    void changedCpuRevisionKeepsOldPayloadAliveUntilBothGpuBatchesComplete() {
        try (Fixture f = new Fixture(true)) {
            Mesh mesh = mesh();
            BufferObject transforms = f.buffer(64);
            BufferObject commands = f.buffer(40);
            VertexBuffer view = f.matrixView();
            for (int revision = 0; revision < 2; revision++) {
                if (revision != 0) {
                    mesh.getBuffer(VertexBuffer.Type.Position).updateData(
                            BufferUtils.createFloatBuffer(new float[]{2, 0, 0, 1, 0, 0, 0, 1, 0}));
                }
                f.begin();
                f.compute(transforms, commands);
                f.renderer.shareVertexBufferStorage(view, transforms);
                f.graphics();
                f.renderer.renderMeshIndirect(mesh, 0, commands, 0, new VertexBuffer[]{view});
                f.backend.end();
            }
            assertEquals(78, f.backend.capturedVertexBytes());
            assertEquals(3, f.backend.capturedVertexBufferVersions());
            assertEquals(78, f.session.used(LegacyRecordingSession.Kind.VERTEX_BUFFER));
            f.gl.completionReady = false;
            for (RGICommandList list : f.lists) {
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
    }

    @Test
    void exactStaticPayloadBudgetAllowsAliasEpochsAndRejectsRevisionWithoutRetiringOldTokens() throws ReflectiveOperationException {
        try (Fixture f = new Fixture(true)) {
            var budgetField = LegacyRecordingSession.class.getDeclaredField("budget");
            budgetField.setAccessible(true);
            Object budget = budgetField.get(f.session);
            var maximumField = budget.getClass().getDeclaredField("maximumBytes");
            maximumField.setAccessible(true);
            ((long[]) maximumField.get(budget))[LegacyRecordingSession.Kind.VERTEX_BUFFER.ordinal()] = 42;
            Mesh mesh = mesh();
            BufferObject transforms = f.buffer(256);
            BufferObject commands = f.buffer(40);
            VertexBuffer view = f.matrixView();
            for (int size : new int[]{64, 128, 192, 64}) {
                transforms.getData().limit(size);
                transforms.setUpdateNeeded();
                f.begin();
                f.compute(transforms, commands);
                f.renderer.shareVertexBufferStorage(view, transforms);
                f.graphics();
                f.renderer.renderMeshIndirect(mesh, 0, commands, 0, new VertexBuffer[]{view});
                f.backend.end();
            }
            assertEquals(42, f.session.used(LegacyRecordingSession.Kind.VERTEX_BUFFER));
            assertEquals(2, f.backend.capturedVertexBufferVersions());
            var nodesField = LegacyRecordingSession.class.getDeclaredField("nodes");
            nodesField.setAccessible(true);
            Map<?, ?> nodes = (Map<?, ?>) nodesField.get(f.session);
            List<LegacyVertexBufferSnapshot> oldTokens = new ArrayList<>();
            for (Object resource : nodes.keySet()) {
                if (resource instanceof LegacyVertexBufferSnapshot) {
                    oldTokens.add((LegacyVertexBufferSnapshot) resource);
                }
            }
            assertEquals(2, oldTokens.size());
            mesh.getBuffer(VertexBuffer.Type.Position).updateData(
                    BufferUtils.createFloatBuffer(new float[]{2, 0, 0, 1, 0, 0, 0, 1, 0}));
            f.begin();
            f.graphics();
            IllegalArgumentException problem = assertThrows(IllegalArgumentException.class,
                    () -> f.renderer.renderMeshIndirect(mesh, 0, commands, 0, new VertexBuffer[]{view}));
            assertTrue(problem.getMessage().contains("Shared vertex snapshot budget exhausted"));
            assertEquals(42, f.backend.capturedVertexBytes());
            assertEquals(42, f.session.used(LegacyRecordingSession.Kind.VERTEX_BUFFER));
            assertEquals(2, f.backend.capturedVertexBufferVersions());
            for (LegacyVertexBufferSnapshot old : oldTokens) {
                assertTrue(f.session.live(old), "Failed capture must preserve each previously published CPU token");
            }
        }
    }

    private static Mesh mesh() {
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0});
        mesh.setBuffer(VertexBuffer.Type.Index, 3, new short[]{0, 1, 2});
        return mesh;
    }

    private static final class MatrixView extends VertexBuffer {
        boolean forbidPayload;

        MatrixView() {
            super(Type.InstanceData);
            setupData(Usage.Stream, 16, Format.Float, BufferUtils.createFloatBuffer(16));
            setInstanced(true);
            forbidPayload = true;
        }

        @Override
        public Buffer getData() {
            if (forbidPayload) {
                throw new AssertionError("Producer shared view must not read its stale CPU payload");
            }
            return super.getData();
        }

        @Override
        public int getId() {
            if (forbidPayload) {
                throw new AssertionError("Producer shared view must not read its native ID");
            }
            return super.getId();
        }
    }

    static final class Fixture implements AutoCloseable {
        final Mock gl;
        final GLRenderer deviceRenderer;
        final OpenGLDrv driver;
        final LegacyRecordingPlayback playback;
        final LegacyRecordingBackend backend;
        final LegacyRecordingSession session;
        final RGIRenderer renderer;
        final List<BufferObject> sources = new ArrayList<>();
        final List<RGICommandList> lists = new ArrayList<>();
        final List<int[]> recordedVertexCounts = new ArrayList<>();
        final List<RGIGpuCompletion> pendingCompletions = new ArrayList<>();
        boolean producerClosed;

        Fixture(boolean counted) {
            this(counted, new Mock());
        }

        Fixture(boolean counted, Mock gl) {
            this.gl = gl;
            deviceRenderer = new GLRenderer(gl.proxy(GL4.class), gl.proxy(GLExt.class), gl.proxy(GLFbo.class));
            deviceRenderer.initialize();
            deviceRenderer.getCaps().add(Caps.OpenGL43);
            deviceRenderer.getCaps().add(Caps.OpenGL31);
            deviceRenderer.getCaps().add(Caps.MeshInstancing);
            deviceRenderer.getCaps().add(Caps.ShaderStorageBufferObject);
            if (counted) {
                deviceRenderer.getCaps().add(Caps.IndirectDrawCount);
            } else {
                deviceRenderer.getCaps().remove(Caps.IndirectDrawCount);
            }
            driver = (OpenGLDrv) deviceRenderer.getRGI();
            driver.RGIGetStatistics().setEnabled(false);
            playback = new LegacyRecordingPlayback(driver);
            session = playback.createRecordingSession(Thread.currentThread());
            backend = new LegacyRecordingBackend(session, driver.RGIGetCaps(), driver.RGIGetLimits(), false, 4096, 4096);
            backend.setOutputTarget(playback.declareCallerOwnedOutput(null, 40, 30, 1));
            renderer = new RGIRenderer(backend);
            renderer.setViewPort(0, 0, 40, 30);
        }

        BufferObject buffer(int bytes) {
            BufferObject source = new BufferObject();
            source.initializeEmpty(bytes);
            source.setUpdateNeeded();
            sources.add(source);
            return source;
        }

        VertexBuffer matrixView() {
            return new MatrixView();
        }

        RGICommandList begin() {
            RGICommandList list = backend.newCommandList();
            lists.add(list);
            backend.begin(list);
            return list;
        }

        void compute(BufferObject transforms, BufferObject commands) {
            backend.RGISetShaderStorageBufferObject(0, transforms);
            backend.RGISetShaderStorageBufferObject(1, commands);
            Shader compute = new Shader();
            compute.addSource(Shader.ShaderType.Compute, "compute", "layout(std430) buffer m_Transforms { float matrices[]; };"
                    + " layout(std430) buffer m_Commands { uint values[]; }; void main() {}", "", "GLSL430");
            compute.getBufferBlock("m_Transforms").setBufferObject(BufferType.ShaderStorageBufferObject, transforms);
            compute.getBufferBlock("m_Commands").setBufferObject(BufferType.ShaderStorageBufferObject, commands);
            renderer.prepareShader(compute);
            renderer.dispatchCompute(1, 1, 1);
        }

        void graphics() {
            Shader shader = new Shader();
            shader.addSource(Shader.ShaderType.Vertex, "vertex", "in vec3 inPosition; in mat4 inInstanceData; void main() {}", "", "GLSL430");
            shader.addSource(Shader.ShaderType.Fragment, "fragment", "void main() {}", "", "GLSL430");
            renderer.prepareRenderState(RenderState.DEFAULT);
            renderer.prepareShader(shader);
        }

        void execute(RGICommandList list) {
            RGICommandContext observed = (RGICommandContext) Proxy.newProxyInstance(
                    RGICommandContext.class.getClassLoader(), new Class<?>[]{RGICommandContext.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("RGIDrawIndexedIndirect") && args[6] != null) {
                            recordedVertexCounts.add(((int[]) args[6]).clone());
                        }
                        try {
                            return method.invoke(playback, args);
                        } catch (java.lang.reflect.InvocationTargetException problem) {
                            throw problem.getCause();
                        }
                    });
            RGIGpuCompletion completion = list.tryExecuteTrackedResources(driver, observed);
            assertNotNull(completion);
            assertEquals(RGIGpuCompletion.Status.SUCCEEDED, driver.RGIPollGpuCompletion(completion));
            driver.RGIRetireGpuCompletion(completion);
            playback.drainRetiredResources();
        }

        @Override
        public void close() {
            gl.completionReady = true;
            for (RGIGpuCompletion completion : pendingCompletions) {
                driver.RGIPollGpuCompletion(completion);
                driver.RGIRetireGpuCompletion(completion);
            }
            pendingCompletions.clear();
            if (!producerClosed) {
                backend.cancel();
                for (RGICommandList list : lists) {
                    if (list.getState() == RGICommandList.State.SEALED) {
                        list.discard();
                    }
                }
                backend.close();
            }
            playback.close();
            deviceRenderer.cleanup();
            for (BufferObject source : sources) {
                source.setData(null);
            }
        }
    }

    static class Mock implements InvocationHandler {
        final LegacyUniformCaptureTest.Recording legacy = new LegacyUniformCaptureTest.Recording();
        final Map<Integer, Integer> bound = new HashMap<>();
        final Map<Integer, Integer> slots = new HashMap<>();
        final Map<Integer, ByteBuffer> gpu = new HashMap<>();
        final Map<Integer, Integer> fullUploads = new HashMap<>();
        final Map<Integer, Integer> deletes = new HashMap<>();
        final Map<Integer, Integer> cpuVertexUploads = new HashMap<>();
        final List<Long> matrixOffsets = new ArrayList<>();
        final List<Integer> matrixStrides = new ArrayList<>();
        final List<Integer> matrixDivisors = new ArrayList<>();
        int computeTransforms;
        int computeCommands;
        int matrixBuffer;
        int drawCommands;
        int drawCounter;
        int drawIndexCount;
        int dispatches;
        int indirectDraws;
        int partialUploads;
        int nativeCalls;
        int lastMaximumDrawCount;
        float drawTranslation;
        boolean completionReady = true;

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
                        slots.put((Integer) args[1], (Integer) args[2]);
                    }
                    break;
                case "glBufferData":
                    if ((Integer) args[0] == GL.GL_ARRAY_BUFFER || (Integer) args[0] == GL.GL_ELEMENT_ARRAY_BUFFER) {
                        cpuVertexUploads.merge(bound.get((Integer) args[0]), 1, Integer::sum);
                    }
                    if (args[1] instanceof ByteBuffer) {
                        ByteBuffer input = ((ByteBuffer) args[1]).duplicate();
                        ByteBuffer bytes = ByteBuffer.allocate(input.remaining()).order(ByteOrder.nativeOrder());
                        bytes.put(input).clear();
                        int id = bound.get((Integer) args[0]);
                        gpu.put(id, bytes);
                        fullUploads.merge(id, 1, Integer::sum);
                    }
                    break;
                case "glBufferSubData":
                    partialUploads++;
                    break;
                case "glDispatchCompute":
                    computeTransforms = slots.get(0);
                    computeCommands = slots.get(1);
                    gpu.get(computeTransforms).putFloat(48, 42f);
                    gpu.get(computeCommands).putInt(0, 3).putInt(4, 1).putInt(8, 0).putInt(12, 0).putInt(16, 0);
                    dispatches++;
                    break;
                case "glGetAttribLocation":
                    return "inPosition".equals(args[1]) ? 0 : "inInstanceData".equals(args[1]) ? 4 : -1;
                case "glVertexAttribPointer":
                    if ((Integer) args[0] >= 4 && (Integer) args[0] < 8) {
                        matrixBuffer = bound.get(GL.GL_ARRAY_BUFFER);
                        matrixStrides.add((Integer) args[4]);
                        matrixOffsets.add(((Number) args[5]).longValue());
                    }
                    break;
                case "glVertexAttribDivisorARB":
                case "glVertexAttribDivisor":
                    if ((Integer) args[0] >= 4 && (Integer) args[0] < 8) {
                        matrixDivisors.add((Integer) args[1]);
                    }
                    break;
                case "glDrawElementsIndirect":
                case "glMultiDrawElementsIndirect":
                case "glMultiDrawElementsIndirectCount":
                    drawCommands = bound.get(0x8F3F);
                    drawCounter = bound.getOrDefault(0x80EE, 0);
                    drawIndexCount = gpu.get(drawCommands).getInt(((Number) args[2]).intValue());
                    drawTranslation = gpu.get(matrixBuffer).getFloat(48);
                    lastMaximumDrawCount = method.getName().equals("glMultiDrawElementsIndirectCount")
                            ? (Integer) args[4] : method.getName().equals("glMultiDrawElementsIndirect") ? (Integer) args[3] : 1;
                    indirectDraws++;
                    break;
                case "glDeleteBuffers":
                    deletes.merge(((IntBuffer) args[0]).get(0), 1, Integer::sum);
                    break;
                case "glClientWaitSync":
                    return completionReady ? GL4.GL_ALREADY_SIGNALED : GL4.GL_TIMEOUT_EXPIRED;
                case "glGetUniformiv":
                case "glGetUniformfv":
                    return null;
                default:
                    break;
            }
            return legacy.invoke(proxy, method, args);
        }
    }
}
