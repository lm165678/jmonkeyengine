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

import com.jme3.scene.VertexBuffer;
import com.jme3.scene.VertexBuffer.Format;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.VertexBuffer.Usage;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.nio.ReadOnlyBufferException;
import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import static org.junit.jupiter.api.Assertions.*;

class LegacyVertexBufferSnapshotTest {
    @Test
    void failingExecutionCopyReleasesItsOriginalDirectAllocation() {
        VertexBuffer source = buffer(Type.Position, Format.Float, FloatBuffer.wrap(new float[]{1, 2, 3, 4}));
        LegacyVertexBufferSnapshot snapshot = LegacyVertexBufferSnapshot.capture(source, 16);
        ByteBuffer allocation = com.jme3.util.BufferUtils.createByteBuffer(16);
        ByteBuffer readOnly = allocation.asReadOnlyBuffer();
        int[] released = {0};
        LegacyVertexBufferSnapshot.ExecutionAllocator allocator = new LegacyVertexBufferSnapshot.ExecutionAllocator() {
            @Override
            public ByteBuffer allocate(int bytes) {
                assertEquals(16, bytes);
                // Force a failure after allocation, while packing the captured payload.
                return readOnly;
            }

            @Override
            public void release(ByteBuffer buffer) {
                assertSame(readOnly, buffer);
                released[0]++;
                com.jme3.util.BufferUtils.destroyDirectBuffer(allocation);
            }
        };
        assertThrows(ReadOnlyBufferException.class, () -> snapshot.createExecutionBuffer(allocator));
        assertEquals(1, released[0]);
        assertEquals(-1, source.getId());
        assertTrue(snapshot.matches(source));
    }

    static Stream<Arguments> formats() {
        return Arrays.stream(Format.values()).flatMap(format -> Stream.of(
                Arguments.of(format, ByteOrder.LITTLE_ENDIAN), Arguments.of(format, ByteOrder.BIG_ENDIAN)));
    }

    @ParameterizedTest
    @MethodSource("formats")
    void copiesWholeLogicalPayloadWithItsTypeOrderAndLayoutWithoutTouchingSource(Format format, ByteOrder order) {
        Buffer payload = payload(format, order);
        VertexBuffer source = buffer(Type.Color, format, payload);
        source.setName("captured stream");
        source.setStride(24);
        source.setOffset(4);
        source.setNormalized(true);
        source.setInstanceSpan(3);
        source.setId(401);
        source.clearUpdateNeeded();
        payload.limit(4).position(1).mark().position(2);
        byte[] expected = bytes(payload, order);
        long revision = source.getDataRevision();

        LegacyVertexBufferSnapshot snapshot = LegacyVertexBufferSnapshot.capture(source, expected.length);
        assertEquals(expected.length, snapshot.byteSize());
        assertEquals(revision, snapshot.sourceRevision());
        assertEquals(revision, source.getDataRevision());
        assertFalse(source.isUpdateNeeded());
        assertEquals(401, source.getId());
        assertEquals(2, payload.position());
        assertEquals(4, payload.limit());
        assertEquals(1, duplicate(payload).reset().position());
        assertTrue(snapshot.matches(source));

        VertexBuffer execution = snapshot.createExecutionBuffer();
        assertEquals(-1, execution.getId());
        assertTrue(execution.isUpdateNeeded());
        assertEquals(Usage.Dynamic, execution.getUsage());
        assertEquals(format, execution.getFormat());
        assertEquals(Type.Color, execution.getBufferType());
        assertEquals(2, execution.getNumComponents());
        assertEquals("captured stream", execution.getName());
        assertEquals(24, execution.getStride());
        assertEquals(4, execution.getOffset());
        assertEquals(3, execution.getInstanceSpan());
        assertTrue(execution.isInstanced());
        assertTrue(execution.isNormalized());
        assertTrue(execution.getData().isDirect());
        assertFalse(execution.getData().isReadOnly());
        assertEquals(0, execution.getData().position());
        assertEquals(4, execution.getData().limit());
        assertArrayEquals(expected, bytes(execution.getData(), order));

        change(payload);
        source.setUpdateNeeded();
        source.setOffset(8);
        assertFalse(snapshot.matches(source));
        assertArrayEquals(expected, bytes(execution.getData(), order));
        change(execution.getData());
        execution.setId(900);
        VertexBuffer replay = snapshot.createExecutionBuffer();
        assertEquals(-1, replay.getId());
        assertArrayEquals(expected, bytes(replay.getData(), order));
    }

