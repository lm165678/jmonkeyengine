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

import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.VertexBuffer.Format;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.VertexBuffer.Usage;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static com.jme3.renderer.opengl.LegacyVertexBufferSnapshotTest.buffer;
import static com.jme3.renderer.opengl.LegacyVertexBufferSnapshotTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class LegacyVertexInputSnapshotTest {
    @Test
    void interleavedMeshCopiesBackingOnceAndKeepsMetadataOnlyAttributes() {
        Mesh mesh = triangle();
        mesh.setInterleaved();
        VertexBuffer[] attributes = mesh.getBufferList().getArray();
        VertexBuffer backing = mesh.getBuffer(Type.InterleavedData);
        VertexBuffer indices = mesh.getBuffer(Type.Index);
        assertNull(mesh.getBuffer(Type.Position).getData());
        assertNull(mesh.getBuffer(Type.TexCoord).getData());
        byte[] expected = bytes(backing.getData(), ByteOrder.nativeOrder());
        LegacyVertexInputSnapshot snapshot = LegacyVertexInputSnapshot.capture(attributes, backing, null, indices, 66);
        assertEquals(66, snapshot.byteSize());
        assertTrue(snapshot.matches(attributes, backing, null, indices));
        LegacyVertexInputSnapshot.ExecutionInput execution = snapshot.createExecutionInput();
        assertEquals(2, execution.attributes.length);
        assertEquals(4, execution.ownedBuffers().length);
        assertNull(execution.instances);
        assertArrayEquals(expected, bytes(execution.interleaved.getData(), ByteOrder.nativeOrder()));
        for (VertexBuffer attribute : execution.attributes) {
            VertexBuffer original = mesh.getBuffer(attribute.getBufferType());
            assertNull(attribute.getData());
            assertEquals(original.getStride(), attribute.getStride());
            assertEquals(original.getOffset(), attribute.getOffset());
            assertEquals(original.getFormat(), attribute.getFormat());
            assertEquals(-1, attribute.getId());
        }
        assertArrayEquals(new short[]{0, 1, 2}, shorts(execution.indices));
        ((ByteBuffer) backing.getData()).put(0, (byte) 99);
        backing.setUpdateNeeded();
        assertFalse(snapshot.matches(attributes, backing, null, indices));
        assertArrayEquals(expected, bytes(execution.interleaved.getData(), ByteOrder.nativeOrder()));
    }

    @Test
    void obsoleteLocalDataOfAnInterleavedAttributeIsNotCopiedOrUsedForReuse() {
        VertexBuffer position = buffer(Type.Position, Format.Float, FloatBuffer.allocate(1000));
        position.setStride(16);
        position.setOffset(4);
        VertexBuffer backing = buffer(Type.InterleavedData, Format.UnsignedByte, ByteBuffer.allocate(32));
        VertexBuffer[] attributes = {position, backing};
        LegacyVertexInputSnapshot snapshot = LegacyVertexInputSnapshot.capture(attributes, backing, null, null, 32);
        assertEquals(32, snapshot.byteSize());
        assertNull(snapshot.createExecutionInput().attributes[0].getData());
        position.setUpdateNeeded();
        assertTrue(snapshot.matches(attributes, backing, null, null));
        position.setOffset(8);
        assertFalse(snapshot.matches(attributes, backing, null, null));
    }

    @Test
    void cpuOnlyMeshAttributesAreExcludedButChangingTheirUsageRequiresRecapture() {
        VertexBuffer cpu = buffer(Type.BindPosePosition, Format.Float, FloatBuffer.allocate(1000));
        cpu.setUsage(Usage.CpuOnly);
        VertexBuffer position = buffer(Type.Position, Format.Float, FloatBuffer.allocate(4));
        VertexBuffer[] attributes = {position, cpu};
        LegacyVertexInputSnapshot snapshot = LegacyVertexInputSnapshot.capture(attributes, null, null, null, 16);
        assertEquals(16, snapshot.byteSize());
        assertEquals(1, snapshot.createExecutionInput().attributes.length);
        cpu.setUpdateNeeded();
        assertTrue(snapshot.matches(attributes, null, null, null));
        cpu.setUsage(Usage.Static);
        assertFalse(snapshot.matches(attributes, null, null, null));
    }

    @Test
    void selectedLodIndicesAreCapturedInsteadOfTheMeshArrayIndexMarker() {
        VertexBuffer position = buffer(Type.Position, Format.Float, FloatBuffer.allocate(4));
        VertexBuffer unused = buffer(Type.Index, Format.UnsignedInt, IntBuffer.allocate(1000));
        VertexBuffer selected = buffer(Type.Index, Format.UnsignedByte, ByteBuffer.wrap(new byte[]{1, 0}));
        VertexBuffer[] attributes = {position, unused};
        LegacyVertexInputSnapshot snapshot = LegacyVertexInputSnapshot.capture(attributes, null, null, selected, 18);
        assertEquals(18, snapshot.byteSize());
        assertEquals(Format.UnsignedByte, snapshot.createExecutionInput().indices.getFormat());
        unused.setUpdateNeeded();
        assertTrue(snapshot.matches(attributes, null, null, selected));
        assertFalse(snapshot.matches(attributes, null, null, unused));
        selected.setUpdateNeeded();
        assertFalse(snapshot.matches(attributes, null, null, selected));
    }

    @Test
    void repeatedStreamsShareOneExecutionVersionAndAreChargedOnce() {
        VertexBuffer shared = buffer(Type.TexCoord, Format.Float, FloatBuffer.wrap(new float[]{1, 2, 3, 4}));
        shared.setInstanceSpan(2);
        VertexBuffer[] attributes = {shared, shared};
        VertexBuffer[] instances = {shared};
        LegacyVertexInputSnapshot snapshot = LegacyVertexInputSnapshot.capture(attributes, null, instances, null, 16);
        assertEquals(16, snapshot.byteSize());
        LegacyVertexInputSnapshot.ExecutionInput execution = snapshot.createExecutionInput();
        assertSame(execution.attributes[0], execution.attributes[1]);
        assertSame(execution.attributes[0], execution.instances[0]);
        assertEquals(1, execution.ownedBuffers().length);
        assertEquals(2, execution.instances[0].getInstanceSpan());
        assertNotSame(shared, execution.instances[0]);
    }

    @Test
    void instanceStreamKeepsItsOwnStridedPayloadEvenWhenMeshHasInterleavedBacking() {
        Mesh mesh = triangle();
        mesh.setInterleaved();
        VertexBuffer instance = new VertexBuffer(Type.InstanceData);
        instance.setupData(Usage.Stream, 16, Format.Float, FloatBuffer.allocate(32));
        instance.setStride(64);
        instance.setInstanceSpan(3);
        VertexBuffer[] instances = {instance};
        LegacyVertexInputSnapshot snapshot = LegacyVertexInputSnapshot.capture(mesh.getBufferList().getArray(),
                mesh.getBuffer(Type.InterleavedData), instances, mesh.getBuffer(Type.Index), 194);
        LegacyVertexInputSnapshot.ExecutionInput execution = snapshot.createExecutionInput();
        assertNotNull(execution.instances[0].getData());
        assertEquals(32, execution.instances[0].getData().limit());
        assertEquals(16, execution.instances[0].getNumComponents());
        assertEquals(3, execution.instances[0].getInstanceSpan());
        assertEquals(64, execution.instances[0].getStride());
    }

    @Test
    void inputArraysAndSourceDataCanChangeAfterPublicationWithoutChangingExecution() throws InterruptedException {
        VertexBuffer position = buffer(Type.Position, Format.Float, FloatBuffer.wrap(new float[]{1, 2, 3, 4}));
        VertexBuffer[] attributes = {position};
        LegacyVertexInputSnapshot snapshot = LegacyVertexInputSnapshot.capture(attributes, null, null, null, 16);
        attributes[0] = null;
        ((FloatBuffer) position.getData()).put(0, 99);
        position.setUpdateNeeded();
        AtomicReference<LegacyVertexInputSnapshot.ExecutionInput> result = new AtomicReference<>();
        Thread consumer = new Thread(() -> result.set(snapshot.createExecutionInput()));
        consumer.start();
        consumer.join();
        assertNotNull(result.get());
        assertEquals(1, ((FloatBuffer) result.get().attributes[0].getData()).get(0));
        assertFalse(snapshot.matches(attributes, null, null, null));
        assertEquals(-1, result.get().attributes[0].getId());
    }

    @Test
    void oldNewOldVersionsStayIndependentIncludingExecutionMutations() {
        VertexBuffer position = buffer(Type.Position, Format.Float, FloatBuffer.wrap(new float[]{1, 2, 3, 4}));
        VertexBuffer[] attributes = {position};
        LegacyVertexInputSnapshot first = LegacyVertexInputSnapshot.capture(attributes, null, null, null, 16);
        ((FloatBuffer) position.getData()).put(0, 99);
        position.setUpdateNeeded();
        LegacyVertexInputSnapshot second = LegacyVertexInputSnapshot.capture(attributes, null, null, null, 16);
        LegacyVertexInputSnapshot.ExecutionInput a = first.createExecutionInput();
        LegacyVertexInputSnapshot.ExecutionInput b = second.createExecutionInput();
        ((FloatBuffer) a.attributes[0].getData()).put(0, 44);
        a.attributes[0].setId(33);
        assertEquals(99, ((FloatBuffer) b.attributes[0].getData()).get(0));
        LegacyVertexInputSnapshot.ExecutionInput again = first.createExecutionInput();
        assertEquals(1, ((FloatBuffer) again.attributes[0].getData()).get(0));
        assertEquals(-1, again.attributes[0].getId());
    }

    @Test
    void totalBudgetCountsAllUniqueStreamsBeforeCopying() {
        VertexBuffer position = buffer(Type.Position, Format.Float, FloatBuffer.allocate(4));
        VertexBuffer color = buffer(Type.Color, Format.Float, FloatBuffer.allocate(4));
        VertexBuffer indices = buffer(Type.Index, Format.UnsignedShort, ShortBuffer.wrap(new short[]{0, 1}));
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexInputSnapshot.capture(
                new VertexBuffer[]{position, color}, null, null, indices, 35));
        LegacyVertexInputSnapshot snapshot = LegacyVertexInputSnapshot.capture(
                new VertexBuffer[]{position, color}, null, null, indices, 36);
        assertEquals(36, snapshot.byteSize());
        assertEquals(3, new HashSet<>(Arrays.asList(snapshot.createExecutionInput().ownedBuffers())).size());
    }

    @Test
    void gpuOnlyMissingBackingAndCpuOnlySelectedInputsFailExplicitly() {
        VertexBuffer position = buffer(Type.Position, Format.Float, FloatBuffer.allocate(4));
        position.setStride(16);
        position.updateData(null);
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexInputSnapshot.capture(
                new VertexBuffer[]{position}, null, null, null, 100));
        VertexBuffer cpu = buffer(Type.Index, Format.UnsignedShort, ShortBuffer.allocate(2));
        cpu.setUsage(Usage.CpuOnly);
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexInputSnapshot.capture(
                new VertexBuffer[0], null, null, cpu, 100));
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexInputSnapshot.capture(
                new VertexBuffer[0], null, new VertexBuffer[]{cpu}, null, 100));
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexInputSnapshot.capture(
                new VertexBuffer[0], cpu, null, null, 100));
        VertexBuffer signedIndex = buffer(Type.Index, Format.Short, ShortBuffer.allocate(2));
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexInputSnapshot.capture(
                new VertexBuffer[0], null, null, signedIndex, 100));
    }

    @Test
    void emptyInputsAndMetadataBudgetAreBounded() {
        LegacyVertexInputSnapshot empty = LegacyVertexInputSnapshot.capture(new VertexBuffer[0], null, null, null, 0);
        assertEquals(0, empty.byteSize());
        assertEquals(0, empty.createExecutionInput().ownedBuffers().length);
        assertFalse(empty.matches(new VertexBuffer[0], null, new VertexBuffer[0], null));
        VertexBuffer[] excessive = new VertexBuffer[257];
        Arrays.fill(excessive, new VertexBuffer(Type.Position));
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexInputSnapshot.capture(excessive, null, null, null, 0));
    }

    @Test
    void failedExecutionAllocationRollsBackEarlierTypedBuffersAndPreservesSnapshot() {
        VertexBuffer position = buffer(Type.Position, Format.Float, FloatBuffer.wrap(new float[]{1, 2, 3, 4}));
        VertexBuffer color = buffer(Type.Color, Format.Float, FloatBuffer.wrap(new float[]{5, 6, 7, 8}));
        LegacyVertexInputSnapshot snapshot = LegacyVertexInputSnapshot.capture(
                new VertexBuffer[]{position, color}, null, null, null, 32);
        FailingAllocator allocator = new FailingAllocator(2, false);
        assertSame(allocator.allocationFailure,
                assertThrows(OutOfMemoryError.class, () -> snapshot.createExecutionInput(allocator)));
        assertEquals(1, allocator.allocations.size());
        assertEquals(allocator.allocations, allocator.released);
        assertTrue(snapshot.matches(new VertexBuffer[]{position, color}, null, null, null));
        assertEquals(-1, position.getId());
        assertEquals(-1, color.getId());

        LegacyVertexInputSnapshot.ExecutionInput retry = snapshot.createExecutionInput();
        try {
            assertEquals(1, ((FloatBuffer) retry.attributes[0].getData()).get(0));
            assertEquals(5, ((FloatBuffer) retry.attributes[1].getData()).get(0));
        } finally {
            for (VertexBuffer buffer : retry.ownedBuffers()) {
                BufferUtils.destroyDirectBuffer(buffer.getData());
            }
        }
    }

    @Test
    void executionRollbackContinuesAfterCleanupFailureAndKeepsOriginalCause() {
        VertexBuffer position = buffer(Type.Position, Format.Float, FloatBuffer.allocate(4));
        VertexBuffer color = buffer(Type.Color, Format.Float, FloatBuffer.allocate(4));
        VertexBuffer normal = buffer(Type.Normal, Format.Float, FloatBuffer.allocate(4));
        LegacyVertexInputSnapshot snapshot = LegacyVertexInputSnapshot.capture(
                new VertexBuffer[]{position, color, normal}, null, null, null, 48);
        FailingAllocator allocator = new FailingAllocator(3, true);
        OutOfMemoryError failure = assertThrows(OutOfMemoryError.class,
                () -> snapshot.createExecutionInput(allocator));
        assertSame(allocator.allocationFailure, failure);
        assertEquals(2, allocator.released.size());
        assertEquals(allocator.allocations, allocator.released);
        assertEquals(1, failure.getSuppressed().length);
        assertSame(allocator.cleanupFailure, failure.getSuppressed()[0]);
    }

    @Test
    void nativeRetirementPrecedesCpuReleaseAndSuccessfulReleasesAreIdempotent() {
        VertexBuffer position = buffer(Type.Position, Format.Float, FloatBuffer.allocate(4));
        VertexBuffer color = buffer(Type.Color, Format.Float, FloatBuffer.allocate(4));
        LegacyVertexInputSnapshot snapshot = LegacyVertexInputSnapshot.capture(
                new VertexBuffer[]{position, color}, null, null, null, 32);
        FailingAllocator allocator = new FailingAllocator(3, false);
        LegacyVertexInputSnapshot.ExecutionInput execution = snapshot.createExecutionInput(allocator);
        execution.attributes[1].setId(17);
        assertThrows(IllegalStateException.class, execution::releaseCpuData);
        assertTrue(allocator.released.isEmpty());
        execution.attributes[1].resetObject();
        execution.releaseCpuData();
        execution.releaseCpuData();
        assertEquals(2, allocator.released.size());
        assertNull(execution.attributes[0].getData());
        assertNull(execution.attributes[1].getData());
        assertNotNull(position.getData());
    }

    @Test
    void failedCpuReleaseCanRetryWithoutFreeingPreviouslyReleasedStorage() {
        VertexBuffer position = buffer(Type.Position, Format.Float, FloatBuffer.allocate(4));
        VertexBuffer color = buffer(Type.Color, Format.Float, FloatBuffer.allocate(4));
        LegacyVertexInputSnapshot snapshot = LegacyVertexInputSnapshot.capture(
                new VertexBuffer[]{position, color}, null, null, null, 32);
        List<ByteBuffer> released = new ArrayList<>();
        boolean[] fail = {true};
        LegacyVertexBufferSnapshot.ExecutionAllocator allocator = new LegacyVertexBufferSnapshot.ExecutionAllocator() {
            @Override
            public ByteBuffer allocate(int bytes) {
                return BufferUtils.createByteBuffer(bytes);
            }

            @Override
            public void release(ByteBuffer allocation) {
                for (ByteBuffer previous : released) {
                    assertNotSame(previous, allocation, "Successful release must not repeat");
                }
                if (released.size() == 1 && fail[0]) {
                    fail[0] = false;
                    throw new IllegalStateException("Injected pre-release failure");
                }
                BufferUtils.destroyDirectBuffer(allocation);
                released.add(allocation);
            }
        };
        LegacyVertexInputSnapshot.ExecutionInput execution = snapshot.createExecutionInput(allocator);
        assertThrows(IllegalStateException.class, execution::releaseCpuData);
        assertEquals(1, released.size());
        // Ownership is deduplicated by identity, not attribute declaration order.
        int cleared = 0;
        for (VertexBuffer attribute : execution.attributes) {
            if (attribute.getData() == null) {
                cleared++;
            }
        }
        assertEquals(1, cleared);
        execution.releaseCpuData();
        assertEquals(2, released.size());
        assertNull(execution.attributes[0].getData());
        assertNull(execution.attributes[1].getData());
    }

    private static final class FailingAllocator implements LegacyVertexBufferSnapshot.ExecutionAllocator {
        final OutOfMemoryError allocationFailure = new OutOfMemoryError("Injected execution allocation failure");
        final IllegalStateException cleanupFailure = new IllegalStateException("Injected cleanup failure");
        final List<ByteBuffer> allocations = new ArrayList<>();
        final List<ByteBuffer> released = new ArrayList<>();
        private final int failAt;
        private final boolean failCleanup;

        FailingAllocator(int failAt, boolean failCleanup) {
            this.failAt = failAt;
            this.failCleanup = failCleanup;
        }

        @Override
        public ByteBuffer allocate(int bytes) {
            if (allocations.size() + 1 == failAt) {
                throw allocationFailure;
            }
            ByteBuffer result = BufferUtils.createByteBuffer(bytes);
            allocations.add(result);
            return result;
        }

        @Override
        public void release(ByteBuffer allocation) {
            // These are the original byte allocations, even for FloatBuffer execution views.
            assertSame(allocations.get(released.size()), allocation);
            released.add(allocation);
            BufferUtils.destroyDirectBuffer(allocation);
            if (failCleanup && released.size() == 1) {
                throw cleanupFailure;
            }
        }
    }

    private static Mesh triangle() {
        Mesh mesh = new Mesh();
        mesh.setBuffer(Type.Position, 3, new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0});
        mesh.setBuffer(Type.TexCoord, 2, new float[]{0, 0, 1, 0, 0, 1});
        mesh.setBuffer(Type.Index, 3, new short[]{0, 1, 2});
        return mesh;
    }

    private static short[] shorts(VertexBuffer buffer) {
        ShortBuffer view = ((ShortBuffer) buffer.getData()).duplicate();
        short[] result = new short[view.remaining()];
        view.get(result);
        return result;
    }
}
