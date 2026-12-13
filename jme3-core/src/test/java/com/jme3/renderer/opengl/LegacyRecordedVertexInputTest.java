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

import com.jme3.scene.VertexBuffer;
import com.jme3.scene.VertexBuffer.Format;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.VertexBuffer.Usage;
import com.jme3.shader.bufferobject.BufferObject;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LegacyRecordedVertexInputTest {
    @Test
    void mixedInputNeverReadsAliasCpuPlaceholderOrNativeId() {
        VertexBuffer position = position();
        VertexBuffer indices = indices();
        AliasSource transform = new AliasSource(Type.InstanceData, 16, 1);
        LegacyBufferStorage storage = storage(128);
        Resolver aliases = new Resolver();
        aliases.put(transform, storage);
        LegacyRecordedVertexInput input = capture(new VertexBuffer[]{position}, null,
                new VertexBuffer[]{transform}, indices, aliases, 42);
        assertEquals(42, input.byteSize());
        assertTrue(input.hasIndices());
        assertArrayEquals(new LegacyBufferStorage[]{storage}, input.aliasStorages());
        assertTrue(input.matches(new VertexBuffer[]{position}, null,
                new VertexBuffer[]{transform}, indices, aliases));
        FakeBuffer device = device(128, 79);
        OpenGLDrv driver = driver();
        Allocator allocator = new Allocator();
        LegacyRecordedVertexInput.ExecutionInput execution = input.createExecutionInput(key -> device, driver, allocator);
        assertEquals(2, execution.ownedBuffers().length);
        assertEquals(16, execution.instances[0].getNumComponents());
        assertEquals(79, execution.instances[0].getId());
        assertNull(execution.instances[0].getData());
        assertFalse(execution.instances[0].isUpdateNeeded());
        assertTrue(LegacyVertexBufferAlias.isExecutionView(execution.instances[0]));
        assertEquals(2, allocator.allocations.size());
        execution.releaseCpuData();
        assertEquals(2, allocator.released.size());
        assertEquals(79, device.getId());
    }

    @Test
    void attributeAndInstanceSlotsPreserveOrderAndDeduplicateAliasViews() {
        VertexBuffer position = position();
        AliasSource color = new AliasSource(Type.Color, 4, 0);
        AliasSource transform = new AliasSource(Type.InstanceData, 16, 1);
        LegacyBufferStorage storage = storage(128);
        Resolver aliases = new Resolver();
        aliases.put(color, storage);
        aliases.put(transform, storage);
        LegacyRecordedVertexInput input = capture(new VertexBuffer[]{color, position, transform, color},
                null, new VertexBuffer[]{transform, color}, null, aliases, 36);
        AtomicInteger resolves = new AtomicInteger();
        OpenGLDrv driver = driver();
        LegacyRecordedVertexInput.ExecutionInput execution = input.createExecutionInput(key -> {
            resolves.incrementAndGet();
            return device(128, 47);
        }, driver, new Allocator());
        assertEquals(1, resolves.get());
        assertEquals(1, input.aliasStorages().length);
        assertSame(execution.attributes[0], execution.attributes[3]);
        assertSame(execution.attributes[0], execution.instances[1]);
        assertSame(execution.attributes[2], execution.instances[0]);
        assertEquals(Type.Position, execution.attributes[1].getBufferType());
        assertEquals(1, execution.ownedBuffers().length);
        execution.releaseCpuData();
    }

    @Test
    void ordinaryInputsKeepStaticMatchingAndDeduplicateCpuBuffersAcrossSlots() {
        VertexBuffer position = position();
        VertexBuffer ignored = new VertexBuffer(Type.TexCoord);
        ignored.setupData(Usage.CpuOnly, 2, Format.Float, FloatBuffer.allocate(4));
        VertexBuffer[] attributes = {position, ignored, position};
        LegacyRecordedVertexInput input = capture(attributes, null,
                new VertexBuffer[]{position}, null, source -> null, 36);
        assertEquals(36, input.byteSize());
        assertEquals(0, input.aliasStorages().length);
        assertTrue(input.matches(attributes.clone(), null, new VertexBuffer[]{position}, null, source -> null));
        LegacyRecordedVertexInput.ExecutionInput execution = input.createExecutionInput(
                key -> { throw new AssertionError("Ordinary input must not resolve GPU storage"); },
                driver(), new Allocator());
        assertEquals(2, execution.attributes.length);
        assertSame(execution.attributes[0], execution.attributes[1]);
        assertSame(execution.attributes[0], execution.instances[0]);
        assertEquals(1, execution.ownedBuffers().length);
        execution.releaseCpuData();
    }

    @Test
    void aliasesWithObsoleteCpuPayloadDoNotConsumeCpuCopyBudget() {
        AliasSource transform = new AliasSource(Type.InstanceData, 16, 1);
        Resolver aliases = new Resolver();
        aliases.put(transform, storage(64));
        LegacyRecordedVertexInput input = capture(new VertexBuffer[]{transform}, null,
                null, null, aliases, 0);
        assertEquals(0, input.byteSize());
        transform.replacePlaceholder(FloatBuffer.allocate(10_000));
        assertTrue(input.matches(new VertexBuffer[]{transform}, null, null, null, aliases));
        assertEquals(0, input.byteSize());
    }

    @Test
    void sameSourcesSurvivesCpuRevisionButMatchesDoesNot() {
        VertexBuffer position = position();
        LegacyRecordedVertexInput input = capture(new VertexBuffer[]{position}, null, null, null,
                source -> null, 36);
        position.updateData(FloatBuffer.wrap(new float[]{9, 8, 7, 6, 5, 4, 3, 2, 1}));
        assertTrue(input.sameSources(new VertexBuffer[]{position}, null, null, null));
        assertFalse(input.matches(new VertexBuffer[]{position}, null, null, null, source -> null));
        LegacyRecordedVertexInput.ExecutionInput execution = input.createExecutionInput(
                key -> null, driver(), new Allocator());
        assertEquals(0f, ((FloatBuffer) execution.attributes[0].getData()).get(0));
        execution.releaseCpuData();
    }

    @Test
    void sameSourcesIsIndependentOfLayoutAndStorageVersion() {
        AliasSource source = new AliasSource(Type.InstanceData, 16, 1);
        Resolver aliases = new Resolver();
        aliases.put(source, storage(128));
        LegacyRecordedVertexInput input = capture(new VertexBuffer[]{source}, null, null, null, aliases, 0);
        source.setInstanceSpan(2);
        aliases.put(source, aliases.apply(source).storage());
        assertTrue(input.sameSources(new VertexBuffer[]{source}, null, null, null));
        assertFalse(input.matches(new VertexBuffer[]{source}, null, null, null, aliases));
        source.setInstanceSpan(1);
        aliases.put(source, storage(128));
        assertTrue(input.sameSources(new VertexBuffer[]{source}, null, null, null));
        assertFalse(input.matches(new VertexBuffer[]{source}, null, null, null, aliases));
    }

    @Test
    void sameSourcesRejectsDifferentArrayStructureOrderAndExplicitInputSlots() {
        VertexBuffer position = position();
        VertexBuffer index = indices();
        VertexBuffer second = position();
        LegacyRecordedVertexInput input = capture(new VertexBuffer[]{position, second},
                null, new VertexBuffer[0], index, source -> null, 78);
        assertTrue(input.sameSources(new VertexBuffer[]{position, second}, null, new VertexBuffer[0], index));
        assertFalse(input.sameSources(new VertexBuffer[]{second, position}, null, new VertexBuffer[0], index));
        assertFalse(input.sameSources(new VertexBuffer[]{position}, null, new VertexBuffer[0], index));
        assertFalse(input.sameSources(new VertexBuffer[]{position, second}, null, null, index));
        assertFalse(input.sameSources(new VertexBuffer[]{position, second}, null, new VertexBuffer[0], indices()));
        assertFalse(input.sameSources(new VertexBuffer[]{position, null}, null, new VertexBuffer[0], index));
    }

    @Test
    void changingBetweenCpuAndAliasStorageInvalidatesTheVersion() {
        VertexBuffer position = position();
        Resolver aliases = new Resolver();
        LegacyRecordedVertexInput cpu = capture(new VertexBuffer[]{position}, null, null, null, aliases, 36);
        aliases.put(position, storage(36));
        assertFalse(cpu.matches(new VertexBuffer[]{position}, null, null, null, aliases));
        LegacyRecordedVertexInput gpu = capture(new VertexBuffer[]{position}, null, null, null, aliases, 0);
        aliases.values.clear();
        assertFalse(gpu.matches(new VertexBuffer[]{position}, null, null, null, aliases));
    }

    @Test
    void aliasInInterleavedAttributeCannotSilentlyUseDifferentBacking() {
        AliasSource alias = new AliasSource(Type.TexCoord, 2, 0);
        alias.setStride(16);
        Resolver aliases = new Resolver();
        aliases.put(alias, storage(64));
        VertexBuffer backing = backing();
        assertThrows(IllegalArgumentException.class, () -> capture(new VertexBuffer[]{alias}, backing,
                null, null, aliases, 64));
        LegacyRecordedVertexInput instances = capture(new VertexBuffer[]{}, backing,
                new VertexBuffer[]{alias}, null, aliases, 48);
        LegacyRecordedVertexInput.ExecutionInput execution = instances.createExecutionInput(
                key -> device(64, 21), driver(), new Allocator());
        assertEquals(16, execution.instances[0].getStride());
        assertEquals(1, execution.ownedBuffers().length);
        execution.releaseCpuData();
    }

    @Test
    void cpuInterleavedLayoutAndAliasInstanceKeepSeparateOwnership() {
        VertexBuffer backing = backing();
        VertexBuffer position = position();
        position.setStride(16);
        position.setOffset(4);
        AliasSource instance = new AliasSource(Type.InstanceData, 16, 1);
        Resolver aliases = new Resolver();
        aliases.put(instance, storage(64));
        LegacyRecordedVertexInput input = capture(new VertexBuffer[]{position, backing}, backing,
                new VertexBuffer[]{instance}, null, aliases, 48);
        assertEquals(48, input.byteSize());
        LegacyRecordedVertexInput.ExecutionInput execution = input.createExecutionInput(
                key -> device(64, 22), driver(), new Allocator());
        assertEquals(1, execution.attributes.length);
        assertNull(execution.attributes[0].getData());
        assertEquals(4, execution.attributes[0].getOffset());
        assertEquals(16, execution.attributes[0].getStride());
        assertEquals(2, execution.ownedBuffers().length);
        execution.releaseCpuData();
    }

    @Test
    void invalidAliasIdentityAndIndexBackingAliasesAreRejectedBeforeCpuCopies() {
        AliasSource source = new AliasSource(Type.Color, 4, 0);
        LegacyBufferStorage storage = storage(64);
        LegacyVertexBufferAlias<LegacyBufferStorage> alias = LegacyVertexBufferAlias.capture(source, storage, 64);
        VertexBuffer other = position();
        assertThrows(IllegalArgumentException.class, () -> capture(new VertexBuffer[]{other},
                null, null, null, ignored -> alias, 128));
        VertexBuffer indices = indices();
        assertThrows(IllegalArgumentException.class, () -> capture(new VertexBuffer[0], null,
                null, indices, ignored -> alias, 128));
        VertexBuffer backing = backing();
        assertThrows(IllegalArgumentException.class, () -> capture(new VertexBuffer[0], backing,
                null, null, ignored -> alias, 128));
        LegacyVertexBufferAlias<LegacyBufferStorage> wrongCapacity =
                LegacyVertexBufferAlias.capture(source, storage, 32);
        assertThrows(IllegalArgumentException.class, () -> capture(new VertexBuffer[]{source},
                null, null, null, ignored -> wrongCapacity, 0));
    }

    @Test
    void budgetsAndSlotCountsAreCheckedWithoutCopyingAliasPlaceholders() {
        VertexBuffer position = position();
        assertThrows(IllegalArgumentException.class, () -> capture(new VertexBuffer[]{position},
                null, null, null, ignored -> null, 35));
        AliasSource alias = new AliasSource(Type.Color, 4, 0);
        Resolver aliases = new Resolver();
        aliases.put(alias, storage(16));
        VertexBuffer[] excessive = new VertexBuffer[257];
        java.util.Arrays.fill(excessive, alias);
        assertThrows(IllegalArgumentException.class, () -> capture(excessive, null, null, null, aliases, 0));
        assertThrows(IllegalArgumentException.class, () -> capture(new VertexBuffer[]{alias},
                null, null, null, aliases, -1));
    }

    @Test
    void knownDirectInstanceRangesUseDivisorAndBaseInstanceWithoutGuessingCounts() {
        AliasSource instance = new AliasSource(Type.InstanceData, 16, 2);
        Resolver aliases = new Resolver();
        aliases.put(instance, storage(4 * 64));
        LegacyRecordedVertexInput input = capture(new VertexBuffer[]{instance},
                null, null, indices(), aliases, 6);
        input.validateDirectDraw(0, 3, 4, 2, true, 3);
        assertThrows(IllegalArgumentException.class,
                () -> input.validateDirectDraw(0, 3, 5, 2, true, 3));
        input.validateDirectDraw(0, 0, Integer.MAX_VALUE, Integer.MAX_VALUE, true, 3);
        input.validateDirectDraw(0, 3, 0, Integer.MAX_VALUE, true, 3);
        assertThrows(IllegalArgumentException.class,
                () -> input.validateDirectDraw(0, 3, -1, 0, true, 3));
    }

    @Test
    void knownNonIndexedAliasRangesRespectOffsetStrideAndFullElementWidth() {
        AliasSource source = new AliasSource(Type.Position, 3, 0);
        source.setOffset(4);
        source.setStride(16);
        Resolver aliases = new Resolver();
        aliases.put(source, storage(48));
        LegacyRecordedVertexInput input = capture(new VertexBuffer[]{source}, null,
                null, null, aliases, 0);
        input.validateDirectDraw(1, 2, 1, 0, false, 0);
        assertThrows(IllegalArgumentException.class,
                () -> input.validateDirectDraw(1, 3, 1, 0, false, 0));
        assertThrows(IllegalArgumentException.class,
                () -> input.validateDirectDraw(0, 3, 1, 0, true, 3));
    }

    @Test
    void executionRejectsMissingDirtyOrWrongCapacityStorageAndRollsBackCpuMemory() {
        AliasSource instance = new AliasSource(Type.InstanceData, 16, 1);
        Resolver aliases = new Resolver();
        aliases.put(instance, storage(64));
        LegacyRecordedVertexInput input = capture(new VertexBuffer[]{position()}, null,
                new VertexBuffer[]{instance}, null, aliases, 36);
        FakeBuffer missingNative = new FakeBuffer(64);
        FakeBuffer dirty = device(64, 9);
        dirty.setUpdateNeeded();
        FakeBuffer shortStorage = device(32, 9);
        for (BufferObject invalid : new BufferObject[]{missingNative, dirty, shortStorage}) {
            Allocator allocator = new Allocator();
            assertThrows(IllegalStateException.class, () -> input.createExecutionInput(
                    key -> invalid, driver(), allocator));
            assertEquals(1, allocator.allocations.size());
            assertEquals(allocator.allocations, allocator.released);
        }
        Allocator allocator = new Allocator();
        assertThrows(NullPointerException.class, () -> input.createExecutionInput(key -> null, driver(), allocator));
        assertEquals(allocator.allocations, allocator.released);
    }

    @Test
    void failedAliasAttachDoesNotDeleteSharedNativeOrLeakEarlierCpuBuffers() {
        AliasSource first = new AliasSource(Type.Color, 4, 0);
        AliasSource second = new AliasSource(Type.InstanceData, 16, 1);
        Resolver aliases = new Resolver();
        LegacyBufferStorage storage = storage(128);
        aliases.put(first, storage);
        aliases.put(second, storage);
        LegacyRecordedVertexInput input = capture(new VertexBuffer[]{position(), first},
                null, new VertexBuffer[]{second}, indices(), aliases, 42);
        OpenGLDrv driver = driver();
        IllegalStateException failure = new IllegalStateException("Injected alias attachment failure");
        FakeBuffer device = new FakeBuffer(128) {
            private int reads;

            @Override
            public int getId() {
                if (++reads == 4) {
                    throw failure;
                }
                return super.getId();
            }
        };
        device.setId(100);
        device.clearUpdateNeeded();
        Allocator allocator = new Allocator();
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> input.createExecutionInput(key -> device, driver, allocator)));
        assertEquals(2, allocator.released.size());
        assertEquals(allocator.allocations, allocator.released);
        assertEquals(100, device.getId());
    }

    @Test
    void nativeCpuOwnershipMustRetireBeforeDataAndBorrowedViewsAreNeverOwned() {
        AliasSource alias = new AliasSource(Type.InstanceData, 16, 1);
        Resolver aliases = new Resolver();
        aliases.put(alias, storage(64));
        LegacyRecordedVertexInput input = capture(new VertexBuffer[]{position()}, null,
                new VertexBuffer[]{alias}, null, aliases, 36);
        Allocator allocator = new Allocator();
        LegacyRecordedVertexInput.ExecutionInput execution = input.createExecutionInput(
                key -> device(64, 30), driver(), allocator);
        VertexBuffer owned = execution.ownedBuffers()[0];
        owned.setId(31);
        assertThrows(IllegalStateException.class, execution::releaseCpuData);
        assertTrue(allocator.released.isEmpty());
        owned.resetObject();
        execution.releaseCpuData();
        execution.releaseCpuData();
        assertEquals(1, allocator.released.size());
        assertEquals(30, execution.instances[0].getId());
    }

    @Test
    void sourceArrayMutationDoesNotAlterFrozenOrderingAndExecutionIsIndependent() {
        VertexBuffer first = position();
        VertexBuffer second = position();
        second.updateData(FloatBuffer.wrap(new float[]{4, 4, 4, 4, 4, 4, 4, 4, 4}));
        VertexBuffer[] attrs = {first, second};
        LegacyRecordedVertexInput input = capture(attrs, null, null, null, source -> null, 72);
        attrs[0] = second;
        LegacyRecordedVertexInput.ExecutionInput one = input.createExecutionInput(key -> null, driver(), new Allocator());
        LegacyRecordedVertexInput.ExecutionInput two = input.createExecutionInput(key -> null, driver(), new Allocator());
        assertEquals(0f, ((FloatBuffer) one.attributes[0].getData()).get(0));
        assertEquals(4f, ((FloatBuffer) one.attributes[1].getData()).get(0));
        assertNotSame(one.attributes[0], two.attributes[0]);
        ((FloatBuffer) one.attributes[0].getData()).put(0, 99f);
        assertEquals(0f, ((FloatBuffer) two.attributes[0].getData()).get(0));
        one.releaseCpuData();
        two.releaseCpuData();
    }

    @Test
    void executionReleaseBelongsToCreatingDeviceThread() throws InterruptedException {
        LegacyRecordedVertexInput input = capture(new VertexBuffer[]{position()}, null, null, null,
                source -> null, 36);
        LegacyRecordedVertexInput.ExecutionInput execution = input.createExecutionInput(key -> null,
                driver(), new Allocator());
        AtomicReference<Throwable> result = new AtomicReference<>();
        Thread other = new Thread(() -> {
            try {
                execution.releaseCpuData();
            } catch (Throwable problem) {
                result.set(problem);
            }
        });
        other.start();
        other.join(5000);
        assertFalse(other.isAlive());
        assertInstanceOf(IllegalStateException.class, result.get());
        execution.releaseCpuData();
    }

    private static LegacyRecordedVertexInput capture(VertexBuffer[] attrs, VertexBuffer backing,
            VertexBuffer[] instances, VertexBuffer indices,
            Function<VertexBuffer, LegacyVertexBufferAlias<LegacyBufferStorage>> aliases, long bytes) {
        return LegacyRecordedVertexInput.capture(attrs, backing, instances, indices, aliases, bytes);
    }

    private static VertexBuffer position() {
        VertexBuffer result = new VertexBuffer(Type.Position);
        result.setupData(Usage.Static, 3, Format.Float,
                FloatBuffer.wrap(new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0}));
        return result;
    }

    private static VertexBuffer indices() {
        VertexBuffer result = new VertexBuffer(Type.Index);
        result.setupData(Usage.Static, 1, Format.UnsignedShort, ShortBuffer.wrap(new short[]{0, 1, 2}));
        return result;
    }

    private static VertexBuffer backing() {
        VertexBuffer result = new VertexBuffer(Type.InterleavedData);
        result.setupData(Usage.Static, 1, Format.UnsignedByte, ByteBuffer.allocate(48));
        return result;
    }

    private static LegacyBufferStorage storage(int bytes) {
        return LegacyBufferStorage.capture(new FakeBuffer(bytes), bytes);
    }

    private static FakeBuffer device(int bytes, int id) {
        FakeBuffer buffer = new FakeBuffer(bytes);
        buffer.setId(id);
        buffer.clearUpdateNeeded();
        return buffer;
    }

    private static class FakeBuffer extends BufferObject {
        FakeBuffer(int bytes) {
            data = ByteBuffer.allocate(bytes);
        }

        @Override
        public ByteBuffer getData() {
            throw new AssertionError("Alias attachment must not read the GPU storage's CPU shadow");
        }
    }

    private static final class Resolver implements Function<VertexBuffer, LegacyVertexBufferAlias<LegacyBufferStorage>> {
        final IdentityHashMap<VertexBuffer, LegacyVertexBufferAlias<LegacyBufferStorage>> values = new IdentityHashMap<>();

        void put(VertexBuffer source, LegacyBufferStorage storage) {
            values.put(source, LegacyVertexBufferAlias.capture(source, storage, storage.byteSize()));
        }

        @Override
        public LegacyVertexBufferAlias<LegacyBufferStorage> apply(VertexBuffer source) {
            return values.get(source);
        }
    }

    private static OpenGLDrv driver() {
        // Sharing only associates the borrowed ID; any accidental native call fails on null GL.
        return new OpenGLDrv(null, null, null);
    }

    private static final class Allocator implements LegacyVertexBufferSnapshot.ExecutionAllocator {
        final List<ByteBuffer> allocations = new ArrayList<>();
        final List<ByteBuffer> released = new ArrayList<>();

        @Override
        public ByteBuffer allocate(int bytes) {
            ByteBuffer allocation = ByteBuffer.allocate(bytes);
            allocations.add(allocation);
            return allocation;
        }

        @Override
        public void release(ByteBuffer allocation) {
            if (released.stream().anyMatch(previous -> previous == allocation)) {
                throw new AssertionError("Double release");
            }
            released.add(allocation);
        }
    }

    private static final class AliasSource extends VertexBuffer {
        AliasSource(Type type, int components, int divisor) {
            super(type);
            this.format = Format.Float;
            this.components = components;
            this.usage = Usage.Stream;
            this.instanceSpan = divisor;
            data = FloatBuffer.allocate(1);
        }

        void replacePlaceholder(Buffer replacement) {
            data = replacement;
        }

        @Override
        public Buffer getData() {
            throw new AssertionError("Alias CPU placeholder read");
        }

        @Override
        public long getDataRevision() {
            throw new AssertionError("Alias CPU revision read");
        }

        @Override
        public int getId() {
            throw new AssertionError("Alias native ID read");
        }

        @Override
        public int getNumElements() {
            throw new AssertionError("Alias instance count guessed from CPU placeholder");
        }
    }
}
