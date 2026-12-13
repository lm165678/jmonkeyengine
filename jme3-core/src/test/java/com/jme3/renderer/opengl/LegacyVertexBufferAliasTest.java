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

import com.jme3.renderer.rgi.RGIResource;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.VertexBuffer.Format;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.VertexBuffer.Usage;
import com.jme3.shader.bufferobject.BufferObject;
import java.nio.Buffer;
import java.nio.FloatBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LegacyVertexBufferAliasTest {
    @Test
    void capturesLayoutWithoutReadingCpuDataNativeIdRevisionOrElementCount() {
        Source source = new Source(Type.Position, Format.Float, 3);
        source.setOffset(16);
        source.setStride(32);
        source.setNormalized(true);
        source.setInstanceSpan(2);
        source.setName("shared-position");
        source.setId(91);
        source.clearUpdateNeeded();
        Storage storage = new Storage();
        LegacyVertexBufferAlias<Storage> alias = LegacyVertexBufferAlias.capture(source, storage, 92);
        assertSame(storage, alias.storage());
        assertEquals(92, alias.byteCapacity());
        assertTrue(alias.matches(source, storage, 92));
        assertEquals(91, source.rawId());
        assertFalse(source.isUpdateNeeded());
        assertEquals(16, source.getOffset());
        assertEquals(32, source.getStride());
        VertexBuffer execution = alias.createExecutionView();
        assertEquals(-1, execution.getId());
        assertEquals(Type.Position, execution.getBufferType());
        assertEquals(Format.Float, execution.getFormat());
        assertEquals(Usage.Stream, execution.getUsage());
        assertEquals(3, execution.getNumComponents());
        assertEquals(16, execution.getOffset());
        assertEquals(32, execution.getStride());
        assertEquals(2, execution.getInstanceSpan());
        assertEquals("shared-position", execution.getName());
        assertTrue(execution.isNormalized());
        assertNull(execution.getData());
        assertFalse(execution.isUpdateNeeded());
        assertEquals(0, execution.getNumElements(), "No CPU placeholder may invent an indirect instance count");
        assertTrue(LegacyVertexBufferAlias.isExecutionView(execution));
        assertFalse(LegacyVertexBufferAlias.isExecutionView(source));
    }

    @Test
    void cpuPayloadReplacementDirtyFlagAndNativeRecreationDoNotChangeAliasIdentity() {
        Source source = new Source(Type.TexCoord, Format.Float, 2);
        Storage storage = new Storage();
        LegacyVertexBufferAlias<Storage> alias = LegacyVertexBufferAlias.capture(source, storage, 16);
        source.replaceCpuPayload(FloatBuffer.wrap(new float[]{9, 8, 7, 6, 5, 4}));
        source.setUpdateNeeded();
        source.setId(31);
        assertTrue(alias.matches(source, storage, 16));
        source.resetObject();
        source.clearUpdateNeeded();
        source.replaceCpuPayload(null);
        assertTrue(alias.matches(source, storage, 16));
        assertNull(alias.createExecutionView().getData());
    }

    @Test
    void sourceAndCanonicalStorageRequireIdentityRatherThanEquals() {
        Source source = new Source(Type.Position, Format.Float, 3);
        Storage first = new Storage();
        Storage second = new Storage();
        assertEquals(first, second, "Fixture intentionally has value-equal resource tokens");
        LegacyVertexBufferAlias<Storage> alias = LegacyVertexBufferAlias.capture(source, first, 24);
        assertFalse(alias.matches(new Source(Type.Position, Format.Float, 3), first, 24));
        assertFalse(alias.matches(source, second, 24));
        assertFalse(alias.matches(source, first, 25));
        assertFalse(alias.matches(null, first, 24));
        assertFalse(alias.matches(source, null, 24));
        assertTrue(alias.matches(source, first, 24));
    }

    @Test
    void allFrozenLayoutFieldsInvalidateMatchesWithoutMutatingPriorView() {
        Source source = new Source(Type.Position, Format.Float, 3);
        Storage storage = new Storage();
        LegacyVertexBufferAlias<Storage> alias = LegacyVertexBufferAlias.capture(source, storage, 128);
        source.setOffset(4);
        assertFalse(alias.matches(source, storage, 128));
        source.setOffset(0);
        source.setStride(16);
        assertFalse(alias.matches(source, storage, 128));
        source.setStride(0);
        source.setInstanceSpan(1);
        assertFalse(alias.matches(source, storage, 128));
        source.setInstanceSpan(0);
        source.setNormalized(true);
        assertFalse(alias.matches(source, storage, 128));
        source.setNormalized(false);
        String originalName = source.getName();
        source.setName("renamed");
        assertTrue(alias.matches(source, storage, 128));
        assertEquals(originalName, alias.createExecutionView().getName());
        source.setName(null);
        source.setUsage(Usage.Dynamic);
        assertFalse(alias.matches(source, storage, 128));
        source.setUsage(Usage.Stream);
        source.changeType(Type.Normal);
        assertFalse(alias.matches(source, storage, 128));
        source.changeType(Type.Position);
        source.changeFormat(Format.Int);
        assertFalse(alias.matches(source, storage, 128));
        source.changeFormat(Format.Float);
        source.changeComponents(2);
        assertFalse(alias.matches(source, storage, 128));
        source.changeComponents(3);
        assertTrue(alias.matches(source, storage, 128));
        VertexBuffer frozen = alias.createExecutionView();
        assertEquals(0, frozen.getOffset());
        assertEquals(0, frozen.getStride());
        assertEquals(0, frozen.getInstanceSpan());
        assertFalse(frozen.isNormalized());
        assertEquals(source.getName(), frozen.getName());
        assertEquals(Usage.Stream, frozen.getUsage());
        assertEquals(3, frozen.getNumComponents());
    }

    @Test
    void packedCapacityAndExplicitElementRangesUseExactLastFetchedByte() {
        LegacyVertexBufferAlias<Storage> alias = LegacyVertexBufferAlias.capture(
                new Source(Type.Position, Format.Float, 3), new Storage(), 36);
        alias.validateElementRange(0, 3);
        alias.validateElementRange(2, 1);
        alias.validateElementRange(Long.MAX_VALUE, 0);
        assertThrows(IllegalArgumentException.class, () -> alias.validateElementRange(0, 4));
        assertThrows(IllegalArgumentException.class, () -> alias.validateElementRange(3, 1));
        assertThrows(IllegalArgumentException.class, () -> alias.validateElementRange(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> alias.validateElementRange(0, -1));
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexBufferAlias.capture(
                new Source(Type.Position, Format.Float, 3), new Storage(), 11));
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexBufferAlias.capture(
                new Source(Type.Position, Format.Float, 3), new Storage(), 0));
    }

    @Test
    void stridedCapacityIncludesOffsetAndLastElementWithoutDemandingTrailingPadding() {
        Source source = new Source(Type.Position, Format.Float, 3);
        source.setOffset(16);
        source.setStride(32);
        LegacyVertexBufferAlias<Storage> alias = LegacyVertexBufferAlias.capture(source, new Storage(), 92);
        alias.validateElementRange(0, 3);
        alias.validateElementRange(2, 1);
        assertThrows(IllegalArgumentException.class, () -> alias.validateElementRange(0, 4));
        LegacyVertexBufferAlias<Storage> shorter = LegacyVertexBufferAlias.capture(source, new Storage(), 91);
        assertThrows(IllegalArgumentException.class, () -> shorter.validateElementRange(0, 3));
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexBufferAlias.capture(source, new Storage(), 27));
    }

    @Test
    void elementAddressArithmeticRejectsOverflowEvenWithMaximumStorageCapacity() {
        Source source = new Source(Type.Position, Format.Float, 3);
        source.setStride(Integer.MAX_VALUE - 3);
        LegacyVertexBufferAlias<Storage> alias = LegacyVertexBufferAlias.capture(source, new Storage(), Long.MAX_VALUE);
        alias.validateElementRange(0, 1);
        assertThrows(IllegalArgumentException.class, () -> alias.validateElementRange(Long.MAX_VALUE, 1));
        assertThrows(IllegalArgumentException.class, () -> alias.validateElementRange(Long.MAX_VALUE, 2));
        assertThrows(IllegalArgumentException.class, () -> alias.validateElementRange(0, Long.MAX_VALUE));
    }

    @Test
    void instanceMatricesPreservePackedFloatColumnsForCurrentAndPreviousTransforms() {
        for (Type type : new Type[]{Type.InstanceData, Type.PreviousInstanceData}) {
            for (int components : new int[]{8, 12, 16}) {
                Source source = new Source(type, Format.Float, components);
                source.setInstanceSpan(1);
                source.setName("matrix");
                Storage storage = new Storage();
                LegacyVertexBufferAlias<Storage> alias = LegacyVertexBufferAlias.capture(
                        source, storage, components * 4L * 10);
                alias.validateElementRange(0, 10);
                assertThrows(IllegalArgumentException.class, () -> alias.validateElementRange(0, 11));
                VertexBuffer view = alias.createExecutionView();
                assertEquals(components, view.getNumComponents());
                assertEquals(1, view.getInstanceSpan());
                assertTrue(view.isInstanced());
                assertEquals(0, view.getNumElements());
                assertEquals(0, view.getBaseInstanceCount());
                source.setStride(components * 4);
                LegacyVertexBufferAlias.capture(source, storage, components * 4L).validateElementRange(0, 1);
            }
        }
    }

    @Test
    void rejectsMatrixLayoutsThatLegacyDriverWouldSilentlyIgnore() {
        Source matrix = new Source(Type.InstanceData, Format.Float, 16);
        matrix.setOffset(16);
        assertInvalid(matrix);
        matrix.setOffset(0);
        matrix.setStride(80);
        assertInvalid(matrix);
        matrix.setStride(0);
        matrix.changeFormat(Format.Short);
        assertInvalid(matrix);
        matrix.changeFormat(Format.Float);
        matrix.changeComponents(5);
        assertInvalid(matrix);
        matrix.changeComponents(20);
        assertInvalid(matrix);
        matrix.changeComponents(16);
        matrix.changeType(Type.Position);
        assertInvalid(matrix);
    }

    @Test
    void supportsNormalizedIntegerAndHalfAttributesWithoutTypedCpuStorage() {
        for (Format format : Format.values()) {
            Source source = new Source(Type.Color, format, 4);
            source.setNormalized(true);
            source.setStride(4 * format.getComponentSize() * 2);
            source.setOffset(format.getComponentSize());
            source.replaceCpuPayload(null);
            long capacity = source.getOffset() + source.getStride() + 4L * format.getComponentSize();
            LegacyVertexBufferAlias<Storage> alias = LegacyVertexBufferAlias.capture(source, new Storage(), capacity);
            alias.validateElementRange(0, 2);
            VertexBuffer view = alias.createExecutionView();
            assertEquals(format, view.getFormat());
            assertTrue(view.isNormalized());
            assertNull(view.getData());
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void rejectsNonAttributeCpuOnlyUnalignedAndIncompleteLayouts() {
        for (Type type : new Type[]{Type.Index, Type.InterleavedData, Type.Reserved0}) {
            assertInvalid(new Source(type, Format.Float, 3));
        }
        Source source = new Source(Type.Position, Format.Float, 3);
        source.setUsage(Usage.CpuOnly);
        assertInvalid(source);
        source.setUsage(Usage.Stream);
        source.setOffset(-1);
        assertInvalid(source);
        source.setOffset(1);
        assertInvalid(source);
        source.setOffset(0);
        source.setStride(-1);
        assertInvalid(source);
        source.setStride(13);
        assertInvalid(source);
        source.setStride(8);
        assertInvalid(source);
        source.setStride(0);
        source.setInstanceSpan(-1);
        assertInvalid(source);
        source.setInstanceSpan(0);
        source.changeComponents(0);
        assertInvalid(source);
        source.changeComponents(3);
        source.changeFormat(null);
        assertInvalid(source);
        source.changeFormat(Format.Float);
        source.setUsage(null);
        assertInvalid(source);
        source.setUsage(Usage.Stream);
        source.changeType(null);
        assertInvalid(source);
    }

    @Test
    void rejectsMissingStorageSourceAndNegativeCapacity() {
        Source source = new Source(Type.Position, Format.Float, 3);
        assertThrows(NullPointerException.class, () -> LegacyVertexBufferAlias.capture(null, new Storage(), 12));
        assertThrows(NullPointerException.class, () -> LegacyVertexBufferAlias.capture(source, null, 12));
        assertThrows(IllegalArgumentException.class, () -> LegacyVertexBufferAlias.capture(source, new Storage(), -1));
    }

    @Test
    void executionLayoutIsIndependentImmutableAndCannotBecomeAnOwningCpuBuffer() {
        Source source = new Source(Type.InstanceData, Format.Float, 16);
        source.setInstanceSpan(1);
        LegacyVertexBufferAlias<Storage> alias = LegacyVertexBufferAlias.capture(source, new Storage(), 64);
        VertexBuffer first = alias.createExecutionView();
        VertexBuffer second = alias.createExecutionView();
        assertNotSame(first, second);
        first.setId(9);
        assertEquals(-1, second.getId());
        assertThrows(UnsupportedOperationException.class, () -> first.setupData(Usage.Stream, 4, Format.Float, FloatBuffer.allocate(4)));
        assertThrows(UnsupportedOperationException.class, () -> first.updateData(FloatBuffer.allocate(16)));
        assertThrows(UnsupportedOperationException.class, first::setUpdateNeeded);
        assertThrows(UnsupportedOperationException.class, () -> first.setOffset(16));
        assertThrows(UnsupportedOperationException.class, () -> first.setStride(128));
        assertThrows(UnsupportedOperationException.class, () -> first.setNormalized(true));
        assertThrows(UnsupportedOperationException.class, () -> first.setInstanced(false));
        assertThrows(UnsupportedOperationException.class, () -> first.setInstanceSpan(2));
        assertThrows(UnsupportedOperationException.class, () -> first.setUsage(Usage.Dynamic));
        assertThrows(UnsupportedOperationException.class, () -> first.setName("changed"));
        assertNull(first.getData());
        assertEquals(16, first.getNumComponents());
        assertFalse(first.isUpdateNeeded());
    }

    @Test
    void executionViewRejectsIndependentDisposalClonesAndNativeRegistration() {
        VertexBuffer view = LegacyVertexBufferAlias.capture(
                new Source(Type.Position, Format.Float, 3), new Storage(), 12).createExecutionView();
        view.setId(17);
        assertThrows(UnsupportedOperationException.class, view::dispose);
        assertThrows(UnsupportedOperationException.class, () -> view.deleteObject(null));
        assertThrows(UnsupportedOperationException.class, view::createDestructableClone);
        assertThrows(UnsupportedOperationException.class, view::clone);
        assertThrows(UnsupportedOperationException.class, () -> view.clone(Type.Normal));
        assertEquals(17, view.getId());
    }

    @Test
    void existingDriverShareOperationAttachesAndReattachesWithoutNativeCallsOrCpuReads() {
        Source source = new Source(Type.InstanceData, Format.Float, 16);
        source.setInstanceSpan(1);
        VertexBuffer view = LegacyVertexBufferAlias.capture(source, new Storage(), 128).createExecutionView();
        OpenGLDrv driver = new OpenGLDrv(null, null, null);
        BufferObject storage = new BufferObject();
        storage.setId(41);
        driver.RGIShareVertexBufferStorage(view, storage);
        assertEquals(41, view.getId());
        assertFalse(view.isUpdateNeeded());
        storage.resetObject();
        storage.setId(42);
        driver.RGIShareVertexBufferStorage(view, storage);
        assertEquals(42, view.getId());
        assertFalse(view.isUpdateNeeded());
        assertNull(view.getData());
        assertEquals(-1, source.rawId());
        assertTrue(source.isUpdateNeeded());
        view.resetObject();
        assertEquals(-1, view.getId());
        assertFalse(view.isUpdateNeeded());
    }

    private static void assertInvalid(Source source) {
        assertThrows(IllegalArgumentException.class,
                () -> LegacyVertexBufferAlias.capture(source, new Storage(), 4096));
    }

    private static final class Storage implements RGIResource {
        @Override
        public boolean equals(Object other) {
            return other instanceof Storage;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    /** Throws if alias capture/matching accidentally observes CPU or native ownership. */
    private static final class Source extends VertexBuffer {
        Source(Type type, Format format, int components) {
            super(type);
            this.format = format;
            this.components = components;
            this.usage = Usage.Stream;
            data = FloatBuffer.allocate(16);
        }

        void replaceCpuPayload(Buffer replacement) {
            data = replacement;
        }

        int rawId() {
            return id;
        }

        void changeType(Type type) {
            bufType = type;
        }

        void changeFormat(Format format) {
            this.format = format;
        }

        void changeComponents(int components) {
            this.components = components;
        }

        @Override
        public Buffer getData() {
            throw new AssertionError("A GPU alias must not read its stale CPU buffer");
        }

        @Override
        public int getId() {
            throw new AssertionError("A GPU alias must not read the producer's native ID");
        }

        @Override
        public long getDataRevision() {
            throw new AssertionError("A GPU alias does not identify storage by CPU revision");
        }

        @Override
        public int getNumElements() {
            throw new AssertionError("A CPU placeholder is not the GPU indirect element count");
        }
    }
}
