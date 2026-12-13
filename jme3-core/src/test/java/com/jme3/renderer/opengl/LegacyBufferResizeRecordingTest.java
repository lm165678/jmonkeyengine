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

import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.bufferobject.BufferRegion;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LegacyBufferResizeRecordingTest {
    @Test
    void completedResizesReuseAllocationsAndUploadFreshValuesBeforeEachDraw() {
        ResizeMock gl = new ResizeMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            BufferObject transforms = f.buffer(128);
            BufferObject commands = f.buffer(40);
            VertexBuffer view = f.matrixView();
            Mesh mesh = mesh();
            for (int frame = 0; frame < 5; frame++) {
                RGICommandList list = f.begin();
                f.graphics();
                cascade(f, transforms, commands, view, mesh, 1, frame * 10f);
                cascade(f, transforms, commands, view, mesh, 2, frame * 10f + 1);
                f.backend.end();
                f.execute(list);
            }
            assertEquals(List.of(0f, 1f, 10f, 11f, 20f, 21f, 30f, 31f, 40f, 41f), gl.translations);
            assertEquals(List.of(64, 128, 64, 128, 64, 128, 64, 128, 64, 128), gl.matrixSizes);
            assertEquals(3, new HashSet<>(gl.matrixIds).size(),
                    "One completed small allocation and two alternating large epochs suffice");
            assertEquals(3, new HashSet<>(gl.commandIds).size());
            assertEquals(5, gl.fullUploads.get(gl.matrixIds.get(0)));
            f.backend.close();
            f.producerClosed = true;
            f.playback.close();
            for (int id : new HashSet<>(gl.allStorageIds())) {
                assertEquals(1, gl.deletes.get(id), "Closing releases active and cached allocations exactly once");
            }
        }
    }

    @Test
    void recycledStorageRejectsStaleEpochUploadsAndRequiresFreshInitialization() {
        ResizeMock gl = new ResizeMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            BufferObject source = f.buffer(64);
            LegacyBufferStorage first = LegacyBufferStorage.capture(source, 64);
            LegacyBufferUploadSnapshot.Capture upload = LegacyBufferUploadSnapshot.capture(first, source, true, 64, 16);
            BufferObject execution = first.createExecutionBuffer();
            try {
                upload.snapshot().applyToExecutionBuffer(execution);
                f.driver.RGIUpdateShaderStorageBufferObjectData(execution);
                int id = execution.getId();
                LegacyBufferStorage second = LegacyBufferStorage.capture(source, 64);
                second.reuseExecutionBuffer(execution);
                assertEquals(id, execution.getId());
                assertThrows(IllegalStateException.class, execution::isUpdateNeeded);
                assertThrows(IllegalArgumentException.class, () -> upload.snapshot().applyToExecutionBuffer(execution));
                source.getData().putFloat(0, 123f);
                source.setUpdateNeeded();
                LegacyBufferUploadSnapshot.capture(second, source, true, 64, 16).snapshot().applyToExecutionBuffer(execution);
                f.driver.RGIUpdateShaderStorageBufferObjectData(execution);
                assertEquals(123f, gl.gpu.get(id).getFloat(0));
                assertFalse(execution.isUpdateNeeded());
            } finally {
                f.driver.RGIDeleteBuffer(execution);
                LegacyBufferStorage.releaseExecutionData(execution);
            }
        }
    }

    @Test
    void idlePoolIsBoundedAndEvictsBeforeLiveAllocationBudgetIsRejected() {
        ResizeMock gl = new ResizeMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            LegacyBufferStoragePool pool = new LegacyBufferStoragePool(f.driver);
            try {
                for (int i = 0; i < 33; i++) {
                    BufferObject source = f.buffer(64);
                    LegacyBufferStorage storage = LegacyBufferStorage.capture(source, 64);
                    BufferObject execution = storage.createExecutionBuffer();
                    LegacyBufferUploadSnapshot.capture(storage, source, true, 64, 16).snapshot().applyToExecutionBuffer(execution);
                    f.driver.RGIUpdateShaderStorageBufferObjectData(execution);
                    storage.markSuperseded();
                    if (i < 32) {
                        assertTrue(pool.offer(storage, execution));
                    } else {
                        assertFalse(pool.offer(storage, execution));
                        f.driver.RGIDeleteBuffer(execution);
                        LegacyBufferStorage.releaseExecutionData(execution);
                    }
                }
                assertEquals(2048, pool.byteSize());
                pool.makeRoom(64, 64 * 1024 * 1024L - 64, 992);
                assertEquals(0, pool.size());
                assertEquals(0, pool.byteSize());
                assertEquals(33, gl.deletes.size());
                assertTrue(gl.deletes.values().stream().allMatch(count -> count == 1));
            } finally {
                pool.clear(false);
            }
        }
    }

    @Test
    void idlePoolByteBudgetAndDeleteFailureKeepOwnershipUntilSuccessfulCleanup() {
        ResizeMock gl = new ResizeMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            LegacyBufferStoragePool pool = new LegacyBufferStoragePool(f.driver);
            try {
                for (int i = 0; i < 3; i++) {
                    int bytes = 512 * 1024;
                    BufferObject source = f.buffer(bytes);
                    LegacyBufferStorage storage = LegacyBufferStorage.capture(source, bytes);
                    BufferObject execution = storage.createExecutionBuffer();
                    LegacyBufferUploadSnapshot.capture(storage, source, true, bytes, 16).snapshot().applyToExecutionBuffer(execution);
                    f.driver.RGIUpdateShaderStorageBufferObjectData(execution);
                    assertFalse(pool.offer(storage, execution), "Explicitly retired current storage is not cached");
                    storage.markSuperseded();
                    if (i < 2) {
                        assertTrue(pool.offer(storage, execution));
                    } else {
                        assertFalse(pool.offer(storage, execution), "Idle bytes are bounded independently of entry count");
                        f.driver.RGIDeleteBuffer(execution);
                        LegacyBufferStorage.releaseExecutionData(execution);
                    }
                }
                gl.failNextDelete = true;
                assertThrows(IllegalStateException.class, () -> pool.clear(false));
                assertEquals(2, pool.size());
                assertEquals(1024 * 1024, pool.byteSize());
                pool.clear(false);
                assertEquals(0, pool.size());
                assertEquals(0, pool.byteSize());
                assertEquals(3, gl.deletes.size());
                assertTrue(gl.deletes.values().stream().allMatch(count -> count == 1));
            } finally {
                gl.failNextDelete = false;
                pool.clear(false);
            }
        }
    }

    @Test
    void contextLossAbandonsCachedAndActiveNamesWithoutNativeDeletion() {
        ResizeMock gl = new ResizeMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            BufferObject transforms = f.buffer(128);
            BufferObject commands = f.buffer(40);
            VertexBuffer view = f.matrixView();
            Mesh mesh = mesh();
            RGICommandList list = f.begin();
            f.graphics();
            cascade(f, transforms, commands, view, mesh, 1, 3f);
            cascade(f, transforms, commands, view, mesh, 2, 4f);
            f.backend.end();
            f.execute(list);
            assertTrue(gl.deletes.isEmpty());
            f.driver.RGIResetGLObjects();
            assertTrue(gl.deletes.isEmpty(), "Context loss must not delete cached names in a different context");
            assertEquals(0, f.session.count(LegacyRecordingSession.Kind.STORAGE_BUFFER));
            assertThrows(IllegalStateException.class, f::begin);
        }
    }

    @Test
    void cascadeLimitShrinkGrowShrinkKeepsEveryEpochUntilGpuCompletion() {
        ResizeMock gl = new ResizeMock();
        gl.signaled = false;
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            BufferObject transforms = f.buffer(128);
            BufferObject commands = f.buffer(40);
            VertexBuffer view = f.matrixView();
            Mesh mesh = mesh();
            RGICommandList list = f.begin();
            f.graphics();
            int[] counts = {1, 2, 1};
            for (int i = 0; i < counts.length; i++) {
                cascade(f, transforms, commands, view, mesh, counts[i], 10f + i);
            }
            f.backend.end();
            assertEquals(6, f.session.count(LegacyRecordingSession.Kind.STORAGE_BUFFER));
            assertEquals(336, f.session.used(LegacyRecordingSession.Kind.STORAGE_BUFFER));
            f.backend.close();
            f.producerClosed = true;
            RGIGpuCompletion token = list.tryExecuteTrackedResources(f.driver, f.playback);
            assertNotNull(token);
            try {
                assertEquals(List.of(10f, 11f, 12f), gl.translations);
                assertEquals(List.of(64, 128, 64), gl.matrixSizes);
                assertEquals(List.of(20, 40, 20), gl.commandSizes);
                assertEquals(List.of(1, 2, 1), gl.drawCounts);
                assertEquals(3, new HashSet<>(gl.matrixIds).size());
                assertEquals(3, new HashSet<>(gl.commandIds).size());
                assertEquals(RGIGpuCompletion.Status.PENDING, f.driver.RGIPollGpuCompletion(token));
                f.playback.drainRetiredResources();
                assertEquals(336, f.session.used(LegacyRecordingSession.Kind.STORAGE_BUFFER));
                for (int id : gl.allStorageIds()) {
                    assertFalse(gl.deletes.containsKey(id), "GPU-pending epoch must remain allocated");
                    assertEquals(1, gl.fullUploads.get(id));
                }
                gl.signaled = true;
                assertEquals(RGIGpuCompletion.Status.SUCCEEDED, f.driver.RGIPollGpuCompletion(token));
                assertEquals(336, f.session.used(LegacyRecordingSession.Kind.STORAGE_BUFFER),
                        "Polling alone does not retire resource holds");
            } finally {
                gl.signaled = true;
                f.driver.RGIPollGpuCompletion(token);
                f.driver.RGIRetireGpuCompletion(token);
            }
            f.playback.drainRetiredResources();
            assertEquals(0, f.session.used(LegacyRecordingSession.Kind.STORAGE_BUFFER));
            assertEquals(0, f.session.count(LegacyRecordingSession.Kind.STORAGE_BUFFER));
            for (int id : gl.allStorageIds()) {
                assertEquals(1, gl.deletes.get(id), "Aliases must not double-delete canonical storage");
            }
        }
    }

    @Test
    void sealedBatchKeepsOldEpochWhileLaterBatchCapturesAResize() {
        ResizeMock gl = new ResizeMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            BufferObject transforms = f.buffer(128);
            BufferObject commands = f.buffer(40);
            VertexBuffer view = f.matrixView();
            Mesh mesh = mesh();
            RGICommandList first = f.begin();
            f.graphics();
            cascade(f, transforms, commands, view, mesh, 1, 7f);
            f.backend.end();
            RGICommandList second = f.begin();
            f.graphics();
            cascade(f, transforms, commands, view, mesh, 2, 9f);
            f.backend.end();
            transforms.getData().putFloat(48, -100f);
            commands.getData().putInt(0, 999);
            f.execute(first);
            f.execute(second);
            assertEquals(List.of(7f, 9f), gl.translations);
            assertEquals(List.of(64, 128), gl.matrixSizes);
            assertEquals(List.of(20, 40), gl.commandSizes);
            assertEquals(List.of(3, 3), gl.indexCounts);
            assertNotEquals(gl.matrixIds.get(0), gl.matrixIds.get(1));
            assertNotEquals(gl.commandIds.get(0), gl.commandIds.get(1));
        }
    }

    @Test
    void pendingInputKeepsOldAliasAfterStorageResizeUntilExplicitRebind() {
        ResizeMock gl = new ResizeMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            BufferObject transforms = f.buffer(128);
            BufferObject commands = f.buffer(20);
            VertexBuffer view = f.matrixView();
            Mesh mesh = mesh();
            RGICommandList list = f.begin();
            f.graphics();
            cascade(f, transforms, commands, view, mesh, 1, 5f);
            RGIBuffer commandStorage = f.backend.RGILegacyBuffer(commands);
            writeMatrices(transforms, 2, 8f);
            f.renderer.updateShaderStorageBufferObjectData(transforms);
            f.backend.RGIGetCommandContext().RGIDrawIndexedIndirect(
                    commandStorage, 0, 1, null, 0, null, null, 3);
            f.renderer.shareVertexBufferStorage(view, transforms);
            f.renderer.renderMeshIndirect(mesh, 0, commands, 0, new VertexBuffer[]{view});
            f.backend.end();
            f.execute(list);
            assertEquals(List.of(5f, 5f, 8f), gl.translations);
            assertEquals(gl.matrixIds.get(0), gl.matrixIds.get(1));
            assertNotEquals(gl.matrixIds.get(0), gl.matrixIds.get(2));
            assertEquals(List.of(64, 64, 128), gl.matrixSizes);
        }
    }

    @Test
    void nameOnlyChangesKeepGpuWrittenContentsAndDoNotCreateOrUploadAnotherEpoch() {
        ResizeMock gl = new ResizeMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            BufferObject transforms = f.buffer(64);
            BufferObject commands = f.buffer(20);
            VertexBuffer view = f.matrixView();
            Mesh mesh = mesh();
            RGICommandList list = f.begin();
            f.compute(transforms, commands);
            f.renderer.shareVertexBufferStorage(view, transforms);
            f.graphics();
            f.renderer.renderMeshIndirect(mesh, 0, commands, 0, new VertexBuffer[]{view});
            transforms.setName("renamed transforms");
            commands.setName("renamed commands");
            f.renderer.shareVertexBufferStorage(view, transforms);
            f.renderer.renderMeshIndirect(mesh, 0, commands, 0, new VertexBuffer[]{view});
            f.backend.end();
            assertEquals(2, f.session.count(LegacyRecordingSession.Kind.STORAGE_BUFFER));
            f.execute(list);
            assertEquals(List.of(42f, 42f), gl.translations);
            assertEquals(gl.matrixIds.get(0), gl.matrixIds.get(1));
            assertEquals(gl.commandIds.get(0), gl.commandIds.get(1));
            assertEquals(1, gl.fullUploads.get(gl.matrixIds.get(0)));
            assertEquals(1, gl.fullUploads.get(gl.commandIds.get(0)));
            assertEquals(0, gl.partialUploads);
            assertEquals(0f, transforms.getData().getFloat(48), "Producer shadow remains stale");
        }
    }

    @Test
    void unnotifiedSizeChangeIsRejectedWithoutReplacingTheLiveGpuEpoch() {
        ResizeMock gl = new ResizeMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            BufferObject transforms = f.buffer(128);
            transforms.getData().limit(64);
            BufferObject commands = f.buffer(20);
            VertexBuffer view = f.matrixView();
            Mesh mesh = mesh();
            RGICommandList list = f.begin();
            f.compute(transforms, commands);
            f.renderer.shareVertexBufferStorage(view, transforms);
            f.graphics();
            f.renderer.renderMeshIndirect(mesh, 0, commands, 0, new VertexBuffer[]{view});
            long bytes = f.session.used(LegacyRecordingSession.Kind.STORAGE_BUFFER);
            transforms.getData().limit(128);
            assertThrows(UnsupportedOperationException.class, () -> f.renderer.updateShaderStorageBufferObjectData(transforms));
            assertEquals(bytes, f.session.used(LegacyRecordingSession.Kind.STORAGE_BUFFER));
            transforms.getData().limit(64);
            f.renderer.renderMeshIndirect(mesh, 0, commands, 0, new VertexBuffer[]{view});
            f.backend.end();
            f.execute(list);
            assertEquals(List.of(42f, 42f), gl.translations);
            assertEquals(gl.matrixIds.get(0), gl.matrixIds.get(1));
            assertEquals(1, gl.fullUploads.get(gl.matrixIds.get(0)));
        }
    }

    @Test
    void partialDirtyResizeIsRejectedAndRestoringLayoutKeepsTheOldGpuContents() {
        ResizeMock gl = new ResizeMock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            BufferObject transforms = f.buffer(128);
            transforms.getData().limit(64);
            transforms.setRegions(List.of(new BufferRegion(0, 31), new BufferRegion(32, 63)));
            BufferObject commands = f.buffer(20);
            VertexBuffer view = f.matrixView();
            Mesh mesh = mesh();
            RGICommandList list = f.begin();
            f.compute(transforms, commands);
            f.renderer.shareVertexBufferStorage(view, transforms);
            f.graphics();
            f.renderer.renderMeshIndirect(mesh, 0, commands, 0, new VertexBuffer[]{view});
            long bytes = f.session.used(LegacyRecordingSession.Kind.STORAGE_BUFFER);
            transforms.getData().limit(128);
            transforms.getRegion(0).markDirty();
            transforms.setUpdateNeeded(false);
            assertThrows(UnsupportedOperationException.class, () -> f.renderer.updateShaderStorageBufferObjectData(transforms));
            assertEquals(bytes, f.session.used(LegacyRecordingSession.Kind.STORAGE_BUFFER));
            transforms.getData().limit(64);
            transforms.getRegion(0).clearDirty();
            transforms.clearUpdateNeeded();
            f.renderer.renderMeshIndirect(mesh, 0, commands, 0, new VertexBuffer[]{view});
            f.backend.end();
            f.execute(list);
            assertEquals(List.of(42f, 42f), gl.translations);
            assertEquals(gl.matrixIds.get(0), gl.matrixIds.get(1));
            assertEquals(1, gl.fullUploads.get(gl.matrixIds.get(0)));
            assertEquals(0, gl.partialUploads);
        }
    }

    private static void cascade(LegacyIndirectRecordingTest.Fixture f, BufferObject transforms,
            BufferObject commands, VertexBuffer view, Mesh mesh, int count, float translation) {
        writeMatrices(transforms, count, translation);
        writeCommands(commands, count);
        f.renderer.updateShaderStorageBufferObjectData(transforms);
        f.renderer.updateShaderStorageBufferObjectData(commands);
        f.renderer.shareVertexBufferStorage(view, transforms);
        f.renderer.renderMeshMultiDrawIndirect(mesh, commands, 0, count, new VertexBuffer[]{view},
                count == 1 ? new int[]{3} : new int[]{3, 3});
    }

    private static void writeMatrices(BufferObject transforms, int count, float translation) {
        ByteBuffer data = transforms.getData();
        data.clear();
        data.limit(count * 64);
        for (int matrix = 0; matrix < count; matrix++) {
            for (int component = 0; component < 16; component++) {
                data.putFloat(matrix * 64 + component * 4, component % 5 == 0 ? 1f : 0f);
            }
            data.putFloat(matrix * 64 + 48, translation + matrix);
        }
        transforms.setUpdateNeeded();
    }

    private static void writeCommands(BufferObject commands, int count) {
        ByteBuffer data = commands.getData();
        data.clear();
        data.limit(count * 20);
        for (int command = 0; command < count; command++) {
            int offset = command * 20;
            data.putInt(offset, 3);
            data.putInt(offset + 4, 1);
            data.putInt(offset + 8, 0);
            data.putInt(offset + 12, 0);
            data.putInt(offset + 16, command);
        }
        commands.setUpdateNeeded();
    }

    private static Mesh mesh() {
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0});
        mesh.setBuffer(VertexBuffer.Type.Index, 3, new short[]{0, 1, 2});
        return mesh;
    }

    private static final class ResizeMock extends LegacyIndirectRecordingTest.Mock {
        final List<Integer> matrixIds = new ArrayList<>();
        final List<Integer> commandIds = new ArrayList<>();
        final List<Integer> matrixSizes = new ArrayList<>();
        final List<Integer> commandSizes = new ArrayList<>();
        final List<Integer> drawCounts = new ArrayList<>();
        final List<Integer> indexCounts = new ArrayList<>();
        final List<Float> translations = new ArrayList<>();
        boolean signaled = true;
        boolean failNextDelete;

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getName().equals("glDeleteBuffers") && failNextDelete) {
                failNextDelete = false;
                throw new IllegalStateException("Injected buffer deletion failure");
            }
            if (method.getName().equals("glClientWaitSync")) {
                nativeCalls++;
                return signaled ? GL4.GL_ALREADY_SIGNALED : GL4.GL_TIMEOUT_EXPIRED;
            }
            Object result = super.invoke(proxy, method, args);
            switch (method.getName()) {
                case "glDrawElementsIndirect":
                case "glMultiDrawElementsIndirect":
                case "glMultiDrawElementsIndirectCount":
                    matrixIds.add(matrixBuffer);
                    commandIds.add(drawCommands);
                    matrixSizes.add(gpu.get(matrixBuffer).capacity());
                    commandSizes.add(gpu.get(drawCommands).capacity());
                    drawCounts.add(lastMaximumDrawCount);
                    indexCounts.add(drawIndexCount);
                    translations.add(drawTranslation);
                    break;
                default:
                    break;
            }
            return result;
        }

        List<Integer> allStorageIds() {
            List<Integer> result = new ArrayList<>(matrixIds);
            result.addAll(commandIds);
            return result;
        }
    }
}
