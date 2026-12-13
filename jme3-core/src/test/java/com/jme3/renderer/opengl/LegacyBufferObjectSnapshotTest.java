package com.jme3.renderer.opengl;

import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.bufferobject.BufferRegion;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.InvalidMarkException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class LegacyBufferObjectSnapshotTest {
    private final List<BufferObject> sources = new ArrayList<>();
    private final List<BufferObject> executions = new ArrayList<>();

    @Test
    void nativeResetSchedulesCompleteUploadWithoutChangingCpuVersion() {
        BufferObject buffer = source(new byte[]{1, 2, 3, 4, 5, 6, 7, 8});
        buffer.setRegions(Arrays.asList(new BufferRegion(0, 3), new BufferRegion(4, 7)));
        buffer.getRegion(0).clearDirty();
        buffer.getRegion(1).clearDirty();
        buffer.clearUpdateNeeded();
        buffer.setId(17);
        LegacyBufferObjectSnapshot version = LegacyBufferObjectSnapshot.capture(buffer, 8);
        long revision = buffer.getDataRevision();
        buffer.resetObject();
        assertEquals(-1, buffer.getId());
        assertTrue(buffer.isUpdateNeeded());
        assertEquals(revision, buffer.getDataRevision());
        assertTrue(version.matches(buffer));
        BufferRegion upload = buffer.getDirtyRegions().next();
        assertNotNull(upload);
        assertTrue(upload.isFullBufferRegion());
        assertArrayEquals(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}, bytes(buffer));
    }

    @AfterEach
    void releaseStorage() {
        for (BufferObject execution : executions) {
            execution.resetObject();
            LegacyBufferObjectSnapshot.releaseExecutionData(execution);
        }
        for (BufferObject source : sources) {
            source.setData(null);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void freezesWholeUploadSpanAndPreservesOrderWithDocumentedRewind(boolean littleEndian) {
        BufferObject source = source(new byte[]{1, 2, 3, 4, 5, 6, 7, 8});
        ByteBuffer data = source.getData();
        data.order(littleEndian ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        data.limit(6);
        data.position(3);
        data.mark();
        source.clearUpdateNeeded();
        long revision = source.getDataRevision();
        LegacyBufferObjectSnapshot snapshot = LegacyBufferObjectSnapshot.capture(source, 6);
        BufferObject execution = execution(snapshot);
        assertArrayEquals(new byte[]{1, 2, 3, 4, 5, 6}, bytes(execution));
        assertEquals(data.order(), execution.getData().order());
        assertEquals(6, snapshot.byteSize());
        assertEquals(0, data.position());
        assertEquals(6, data.limit());
        assertThrows(InvalidMarkException.class, data::reset);
        assertFalse(source.isUpdateNeeded());
        assertEquals(revision, source.getDataRevision());
        assertTrue(snapshot.matches(source));
    }

    @ParameterizedTest
    @EnumSource(value = BufferObject.AccessHint.class, names = {"Static", "Stream", "Dynamic"})
    void executionOwnsFreshStorageAndNeverCopiesNativeIdOrBinding(BufferObject.AccessHint hint) {
        BufferObject source = source(new byte[]{9, 8, 7, 6});
        source.setName("FrameData");
        source.setAccessHint(hint);
        source.setBinding(12);
        source.setId(41);
        source.clearUpdateNeeded();
        BufferObject execution = execution(LegacyBufferObjectSnapshot.capture(source, 4));
        assertEquals(-1, execution.getId());
        assertEquals(-1, execution.getBinding());
        assertEquals("FrameData", execution.getName());
        assertEquals(hint, execution.getAccessHint());
        assertEquals(BufferObject.NatureHint.Draw, execution.getNatureHint());
        assertTrue(execution.isUpdateNeeded());
        assertTrue(execution.getData().isDirect());
        assertNotSame(source.getData(), execution.getData());
        assertEquals(41, source.getId());
        assertEquals(12, source.getBinding());
        assertFalse(source.isUpdateNeeded());
    }

    @Test
    void oldNewOldVersionsSurviveSourceAndExecutionEdits() {
        BufferObject source = source(new byte[]{1, 2, 3, 4});
        LegacyBufferObjectSnapshot first = LegacyBufferObjectSnapshot.capture(source, 4);
        source.getData().put(1, (byte) 99);
        source.setUpdateNeeded(false);
        assertFalse(first.matches(source));
        LegacyBufferObjectSnapshot second = LegacyBufferObjectSnapshot.capture(source, 4);
        BufferObject a = execution(first);
        BufferObject b = execution(second);
        a.getData().put(0, (byte) 88);
        source.setData(null);
        BufferObject again = execution(first);
        assertArrayEquals(new byte[]{1, 99, 3, 4}, bytes(b));
        assertArrayEquals(new byte[]{1, 2, 3, 4}, bytes(again));
        assertFalse(first.matches(source));
    }

    @Test
    void dirtyConsumptionDoesNotInvalidateButRepeatedNotificationsDo() {
        BufferObject source = source(new byte[]{1, 2});
        source.setUpdateNeeded();
        LegacyBufferObjectSnapshot snapshot = LegacyBufferObjectSnapshot.capture(source, 2);
        long revision = source.getDataRevision();
        source.clearUpdateNeeded();
        assertEquals(revision, source.getDataRevision());
        assertTrue(snapshot.matches(source));
        source.setUpdateNeeded(false);
        assertEquals(revision + 1, source.getDataRevision());
        assertFalse(snapshot.matches(source));
        source.setUpdateNeeded();
        assertEquals(revision + 2, source.getDataRevision());
    }

    @Test
    void successfulStorageReplacementUpdatesRevisionWithoutChangingDirtySemantics() {
        BufferObject source = source(new byte[]{1, 2});
        source.clearUpdateNeeded();
        long revision = source.getDataRevision();
        source.initializeEmpty(3);
        assertEquals(revision + 1, source.getDataRevision());
        assertFalse(source.isUpdateNeeded());
        source.setData(ByteBuffer.wrap(new byte[]{7, 8}));
        assertEquals(revision + 2, source.getDataRevision());
        assertFalse(source.isUpdateNeeded());
        source.setData(null);
        assertEquals(revision + 3, source.getDataRevision());
        source.setData(null);
        assertEquals(revision + 3, source.getDataRevision());
    }

    @Test
    void invalidReplacementKeepsTheOldDataAndRevisionAvailable() {
        BufferObject source = source(new byte[]{1, 2, 3});
        ByteBuffer old = source.getData();
        long revision = source.getDataRevision();
        assertThrows(IllegalArgumentException.class, () -> source.initializeEmpty(-1));
        assertSame(old, source.getData());
        assertArrayEquals(new byte[]{1, 2, 3}, bytes(source));
        assertEquals(revision, source.getDataRevision());
    }

    @Test
    void growthPreservesZeroToLimitRatherThanOnlyRemainingBytes() {
        BufferObject source = source(new byte[]{1, 2, 3, 4, 5, 6, 7, 8});
        ByteBuffer old = source.getData();
        old.order(ByteOrder.LITTLE_ENDIAN);
        old.limit(6);
        old.position(4);
        source.setRegions(Arrays.asList(new BufferRegion(0, 3), new BufferRegion(4, 9)));
        source.getRegion(0).clearDirty();
        long revision = source.getDataRevision();
        assertEquals(10, source.getDataSize());
        assertEquals(4, old.position());
        assertEquals(6, old.limit());
        ByteBuffer grown = source.getData();
        assertEquals(revision + 1, source.getDataRevision());
        assertEquals(ByteOrder.LITTLE_ENDIAN, grown.order());
        assertArrayEquals(new byte[]{1, 2, 3, 4, 5, 6, 0, 0, 0, 0}, bytes(source));
        assertFalse(source.getRegion(0).isDirty());
        assertTrue(source.getRegion(1).isDirty());
    }

    @Test
    void snapshotIncludesCleanRegionsAndExecutionUsesOneWholeUpload() {
        BufferObject source = source(new byte[]{1, 2, 3, 4, 5, 6, 7, 8});
        source.setRegions(Arrays.asList(new BufferRegion(0, 3), new BufferRegion(4, 7)));
        source.getRegion(0).clearDirty();
        source.setUpdateNeeded(false);
        BufferObject execution = execution(LegacyBufferObjectSnapshot.capture(source, 8));
        assertArrayEquals(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}, bytes(execution));
        BufferRegion upload = execution.getDirtyRegions().next();
        assertTrue(upload.isFullBufferRegion());
        assertEquals(0, upload.getStart());
        assertEquals(7, upload.getEnd());
        assertFalse(source.getRegion(0).isDirty());
    }

    @Test
    void budgetIsCheckedBeforeLazyRegionStorageIsPrepared() {
        InspectableBuffer source = new InspectableBuffer();
        source.setRegions(Arrays.asList(new BufferRegion(0, 1_000_000_000)));
        long revision = source.getDataRevision();
        assertThrows(IllegalArgumentException.class, () -> LegacyBufferObjectSnapshot.capture(source, 32));
        assertEquals(0, source.reads);
        assertNull(source.stored());
        assertEquals(revision, source.getDataRevision());
    }

    @Test
    void layoutOverflowFailsBeforeAllocation() {
        InspectableBuffer source = new InspectableBuffer();
        source.setRegions(Arrays.asList(new BufferRegion(0, Integer.MAX_VALUE)));
        assertThrows(IllegalArgumentException.class, source::getDataSize);
        assertThrows(IllegalArgumentException.class, () -> LegacyBufferObjectSnapshot.capture(source, Long.MAX_VALUE));
        assertEquals(0, source.reads);
        assertNull(source.stored());
    }

    @Test
    void exactAndZeroBudgetsAreValidAndNegativeBudgetsFail() {
        BufferObject source = source(new byte[]{1, 2});
        assertEquals(2, LegacyBufferObjectSnapshot.capture(source, 2).byteSize());
        assertThrows(IllegalArgumentException.class, () -> LegacyBufferObjectSnapshot.capture(source, 1));
        assertThrows(IllegalArgumentException.class, () -> LegacyBufferObjectSnapshot.capture(source, -1));
        BufferObject empty = source(new byte[0]);
        assertEquals(0, execution(LegacyBufferObjectSnapshot.capture(empty, 0)).getData().remaining());
    }

    @ParameterizedTest
    @EnumSource(value = BufferObject.NatureHint.class, names = {"Read", "Copy"})
    void gpuProducedNatureCannotPretendToBeACpuUploadSnapshot(BufferObject.NatureHint nature) {
        BufferObject source = source(new byte[]{1});
        source.setNatureHint(nature);
        assertThrows(IllegalArgumentException.class, () -> LegacyBufferObjectSnapshot.capture(source, 1));
    }

    @Test
    void cpuOnlyAndNullUsageAreRejected() {
        BufferObject source = source(new byte[]{1});
        source.setAccessHint(BufferObject.AccessHint.CpuOnly);
        assertThrows(IllegalArgumentException.class, () -> LegacyBufferObjectSnapshot.capture(source, 1));
        source.setAccessHint(null);
        assertThrows(IllegalArgumentException.class, () -> LegacyBufferObjectSnapshot.capture(source, 1));
        assertThrows(NullPointerException.class, () -> LegacyBufferObjectSnapshot.capture(null, 1));
    }

    @Test
    void cacheMatchingUsesIdentityStorageLayoutAndMetadata() {
        BufferObject source = source(new byte[]{1, 2, 3, 4});
        LegacyBufferObjectSnapshot snapshot = LegacyBufferObjectSnapshot.capture(source, 4);
        assertFalse(snapshot.matches(source(new byte[]{1, 2, 3, 4})));
        assertFalse(snapshot.matches(null));
        source.getData().order(source.getData().order() == ByteOrder.BIG_ENDIAN
                ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        assertFalse(snapshot.matches(source));
        snapshot = LegacyBufferObjectSnapshot.capture(source, 4);
        source.setName("changed");
        assertFalse(snapshot.matches(source));
        snapshot = LegacyBufferObjectSnapshot.capture(source, 4);
        source.getData().limit(2);
        assertFalse(snapshot.matches(source));
    }

    @Test
    void revisionChangeDuringFinalReadRejectsCapture() {
        InspectableBuffer source = new InspectableBuffer();
        source.initializeEmpty(4);
        sources.add(source);
        source.mutateAtRead = 2;
        assertThrows(ConcurrentModificationException.class, () -> LegacyBufferObjectSnapshot.capture(source, 4));
    }

    @Test
    void allocationFailureCanRetryTheSameSnapshot() {
        LegacyBufferObjectSnapshot snapshot = LegacyBufferObjectSnapshot.capture(source(new byte[]{1, 2}), 2);
        Allocator allocator = new Allocator();
        allocator.failAllocate = true;
        assertThrows(IllegalStateException.class, () -> snapshot.createExecutionBuffer(allocator));
        assertEquals(0, allocator.releases);
        allocator.failAllocate = false;
        BufferObject execution = snapshot.createExecutionBuffer(allocator);
        executions.add(execution);
        assertArrayEquals(new byte[]{1, 2}, bytes(execution));
        assertEquals(2, allocator.allocations);
    }

    @ParameterizedTest
    @ValueSource(strings = {"readonly", "heap", "size", "null"})
    void invalidAllocationIsRolledBackUsingTheOriginalOwner(String kind) {
        LegacyBufferObjectSnapshot snapshot = LegacyBufferObjectSnapshot.capture(source(new byte[]{1, 2}), 2);
        Allocator allocator = new Allocator();
        allocator.invalid = kind;
        assertThrows(RuntimeException.class, () -> snapshot.createExecutionBuffer(allocator));
        assertEquals(kind.equals("null") ? 0 : 1, allocator.releases);
        assertSame(allocator.returned, allocator.released);
    }

    @Test
    void failedConstructionPreservesItsPrimaryErrorWhenCleanupAlsoFails() {
        LegacyBufferObjectSnapshot snapshot = LegacyBufferObjectSnapshot.capture(source(new byte[]{1}), 1);
        Allocator allocator = new Allocator();
        allocator.invalid = "readonly";
        allocator.failRelease = true;
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> snapshot.createExecutionBuffer(allocator));
        assertEquals(1, failure.getSuppressed().length);
        assertEquals("release failed", failure.getSuppressed()[0].getMessage());
        allocator.failRelease = false;
        allocator.release(allocator.returned);
    }

    @Test
    void retirementReleaseIsRetryableAndDoesNotResurrectStorage() {
        LegacyBufferObjectSnapshot snapshot = LegacyBufferObjectSnapshot.capture(source(new byte[]{1, 2}), 2);
        Allocator allocator = new Allocator();
        BufferObject execution = snapshot.createExecutionBuffer(allocator);
        executions.add(execution);
        execution.setId(7);
        assertThrows(IllegalArgumentException.class, () -> LegacyBufferObjectSnapshot.releaseExecutionData(execution));
        assertEquals(0, allocator.releases);
        execution.resetObject();
        allocator.failRelease = true;
        assertThrows(IllegalStateException.class, () -> LegacyBufferObjectSnapshot.releaseExecutionData(execution));
        assertArrayEquals(new byte[]{1, 2}, bytes(execution));
        allocator.failRelease = false;
        LegacyBufferObjectSnapshot.releaseExecutionData(execution);
        LegacyBufferObjectSnapshot.releaseExecutionData(execution);
        assertEquals(2, allocator.releases);
        assertThrows(IllegalStateException.class, execution::getData);
        assertThrows(IllegalArgumentException.class, () -> LegacyBufferObjectSnapshot.releaseExecutionData(sources.get(0)));
    }

    @Test
    void executionStorageCannotLoseItsAllocationOwnerThroughInheritedMutators() {
        BufferObject execution = execution(LegacyBufferObjectSnapshot.capture(source(new byte[]{1, 2}), 2));
        assertThrows(UnsupportedOperationException.class, () -> execution.setData(null));
        assertThrows(UnsupportedOperationException.class, () -> execution.initializeEmpty(8));
        assertThrows(UnsupportedOperationException.class,
                () -> execution.setRegions(Arrays.asList(new BufferRegion(0, 7))));
        assertThrows(UnsupportedOperationException.class, execution::clone);
        assertArrayEquals(new byte[]{1, 2}, bytes(execution));
    }

    private BufferObject source(byte[] contents) {
        BufferObject source = new BufferObject();
        source.setData(ByteBuffer.wrap(contents));
        sources.add(source);
        return source;
    }

    private BufferObject execution(LegacyBufferObjectSnapshot snapshot) {
        BufferObject execution = snapshot.createExecutionBuffer();
        executions.add(execution);
        return execution;
    }

    private static byte[] bytes(BufferObject buffer) {
        ByteBuffer data = buffer.getData().duplicate();
        byte[] bytes = new byte[data.remaining()];
        data.get(bytes);
        return bytes;
    }

    private static final class InspectableBuffer extends BufferObject {
        int reads;
        int mutateAtRead = -1;

        ByteBuffer stored() {
            return data;
        }

        @Override
        public ByteBuffer getData() {
            if (++reads == mutateAtRead) {
                setUpdateNeeded(false);
            }
            return super.getData();
        }
    }

    private static final class Allocator implements LegacyBufferObjectSnapshot.ExecutionAllocator {
        int allocations;
        int releases;
        boolean failAllocate;
        boolean failRelease;
        String invalid;
        ByteBuffer allocation;
        ByteBuffer returned;
        ByteBuffer released;

        @Override
        public ByteBuffer allocate(int bytes) {
            allocations++;
            if (failAllocate) {
                throw new IllegalStateException("allocation failed");
            }
            if ("null".equals(invalid)) {
                return null;
            }
            allocation = "heap".equals(invalid) ? ByteBuffer.allocate(bytes)
                    : BufferUtils.createByteBuffer("size".equals(invalid) ? bytes + 1 : bytes);
            returned = "readonly".equals(invalid) ? allocation.asReadOnlyBuffer() : allocation;
            return returned;
        }

        @Override
        public void release(ByteBuffer buffer) {
            releases++;
            released = buffer;
            assertSame(returned, buffer);
            if (failRelease) {
                throw new IllegalStateException("release failed");
            }
            if (allocation.isDirect()) {
                BufferUtils.destroyDirectBuffer(allocation);
            }
        }
    }
}
