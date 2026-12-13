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

import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.bufferobject.BufferRegion;
import com.jme3.shader.bufferobject.DirtyRegionsIterator;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyCanonicalBufferTest {
    private final List<BufferObject> sources = new ArrayList<>();
    private final List<BufferObject> executions = new ArrayList<>();

    private BufferObject source(int bytes) {
        BufferObject source = new BufferObject() {
            @Override
            public int getId() {
                throw new AssertionError("Producer capture must never read a native ID");
            }
        };
        source.setData(ByteBuffer.allocate(bytes));
        source.setUpdateNeeded();
        sources.add(source);
        return source;
    }

    private LegacyBufferStorage storage(BufferObject source) {
        return LegacyBufferStorage.capture(source, 4096);
    }

    private BufferObject execution(LegacyBufferStorage storage) {
        BufferObject execution = storage.createExecutionBuffer();
        executions.add(execution);
        return execution;
    }

    private LegacyBufferUploadSnapshot.Capture capture(LegacyBufferStorage storage, BufferObject source, boolean first) {
        return LegacyBufferUploadSnapshot.capture(storage, source, first, 4096, 32);
    }

    @AfterEach
    void release() {
        for (BufferObject execution : executions) {
            if (execution.getId() != -1) {
                execution.resetObject();
            }
            LegacyBufferStorage.releaseExecutionData(execution);
        }
        for (BufferObject source : sources) {
            source.setData(null);
        }
    }

    @Test
    void gpuWritesSurviveLaterDisjointPartialCpuUploadsAndCleanBindingsDoNothing() {
        BufferObject source = source(16);
        source.setRegions(Arrays.asList(new BufferRegion(0, 3), new BufferRegion(4, 7),
                new BufferRegion(8, 11), new BufferRegion(12, 15)));
        LegacyBufferStorage storage = storage(source);
        BufferObject execution = execution(storage);
        FakeGpu gpu = new FakeGpu(16);
        var first = capture(storage, source, true);
        assertTrue(source.isUpdateNeeded());
        first.acknowledge(source);
        first.snapshot().applyToExecutionBuffer(execution);
        gpu.upload(execution);
        Arrays.fill(gpu.bytes, (byte) 77);
        source.getData().putInt(0, 0x11223344).putInt(8, 0x55667700);
        source.getRegion(0).markDirty();
        source.getRegion(2).markDirty();
        source.setUpdateNeeded(false);
        var partial = LegacyBufferUploadSnapshot.capture(storage, source, false, 8, 2);
        assertFalse(partial.snapshot().initializesStorage());
        assertEquals(2, partial.snapshot().rangeCount());
        assertEquals(8, partial.snapshot().byteSize());
        partial.acknowledge(source);
        partial.snapshot().applyToExecutionBuffer(execution);
        gpu.upload(execution);
        byte[] cpu = new byte[16];
        source.getData().duplicate().get(cpu);
        assertArrayEquals(Arrays.copyOfRange(cpu, 0, 4), Arrays.copyOfRange(gpu.bytes, 0, 4));
        assertArrayEquals(Arrays.copyOfRange(cpu, 8, 12), Arrays.copyOfRange(gpu.bytes, 8, 12));
        for (int i : new int[]{4, 5, 6, 7, 12, 13, 14, 15}) {
            assertEquals(77, gpu.bytes[i], "Unmodified GPU bytes must survive stale CPU shadow contents");
        }
        assertEquals(1, gpu.fullUploads);
        assertEquals(2, gpu.partialUploads);
        assertNull(capture(storage, source, false).snapshot());
        assertFalse(execution.isUpdateNeeded());
    }

    @Test
    void captureDoesNotConsumeDirtyUntilExplicitAcknowledgmentAndNativeResetDoesNotReupload() {
        BufferObject source = source(8);
        LegacyBufferStorage storage = storage(source);
        var first = capture(storage, source, true);
        assertTrue(source.isUpdateNeeded());
        assertTrue(storage.needsUpload(source));
        long revision = first.revision();
        first.acknowledge(source);
        assertFalse(source.isUpdateNeeded());
        assertEquals(revision, source.getDataRevision());
        source.setBinding(6);
        source.resetObject();
        assertTrue(source.isUpdateNeeded());
        assertEquals(revision, source.getDataRevision());
        assertTrue(storage.matches(source));
        assertFalse(storage.needsUpload(source));
        assertNull(capture(storage, source, false).snapshot());
        assertTrue(source.isUpdateNeeded(), "Ignoring native reset must not consume its source dirty flags");
    }

    @Test
    void sourceMutationAndCpuReleaseCannotChangeFrozenUploadBytes() {
        BufferObject source = source(8);
        source.getData().putInt(0, 0x12345678);
        LegacyBufferStorage storage = storage(source);
        var first = capture(storage, source, true);
        byte[] expected = new byte[8];
        source.getData().duplicate().get(expected);
        first.acknowledge(source);
        source.getData().putInt(0, 0);
        source.setData(null);
        BufferObject execution = execution(storage);
        first.snapshot().applyToExecutionBuffer(execution);
        FakeGpu gpu = new FakeGpu(8);
        gpu.upload(execution);
        assertArrayEquals(expected, gpu.bytes);
    }

    @Test
    void metadataChangesReplaceAllocationButCpuRevisionsAndBindingsDoNot() {
        BufferObject source = source(8);
        LegacyBufferStorage storage = storage(source);
        source.setUpdateNeeded();
        source.setBinding(7);
        assertTrue(storage.matches(source));
        source.setData(ByteBuffer.allocate(16));
        assertFalse(storage.matches(source));
        LegacyBufferStorage larger = storage(source);
        assertNotSame(storage, larger);
        source.setAccessHint(BufferObject.AccessHint.Stream);
        assertFalse(larger.matches(source));
        LegacyBufferStorage streamed = storage(source);
        source.setNatureHint(BufferObject.NatureHint.Copy);
        assertFalse(streamed.matches(source));
        LegacyBufferStorage copied = storage(source);
        source.setName("renamed");
        assertTrue(copied.matches(source), "A debug label does not change GPU allocation identity");
        assertEquals(8, storage.byteSize());
    }

    @Test
    void fullCascadeLimitShrinkAndGrowPermitDistinctRetainedEpochsWithoutConsumingDirtyState() {
        BufferObject source = source(256);
        source.setName("shadow transforms");
        LegacyBufferStorage previous = storage(source);
        var first = capture(previous, source, true);
        first.acknowledge(source);
        BufferObject original = execution(previous);
        first.snapshot().applyToExecutionBuffer(original);
        FakeGpu oldGpu = new FakeGpu(256);
        oldGpu.upload(original);
        Arrays.fill(oldGpu.bytes, (byte) 77);
        for (int count : new int[]{2, 3, 1, 4}) {
            int bytes = count * 64;
            source.getData().position(0).limit(bytes);
            source.setUpdateNeeded();
            long revision = source.getDataRevision();
            assertFalse(previous.matches(source));
            assertTrue(previous.permitsReplacement(source));
            assertTrue(source.isUpdateNeeded(), "Replacement preflight must not consume the CPU update");
            assertEquals(revision, source.getDataRevision());
            LegacyBufferStorage replacement = storage(source);
            var initialization = capture(replacement, source, true);
            assertEquals(bytes, initialization.snapshot().byteSize());
            assertTrue(initialization.snapshot().initializesStorage());
            initialization.acknowledge(source);
            assertTrue(replacement.matches(source));
            assertFalse(replacement.needsUpload(source));
            assertNotSame(previous, replacement);
            previous = replacement;
        }
        assertEquals(256, first.snapshot().byteSize());
        assertEquals(77, oldGpu.bytes[255], "Retained earlier epochs keep their own GPU contents");
    }

    @Test
    void hintChangesNeedNotifiedCompleteCpuContentsButNameOnlyKeepsIdentityAndFirstDebugLabel() {
        BufferObject source = source(16);
        source.setName("first label");
        source.setRegions(Arrays.asList(new BufferRegion(0, 3), new BufferRegion(4, 7),
                new BufferRegion(8, 11), new BufferRegion(12, 15)));
        LegacyBufferStorage storage = storage(source);
        var first = capture(storage, source, true);
        first.acknowledge(source);
        source.setName("new debug label");
        assertTrue(storage.matches(source));
        assertFalse(storage.needsUpload(source));
        assertFalse(storage.permitsReplacement(source));
        assertNull(capture(storage, source, false).snapshot());
        assertEquals("first label", execution(storage).getName());
        source.setAccessHint(BufferObject.AccessHint.Stream);
        for (int i = 1; i < 4; i++) {
            source.getRegion(i).clearDirty();
        }
        source.getRegion(0).markDirty();
        source.setUpdateNeeded(false);
        assertFalse(storage.matches(source));
        assertFalse(storage.permitsReplacement(source), "A partial CPU patch cannot recreate GPU-written tails under a new hint");
        source.setUpdateNeeded();
        assertTrue(storage.permitsReplacement(source));
        LegacyBufferStorage replacement = storage(source);
        var initialization = capture(replacement, source, true);
        initialization.acknowledge(source);
        assertFalse(replacement.needsUpload(source));
    }

    @Test
    void unnotifiedSizeChangeForeignSourceAndObservedResetCannotAuthorizeReplacement() {
        BufferObject source = source(16);
        LegacyBufferStorage storage = storage(source);
        capture(storage, source, true).acknowledge(source);
        source.getData().limit(8);
        assertFalse(storage.permitsReplacement(source));
        String details = storage.describeMismatch(source);
        assertTrue(details.contains("oldBytes=16"));
        assertTrue(details.contains("newBytes=8"));
        assertTrue(details.contains("oldRevision="));
        assertTrue(details.contains("newRevision="));
        assertTrue(details.contains("oldName="));
        assertFalse(storage.permitsReplacement(source(8)));
        source.getData().limit(16);
        source.resetObject();
        assertFalse(storage.needsUpload(source));
        source.getData().limit(8);
        source.setUpdateNeeded();
        assertFalse(storage.permitsReplacement(source), "Observed reset ambiguity must not be bypassed by allocating a new epoch");
        assertTrue(storage.describeMismatch(source).contains("observedReset=true"));
    }

    @Test
    void replacementPreflightRejectsDirtyIteratorCpuPreparationThatChangesItsRevision() {
        class PreparingBuffer extends BufferObject {
            boolean prepare;
            boolean prepareOnIteration;

            @Override
            public ByteBuffer getData() {
                ByteBuffer result = super.getData();
                if (prepare) {
                    prepare = false;
                    setUpdateNeeded();
                }
                return result;
            }

            @Override
            public com.jme3.shader.bufferobject.DirtyRegionsIterator getDirtyRegions() {
                prepare = prepareOnIteration;
                return super.getDirtyRegions();
            }
        }
        PreparingBuffer source = new PreparingBuffer();
        sources.add(source);
        source.setData(ByteBuffer.allocate(16));
        source.setRegions(Arrays.asList(new BufferRegion(0, 3), new BufferRegion(4, 7),
                new BufferRegion(8, 11), new BufferRegion(12, 15)));
        LegacyBufferStorage storage = storage(source);
        var initial = capture(storage, source, true);
        initial.acknowledge(source);
        source.unsetRegions();
        source.getData().limit(8);
        source.setUpdateNeeded();
        source.prepareOnIteration = true;
        assertFalse(storage.permitsReplacement(source));
        assertTrue(source.isUpdateNeeded());
    }

    @Test
    void replacementAcceptsCompletePartialSpanCoverageButRejectsGaps() {
        class RangedBuffer extends BufferObject {
            boolean custom;
            final List<BufferRegion> writes = new ArrayList<>();

            @Override
            public DirtyRegionsIterator getDirtyRegions() {
                if (!custom) {
                    return super.getDirtyRegions();
                }
                return new DirtyRegionsIterator(this) {
                    int next;

                    @Override
                    public BufferRegion next() {
                        return next < writes.size() ? writes.get(next++) : null;
                    }
                };
            }
        }
        RangedBuffer source = new RangedBuffer();
        sources.add(source);
        source.setData(ByteBuffer.allocate(16));
        source.setUpdateNeeded();
        LegacyBufferStorage storage = storage(source);
        capture(storage, source, true).acknowledge(source);
        source.setData(ByteBuffer.allocate(32));
        source.setUpdateNeeded();
        source.custom = true;
        source.writes.add(new BufferRegion(0, 15));
        source.writes.add(new BufferRegion(16, 31));
        assertTrue(storage.permitsReplacement(source));
        assertTrue(source.writes.stream().allMatch(BufferRegion::isDirty));
        source.writes.set(0, new BufferRegion(0, 7));
        source.setUpdateNeeded();
        assertFalse(storage.permitsReplacement(source), "Coverage with an unknown CPU gap cannot initialize a replacement");
        assertTrue(source.isUpdateNeeded());
    }

    @Test
    void initialCaptureIsFullEvenWhenOnlyOneSourceRegionIsDirtyAndFullUpdatesStayFull() {
        BufferObject source = source(16);
        source.setRegions(Arrays.asList(new BufferRegion(4, 7), new BufferRegion(8, 11)));
        source.getRegion(1).clearDirty();
        LegacyBufferStorage storage = storage(source);
        var first = capture(storage, source, true);
        assertTrue(first.snapshot().initializesStorage());
        assertEquals(16, first.snapshot().byteSize());
        first.acknowledge(source);
        source.setUpdateNeeded();
        var full = capture(storage, source, false);
        assertTrue(full.snapshot().initializesStorage(), "Legacy full flag uploads the whole CPU buffer including gaps");
        assertEquals(16, full.snapshot().byteSize());
    }

    @Test
    void changedSourceOrDirtyDirectoryCannotBeAcknowledgedAndNoFailedCaptureConsumesDirty() {
        BufferObject source = source(16);
        source.setRegions(Arrays.asList(new BufferRegion(0, 3), new BufferRegion(4, 7)));
        LegacyBufferStorage storage = storage(source);
        var first = capture(storage, source, true);
        source.setUpdateNeeded();
        assertThrows(IllegalStateException.class, () -> first.acknowledge(source));
        assertTrue(source.isUpdateNeeded());
        var current = capture(storage, source, true);
        source.getRegion(0).clearDirty();
        assertThrows(IllegalStateException.class, () -> current.acknowledge(source));
        assertTrue(source.isUpdateNeeded());
        source.setUpdateNeeded();
        var valid = capture(storage, source, true);
        valid.acknowledge(source);
        assertThrows(IllegalStateException.class, () -> valid.acknowledge(source));
        var clean = capture(storage, source, false);
        clean.acknowledge(source);
        assertThrows(IllegalStateException.class, () -> clean.acknowledge(source));
    }

    @Test
    void revisionChangeWithoutDirtyRangesAcknowledgesNoByteUpdateOnce() {
        BufferObject source = source(8);
        source.setRegions(Arrays.asList(new BufferRegion(0, 3), new BufferRegion(4, 7)));
        LegacyBufferStorage storage = storage(source);
        var first = capture(storage, source, true);
        first.acknowledge(source);
        source.setUpdateNeeded(false);
        assertTrue(storage.needsUpload(source));
        var empty = capture(storage, source, false);
        assertNull(empty.snapshot());
        assertTrue(source.isUpdateNeeded());
        empty.acknowledge(source);
        assertFalse(source.isUpdateNeeded());
        assertFalse(storage.needsUpload(source));
        assertNull(capture(storage, source, false).snapshot());
        assertThrows(IllegalStateException.class, () -> empty.acknowledge(source));
    }

    @Test
    void observedNativeResetMakesFollowingPartialCpuNotificationAmbiguousAndRequiresExplicitBaseline() {
        BufferObject source = source(8);
        source.setRegions(Arrays.asList(new BufferRegion(0, 3), new BufferRegion(4, 7)));
        LegacyBufferStorage storage = storage(source);
        BufferObject execution = execution(storage);
        FakeGpu gpu = new FakeGpu(8);
        var first = capture(storage, source, true);
        first.acknowledge(source);
        first.snapshot().applyToExecutionBuffer(execution);
        gpu.upload(execution);
        Arrays.fill(gpu.bytes, (byte) 77);
        source.resetObject();
        var ignored = capture(storage, source, false);
        assertNull(ignored.snapshot());
        ignored.acknowledge(source);
        assertTrue(source.isUpdateNeeded());
        source.getData().put(0, (byte) 5);
        source.getRegion(0).markDirty();
        source.setUpdateNeeded(false);
        assertTrue(source.getDirtyRegions().next().isFullBufferRegion(), "Reset left every region dirty in the legacy iterator");
        assertThrows(IllegalStateException.class, () -> capture(storage, source, false));
        assertTrue(source.getRegion(1).isDirty());
        assertEquals(77, gpu.bytes[7]);
        var explicit = capture(storage, source, true);
        assertTrue(explicit.snapshot().initializesStorage());
        explicit.acknowledge(source);
        explicit.snapshot().applyToExecutionBuffer(execution);
        gpu.upload(execution);
        assertEquals(5, gpu.bytes[0]);
        assertEquals(0, gpu.bytes[7], "Explicit authoritative full CPU initialization intentionally replaces GPU history");
        assertFalse(storage.needsUpload(source));
    }

    @Test
    void resetHiddenBetweenHelperCallsIsIndistinguishableFromLegacyFullCpuNotification() {
        List<byte[]> results = new ArrayList<>();
        for (boolean reset : new boolean[]{true, false}) {
            BufferObject source = source(8);
            source.setRegions(Arrays.asList(new BufferRegion(0, 3), new BufferRegion(4, 7)));
            LegacyBufferStorage storage = storage(source);
            var first = capture(storage, source, true);
            first.acknowledge(source);
            if (reset) {
                source.resetObject();
            }
            source.getData().put(0, (byte) 5);
            source.getRegion(0).markDirty();
            source.setUpdateNeeded(!reset);
            var update = capture(storage, source, false);
            assertTrue(update.snapshot().initializesStorage());
            assertEquals(8, update.snapshot().byteSize());
            update.acknowledge(source);
            BufferObject execution = execution(storage);
            update.snapshot().applyToExecutionBuffer(execution);
            FakeGpu gpu = new FakeGpu(8);
            gpu.upload(execution);
            results.add(gpu.bytes);
        }
        assertArrayEquals(results.get(0), results.get(1), "The old API exposes identical CPU revision/dirty state for both histories");
    }

    @Test
    void capacityAndPayloadBudgetsRejectBeforeCopyAndRangeBudgetDoesNotClearDirty() {
        BufferObject source = source(16);
        assertThrows(IllegalArgumentException.class, () -> LegacyBufferStorage.capture(source, 15));
        LegacyBufferStorage storage = storage(source);
        assertThrows(IllegalArgumentException.class, () -> LegacyBufferUploadSnapshot.capture(storage, source, true, 15, 2));
        var first = capture(storage, source, true);
        first.acknowledge(source);
        source.setRegions(Arrays.asList(new BufferRegion(0, 3), new BufferRegion(4, 7),
                new BufferRegion(8, 11), new BufferRegion(12, 15)));
        source.getRegion(1).clearDirty();
        source.getRegion(3).clearDirty();
        assertThrows(IllegalArgumentException.class, () -> LegacyBufferUploadSnapshot.capture(storage, source, false, 7, 2));
        assertThrows(IllegalArgumentException.class, () -> LegacyBufferUploadSnapshot.capture(storage, source, false, 8, 1));
        assertTrue(source.getRegion(0).isDirty());
        assertTrue(source.getRegion(2).isDirty());
        assertThrows(IllegalArgumentException.class, () -> LegacyBufferUploadSnapshot.capture(storage, source, false, 8, 4097));
    }

    @Test
    void malformedPartialLayoutAndForeignSourceRejectWithoutConsumingDirtyState() {
        BufferObject source = source(16);
        LegacyBufferStorage storage = storage(source);
        var first = capture(storage, source, true);
        first.acknowledge(source);
        source.setRegions(Arrays.asList(new BufferRegion(8, 11), new BufferRegion(4, 7),
                new BufferRegion(0, 3), new BufferRegion(12, 15)));
        source.getRegion(1).clearDirty();
        source.getRegion(3).clearDirty();
        assertThrows(IllegalArgumentException.class, () -> capture(storage, source, false));
        assertTrue(source.getRegion(0).isDirty());
        assertTrue(source.getRegion(2).isDirty());
        BufferObject foreign = source(16);
        assertThrows(IllegalArgumentException.class, () -> capture(storage, foreign, true));
        assertTrue(foreign.isUpdateNeeded());
    }

    @Test
    void failedExecutionAllocationReleasesOnlyTheOriginalBuffer() {
        BufferObject source = source(8);
        LegacyBufferStorage storage = storage(source);
        Allocator allocator = new Allocator() {
            @Override
            public ByteBuffer allocate(int bytes) {
                allocation = ByteBuffer.allocate(bytes);
                return allocation;
            }
        };
        assertThrows(IllegalArgumentException.class, () -> storage.createExecutionBuffer(allocator));
        assertEquals(1, allocator.releases);
        source.setAccessHint(BufferObject.AccessHint.CpuOnly);
        assertThrows(IllegalArgumentException.class, () -> storage(source));
    }

    @Test
    void executionRejectsWrongEpochPendingOverwriteAndPartialInitializationAfterReset() {
        BufferObject source = source(8);
        source.setRegions(Arrays.asList(new BufferRegion(0, 3), new BufferRegion(4, 7)));
        LegacyBufferStorage storage = storage(source);
        BufferObject execution = execution(storage);
        assertThrows(IllegalStateException.class, execution::getDirtyRegions);
        assertThrows(IllegalStateException.class, execution::isUpdateNeeded);
        var initial = capture(storage, source, true);
        initial.acknowledge(source);
        source.getRegion(0).markDirty();
        source.setUpdateNeeded(false);
        var partial = capture(storage, source, false);
        assertThrows(IllegalStateException.class, () -> partial.snapshot().applyToExecutionBuffer(execution));
        initial.snapshot().applyToExecutionBuffer(execution);
        assertThrows(IllegalStateException.class, () -> partial.snapshot().applyToExecutionBuffer(execution));
        new FakeGpu(8).upload(execution);
        BufferObject other = execution(storage(source));
        assertThrows(IllegalArgumentException.class, () -> partial.snapshot().applyToExecutionBuffer(other));
        execution.resetObject();
        assertThrows(IllegalStateException.class, () -> partial.snapshot().applyToExecutionBuffer(execution));
        assertThrows(IllegalStateException.class, execution::isUpdateNeeded);
    }

    @Test
    void failedPendingFullUploadRetriesItsExplicitPayloadAndNewMirrorHasNoGpuHistory() {
        BufferObject source = source(8);
        source.getData().put(0, (byte) 9);
        LegacyBufferStorage storage = storage(source);
        var first = capture(storage, source, true);
        first.acknowledge(source);
        BufferObject execution = execution(storage);
        first.snapshot().applyToExecutionBuffer(execution);
        assertTrue(execution.getDirtyRegions().next().isFullBufferRegion());
        // A failed native upload does not clear this pending region.
        assertTrue(execution.isUpdateNeeded());
        assertTrue(execution.getDirtyRegions().next().isDirty());
        FakeGpu original = new FakeGpu(8);
        original.upload(execution);
        Arrays.fill(original.bytes, (byte) 77);
        BufferObject replacement = execution(storage);
        assertNull(capture(storage, source, false).snapshot());
        assertThrows(IllegalStateException.class, replacement::isUpdateNeeded);
        assertThrows(IllegalStateException.class, replacement::getDirtyRegions);
        // Reapplying an explicit full snapshot is CPU initialization, not GPU history recovery.
        first.snapshot().applyToExecutionBuffer(replacement);
        FakeGpu initialized = new FakeGpu(8);
        initialized.upload(replacement);
        assertEquals(9, initialized.bytes[0]);
        assertEquals(0, initialized.bytes[7]);
        assertEquals(77, original.bytes[7]);
    }

    @Test
    void executionHasOneStrongAllocationAndCpuReleaseIsRetrySafeAfterNativeDeletion() {
        BufferObject source = source(8);
        LegacyBufferStorage storage = storage(source);
        Allocator allocator = new Allocator();
        BufferObject execution = storage.createExecutionBuffer(allocator);
        execution.setId(42);
        assertThrows(IllegalStateException.class, () -> LegacyBufferStorage.releaseExecutionData(execution));
        assertEquals(0, allocator.releases);
        execution.resetObject();
        allocator.failRelease = true;
        assertThrows(IllegalStateException.class, () -> LegacyBufferStorage.releaseExecutionData(execution));
        assertThrows(IllegalStateException.class, execution::getData);
        assertThrows(IllegalStateException.class, execution::isUpdateNeeded);
        execution.resetObject();
        assertThrows(IllegalStateException.class, execution::getDirtyRegions);
        allocator.failRelease = false;
        LegacyBufferStorage.releaseExecutionData(execution);
        LegacyBufferStorage.releaseExecutionData(execution);
        assertEquals(2, allocator.releases);
        assertThrows(IllegalStateException.class, execution::getData);
        assertThrows(UnsupportedOperationException.class, () -> execution.setData(ByteBuffer.allocate(8)));
        assertThrows(UnsupportedOperationException.class, () -> execution.initializeEmpty(8));
        assertThrows(UnsupportedOperationException.class, execution::clone);
    }

    @Test
    void producerAcknowledgmentAndExecutionDataRequireTheirCreatingThreads() throws Exception {
        BufferObject source = source(8);
        LegacyBufferStorage storage = storage(source);
        var first = capture(storage, source, true);
        BufferObject execution = execution(storage);
        AtomicReference<Throwable> problem = new AtomicReference<>();
        Thread other = new Thread(() -> {
            try {
                assertThrows(IllegalStateException.class, () -> first.acknowledge(source));
                assertThrows(IllegalStateException.class, () -> storage.needsUpload(source));
                assertThrows(IllegalStateException.class, () -> storage.matches(source));
                assertThrows(IllegalStateException.class, () -> first.snapshot().applyToExecutionBuffer(execution));
                assertThrows(IllegalStateException.class, () -> LegacyBufferStorage.releaseExecutionData(execution));
            } catch (Throwable failure) {
                problem.set(failure);
            }
        });
        other.start();
        other.join(2000);
        assertFalse(other.isAlive());
        assertNull(problem.get());
        assertTrue(source.isUpdateNeeded());
    }

    private static final class FakeGpu {
        final byte[] bytes;
        int fullUploads;
        int partialUploads;

        FakeGpu(int bytes) {
            this.bytes = new byte[bytes];
        }

        void upload(BufferObject execution) {
            DirtyRegionsIterator iterator = execution.getDirtyRegions();
            BufferRegion region;
            while ((region = iterator.next()) != null) {
                if (region.isFullBufferRegion()) {
                    execution.getData().duplicate().get(bytes);
                    fullUploads++;
                    region.clearDirty();
                    break;
                }
                region.getData().get(bytes, region.getStart(), region.length());
                partialUploads++;
                region.clearDirty();
            }
            execution.clearUpdateNeeded();
        }
    }

    private static class Allocator implements LegacyBufferObjectSnapshot.ExecutionAllocator {
        ByteBuffer allocation;
        int releases;
        boolean failRelease;

        @Override
        public ByteBuffer allocate(int bytes) {
            allocation = ByteBuffer.allocateDirect(bytes);
            return allocation;
        }

        @Override
        public void release(ByteBuffer bytes) {
            assertSame(allocation, bytes);
            releases++;
            if (failRelease) {
                throw new IllegalStateException("Injected CPU release failure");
            }
        }
    }
}