    @Test
    void nativeIdsDirtyFlagsAndBufferPositionsDoNotDefineTheDataVersion() {
        VertexBuffer source = buffer(Type.Position, Format.Float, FloatBuffer.wrap(new float[]{1, 2, 3, 4}));
        LegacyVertexBufferSnapshot snapshot = LegacyVertexBufferSnapshot.capture(source, 16);
        source.clearUpdateNeeded();
        source.setId(21);
        source.getData().position(3);
        assertTrue(snapshot.matches(source));
        source.setUpdateNeeded();
        assertFalse(snapshot.matches(source));
        assertFalse(snapshot.matches(buffer(Type.Position, Format.Float, FloatBuffer.wrap(new float[]{1, 2, 3, 4}))));
    }

    static Stream<Consumer<VertexBuffer>> layoutChanges() {
        return Stream.of(buffer -> buffer.setOffset(4), buffer -> buffer.setStride(16),
                buffer -> buffer.setNormalized(true), buffer -> buffer.setInstanceSpan(7),
                buffer -> buffer.setInstanced(true));
    }

    @Test
    void debugLabelChangesKeepTheStorageVersionAndCapturedLabel() {
        VertexBuffer source = buffer(Type.Position, Format.Float, FloatBuffer.allocate(4));
        source.setName("original");
        LegacyVertexBufferSnapshot snapshot = LegacyVertexBufferSnapshot.capture(source, 16);
        source.setName("renamed");
        assertTrue(snapshot.matches(source));
        VertexBuffer execution = snapshot.createExecutionBuffer();
        try {
            assertEquals("original", execution.getName());
            source.setName(null);
            assertTrue(snapshot.matches(source));
            source.setOffset(4);
            assertFalse(snapshot.matches(source));
        } finally {
            LegacyVertexBufferSnapshot.releaseExecutionData(execution, LegacyVertexBufferSnapshot.DIRECT_ALLOCATOR);
        }
    }

    @ParameterizedTest
    @MethodSource("layoutChanges")
    void settersWithoutRevisionChangesStillInvalidateReuse(Consumer<VertexBuffer> mutation) {
        VertexBuffer source = buffer(Type.Position, Format.Float, FloatBuffer.allocate(4));
        long revision = source.getDataRevision();
        LegacyVertexBufferSnapshot snapshot = LegacyVertexBufferSnapshot.capture(source, 16);
        mutation.accept(source);
        assertEquals(revision, source.getDataRevision());
        assertFalse(snapshot.matches(source));
    }

    @Test
    void changingLimitOrByteOrderInvalidatesReuseWithoutARevisionChange() {
        ByteBuffer data = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        VertexBuffer source = buffer(Type.Color, Format.UnsignedByte, data);
        LegacyVertexBufferSnapshot snapshot = LegacyVertexBufferSnapshot.capture(source, 8);
        data.limit(4);
        assertFalse(snapshot.matches(source));
        data.limit(8).order(ByteOrder.BIG_ENDIAN);
        assertFalse(snapshot.matches(source));
    }

