/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.rgi;

import com.jme3.scene.VertexBuffer;
import com.jme3.export.InputCapsule;
import com.jme3.export.JmeImporter;
import com.jme3.util.NativeObject;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RGIResourceDependenciesTest {
    @Test
    void unchangedRecordUsesOneGenerationAndRepeatedDirtyRequestsInvalidate() {
        VertexBuffer source = new VertexBuffer(VertexBuffer.Type.Position);
        try (RGIResourceDependencies dependencies = new RGIResourceDependencies()) {
            dependencies.add(source);
            long first = dependencies.version();
            dependencies.add(source);
            assertTrue(dependencies.isCurrent(first));
            source.clearUpdateNeeded();
            assertTrue(dependencies.isCurrent(first));
            source.setUpdateNeeded();
            assertFalse(dependencies.isCurrent(first));
            long second = dependencies.version();
            source.setUpdateNeeded();
            assertFalse(dependencies.isCurrent(second));
            source.clearUpdateNeeded();
            assertFalse(dependencies.isCurrent(first));
        }
    }

    @Test
    void independentGroupsAndClonesDoNotInvalidateEachOther() {
        VertexBuffer source = new VertexBuffer(VertexBuffer.Type.Position);
        try (RGIResourceDependencies first = new RGIResourceDependencies();
                RGIResourceDependencies second = new RGIResourceDependencies()) {
            first.add(source);
            VertexBuffer clone = source.clone();
            second.add(clone);
            long one = first.version();
            long two = second.version();
            clone.setUpdateNeeded();
            assertTrue(first.isCurrent(one));
            assertFalse(second.isCurrent(two));
            source.dispose();
            assertFalse(first.isCurrent(one));
        }
    }

    @Test
    void unsubscribeAndCloseRejectOldPreparedRecords() {
        VertexBuffer source = new VertexBuffer(VertexBuffer.Type.Position);
        RGIResourceDependencies dependencies = new RGIResourceDependencies();
        dependencies.add(source);
        long old = dependencies.version();
        dependencies.remove(source);
        assertFalse(dependencies.isCurrent(old));
        long detached = dependencies.version();
        source.setUpdateNeeded();
        source.dispose();
        assertTrue(dependencies.isCurrent(detached));
        dependencies.invalidate();
        assertFalse(dependencies.isCurrent(detached));
        long last = dependencies.version();
        dependencies.close();
        dependencies.close();
        assertFalse(dependencies.isCurrent(last));
        assertThrows(IllegalStateException.class, dependencies::version);
        assertThrows(IllegalStateException.class, () -> dependencies.add(source));
    }

    @Test
    void failingObserverCannotHideInvalidationFromPreparedRecords() {
        VertexBuffer source = new VertexBuffer(VertexBuffer.Type.Position);
        IllegalStateException failure = new IllegalStateException("observer");
        Consumer<NativeObject> failing = ignored -> {
            throw failure;
        };
        source.addUpdateListener(failing);
        try (RGIResourceDependencies dependencies = new RGIResourceDependencies()) {
            dependencies.add(source);
            long before = dependencies.version();
            assertSame(failure, assertThrows(IllegalStateException.class, source::setUpdateNeeded));
            assertTrue(source.isUpdateNeeded());
            assertFalse(dependencies.isCurrent(before));
        } finally {
            source.removeUpdateListener(failing);
        }
    }

    @Test
    void callbacksPublishInvalidationButPreparationStaysOnOwnerThread() throws InterruptedException {
        VertexBuffer source = new VertexBuffer(VertexBuffer.Type.Position);
        try (RGIResourceDependencies dependencies = new RGIResourceDependencies()) {
            dependencies.add(source);
            long before = dependencies.version();
            AtomicReference<Throwable> rejected = new AtomicReference<>();
            Thread producer = new Thread(() -> {
                source.setUpdateNeeded();
                try {
                    dependencies.version();
                } catch (Throwable failure) {
                    rejected.set(failure);
                }
            });
            producer.start();
            producer.join();
            assertInstanceOf(IllegalStateException.class, rejected.get());
            assertFalse(dependencies.isCurrent(before));
        }
    }

    @Test
    void duplicateListenerRegistrationAndRemovalUseIdentity() {
        VertexBuffer source = new VertexBuffer(VertexBuffer.Type.Position);
        AtomicInteger calls = new AtomicInteger();
        Consumer<NativeObject> observer = ignored -> calls.incrementAndGet();
        source.addUpdateListener(observer);
        source.addUpdateListener(observer);
        source.setUpdateNeeded();
        assertEquals(1, calls.get());
        source.removeUpdateListener(observer);
        source.setUpdateNeeded();
        assertEquals(1, calls.get());
    }

    @Test
    void layoutUpdatesInvalidateWithoutSchedulingDataUploads() {
        VertexBuffer source = new VertexBuffer(VertexBuffer.Type.Position);
        source.clearUpdateNeeded();
        long dataRevision = source.getDataRevision();
        try (RGIResourceDependencies dependencies = new RGIResourceDependencies()) {
            dependencies.add(source);
            Runnable[] changes = {
                () -> source.setOffset(4),
                () -> source.setStride(24),
                () -> source.setNormalized(true),
                () -> source.setInstanced(true),
                () -> source.setInstanceSpan(3),
                () -> source.setInstanced(false)
            };
            for (Runnable change : changes) {
                long before = dependencies.version();
                change.run();
                assertFalse(dependencies.isCurrent(before));
                long after = dependencies.version();
                change.run();
                assertTrue(dependencies.isCurrent(after));
                assertFalse(source.isUpdateNeeded());
                assertEquals(dataRevision, source.getDataRevision());
            }
        }
    }

    @Test
    void abandonedSubscriptionDoesNotKeepPreparedRecordsAlive() throws ReflectiveOperationException {
        VertexBuffer source = new VertexBuffer(VertexBuffer.Type.Position);
        AtomicInteger calls = new AtomicInteger();
        Consumer<NativeObject> observer = ignored -> calls.incrementAndGet();
        source.addUpdateListener(observer);
        Field field = NativeObject.class.getDeclaredField("updateListeners");
        field.setAccessible(true);
        List<?> listeners = (List<?>) field.get(source);
        ((WeakReference<?>) listeners.get(0)).clear();
        source.setUpdateNeeded();
        assertEquals(0, calls.get());
        assertTrue(listeners.isEmpty());
    }

    @Test
    void importingIntoExistingSourceInvalidatesEvenWhenReadFails() throws IOException {
        VertexBuffer source = new VertexBuffer(VertexBuffer.Type.Position);
        source.setupData(VertexBuffer.Usage.Dynamic, 3, VertexBuffer.Format.Float,
                FloatBuffer.wrap(new float[]{1, 2, 3}));
        InputCapsule capsule = mock(InputCapsule.class);
        JmeImporter importer = mock(JmeImporter.class);
        when(importer.getCapsule(source)).thenReturn(capsule);
        when(capsule.readInt("components", 0)).thenReturn(3);
        when(capsule.readEnum("usage", VertexBuffer.Usage.class, VertexBuffer.Usage.Dynamic))
                .thenReturn(VertexBuffer.Usage.Dynamic);
        when(capsule.readEnum("buffer_type", VertexBuffer.Type.class, null))
                .thenReturn(VertexBuffer.Type.Position);
        when(capsule.readEnum("format", VertexBuffer.Format.class, VertexBuffer.Format.Float))
                .thenReturn(VertexBuffer.Format.Float);
        when(capsule.readFloatBuffer("dataFloat", null))
                .thenReturn(FloatBuffer.wrap(new float[]{4, 5, 6}));
        try (RGIResourceDependencies dependencies = new RGIResourceDependencies()) {
            dependencies.add(source);
            long before = dependencies.version();
            long content = source.getDataRevision();
            source.read(importer);
            assertFalse(dependencies.isCurrent(before));
            assertTrue(source.getDataRevision() > content);
            assertEquals(4, ((FloatBuffer) source.getData()).get(0));
            before = dependencies.version();
            when(capsule.readInt("components", 0)).thenThrow(new IOException("incomplete asset"));
            assertThrows(IOException.class, () -> source.read(importer));
            assertFalse(dependencies.isCurrent(before));
        }
    }
}
