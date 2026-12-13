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
package com.jme3.renderer.rgi;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RGICommandExecutorTest {
    private static final RGIGraphicsPipeline PIPELINE = new RGIGraphicsPipeline() { };
    private static final RGIVertexInput INPUT = new RGIVertexInput() { };

    @Test
    void fifoCompletionBackpressureAndStaleHandles() throws Exception {
        try (Worker worker = new Worker()) {
            Target target = new Target(worker.thread);
            Retention retention = new Retention();
            RGICommandExecutor executor = executor(worker, target, retention, 2);
            RGICommandExecutor.Batch first = executor.tryAcquire();
            RGICommandExecutor.Batch second = executor.tryAcquire();
            first.RGIDispatch(1, 2, 3);
            second.RGIDispatch(4, 5, 6);
            assertNull(executor.tryAcquire());
            executor.submit(second);
            executor.submit(first);
            assertEquals(2, executor.getOutstandingBatchCount());
            assertFalse(executor.awaitCompletion(first, 0, TimeUnit.NANOSECONDS));
            assertEquals(2, worker.call(() -> executor.pump(9)));
            assertEquals(Arrays.asList("dispatch:4:5:6", "dispatch:1:2:3"), target.calls);
            assertTrue(executor.awaitCompletion(first, 0, TimeUnit.NANOSECONDS));
            assertTrue(executor.isDrained());
            assertNull(executor.tryAcquire(), "completed handles must still be recycled");
            executor.recycle(first);
            RGICommandExecutor.Batch next = executor.tryAcquire();
            assertNotNull(next);
            assertTrue(first.isRecycled());
            assertEquals(RGICommandExecutor.State.SUCCEEDED, first.getState());
            assertTrue(next.getSequence() > second.getSequence());
            assertThrows(IllegalStateException.class, () -> first.RGIDispatch(9, 9, 9));
            assertThrows(IllegalStateException.class, () -> executor.submit(first));
            assertThrows(IllegalStateException.class, () -> executor.recycle(first));
            executor.cancel(next);
            executor.recycle(next);
            executor.recycle(second);
            executor.close();
            assertEquals(0, executor.getOutstandingBatchCount());
            assertEquals(0, target.destructiveCalls);
        }
    }

    @Test
    void repeatedPoolReuseKeepsOldResultsImmutable() {
        Target target = new Target(Thread.currentThread());
        RGICommandExecutor executor = sameThread(target, RGIResourceRetention.callerOwned(), 1);
        List<RGICommandExecutor.Batch> old = new ArrayList<>();
        for (int index = 0; index < 64; index++) {
            RGICommandExecutor.Batch batch = executor.tryAcquire();
            batch.RGIDispatch(index, 1, 1);
            executor.submit(batch);
            assertTrue(executor.pumpOnce());
            executor.recycle(batch);
            old.add(batch);
        }
        for (RGICommandExecutor.Batch batch : old) {
            assertEquals(RGICommandExecutor.State.SUCCEEDED, batch.getState());
            assertNull(batch.getFailure());
            assertTrue(batch.isRecycled());
            assertThrows(IllegalStateException.class, () -> batch.RGIDispatch(0, 0, 0));
        }
        assertEquals(64, target.calls.size());
        executor.close();
    }

    @Test
    void wrongThreadsAreRejectedBeforeTouchingTargetsOrHolds() throws Exception {
        try (Worker worker = new Worker()) {
            Target target = new Target(worker.thread);
            Retention retention = new Retention();
            RGICommandExecutor executor = executor(worker, target, retention, 1);
            RGICommandExecutor.Batch batch = executor.tryAcquire();
            RGIGraphicsPipeline pipeline = new RGIGraphicsPipeline() { };
            worker.call(() -> {
                assertThrows(IllegalStateException.class, executor::tryAcquire);
                assertThrows(IllegalStateException.class, () -> batch.RGISetGraphicsPipeline(pipeline));
                assertThrows(IllegalStateException.class, () -> executor.submit(batch));
                assertThrows(IllegalStateException.class, () -> executor.cancel(batch));
                assertThrows(IllegalStateException.class, () -> executor.recycle(batch));
                assertThrows(IllegalStateException.class, executor::close);
                assertThrows(IllegalStateException.class,
                        () -> executor.awaitCompletion(batch, 0, TimeUnit.SECONDS));
                assertThrows(IllegalStateException.class, () -> executor.awaitDrained(0, TimeUnit.SECONDS));
                return null;
            });
            assertThrows(IllegalStateException.class, executor::pumpOnce);
            assertThrows(IllegalStateException.class, () -> executor.pump(1));
            assertThrows(IllegalStateException.class, () -> executor.awaitWork(0, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, () -> executor.abort(new Exception("context")));
            assertTrue(target.calls.isEmpty());
            assertEquals(0, retention.count());
            executor.cancel(batch);
            executor.recycle(batch);
            executor.close();
        }
    }

    @Test
    void backendExecutionDoesNotHoldQueueMonitor() throws Exception {
        try (Worker worker = new Worker()) {
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch continueBackend = new CountDownLatch(1);
            Target target = new Target(worker.thread);
            target.dispatchHook = () -> {
                entered.countDown();
                await(continueBackend);
            };
            RGICommandExecutor executor = executor(worker, target, RGIResourceRetention.callerOwned(), 2);
            RGICommandExecutor.Batch first = executor.tryAcquire();
            first.RGIDispatch(1, 1, 1);
            executor.submit(first);
            Job<Boolean> running = worker.start(executor::pumpOnce);
            try {
                await(entered);
                RGICommandExecutor.Batch second = executor.tryAcquire();
                second.RGIDispatch(2, 1, 1);
                executor.submit(second);
                executor.close();
                assertEquals(RGICommandExecutor.State.EXECUTING, first.getState());
                assertFalse(executor.awaitDrained(0, TimeUnit.NANOSECONDS));
                assertFalse(executor.awaitCompletion(first, 1, TimeUnit.MILLISECONDS));
                continueBackend.countDown();
                assertTrue(running.result());
                assertTrue(worker.call(executor::pumpOnce));
                assertTrue(executor.awaitDrained(1, TimeUnit.SECONDS));
                executor.recycle(second);
                executor.recycle(first);
            } finally {
                continueBackend.countDown();
            }
        }
    }

    @Test
    void retentionCallbacksDoNotHoldQueueMonitor() throws Exception {
        try (Worker worker = new Worker()) {
            CountDownLatch releasing = new CountDownLatch(1);
            CountDownLatch continueRelease = new CountDownLatch(1);
            AtomicBoolean firstRelease = new AtomicBoolean(true);
            Retention retention = new Retention();
            retention.releaseHook = () -> {
                if (firstRelease.getAndSet(false)) {
                    releasing.countDown();
                    await(continueRelease);
                }
            };
            RGICommandExecutor executor = executor(worker, new Target(worker.thread), retention, 2);
            RGICommandExecutor.Batch first = executor.tryAcquire();
            first.RGISetGraphicsPipeline(new RGIGraphicsPipeline() { });
            executor.submit(first);
            Job<Boolean> running = worker.start(executor::pumpOnce);
            try {
                await(releasing);
                RGICommandExecutor.Batch second = executor.tryAcquire();
                second.RGISetGraphicsPipeline(new RGIGraphicsPipeline() { });
                executor.submit(second);
                assertFalse(executor.isDrained());
                continueRelease.countDown();
                running.result();
                worker.call(executor::pumpOnce);
                executor.recycle(first);
                executor.recycle(second);
                executor.close();
                assertEquals(0, retention.count());
            } finally {
                continueRelease.countDown();
            }
        }
    }

    @Test
    void failurePoisonsQueueCancelsLaterWorkAndPreservesRecordingOwnership() throws Exception {
        try (Worker worker = new Worker()) {
            RuntimeException failure = new IllegalArgumentException("native failure");
            Target target = new Target(worker.thread);
            target.dispatchHook = () -> {
                throw failure;
            };
            Retention retention = new Retention();
            RGICommandExecutor executor = executor(worker, target, retention, 3);
            RGICommandExecutor.Batch first = retained(executor);
            first.RGIDispatch(1, 1, 1);
            RGICommandExecutor.Batch second = retained(executor);
            RGICommandExecutor.Batch recording = retained(executor);
            executor.submit(first);
            executor.submit(second);
            worker.call(() -> {
                assertSame(failure, assertThrows(IllegalArgumentException.class, executor::pumpOnce));
                assertThrows(IllegalStateException.class, executor::pumpOnce);
                return null;
            });
            assertEquals(RGICommandExecutor.State.FAILED, first.getState());
            assertSame(failure, first.getFailure());
            assertEquals(RGICommandExecutor.State.CANCELLED, second.getState());
            assertSame(failure, second.getFailure());
            assertEquals(RGICommandExecutor.State.RECORDING, recording.getState());
            assertEquals(1, retention.count());
            assertSame(failure, executor.getFailure());
            assertSame(failure, assertThrows(IllegalStateException.class, executor::throwIfFailed).getCause());
            assertThrows(IllegalStateException.class, executor::tryAcquire);
            assertThrows(IllegalStateException.class, () -> executor.submit(recording));
            assertThrows(IllegalStateException.class, () -> recording.RGIDispatch(1, 1, 1));
            executor.close();
            assertEquals(0, retention.count());
            executor.recycle(first);
            executor.recycle(second);
            executor.recycle(recording);
            assertTrue(executor.isDrained());
            assertEquals(1, target.calls.size(), "later queued binding must never execute");
            assertEquals(0, target.destructiveCalls);
        }
    }

    @Test
    void preflightFailureDiscardsStillSealedResources() {
        Retention retention = new Retention();
        Target target = new Target(Thread.currentThread());
        RGICommandExecutor executor = new RGICommandExecutor(Thread.currentThread(),
                Thread.currentThread(), target, null, retention, 1);
        RGICommandExecutor.Batch batch = executor.tryAcquire();
        batch.RGIBeginResourcePass(new RGIRenderTarget() { }, 0, 0, 0, 1);
        batch.RGIEndResourcePass();
        executor.submit(batch);
        assertEquals(1, retention.count());
        assertThrows(UnsupportedOperationException.class, executor::pumpOnce);
        assertEquals(0, retention.count());
        assertEquals(RGICommandExecutor.State.FAILED, batch.getState());
        assertTrue(target.calls.isEmpty());
        executor.recycle(batch);
        executor.close();
    }

    @Test
    void closeCancelsRecordingsButDrainsPublishedBatches() throws Exception {
        try (Worker worker = new Worker()) {
            Retention retention = new Retention();
            Target target = new Target(worker.thread);
            RGICommandExecutor executor = executor(worker, target, retention, 2);
            RGICommandExecutor.Batch queued = retained(executor);
            RGICommandExecutor.Batch recording = retained(executor);
            executor.submit(queued);
            executor.close();
            executor.close();
            assertTrue(executor.isClosed());
            assertFalse(executor.isDrained());
            assertEquals(RGICommandExecutor.State.CANCELLED, recording.getState());
            assertEquals(1, retention.count());
            assertThrows(IllegalStateException.class, executor::tryAcquire);
            assertTrue(worker.call(executor::pumpOnce));
            assertFalse(worker.call(executor::pumpOnce));
            assertTrue(executor.awaitDrained(1, TimeUnit.SECONDS));
            assertNull(executor.getFailure());
            assertEquals(0, retention.count());
            executor.recycle(queued);
            executor.recycle(recording);
        }
    }

    @Test
    void abortCancelsSubmittedWorkWithoutExecutingOrDestroyingIt() throws Exception {
        try (Worker worker = new Worker()) {
            Retention retention = new Retention();
            Target target = new Target(worker.thread);
            RGICommandExecutor executor = executor(worker, target, retention, 2);
            RGICommandExecutor.Batch queued = retained(executor);
            RGICommandExecutor.Batch recording = retained(executor);
            executor.submit(queued);
            Exception contextLoss = new Exception("context lost");
            worker.call(() -> {
                executor.abort(contextLoss);
                return null;
            });
            assertEquals(RGICommandExecutor.State.CANCELLED, queued.getState());
            assertSame(contextLoss, queued.getFailure());
            assertSame(contextLoss, executor.getFailure());
            assertTrue(executor.isDrained());
            executor.close();
            assertEquals(0, retention.count());
            assertTrue(target.calls.isEmpty());
            assertEquals(0, target.destructiveCalls);
            executor.recycle(queued);
            executor.recycle(recording);
        }
    }

    @Test
    void sameThreadPumpingRejectsOnlyBlockingUnfinishedWaits() throws Exception {
        RGICommandExecutor executor = sameThread(new Target(Thread.currentThread()),
                RGIResourceRetention.callerOwned(), 1);
        assertFalse(executor.awaitWork(0, TimeUnit.NANOSECONDS));
        assertThrows(IllegalStateException.class, () -> executor.awaitWork(1, TimeUnit.SECONDS));
        RGICommandExecutor.Batch batch = executor.tryAcquire();
        assertNull(executor.tryAcquire());
        assertThrows(IllegalStateException.class,
                () -> executor.awaitCompletion(batch, 0, TimeUnit.SECONDS));
        executor.submit(batch);
        assertTrue(executor.awaitWork(1, TimeUnit.SECONDS));
        assertFalse(executor.awaitCompletion(batch, 0, TimeUnit.SECONDS));
        assertFalse(executor.awaitDrained(0, TimeUnit.SECONDS));
        assertThrows(IllegalStateException.class,
                () -> executor.awaitCompletion(batch, 1, TimeUnit.SECONDS));
        assertThrows(IllegalStateException.class, () -> executor.awaitDrained(1, TimeUnit.SECONDS));
        executor.pumpOnce();
        assertTrue(executor.awaitCompletion(batch, 1, TimeUnit.SECONDS));
        assertTrue(executor.awaitDrained(1, TimeUnit.SECONDS));
        executor.recycle(batch);
        assertNotNull(executor.tryAcquire());
        executor.close();
    }

    @Test
    void timeoutsAndInterruptionsDoNotAlterQueuedOwnership() throws Exception {
        try (Worker worker = new Worker()) {
            RGICommandExecutor executor = executor(worker, new Target(worker.thread),
                    RGIResourceRetention.callerOwned(), 1);
            RGICommandExecutor.Batch batch = executor.tryAcquire();
            executor.submit(batch);
            assertNull(executor.tryAcquire());
            assertFalse(executor.awaitCompletion(batch, 1, TimeUnit.MILLISECONDS));
            assertFalse(executor.awaitCompletion(batch, 1, TimeUnit.NANOSECONDS));
            assertFalse(executor.awaitDrained(1, TimeUnit.NANOSECONDS));
            Thread.currentThread().interrupt();
            try {
                assertThrows(InterruptedException.class,
                        () -> executor.awaitCompletion(batch, 1, TimeUnit.SECONDS));
            } finally {
                Thread.interrupted();
            }
            assertEquals(RGICommandExecutor.State.QUEUED, batch.getState());
            Thread.currentThread().interrupt();
            try {
                assertThrows(InterruptedException.class, () -> executor.awaitDrained(1, TimeUnit.SECONDS));
            } finally {
                Thread.interrupted();
            }
            worker.call(executor::pumpOnce);
            assertTrue(executor.awaitCompletion(batch, 1, TimeUnit.SECONDS));
            executor.recycle(batch);
            executor.close();
        }
    }

    @Test
    void recordingBudgetOrUnbalancedPassCanBeCorrectedBeforeSubmit() {
        Target target = new Target(Thread.currentThread());
        RGICommandExecutor executor = new RGICommandExecutor(Thread.currentThread(),
                Thread.currentThread(), target, target, RGIResourceRetention.callerOwned(),
                new RGICommandExecutor.Limits(1, 1, 2, 4));
        RGICommandExecutor.Batch batch = executor.tryAcquire();
        batch.RGIBeginResourcePass(new RGIRenderTarget() { }, 0, 0, 0, 1);
        assertThrows(IllegalStateException.class, () -> executor.submit(batch));
        assertEquals(RGICommandExecutor.State.RECORDING, batch.getState());
        batch.RGIEndResourcePass();
        assertThrows(IllegalStateException.class, () -> batch.RGIDispatch(1, 1, 1));
        executor.submit(batch);
        assertThrows(IllegalStateException.class, () -> batch.RGIDispatch(1, 1, 1));
        executor.pumpOnce();
        assertNull(executor.getFailure());
        executor.recycle(batch);
        executor.close();
    }

    @Test
    void retentionFailureDuringCancelPoisonsAndReleasesRemainingQueuedHolds() {
        RuntimeException cleanup = new IllegalStateException("release failed");
        Retention retention = new Retention();
        AtomicBoolean once = new AtomicBoolean(true);
        retention.releaseHook = () -> {
            if (once.getAndSet(false)) {
                throw cleanup;
            }
        };
        RGICommandExecutor executor = sameThread(new Target(Thread.currentThread()), retention, 2);
        RGICommandExecutor.Batch queued = retained(executor);
        executor.submit(queued);
        RGICommandExecutor.Batch cancelled = retained(executor);
        assertSame(cleanup, assertThrows(IllegalStateException.class, () -> executor.cancel(cancelled)));
        assertSame(cleanup, executor.getFailure());
        assertEquals(RGICommandExecutor.State.FAILED, cancelled.getState());
        assertEquals(RGICommandExecutor.State.CANCELLED, queued.getState());
        assertEquals(0, retention.count());
        assertTrue(executor.isDrained());
        executor.recycle(queued);
        executor.recycle(cancelled);
        executor.close();
    }

    @Test
    void errorPropagationAndReentrantPumpDoNotRetry() {
        Target target = new Target(Thread.currentThread());
        RGICommandExecutor executor = sameThread(target, RGIResourceRetention.callerOwned(), 1);
        AssertionError problem = new AssertionError("driver error");
        target.dispatchHook = () -> {
            assertThrows(IllegalStateException.class, executor::pumpOnce);
            assertThrows(IllegalStateException.class, () -> executor.abort(problem));
            throw problem;
        };
        RGICommandExecutor.Batch batch = executor.tryAcquire();
        batch.RGIDispatch(1, 1, 1);
        executor.submit(batch);
        assertSame(problem, assertThrows(AssertionError.class, executor::pumpOnce));
        assertSame(problem, executor.getFailure());
        executor.recycle(batch);
        executor.close();
    }

    @Test
    void failingCleanupPreservesFirstBackendErrorAndDrainsEveryQueuedBatch() {
        RuntimeException nativeFailure = new IllegalArgumentException("draw");
        Retention retention = new Retention();
        retention.releaseHook = () -> {
            throw new IllegalStateException("release");
        };
        Target target = new Target(Thread.currentThread());
        target.dispatchHook = () -> {
            throw nativeFailure;
        };
        RGICommandExecutor executor = sameThread(target, retention, 3);
        RGICommandExecutor.Batch first = retained(executor);
        first.RGIDispatch(1, 1, 1);
        RGICommandExecutor.Batch second = retained(executor);
        RGICommandExecutor.Batch third = retained(executor);
        executor.submit(first);
        executor.submit(second);
        executor.submit(third);
        assertSame(nativeFailure, assertThrows(IllegalArgumentException.class, executor::pumpOnce));
        assertSame(nativeFailure, executor.getFailure());
        assertEquals(3, nativeFailure.getSuppressed().length);
        assertEquals(RGICommandExecutor.State.FAILED, first.getState());
        assertEquals(RGICommandExecutor.State.FAILED, second.getState());
        assertEquals(RGICommandExecutor.State.FAILED, third.getState());
        assertTrue(executor.isDrained());
        assertEquals(0, retention.count());
        executor.recycle(first);
        executor.recycle(second);
        executor.recycle(third);
        executor.close();
    }

    @Test
    void closeFinishesOtherCancellationsWhenOneReleaseFails() {
        Retention retention = new Retention();
        AtomicBoolean once = new AtomicBoolean(true);
        RuntimeException cleanup = new IllegalStateException("close cleanup");
        retention.releaseHook = () -> {
            if (once.getAndSet(false)) {
                throw cleanup;
            }
        };
        RGICommandExecutor executor = sameThread(new Target(Thread.currentThread()), retention, 3);
        RGICommandExecutor.Batch first = retained(executor);
        RGICommandExecutor.Batch second = retained(executor);
        RGICommandExecutor.Batch queued = retained(executor);
        executor.submit(queued);
        assertSame(cleanup, assertThrows(IllegalStateException.class, executor::close));
        assertEquals(RGICommandExecutor.State.FAILED, first.getState());
        assertEquals(RGICommandExecutor.State.CANCELLED, second.getState());
        assertEquals(RGICommandExecutor.State.CANCELLED, queued.getState());
        assertEquals(0, retention.count());
        assertTrue(executor.isDrained());
        executor.recycle(first);
        executor.recycle(second);
        executor.recycle(queued);
        executor.close();
    }

    @Test
    void awaitDrainIncludesCancellationCallbacksAfterExecutionFailure() throws Exception {
        try (Worker worker = new Worker()) {
            RuntimeException problem = new IllegalArgumentException("native");
            Target target = new Target(worker.thread);
            target.dispatchHook = () -> {
                throw problem;
            };
            CountDownLatch cancelling = new CountDownLatch(1);
            CountDownLatch continueCancellation = new CountDownLatch(1);
            AtomicBoolean first = new AtomicBoolean(true);
            Retention retention = new Retention();
            retention.releaseHook = () -> {
                if (!first.getAndSet(false)) {
                    cancelling.countDown();
                    await(continueCancellation);
                }
            };
            RGICommandExecutor executor = executor(worker, target, retention, 2);
            RGICommandExecutor.Batch failing = retained(executor);
            failing.RGIDispatch(1, 1, 1);
            RGICommandExecutor.Batch queued = retained(executor);
            executor.submit(failing);
            executor.submit(queued);
            Job<Void> running = worker.start(() -> {
                assertSame(problem, assertThrows(IllegalArgumentException.class, executor::pumpOnce));
                return null;
            });
            try {
                await(cancelling);
                assertTrue(executor.awaitCompletion(failing, 0, TimeUnit.NANOSECONDS));
                assertEquals(RGICommandExecutor.State.CANCELLING, queued.getState());
                assertFalse(executor.isDrained());
                assertFalse(executor.awaitDrained(1, TimeUnit.MILLISECONDS));
                executor.recycle(failing);
                executor.close();
                continueCancellation.countDown();
                running.result();
                assertTrue(executor.awaitDrained(1, TimeUnit.SECONDS));
                executor.recycle(queued);
            } finally {
                continueCancellation.countDown();
            }
        }
    }

    @Test
    void producerWaitIsWokenByConsumerCompletion() throws Exception {
        try (Worker worker = new Worker()) {
            RGICommandExecutor executor = executor(worker, new Target(worker.thread),
                    RGIResourceRetention.callerOwned(), 1);
            RGICommandExecutor.Batch batch = executor.tryAcquire();
            batch.RGIDispatch(1, 1, 1);
            executor.submit(batch);
            Thread producer = Thread.currentThread();
            Job<Boolean> running = worker.start(() -> {
                long started = System.nanoTime();
                while (producer.getState() != Thread.State.TIMED_WAITING
                        && System.nanoTime() - started < TimeUnit.SECONDS.toNanos(5)) {
                    Thread.yield();
                }
                assertEquals(Thread.State.TIMED_WAITING, producer.getState());
                return executor.pumpOnce();
            });
            assertTrue(executor.awaitCompletion(batch, 5, TimeUnit.SECONDS));
            assertTrue(running.result());
            executor.recycle(batch);
            executor.close();
        }
    }

    @Test
    void consumerIdleWaitWakesOnSubmissionAndClose() throws Exception {
        try (Worker worker = new Worker()) {
            RGICommandExecutor executor = executor(worker, new Target(worker.thread),
                    RGIResourceRetention.callerOwned(), 1);
            CountDownLatch waiting = new CountDownLatch(1);
            Job<Boolean> work = worker.start(() -> {
                waiting.countDown();
                return executor.awaitWork(5, TimeUnit.SECONDS);
            });
            await(waiting);
            RGICommandExecutor.Batch batch = executor.tryAcquire();
            batch.RGIDispatch(1, 1, 1);
            executor.submit(batch);
            assertTrue(work.result());
            worker.call(executor::pumpOnce);
            executor.recycle(batch);
            assertFalse(worker.call(() -> executor.awaitWork(1, TimeUnit.NANOSECONDS)));
            CountDownLatch closingWait = new CountDownLatch(1);
            Job<Boolean> closed = worker.start(() -> {
                closingWait.countDown();
                return executor.awaitWork(5, TimeUnit.SECONDS);
            });
            await(closingWait);
            executor.close();
            assertFalse(closed.result());
        }
    }

    @Test
    void consumerWaitPropagatesProducerCleanupFailureAndInterruption() throws Exception {
        try (Worker worker = new Worker()) {
            Retention retention = new Retention();
            RuntimeException cleanup = new IllegalStateException("producer cleanup");
            retention.releaseHook = () -> {
                throw cleanup;
            };
            RGICommandExecutor executor = executor(worker, new Target(worker.thread), retention, 1);
            RGICommandExecutor.Batch batch = retained(executor);
            worker.call(() -> {
                Thread.currentThread().interrupt();
                try {
                    assertThrows(InterruptedException.class,
                            () -> executor.awaitWork(1, TimeUnit.SECONDS));
                } finally {
                    Thread.interrupted();
                }
                return null;
            });
            CountDownLatch waiting = new CountDownLatch(1);
            Job<Void> job = worker.start(() -> {
                waiting.countDown();
                assertSame(cleanup, assertThrows(IllegalStateException.class,
                        () -> executor.awaitWork(5, TimeUnit.SECONDS)).getCause());
                return null;
            });
            await(waiting);
            assertSame(cleanup, assertThrows(IllegalStateException.class, () -> executor.cancel(batch)));
            job.result();
            executor.recycle(batch);
            executor.close();
        }
    }

    @Test
    void rejectsForeignHandlesInvalidLimitsAndNativeOperations() {
        Target target = new Target(Thread.currentThread());
        RGICommandExecutor executor = sameThread(target, RGIResourceRetention.callerOwned(), 1);
        RGICommandExecutor foreign = sameThread(target, RGIResourceRetention.callerOwned(), 1);
        RGICommandExecutor.Batch batch = executor.tryAcquire();
        assertThrows(IllegalArgumentException.class, () -> foreign.submit(batch));
        assertThrows(IllegalArgumentException.class, () -> foreign.cancel(batch));
        assertThrows(IllegalArgumentException.class, () -> foreign.recycle(batch));
        assertThrows(IllegalArgumentException.class,
                () -> foreign.awaitCompletion(batch, 0, TimeUnit.SECONDS));
        assertThrows(IllegalArgumentException.class, () -> executor.awaitDrained(-1, TimeUnit.SECONDS));
        assertThrows(IllegalArgumentException.class,
                () -> executor.awaitCompletion(batch, -1, TimeUnit.NANOSECONDS));
        assertThrows(IllegalArgumentException.class, () -> executor.pump(0));
        assertThrows(IllegalArgumentException.class, () -> new RGICommandExecutor.Limits(0));
        assertThrows(IllegalArgumentException.class, () -> new RGICommandExecutor.Limits(1, 2, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new RGICommandExecutor.Limits(1, 1, 2, -1));
        assertThrows(IllegalArgumentException.class, () -> new RGICommandExecutor(
                Thread.currentThread(), Thread.currentThread(), batch, null,
                RGIResourceRetention.callerOwned(), 1));
        assertThrows(UnsupportedOperationException.class,
                () -> batch.RGICreateBufferResource(null, null));
        assertThrows(UnsupportedOperationException.class,
                () -> batch.RGICreateTextureResource(null, null));
        assertThrows(UnsupportedOperationException.class,
                () -> batch.RGICreatePipelineResource(null));
        assertThrows(UnsupportedOperationException.class,
                () -> batch.RGICreateRenderTargetResource(null));
        assertThrows(UnsupportedOperationException.class,
                () -> batch.RGIReadRenderTargetResource(null, null));
        assertThrows(UnsupportedOperationException.class, () -> batch.RGIDestroyResource(null));
        assertThrows(UnsupportedOperationException.class, batch::RGICloseResourceCommands);
        executor.close();
        executor.recycle(batch);
        foreign.close();
        assertEquals(0, target.destructiveCalls);
    }

    @Test
    void resourceAndDrawCommandsRetainSnapshotsAndReachTheConsumerInOrder() throws Exception {
        try (Worker worker = new Worker()) {
            Target direct = new Target(Thread.currentThread());
            Target replay = new Target(worker.thread);
            RGICommandExecutor executor = executor(worker, replay, RGIResourceRetention.callerOwned(), 1);
            RGICommandExecutor.Batch batch = executor.tryAcquire();
            RGIBuffer buffer = new RGIBuffer() { };
            RGIRenderTarget target = new RGIRenderTarget() { };
            ByteBuffer source = ByteBuffer.allocateDirect(4);
            source.putInt(0x12345678).flip();
            int[] counts = {3, 6};
            record(batch, batch, batch, target, buffer, source, counts);
            record(direct, direct, null, target, buffer, source, counts);
            source.put(0, (byte) 0);
            counts[0] = 900;
            executor.submit(batch);
            worker.call(executor::pumpOnce);
            assertEquals(direct.calls, replay.calls);
            executor.recycle(batch);
            executor.close();
        }
    }

    @Test
    void retentionCallbackCannotReenterRecordingOrInvalidateAnAppendingList() {
        Retention retention = new Retention();
        RGICommandExecutor executor = sameThread(new Target(Thread.currentThread()), retention, 2);
        RGICommandExecutor.Batch batch = executor.tryAcquire();
        retention.retainHook = () -> {
            assertEquals(RGICommandExecutor.State.RECORDING, batch.getState());
            assertThrows(IllegalStateException.class, executor::close);
            assertThrows(IllegalStateException.class, executor::tryAcquire);
            assertThrows(IllegalStateException.class, () -> executor.cancel(batch));
            assertThrows(IllegalStateException.class, () -> executor.submit(batch));
            assertThrows(IllegalStateException.class, () -> executor.recycle(batch));
            assertThrows(IllegalStateException.class, () -> batch.RGIDispatch(1, 1, 1));
            assertThrows(IllegalStateException.class, executor::pumpOnce);
            assertThrows(IllegalStateException.class, () -> executor.awaitWork(0, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, () -> executor.awaitDrained(0, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, () -> executor.abort(new Exception("reentry")));
        };
        batch.RGISetGraphicsPipeline(PIPELINE);
        assertFalse(executor.isClosed());
        assertEquals(1, retention.count());
        executor.submit(batch);
        executor.pumpOnce();
        assertEquals(0, retention.count());
        executor.recycle(batch);
        executor.close();
    }

    @Test
    void failedRetainClearsTheRecordingGuardForCancellationAndReuse() {
        Retention retention = new Retention();
        RGICommandExecutor executor = sameThread(new Target(Thread.currentThread()), retention, 1);
        RGICommandExecutor.Batch batch = executor.tryAcquire();
        RuntimeException rejected = new IllegalArgumentException("retain rejected");
        retention.retainHook = () -> {
            throw rejected;
        };
        assertSame(rejected, assertThrows(IllegalArgumentException.class,
                () -> batch.RGISetGraphicsPipeline(PIPELINE)));
        assertEquals(0, retention.count());
        executor.cancel(batch);
        executor.recycle(batch);
        retention.retainHook = null;
        RGICommandExecutor.Batch next = retained(executor);
        executor.submit(next);
        executor.pumpOnce();
        executor.recycle(next);
        assertEquals(0, retention.count());
        executor.close();
    }

    private static void record(RGICommandContext commands, RGICommands resources,
            RGICommandExecutor.Batch batch, RGIRenderTarget target, RGIBuffer buffer,
            ByteBuffer bytes, int[] counts) {
        resources.RGIUpdateBufferResource(buffer, 7, bytes);
        resources.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
        resources.RGIBeginResourcePass(target, 0.1f, 0.2f, 0.3f, 1);
        resources.RGIBindPipelineResource(new SharedPipeline());
        resources.RGIBindTextureResource(new SharedTexture());
        resources.RGIBindVertexBufferResource(buffer, 8);
        resources.RGIBindIndexBufferResource(buffer, 4, RGIIndexType.UINT32);
        resources.RGIDrawIndexedResource(3, 2, 0, -1, 0);
        commands.RGISetGraphicsPipeline(PIPELINE);
        commands.RGISetShaderBindings(null);
        commands.RGISetVertexInput(INPUT);
        commands.RGIDrawPrimitive(2, 3, 4);
        commands.RGIDrawIndexedPrimitive(1, 3, -1, 2, 0, 3);
        commands.RGIDrawIndexedIndirect(buffer, 16, 2, null, 0, null, counts, 6);
        commands.RGIDispatch(2, 3, 4);
        if (batch != null) {
            batch.RGIResourceBarrier(RGIBarrier.VERTEX_BUFFER);
        } else {
            ((RGIInterface) resources).RGIResourceBarrier(RGIBarrier.VERTEX_BUFFER);
        }
        resources.RGIEndResourcePass();
        resources.RGISubmitResourceCommands();
        resources.RGIWaitResourceCommands();
    }

    private static final class SharedPipeline implements RGIPipeline {
    }

    private static final class SharedTexture implements RGITexture {
    }

    private static RGICommandExecutor executor(Worker worker, Target target,
            RGIResourceRetention retention, int batches) {
        return new RGICommandExecutor(Thread.currentThread(), worker.thread, target, target,
                retention, batches);
    }

    private static RGICommandExecutor sameThread(Target target, RGIResourceRetention retention,
            int batches) {
        return new RGICommandExecutor(Thread.currentThread(), Thread.currentThread(),
                target, target, retention, batches);
    }

    private static RGICommandExecutor.Batch retained(RGICommandExecutor executor) {
        RGICommandExecutor.Batch batch = executor.tryAcquire();
        batch.RGISetGraphicsPipeline(new RGIGraphicsPipeline() { });
        return batch;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS), "Test thread did not reach its rendezvous");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }

    private static final class Retention implements RGIResourceRetention {
        final Map<RGIResource, Integer> holds = new IdentityHashMap<>();
        Runnable retainHook;
        Runnable releaseHook;

        @Override
        public synchronized void retain(RGIResource resource) {
            if (retainHook != null) {
                retainHook.run();
            }
            holds.put(resource, holds.getOrDefault(resource, 0) + 1);
        }

        @Override
        public void release(RGIResource resource) {
            synchronized (this) {
                int count = holds.get(resource);
                if (count == 1) {
                    holds.remove(resource);
                } else {
                    holds.put(resource, count - 1);
                }
            }
            if (releaseHook != null) {
                releaseHook.run();
            }
        }

        synchronized int count() {
            int total = 0;
            for (int count : holds.values()) {
                total += count;
            }
            return total;
        }
    }

    private static final class Target implements RGICommandContext, RGIInterface {
        final Thread owner;
        final List<Object> calls = new ArrayList<>();
        Runnable dispatchHook;
        int destructiveCalls;

        Target(Thread owner) {
            this.owner = owner;
        }

        private void call(Object value) {
            assertSame(owner, Thread.currentThread(), "native target must stay on its owner");
            calls.add(value);
        }

        @Override
        public boolean RGISupportsResourceCommands() {
            assertSame(owner, Thread.currentThread());
            return true;
        }

        @Override
        public void RGISetGraphicsPipeline(RGIGraphicsPipeline pipeline) {
            call(pipeline);
        }

        @Override
        public void RGISetShaderBindings(RGIShaderBindings bindings) {
            call(bindings);
        }

        @Override
        public void RGISetVertexInput(RGIVertexInput input) {
            call(input);
        }

        @Override
        public void RGIDrawPrimitive(int first, int vertices, int instances) {
            call("draw:" + first + ":" + vertices + ":" + instances);
        }

        @Override
        public void RGIDrawIndexedPrimitive(int first, int count, int base, int instances,
                int firstInstance, int maxVertex) {
            call("indexed:" + first + ":" + count + ":" + base + ":" + instances
                    + ":" + firstInstance + ":" + maxVertex);
        }

        @Override
        public void RGIDrawIndexedIndirect(RGIBuffer commands, long offset, int draws,
                RGIBuffer countBuffer, long countOffset, RGIBuffer statistics,
                int[] vertexCounts, int maxVertex) {
            call(Arrays.asList(commands, offset, draws, countBuffer, countOffset,
                    statistics, Arrays.toString(vertexCounts), maxVertex));
        }

        @Override
        public void RGIDispatch(int x, int y, int z) {
            if (dispatchHook != null) {
                dispatchHook.run();
            }
            call("dispatch:" + x + ":" + y + ":" + z);
        }

        @Override
        public void RGIUpdateBufferResource(RGIBuffer buffer, long offset, ByteBuffer source) {
            List<Byte> bytes = new ArrayList<>();
            for (int index = source.position(); index < source.limit(); index++) {
                bytes.add(source.get(index));
            }
            call(Arrays.asList(buffer, offset, bytes));
        }

        @Override
        public void RGITransitionResource(RGIRenderTarget target, RGIAccess access) {
            call(Arrays.asList("transition", target, access));
        }

        @Override
        public void RGIBeginResourcePass(RGIRenderTarget target, float red, float green,
                float blue, float alpha) {
            call(Arrays.asList("begin", target, red, green, blue, alpha));
        }

        @Override
        public void RGIEndResourcePass() {
            call("end");
        }

        @Override
        public void RGIBindPipelineResource(RGIPipeline pipeline) {
            call("resourcePipeline");
        }

        @Override
        public void RGIBindTextureResource(RGITexture texture) {
            call("resourceTexture");
        }

        @Override
        public void RGIBindVertexBufferResource(RGIBuffer buffer, long offset) {
            call(Arrays.asList("vertex", buffer, offset));
        }

        @Override
        public void RGIBindIndexBufferResource(RGIBuffer buffer, long offset, RGIIndexType type) {
            call(Arrays.asList("index", buffer, offset, type));
        }

        @Override
        public void RGIDrawIndexedResource(int count, int instances, int first, int base, int firstInstance) {
            call(Arrays.asList("resourceDraw", count, instances, first, base, firstInstance));
        }

        @Override
        public void RGISubmitResourceCommands() {
            call("submit");
        }

        @Override
        public void RGIWaitResourceCommands() {
            call("wait");
        }

        @Override
        public void RGIResourceBarrier(int domains) {
            call(Arrays.asList("barrier", domains));
        }

        @Override
        public void RGIDestroyResource(RGIResource resource) {
            destructiveCalls++;
            fail("Executor must not destroy native resources");
        }

        @Override
        public void RGICloseResourceCommands() {
            destructiveCalls++;
            fail("Executor must not close the native device");
        }
    }

    @FunctionalInterface
    private interface Checked<T> {
        T run() throws Exception;
    }

    private static final class Job<T> {
        final Checked<T> action;
        final CountDownLatch done = new CountDownLatch(1);
        T value;
        Throwable failure;

        Job(Checked<T> action) {
            this.action = action;
        }

        void run() {
            try {
                value = action.run();
            } catch (Throwable problem) {
                failure = problem;
            } finally {
                done.countDown();
            }
        }

        T result() {
            await(done);
            if (failure != null) {
                throw new AssertionError("Worker action failed", failure);
            }
            return value;
        }
    }

    private static final class Worker implements AutoCloseable {
        final BlockingQueue<Job<?>> work = new LinkedBlockingQueue<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread thread = new Thread(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    work.take().run();
                }
            } catch (InterruptedException expected) {
                Thread.currentThread().interrupt();
            } catch (Throwable unexpected) {
                failure.set(unexpected);
            }
        }, "RGI-executor-test-consumer");

        Worker() {
            thread.setDaemon(true);
            thread.start();
        }

        <T> Job<T> start(Checked<T> action) {
            Job<T> job = new Job<>(action);
            work.add(job);
            return job;
        }

        <T> T call(Checked<T> action) {
            return start(action).result();
        }

        @Override
        public void close() throws InterruptedException {
            thread.interrupt();
            thread.join(5000);
            assertFalse(thread.isAlive(), "Test consumer did not stop");
            assertNull(failure.get());
        }
    }
}