    @Test
    void preflightRejectsBudgetMissingGpuDataAndMismatchedTypesWithoutMutatingSource() {
        VertexBuffer source = buffer(Type.Position, Format.Float, FloatBuffer.allocate(4));
        source.getData().position(1).mark();
        long revision = source.getDataRevision();
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexBufferSnapshot.capture(source, 15));
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexBufferSnapshot.capture(source, -1));
        assertEquals(revision, source.getDataRevision());
        assertEquals(1, source.getData().reset().position());
        source.updateData(null);
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexBufferSnapshot.capture(source, 100));
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexBufferSnapshot.capture(
                buffer(Type.Position, Format.Float, ByteBuffer.allocate(16)), 16));
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexBufferSnapshot.capture(
                buffer(Type.Position, Format.Half, ByteBuffer.allocate(3)), 16));
        assertThrows(UnsupportedOperationException.class, () -> LegacyVertexBufferSnapshot.capture(
                buffer(Type.Position, Format.Int, java.nio.LongBuffer.allocate(4)), 100));
    }

    @Test
    void invalidLayoutIsRejectedBeforeAllocation() {
        VertexBuffer source = buffer(Type.Position, Format.Float, FloatBuffer.allocate(4));
        source.setStride(-1);
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexBufferSnapshot.capture(source, 16));
        source.setStride(0);
        source.setInstanceSpan(-1);
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexBufferSnapshot.capture(source, 16));
        VertexBuffer malformedMatrix = new VertexBuffer(Type.InstanceData);
        malformedMatrix.setupData(Usage.Stream, 6, Format.Float, FloatBuffer.allocate(12));
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexBufferSnapshot.capture(malformedMatrix, 48));
    }

    @Test
    void reportedMutationDuringCaptureFailsInsteadOfPublishingAnUnstableVersion() {
        VertexBuffer source = new VertexBuffer(Type.Position) {
            private long read;

            @Override
            public long getDataRevision() {
                return ++read;
            }
        };
        source.setupData(Usage.Static, 2, Format.Float, FloatBuffer.allocate(4));
        assertThrows(ConcurrentModificationException.class, () -> LegacyVertexBufferSnapshot.capture(source, 16));
    }

    @Test
    void packedInstanceMatrixAndCpuOnlyUsageArePreservedForExplicitIndividualCapture() {
        VertexBuffer matrix = new VertexBuffer(Type.PreviousInstanceData);
        matrix.setupData(Usage.CpuOnly, 12, Format.Float, FloatBuffer.allocate(24));
        matrix.setInstanceSpan(4);
        VertexBuffer execution = LegacyVertexBufferSnapshot.capture(matrix, 96).createExecutionBuffer();
        assertEquals(12, execution.getNumComponents());
        assertEquals(4, execution.getInstanceSpan());
        assertEquals(8, execution.getBaseInstanceCount());
        assertEquals(Usage.CpuOnly, execution.getUsage());
    }

    static VertexBuffer buffer(Type type, Format format, Buffer data) {
        VertexBuffer result = new VertexBuffer(type);
        result.setupData(Usage.Dynamic, 2, format, data);
        return result;
    }

    private static Buffer payload(Format format, ByteOrder order) {
        ByteBuffer allocation = ByteBuffer.allocateDirect(64).order(order);
        for (int i = 0; i < allocation.capacity(); i++) {
            allocation.put(i, (byte) (i * 13 + 1));
        }
        switch (format) {
            case Byte:
            case UnsignedByte:
            case Half:
                return allocation;
            case Short:
            case UnsignedShort:
                return allocation.asShortBuffer();
            case Int:
            case UnsignedInt:
                return allocation.asIntBuffer();
            case Float:
                FloatBuffer floats = allocation.asFloatBuffer();
                floats.put(0, Float.intBitsToFloat(0x7FC00042));
                floats.put(1, -0.0f);
                return floats;
            case Double:
                DoubleBuffer doubles = allocation.asDoubleBuffer();
                doubles.put(0, Double.longBitsToDouble(0x7FF8000000000042L));
                doubles.put(1, -0.0);
                return doubles;
            default:
                throw new AssertionError(format);
        }
    }

    static byte[] bytes(Buffer data, ByteOrder order) {
        Buffer view = duplicate(data);
        view.position(0);
        int width = data instanceof ByteBuffer ? 1 : data instanceof ShortBuffer ? 2
                : data instanceof DoubleBuffer ? 8 : 4;
        ByteBuffer result = ByteBuffer.allocate(data.limit() * width).order(order);
        if (view instanceof ByteBuffer) {
            result.put((ByteBuffer) view);
        } else if (view instanceof ShortBuffer) {
            result.asShortBuffer().put((ShortBuffer) view);
        } else if (view instanceof IntBuffer) {
            result.asIntBuffer().put((IntBuffer) view);
        } else if (view instanceof FloatBuffer) {
            result.asFloatBuffer().put((FloatBuffer) view);
        } else {
            result.asDoubleBuffer().put((DoubleBuffer) view);
        }
        return result.array();
    }

    private static Buffer duplicate(Buffer data) {
        if (data instanceof ByteBuffer) {
            return ((ByteBuffer) data).duplicate();
        }
        if (data instanceof ShortBuffer) {
            return ((ShortBuffer) data).duplicate();
        }
        if (data instanceof IntBuffer) {
            return ((IntBuffer) data).duplicate();
        }
        if (data instanceof FloatBuffer) {
            return ((FloatBuffer) data).duplicate();
        }
        return ((DoubleBuffer) data).duplicate();
    }

    static void change(Buffer data) {
        if (data instanceof ByteBuffer) {
            ((ByteBuffer) data).put(0, (byte) 0);
        } else if (data instanceof ShortBuffer) {
            ((ShortBuffer) data).put(0, (short) 0);
        } else if (data instanceof IntBuffer) {
            ((IntBuffer) data).put(0, 0);
        } else if (data instanceof FloatBuffer) {
            ((FloatBuffer) data).put(0, 0);
        } else {
            ((DoubleBuffer) data).put(0, 0);
        }
    }
}
