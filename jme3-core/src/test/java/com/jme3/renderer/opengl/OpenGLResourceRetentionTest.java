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

import com.jme3.renderer.rgi.RGIResource;
import com.jme3.renderer.rgi.RGIGpuResourceRetention;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OpenGLResourceRetentionTest {
    private static final class Resource implements RGIResource {
    }

    @Test
    void interleavedScopesKeepIndependentDependencyHoldsAcrossReleaseAndReuse() {
        List<RGIResource> destroyed = new ArrayList<>();
        OpenGLResourceRetention retention = new OpenGLResourceRetention(Thread.currentThread(), destroyed::add);
        Resource shared = new Resource();
        Resource first = new Resource();
        Resource second = new Resource();
        retention.register(shared);
        retention.register(first, shared);
        retention.register(second, shared);
        RGIGpuResourceRetention a = retention.openRecordingScope();
        RGIGpuResourceRetention b = retention.openRecordingScope();
        a.retain(first);
        b.retain(second);
        a.release(first);
        assertThrows(IllegalStateException.class, () -> a.release(shared));
        a.retain(second);
        b.release(second);
        b.retain(first);
        a.release(second);
        assertThrows(IllegalStateException.class, () -> a.release(first));
        assertThrows(IllegalStateException.class, () -> retention.update(shared, () -> fail("Still held")));

        retention.requestDestroy(first);
        retention.requestDestroy(second);
        retention.requestDestroy(shared);
        retention.drain();
        assertEquals(List.of(second), destroyed);
        assertThrows(IllegalArgumentException.class, () -> a.retain(first));
        b.release(first);
        retention.drain();
        assertEquals(3, destroyed.size());
        assertTrue(destroyed.contains(first));
        assertTrue(destroyed.contains(shared));
        assertThrows(IllegalArgumentException.class, () -> b.release(first));
    }

    @Test
    void failedRegistrationDoesNotPolluteTheNextDependencyClosure() throws Exception {
        List<RGIResource> destroyed = new ArrayList<>();
        try (Producer producer = new Producer()) {
            OpenGLResourceRetention retention = new OpenGLResourceRetention(Thread.currentThread(),
                    destroyed::add, null, producer.thread, 4);
            Resource root = new Resource();
            Resource independent = new Resource();
            producer.run(() -> {
                retention.registerSnapshotVersion(root);
                assertThrows(IllegalArgumentException.class,
                        () -> retention.registerSnapshotVersion(new Resource(), root, new Resource()));
                retention.registerSnapshotVersion(independent);
                retention.retain(independent);
                retention.retireSnapshotVersion(root);
                retention.retireSnapshotVersion(independent);
            });
            retention.drain();
            assertEquals(List.of(root), destroyed);
            producer.run(() -> retention.release(independent));
            retention.drain();
            assertEquals(List.of(root, independent), destroyed);
        }
    }

    @Test
    void snapshotProducerRetiresMetadataButOnlyDeviceOwnerReclaimsVersions() throws Exception {
        Thread owner = Thread.currentThread();
        List<RGIResource> destroyed = new ArrayList<>();
        try (Producer producer = new Producer()) {
            OpenGLResourceRetention retention = new OpenGLResourceRetention(owner, resource -> {
                assertSame(owner, Thread.currentThread());
                destroyed.add(resource);
            }, null, producer.thread, 2);
            Resource program = new Resource();
            Resource bindings = new Resource();
            producer.run(() -> {
                retention.registerSnapshotVersion(program);
                retention.registerSnapshotVersion(bindings, program);
                retention.retain(bindings);
                retention.retireSnapshotVersion(program);
                retention.retireSnapshotVersion(bindings);
                assertTrue(destroyed.isEmpty());
            });
            retention.drain();
            assertTrue(destroyed.isEmpty());
            producer.run(() -> retention.release(bindings));
            assertTrue(destroyed.isEmpty());
            retention.drain();
            assertEquals(2, destroyed.size());
        }
    }

    @Test
    void producerCannotPerformNativeOperationsAndOwnerCannotImpersonateProducer() throws Exception {
        try (Producer producer = new Producer()) {
            OpenGLResourceRetention retention = new OpenGLResourceRetention(Thread.currentThread(),
                    resource -> fail("Unexpected native deletion"), null, producer.thread, 2);
            assertThrows(IllegalStateException.class, () -> retention.registerSnapshotVersion(new Resource()));
            producer.run(() -> {
                assertThrows(IllegalStateException.class, () -> retention.register(new Resource()));
                assertThrows(IllegalStateException.class, retention::drain);
                assertThrows(IllegalStateException.class, retention::requestClose);
            });
        }
        OpenGLResourceRetention ordinary = new OpenGLResourceRetention(Thread.currentThread(), resource -> { });
        assertThrows(IllegalStateException.class, () -> ordinary.registerSnapshotVersion(new Resource()));
    }

    @Test
    void snapshotBudgetReturnsOnlyAfterSuccessfulNativeRetirement() throws Exception {
        AtomicInteger deletes = new AtomicInteger();
        try (Producer producer = new Producer()) {
            OpenGLResourceRetention retention = new OpenGLResourceRetention(Thread.currentThread(),
                    resource -> deletes.incrementAndGet(), null, producer.thread, 1);
            Resource old = new Resource();
            Resource next = new Resource();
            producer.run(() -> {
                retention.registerSnapshotVersion(old);
                retention.retireSnapshotVersion(old);
                assertThrows(IllegalStateException.class, () -> retention.registerSnapshotVersion(next));
            });
            retention.drain();
            producer.run(() -> {
                retention.registerSnapshotVersion(next);
                retention.retireSnapshotVersion(next);
            });
            retention.drain();
            assertEquals(2, deletes.get());
        }
    }

    @Test
    void contextLossRejectsProducerRegistrationWhileAllowingHeldBatchDiscard() throws Exception {
        List<RGIResource> destroyed = new ArrayList<>();
        try (Producer producer = new Producer()) {
            OpenGLResourceRetention retention = new OpenGLResourceRetention(Thread.currentThread(),
                    destroyed::add, null, producer.thread, 2);
            Resource old = new Resource();
            producer.run(() -> {
                retention.registerSnapshotVersion(old);
                retention.retain(old);
            });
            retention.abandonGpuGeneration(new IllegalStateException("Lost context"));
            producer.run(() -> {
                assertThrows(IllegalStateException.class, () -> retention.registerSnapshotVersion(new Resource()));
                assertThrows(IllegalStateException.class, () -> retention.retireSnapshotVersion(old));
                retention.release(old);
            });
            retention.invalidate();
            retention.drain();
            assertTrue(destroyed.isEmpty());
        }
    }

    private static final class Producer implements AutoCloseable {
        final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
            Thread worker = new Thread(task, "snapshot-producer-test");
            worker.setDaemon(true);
            return worker;
        });
        final Thread thread;

        Producer() throws Exception {
            thread = executor.submit(Thread::currentThread).get(5, TimeUnit.SECONDS);
        }

        void run(Runnable task) throws Exception {
            executor.submit(task).get(5, TimeUnit.SECONDS);
        }

        @Override
        public void close() throws InterruptedException {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void failedTransitiveRetainDoesNotLeakAnyReferences() {
        List<RGIResource> destroyed = new ArrayList<>();
        OpenGLResourceRetention retention = new OpenGLResourceRetention(Thread.currentThread(), destroyed::add);
        Resource program = new Resource();
        Resource texture = new Resource();
        Resource bindings = new Resource();
        retention.register(program);
        retention.register(texture);
        retention.register(bindings, program, texture);
        retention.requestDestroy(texture);
        assertThrows(IllegalArgumentException.class, () -> retention.retain(bindings));
        retention.requestClose();
        retention.drain();
        assertEquals(3, destroyed.size());
        assertTrue(destroyed.containsAll(List.of(program, texture, bindings)));
    }

    @Test
    void duplicateDependenciesAndRepeatedRetainsBalanceExactly() {
        List<RGIResource> destroyed = new ArrayList<>();
        OpenGLResourceRetention retention = new OpenGLResourceRetention(Thread.currentThread(), destroyed::add);
        Resource buffer = new Resource();
        Resource input = new Resource();
        retention.register(buffer);
        retention.register(input, buffer, buffer);
        retention.retain(input);
        retention.retain(input);
        assertThrows(IllegalStateException.class, () -> retention.release(buffer));
        retention.requestDestroy(buffer);
        retention.requestDestroy(input);
        retention.release(input);
        retention.drain();
        assertTrue(destroyed.isEmpty());
        retention.release(input);
        assertThrows(IllegalStateException.class, () -> retention.release(input));
        retention.drain();
        assertEquals(2, destroyed.size());
    }

    @Test
    void closeAndInvalidationRejectLiveUsesAtomically() {
        List<RGIResource> destroyed = new ArrayList<>();
        OpenGLResourceRetention retention = new OpenGLResourceRetention(Thread.currentThread(), destroyed::add);
        Resource first = new Resource();
        Resource second = new Resource();
        retention.register(first);
        retention.register(second);
        retention.retain(first);
        assertThrows(IllegalStateException.class, retention::requestClose);
        assertThrows(IllegalStateException.class, retention::invalidate);
        retention.retain(second);
        retention.release(second);
        retention.release(first);
        retention.requestClose();
        assertThrows(IllegalStateException.class, () -> retention.retain(first));
        retention.drain();
        assertEquals(2, destroyed.size());
        Resource reopened = new Resource();
        assertThrows(IllegalStateException.class, () -> retention.register(reopened));
        OpenGLResourceRetention replacement = new OpenGLResourceRetention(Thread.currentThread(), destroyed::add);
        replacement.register(reopened);
        replacement.retain(reopened);
        replacement.release(reopened);
        replacement.invalidate();
        assertEquals(2, destroyed.size(), "Context loss must not delete stale native names");
        assertThrows(IllegalArgumentException.class, () -> replacement.retain(reopened));
    }

    @Test
    void failedNativeReclamationRemainsPendingForTheNextOwnerDrain() {
        AtomicInteger attempts = new AtomicInteger();
        OpenGLResourceRetention retention = new OpenGLResourceRetention(Thread.currentThread(), resource -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("Injected native wait failure");
            }
        });
        Resource resource = new Resource();
        retention.register(resource);
        retention.requestDestroy(resource);
        assertThrows(IllegalStateException.class, retention::drain);
        assertTrue(retention.contains(resource));
        assertThrows(IllegalArgumentException.class, () -> retention.retain(resource));
        retention.requestClose();
        retention.drain();
        assertFalse(retention.contains(resource));
        assertEquals(2, attempts.get());
        retention.drain();
        assertEquals(2, attempts.get());
    }

    @Test
    void retainedDependenciesRejectInPlaceMutationAndFailedUploadsReleaseTheLock() {
        OpenGLResourceRetention retention = new OpenGLResourceRetention(Thread.currentThread(), resource -> { });
        Resource buffer = new Resource();
        Resource input = new Resource();
        retention.register(buffer);
        retention.register(input, buffer);
        retention.retain(input);
        AtomicInteger uploads = new AtomicInteger();
        assertThrows(IllegalStateException.class, () -> retention.update(buffer, uploads::incrementAndGet));
        assertEquals(0, uploads.get());
        retention.release(input);
        assertThrows(IllegalStateException.class, () -> retention.update(buffer, () -> {
            throw new IllegalStateException("Injected upload failure");
        }));
        retention.retain(input);
        retention.release(input);
        retention.update(buffer, uploads::incrementAndGet);
        assertEquals(1, uploads.get());
        retention.requestDestroy(buffer);
        assertThrows(IllegalArgumentException.class, () -> retention.update(buffer, uploads::incrementAndGet));
        assertEquals(1, uploads.get());
    }

    @Test
    void nativeReclamationCannotReenterDrainOrPartiallyResetTheRegistry() {
        OpenGLResourceRetention[] holder = new OpenGLResourceRetention[1];
        AtomicInteger deletions = new AtomicInteger();
        OpenGLResourceRetention retention = new OpenGLResourceRetention(Thread.currentThread(), resource -> {
            deletions.incrementAndGet();
            assertThrows(IllegalStateException.class, holder[0]::drain);
            assertThrows(IllegalStateException.class, holder[0]::checkCanAbandonGeneration);
            assertThrows(IllegalStateException.class,
                    () -> holder[0].abandonGpuGeneration(new IllegalStateException("nested reset")));
        });
        holder[0] = retention;
        Resource first = new Resource();
        retention.register(first);
        retention.requestDestroy(first);
        retention.drain();
        assertEquals(1, deletions.get());
        assertFalse(retention.contains(first));
        Resource next = new Resource();
        retention.register(next);
        retention.retain(next);
        retention.release(next);
        retention.requestDestroy(next);
        retention.drain();
        assertEquals(2, deletions.get());
    }

    @Test
    void producerCanRetainAndDiscardButCannotReclaimNativeResources() throws Exception {
        List<RGIResource> destroyed = new ArrayList<>();
        OpenGLResourceRetention retention = new OpenGLResourceRetention(Thread.currentThread(), destroyed::add);
        Resource resource = new Resource();
        retention.register(resource);
        FutureTask<Void> record = new FutureTask<>(() -> {
            retention.retain(resource);
            assertThrows(IllegalStateException.class, retention::drain);
            assertThrows(IllegalStateException.class, () -> retention.requestDestroy(resource));
            return null;
        });
        Thread producer = new Thread(record, "RGI record");
        producer.start();
        record.get(5, TimeUnit.SECONDS);
        producer.join();
        retention.requestDestroy(resource);
        FutureTask<Void> discard = new FutureTask<>(() -> {
            retention.release(resource);
            return null;
        });
        Thread cancellation = new Thread(discard, "RGI discard");
        cancellation.start();
        discard.get(5, TimeUnit.SECONDS);
        cancellation.join();
        assertTrue(destroyed.isEmpty());
        retention.drain();
        assertEquals(List.of(resource), destroyed);
    }
}
