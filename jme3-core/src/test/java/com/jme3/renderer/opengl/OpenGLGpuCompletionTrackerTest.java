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

import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.renderer.rgi.RGIGpuCompletion.Status;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.util.NativeObject;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OpenGLGpuCompletionTrackerTest {
    @Test
    void submissionFlushesOnceButPollAndZeroWaitNeverFlush() {
        NativeCalls nativeCalls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(4);
        RGIGpuCompletion token = tracker.submit();
        assertEquals(Status.PENDING, token.getStatus());
        assertEquals(1, nativeCalls.creates);
        assertEquals(1, nativeCalls.waits.size());
        nativeCalls.assertWait(0, 1, 0);
        assertEquals(Status.PENDING, tracker.poll(token));
        assertEquals(Status.PENDING, tracker.await(token, 0));
        nativeCalls.assertWait(1, 0, 0);
        nativeCalls.assertWait(2, 0, 0);
        assertEquals(0, nativeCalls.deletes);
        tracker.failAll(new IllegalStateException("test teardown"));
        tracker.close();
    }

    @Test
    void oneFiniteWaitReturnsTimeoutWithoutRetryAndValidatesBounds() {
        NativeCalls nativeCalls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(1);
        RGIGpuCompletion token = tracker.submit();
        assertEquals(Status.PENDING, tracker.await(token, 1));
        assertEquals(Status.PENDING, tracker.await(token, RGIGpuCompletion.MAX_WAIT_NANOS));
        assertEquals(3, nativeCalls.waits.size());
        nativeCalls.assertWait(1, 0, 1);
        nativeCalls.assertWait(2, 0, 1_000_000_000L);
        assertThrows(IllegalArgumentException.class, () -> tracker.await(token, -1));
        assertThrows(IllegalArgumentException.class,
                () -> tracker.await(token, RGIGpuCompletion.MAX_WAIT_NANOS + 1));
        assertThrows(IllegalArgumentException.class, () -> tracker.await(token, Long.MAX_VALUE));
        assertEquals(3, nativeCalls.waits.size());
        assertNull(token.getFailure());
        tracker.abandon(new IllegalStateException("test teardown"));
    }

    @Test
    void signaledResultsAreCachedAndRetirementNeverRewritesThem() {
        NativeCalls nativeCalls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(2);
        RGIGpuCompletion first = tracker.submit();
        nativeCalls.result = GL4.GL_CONDITION_SATISFIED;
        assertEquals(Status.SUCCEEDED, tracker.poll(first));
        int waits = nativeCalls.waits.size();
        assertEquals(Status.SUCCEEDED, tracker.await(first, 1_000_000));
        assertEquals(waits, nativeCalls.waits.size());
        nativeCalls.result = GL4.GL_ALREADY_SIGNALED;
        RGIGpuCompletion second = tracker.submit();
        assertEquals(Status.SUCCEEDED, second.getStatus());
        assertNotEquals(first.getSequence(), second.getSequence());
        tracker.retire(first);
        tracker.retire(first);
        assertEquals(1, nativeCalls.deletes);
        assertEquals(Status.SUCCEEDED, tracker.poll(first));
        assertEquals(Status.SUCCEEDED, first.getStatus());
        assertNull(first.getFailure());
        tracker.close();
        assertEquals(Status.SUCCEEDED, second.getStatus());
        assertEquals(2, nativeCalls.deletes);
        assertFalse(NativeObject.class.isAssignableFrom(first.getClass()));
    }

    @Test
    void producerReadsPublishedOutcomeAndCauseWithoutNativeCalls() throws Exception {
        NativeCalls nativeCalls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(1);
        RGIGpuCompletion token = tracker.submit();
        CountDownLatch sawPending = new CountDownLatch(1);
        CountDownLatch failed = new CountDownLatch(1);
        AtomicReference<Throwable> readerFailure = new AtomicReference<>();
        RuntimeException cause = new IllegalStateException("context gone");
        Thread reader = new Thread(() -> {
            try {
                assertEquals(Status.PENDING, token.getStatus());
                assertNull(token.getFailure());
                assertEquals(1, token.getSequence());
                sawPending.countDown();
                await(failed);
                assertEquals(Status.FAILED, token.getStatus());
                assertSame(cause, token.getFailure());
            } catch (Throwable problem) {
                readerFailure.set(problem);
            }
        }, "GPU completion producer");
        reader.start();
        try {
            await(sawPending);
            tracker.failAll(cause);
            failed.countDown();
            reader.join(5000);
            assertFalse(reader.isAlive());
            assertNull(readerFailure.get());
            assertEquals(1, nativeCalls.waits.size());
            tracker.close();
        } finally {
            failed.countDown();
            reader.interrupt();
            reader.join(5000);
        }
    }

    @Test
    void everyDeviceOperationRejectsWrongThreadIncludingAlreadyRetiredTokens() throws Exception {
        NativeCalls nativeCalls = new NativeCalls();
        nativeCalls.result = GL4.GL_ALREADY_SIGNALED;
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(1);
        RGIGpuCompletion token = tracker.submit();
        tracker.retire(token);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try {
                assertThrows(IllegalStateException.class, tracker::submit);
                assertThrows(IllegalStateException.class, () -> tracker.poll(token));
                assertThrows(IllegalStateException.class, () -> tracker.await(token, 0));
                assertThrows(IllegalStateException.class, () -> tracker.retire(token));
                assertThrows(IllegalStateException.class, tracker::checkCanClose);
                assertThrows(IllegalStateException.class, tracker::close);
                assertThrows(IllegalStateException.class, tracker::liveCount);
                assertThrows(IllegalStateException.class, () -> tracker.failAll(new Exception("fail")));
                assertThrows(IllegalStateException.class, () -> tracker.abandon(new Exception("loss")));
                assertEquals(Status.SUCCEEDED, token.getStatus());
            } catch (Throwable problem) {
                failure.set(problem);
            }
        });
        thread.start();
        thread.join(5000);
        assertFalse(thread.isAlive());
        assertNull(failure.get());
        assertEquals(1, nativeCalls.waits.size());
        assertEquals(1, nativeCalls.deletes);
        tracker.close();
    }

    @Test
    void foreignAndForgedTokensNeverReachNativeCalls() {
        NativeCalls nativeCalls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(2);
        OpenGLGpuCompletionTracker other = nativeCalls.tracker(2);
        RGIGpuCompletion token = tracker.submit();
        RGIGpuCompletion forged = new RGIGpuCompletion() {
            @Override
            public Status getStatus() {
                throw new AssertionError("Do not trust foreign getters");
            }

            @Override
            public Throwable getFailure() {
                throw new AssertionError("Do not trust foreign getters");
            }

            @Override
            public long getSequence() {
                throw new AssertionError("Do not trust foreign getters");
            }
        };
        for (RGIGpuCompletion foreign : new RGIGpuCompletion[]{token, forged, null}) {
            assertThrows(IllegalArgumentException.class, () -> other.poll(foreign));
            assertThrows(IllegalArgumentException.class, () -> other.await(foreign, 1));
            assertThrows(IllegalArgumentException.class, () -> other.retire(foreign));
        }
        assertEquals(1, nativeCalls.waits.size());
        tracker.abandon(new Exception("loss"));
        other.close();
    }

    @Test
    void contextAbandonFailsPendingWithoutDeletingOldNativeNames() {
        NativeCalls nativeCalls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(2);
        RGIGpuCompletion pending = tracker.submit();
        nativeCalls.result = GL4.GL_ALREADY_SIGNALED;
        RGIGpuCompletion completed = tracker.submit();
        Exception lost = new Exception("old context destroyed");
        tracker.abandon(lost);
        assertEquals(Status.FAILED, pending.getStatus());
        assertSame(lost, pending.getFailure());
        assertEquals(Status.SUCCEEDED, completed.getStatus());
        assertEquals(0, tracker.liveCount());
        assertEquals(0, nativeCalls.deletes);
        tracker.close();
        assertThrows(IllegalStateException.class, tracker::submit);
        assertThrows(IllegalStateException.class, () -> tracker.poll(pending));
        assertThrows(IllegalStateException.class, () -> tracker.retire(completed));
        // Recreated trackers are new generations even if the native driver reuses an address.
        nativeCalls.nextHandle = 1;
        OpenGLGpuCompletionTracker recreated = nativeCalls.tracker(1);
        RGIGpuCompletion fresh = recreated.submit();
        assertThrows(IllegalArgumentException.class, () -> recreated.poll(pending));
        assertThrows(IllegalArgumentException.class, () -> recreated.retire(completed));
        recreated.close();
        assertEquals(Status.SUCCEEDED, fresh.getStatus());
        assertEquals(1, nativeCalls.deletes);
    }

    @Test
    void failAllPreservesSuccessfulResultsAndTheFirstFailure() {
        NativeCalls nativeCalls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(2);
        RGIGpuCompletion pending = tracker.submit();
        nativeCalls.result = GL4.GL_ALREADY_SIGNALED;
        RGIGpuCompletion completed = tracker.submit();
        Exception first = new Exception("first");
        tracker.failAll(first);
        tracker.failAll(new Exception("later"));
        assertEquals(Status.FAILED, tracker.poll(pending));
        assertSame(first, pending.getFailure());
        assertEquals(Status.SUCCEEDED, tracker.poll(completed));
        assertNull(completed.getFailure());
        assertThrows(IllegalStateException.class, tracker::submit);
        assertEquals(2, nativeCalls.waits.size());
        tracker.retire(pending);
        tracker.close();
        assertEquals(2, nativeCalls.deletes);
    }

    @Test
    void nativeWaitFailureFailsEveryPendingTokenAndStopsSubmission() {
        NativeCalls nativeCalls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(2);
        RGIGpuCompletion first = tracker.submit();
        RGIGpuCompletion second = tracker.submit();
        nativeCalls.result = GL4.GL_WAIT_FAILED;
        assertEquals(Status.FAILED, tracker.poll(first));
        assertEquals(Status.FAILED, second.getStatus());
        assertSame(first.getFailure(), second.getFailure());
        assertNotNull(first.getFailure());
        assertThrows(IllegalStateException.class, tracker::submit);
        int waits = nativeCalls.waits.size();
        assertEquals(Status.FAILED, tracker.await(second, 1_000));
        assertEquals(waits, nativeCalls.waits.size());
        tracker.close();
        assertEquals(2, nativeCalls.deletes);
    }

    @Test
    void failedOrUnknownStatusDuringSubmitReturnsAnExplicitFailedToken() {
        for (int result : new int[]{GL4.GL_WAIT_FAILED, 123456}) {
            NativeCalls nativeCalls = new NativeCalls();
            nativeCalls.result = result;
            OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(1);
            RGIGpuCompletion token = tracker.submit();
            assertEquals(Status.FAILED, token.getStatus());
            assertNotNull(token.getFailure());
            assertEquals(1, tracker.liveCount());
            assertThrows(IllegalStateException.class, tracker::submit);
            tracker.close();
        }
    }

    @Test
    void nativeJavaWaitExceptionPublishesFailureBeforePropagating() {
        NativeCalls nativeCalls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(1);
        RGIGpuCompletion token = tracker.submit();
        RuntimeException failure = new IllegalArgumentException("native query threw");
        nativeCalls.waitFailure = failure;
        assertSame(failure, assertThrows(IllegalArgumentException.class, () -> tracker.poll(token)));
        assertEquals(Status.FAILED, token.getStatus());
        assertSame(failure, token.getFailure());
        tracker.close();
    }

    @Test
    void fenceCreationFailureFailsPriorTokensWithoutLosingTheirCleanup() {
        NativeCalls nativeCalls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(2);
        RGIGpuCompletion first = tracker.submit();
        RuntimeException failure = new IllegalArgumentException("fence allocation");
        nativeCalls.createFailure = failure;
        assertSame(failure, assertThrows(IllegalArgumentException.class, tracker::submit));
        assertEquals(Status.FAILED, first.getStatus());
        assertSame(failure, first.getFailure());
        assertEquals(1, tracker.liveCount());
        assertEquals(0, nativeCalls.deletes);
        tracker.close();
        assertEquals(1, nativeCalls.deletes);
    }

    @Test
    void nullAndZeroNativeFencesAreRejectedWithoutDeletingInvalidHandles() {
        for (int invalid : new int[]{1, 2}) {
            NativeCalls nativeCalls = new NativeCalls();
            nativeCalls.invalidFence = invalid;
            OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(1);
            assertThrows(IllegalStateException.class, tracker::submit);
            assertEquals(0, tracker.liveCount());
            assertEquals(0, nativeCalls.waits.size());
            assertEquals(0, nativeCalls.deletes);
            assertThrows(IllegalStateException.class, tracker::submit);
            tracker.close();
        }
    }

    @Test
    void failedInitialSubmissionRollsBackItsUnpublishedFence() {
        NativeCalls nativeCalls = new NativeCalls();
        RuntimeException failure = new IllegalArgumentException("initial flush");
        nativeCalls.waitFailure = failure;
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(1);
        assertSame(failure, assertThrows(IllegalArgumentException.class, tracker::submit));
        assertEquals(0, tracker.liveCount());
        assertEquals(1, nativeCalls.deletes);
        tracker.close();
        assertEquals(1, nativeCalls.deletes);
    }

    @Test
    void failedRollbackRemainsOwnedUntilCloseCanRetry() {
        NativeCalls nativeCalls = new NativeCalls();
        RuntimeException failure = new IllegalArgumentException("initial flush");
        nativeCalls.waitFailure = failure;
        nativeCalls.deleteFailures = 1;
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(1);
        assertSame(failure, assertThrows(IllegalArgumentException.class, tracker::submit));
        assertEquals(1, failure.getSuppressed().length);
        assertEquals(1, tracker.liveCount());
        assertEquals(0, nativeCalls.deletes);
        tracker.close();
        assertEquals(0, tracker.liveCount());
        assertEquals(1, nativeCalls.deletes);
    }

    @Test
    void liveBudgetIncludesTerminalUnretiredTokensAndNoImplicitRetirementOccurs() {
        NativeCalls nativeCalls = new NativeCalls();
        nativeCalls.result = GL4.GL_ALREADY_SIGNALED;
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(2);
        RGIGpuCompletion first = tracker.submit();
        tracker.submit();
        assertThrows(IllegalStateException.class, tracker::submit);
        assertEquals(2, nativeCalls.creates);
        assertEquals(0, nativeCalls.deletes);
        tracker.retire(first);
        RGIGpuCompletion replacement = tracker.submit();
        assertNotEquals(first.getSequence(), replacement.getSequence());
        assertEquals(Status.SUCCEEDED, first.getStatus());
        assertEquals(2, tracker.liveCount());
        tracker.close();
        assertEquals(3, nativeCalls.deletes);
    }

    @Test
    void defaultBudgetIsFiniteAndConfiguredBudgetMustBePositive() {
        NativeCalls nativeCalls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = new OpenGLGpuCompletionTracker(
                Thread.currentThread(), nativeCalls.gl);
        for (int index = 0; index < 256; index++) {
            tracker.submit();
        }
        assertThrows(IllegalStateException.class, tracker::submit);
        assertEquals(256, nativeCalls.creates);
        tracker.abandon(new Exception("teardown"));
        assertThrows(IllegalArgumentException.class, () -> nativeCalls.tracker(0));
        assertThrows(IllegalArgumentException.class, () -> nativeCalls.tracker(-1));
    }

    @Test
    void pendingRetireAndCloseRejectBeforeAnyNativeOrLifecycleMutation() {
        NativeCalls nativeCalls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(2);
        RGIGpuCompletion first = tracker.submit();
        assertThrows(IllegalStateException.class, () -> tracker.retire(first));
        assertThrows(IllegalStateException.class, tracker::checkCanClose);
        assertThrows(IllegalStateException.class, tracker::close);
        assertEquals(1, nativeCalls.waits.size());
        assertEquals(0, nativeCalls.deletes);
        RGIGpuCompletion second = tracker.submit();
        assertEquals(Status.PENDING, second.getStatus(), "failed close must not stop submissions");
        nativeCalls.result = GL4.GL_ALREADY_SIGNALED;
        tracker.poll(first);
        tracker.poll(second);
        tracker.checkCanClose();
        assertEquals(0, nativeCalls.deletes);
        tracker.close();
        tracker.close();
        assertEquals(2, nativeCalls.deletes);
        assertThrows(IllegalStateException.class, tracker::submit);
    }

    @Test
    void closeKeepsFailedDeletionForRetryAndContinuesOtherCleanup() {
        NativeCalls nativeCalls = new NativeCalls();
        nativeCalls.result = GL4.GL_ALREADY_SIGNALED;
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(2);
        RGIGpuCompletion first = tracker.submit();
        RGIGpuCompletion second = tracker.submit();
        nativeCalls.deleteFailures = 1;
        assertThrows(IllegalStateException.class, tracker::close);
        assertEquals(1, nativeCalls.deletes);
        assertEquals(1, tracker.liveCount());
        assertThrows(IllegalStateException.class, tracker::submit);
        tracker.close();
        assertEquals(0, tracker.liveCount());
        assertEquals(2, nativeCalls.deletes);
        assertEquals(Status.SUCCEEDED, first.getStatus());
        assertEquals(Status.SUCCEEDED, second.getStatus());
    }

    @Test
    void retireFailurePoisonsPendingQueriesButKeepsItsFenceForRetry() {
        NativeCalls nativeCalls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(2);
        RGIGpuCompletion pending = tracker.submit();
        nativeCalls.result = GL4.GL_ALREADY_SIGNALED;
        RGIGpuCompletion completed = tracker.submit();
        nativeCalls.deleteFailures = 1;
        RuntimeException failure = assertThrows(IllegalStateException.class, () -> tracker.retire(completed));
        assertEquals(Status.FAILED, pending.getStatus());
        assertSame(failure, pending.getFailure());
        assertEquals(Status.SUCCEEDED, completed.getStatus());
        assertEquals(2, tracker.liveCount());
        tracker.retire(completed);
        tracker.close();
        assertEquals(2, nativeCalls.deletes);
    }

    @Test
    void nativeCallbackCannotReenterLifecycleButMayReadTokenStatus() {
        NativeCalls nativeCalls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = nativeCalls.tracker(1);
        RGIGpuCompletion token = tracker.submit();
        nativeCalls.hook = () -> {
            assertEquals(Status.PENDING, token.getStatus());
            assertEquals(1, tracker.liveCount());
            assertThrows(IllegalStateException.class, tracker::submit);
            assertThrows(IllegalStateException.class, () -> tracker.poll(token));
            assertThrows(IllegalStateException.class, () -> tracker.retire(token));
            assertThrows(IllegalStateException.class, tracker::close);
            assertThrows(IllegalStateException.class, tracker::checkCanClose);
            assertThrows(IllegalStateException.class, () -> tracker.failAll(new Exception("reentry")));
            assertThrows(IllegalStateException.class, () -> tracker.abandon(new Exception("reentry")));
        };
        tracker.poll(token);
        nativeCalls.hook = null;
        nativeCalls.result = GL4.GL_ALREADY_SIGNALED;
        assertEquals(Status.SUCCEEDED, tracker.poll(token));
        tracker.close();
    }

    @Test
    void defaultBackendCompletionAndSamplerEntrypointsFailExplicitly() {
        RGIInterface unsupported = new RGIInterface() { };
        assertThrows(UnsupportedOperationException.class, unsupported::RGISubmitGpuCompletion);
        assertThrows(UnsupportedOperationException.class, () -> unsupported.RGIPollGpuCompletion(null));
        assertThrows(UnsupportedOperationException.class, () -> unsupported.RGIWaitGpuCompletion(null, 0));
        assertThrows(UnsupportedOperationException.class, () -> unsupported.RGIRetireGpuCompletion(null));
        assertThrows(UnsupportedOperationException.class, () -> unsupported.RGICreateSamplerResource(null));
    }

    @Test
    void reservationsShareFiniteBudgetWithLiveTokensBeforeAnyNativeCall() {
        NativeCalls calls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = calls.tracker(2);
        OpenGLGpuCompletionTracker.Reservation first = tracker.tryReserve();
        OpenGLGpuCompletionTracker.Reservation second = tracker.tryReserve();
        assertNotNull(first);
        assertNotNull(second);
        assertNull(tracker.tryReserve());
        assertThrows(IllegalStateException.class, tracker::submit);
        assertThrows(IllegalStateException.class, tracker::checkCanClose);
        assertEquals(0, calls.creates);
        tracker.cancelReservation(second);
        tracker.cancelReservation(second);
        RGIGpuCompletion direct = tracker.submit();
        assertNull(tracker.tryReserve());
        RGIGpuCompletion protectedToken = tracker.submitReserved(first);
        assertEquals(2, tracker.liveCount());
        assertEquals(0, tracker.reservationCount());
        assertThrows(IllegalStateException.class, () -> tracker.submitReserved(first));
        assertThrows(IllegalStateException.class, () -> tracker.cancelReservation(first));
        calls.result = GL4.GL_ALREADY_SIGNALED;
        tracker.poll(direct);
        tracker.poll(protectedToken);
        tracker.retire(protectedToken);
        assertTrue(tracker.isRetired(protectedToken));
        OpenGLGpuCompletionTracker.Reservation replacement = tracker.tryReserve();
        assertNotNull(replacement);
        tracker.cancelReservation(replacement);
        tracker.close();
    }

    @Test
    void unusedReservationCancellationAllowsCloseWithoutNativeCalls() {
        NativeCalls calls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = calls.tracker(1);
        OpenGLGpuCompletionTracker.Reservation reservation = tracker.tryReserve();
        tracker.cancelReservation(reservation);
        assertThrows(IllegalStateException.class, () -> tracker.submitReserved(reservation));
        assertThrows(IllegalStateException.class,
                () -> tracker.quarantineReservation(reservation, new Exception("invalid")));
        tracker.close();
        assertEquals(0, calls.creates);
        assertEquals(0, calls.deletes);
    }

    @Test
    void replayFailureKeepsReservationQuarantinedUntilContextAbandon() {
        NativeCalls calls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = calls.tracker(2);
        RGIGpuCompletion prior = tracker.submit();
        OpenGLGpuCompletionTracker.Reservation reservation = tracker.tryReserve();
        Exception cause = new Exception("partial replay");
        tracker.quarantineReservation(reservation, cause);
        tracker.quarantineReservation(reservation, cause);
        assertEquals(Status.FAILED, prior.getStatus());
        assertSame(cause, prior.getFailure());
        assertEquals(1, tracker.reservationCount());
        assertThrows(IllegalStateException.class, tracker::tryReserve);
        assertThrows(IllegalStateException.class, () -> tracker.cancelReservation(reservation));
        assertThrows(IllegalStateException.class, tracker::close);
        tracker.abandon(cause);
        assertEquals(0, tracker.reservationCount());
        assertEquals(0, calls.deletes);
        assertThrows(IllegalStateException.class, () -> tracker.cancelReservation(reservation));
        tracker.close();
    }

    @Test
    void reservationSubmissionExceptionCannotFreeCapacityForUncertainGpuWork() {
        for (boolean failRollback : new boolean[]{false, true}) {
            NativeCalls calls = new NativeCalls();
            OpenGLGpuCompletionTracker tracker = calls.tracker(1);
            OpenGLGpuCompletionTracker.Reservation reservation = tracker.tryReserve();
            calls.waitFailure = new IllegalStateException("flush failed");
            calls.deleteFailures = failRollback ? 1 : 0;
            assertSame(calls.waitFailure,
                    assertThrows(IllegalStateException.class, () -> tracker.submitReserved(reservation)));
            assertEquals(1, tracker.reservationCount());
            assertEquals(failRollback ? 1 : 0, tracker.liveCount());
            assertThrows(IllegalStateException.class, tracker::close);
            assertThrows(IllegalStateException.class, tracker::tryReserve);
            tracker.quarantineReservation(reservation, calls.waitFailure);
            int deletes = calls.deletes;
            tracker.abandon(calls.waitFailure);
            assertEquals(deletes, calls.deletes);
        }
    }

    @Test
    void invalidFenceDuringReservedSubmissionLeavesAQuarantineSlot() {
        NativeCalls calls = new NativeCalls();
        calls.invalidFence = 1;
        OpenGLGpuCompletionTracker tracker = calls.tracker(1);
        OpenGLGpuCompletionTracker.Reservation reservation = tracker.tryReserve();
        assertThrows(IllegalStateException.class, () -> tracker.submitReserved(reservation));
        assertEquals(1, tracker.reservationCount());
        assertEquals(0, tracker.liveCount());
        assertThrows(IllegalStateException.class, tracker::checkCanClose);
        tracker.abandon(new Exception("teardown"));
    }

    @Test
    void reservationIdentityAndOwnerAreValidatedWithoutNativeCalls() throws Exception {
        NativeCalls calls = new NativeCalls();
        OpenGLGpuCompletionTracker tracker = calls.tracker(1);
        OpenGLGpuCompletionTracker other = calls.tracker(1);
        OpenGLGpuCompletionTracker.Reservation reservation = tracker.tryReserve();
        assertThrows(IllegalArgumentException.class, () -> other.submitReserved(reservation));
        assertThrows(IllegalArgumentException.class, () -> other.cancelReservation(reservation));
        assertThrows(IllegalArgumentException.class,
                () -> other.quarantineReservation(reservation, new Exception("foreign")));
        AtomicReference<Throwable> problem = new AtomicReference<>();
        Thread wrong = new Thread(() -> {
            try {
                assertThrows(IllegalStateException.class, tracker::tryReserve);
                assertThrows(IllegalStateException.class, () -> tracker.submitReserved(reservation));
                assertThrows(IllegalStateException.class, () -> tracker.cancelReservation(reservation));
                assertThrows(IllegalStateException.class,
                        () -> tracker.quarantineReservation(reservation, new Exception("wrong thread")));
            } catch (Throwable failure) {
                problem.set(failure);
            }
        });
        wrong.start();
        wrong.join(5000);
        assertFalse(wrong.isAlive());
        assertNull(problem.get());
        assertEquals(0, calls.creates);
        tracker.cancelReservation(reservation);
        tracker.close();
        other.close();
    }

    @Test
    void nativeCallbackCannotReenterReservationStateTransitions() {
        NativeCalls calls = new NativeCalls();
        calls.result = GL4.GL_ALREADY_SIGNALED;
        OpenGLGpuCompletionTracker tracker = calls.tracker(1);
        OpenGLGpuCompletionTracker.Reservation reservation = tracker.tryReserve();
        calls.hook = () -> {
            assertThrows(IllegalStateException.class, tracker::tryReserve);
            assertThrows(IllegalStateException.class, () -> tracker.submitReserved(reservation));
            assertThrows(IllegalStateException.class, () -> tracker.cancelReservation(reservation));
            assertThrows(IllegalStateException.class,
                    () -> tracker.quarantineReservation(reservation, new Exception("reentry")));
        };
        RGIGpuCompletion token = tracker.submitReserved(reservation);
        calls.hook = null;
        tracker.retire(token);
        tracker.close();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private static final class Wait {
        final GLFence fence;
        final int flags;
        final long timeout;

        Wait(GLFence fence, int flags, long timeout) {
            this.fence = fence;
            this.flags = flags;
            this.timeout = timeout;
        }
    }

    private static final class NativeCalls {
        final Thread owner = Thread.currentThread();
        final Set<GLFence> allocated = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<GLFence> deleted = Collections.newSetFromMap(new IdentityHashMap<>());
        final List<Wait> waits = new ArrayList<>();
        int creates;
        int deletes;
        int nextHandle = 1;
        int result = GL4.GL_TIMEOUT_EXPIRED;
        int invalidFence;
        int deleteFailures;
        RuntimeException createFailure;
        RuntimeException waitFailure;
        Runnable hook;
        final GL4 gl = (GL4) Proxy.newProxyInstance(GL4.class.getClassLoader(),
                new Class<?>[]{GL4.class}, (proxy, method, arguments) -> {
                    assertSame(owner, Thread.currentThread(), "Native calls must stay on the owner");
                    if (hook != null) {
                        hook.run();
                    }
                    switch (method.getName()) {
                        case "glFenceSync":
                            assertEquals(GL4.GL_SYNC_GPU_COMMANDS_COMPLETE, arguments[0]);
                            assertEquals(0, arguments[1]);
                            creates++;
                            if (createFailure != null) {
                                throw createFailure;
                            }
                            if (invalidFence == 1) {
                                return null;
                            }
                            GLFence fence = new GLFence(invalidFence == 2 ? 0 : nextHandle++, null);
                            allocated.add(fence);
                            return fence;
                        case "glClientWaitSync":
                            GLFence queried = (GLFence) arguments[0];
                            assertTrue(allocated.contains(queried));
                            assertFalse(deleted.contains(queried));
                            waits.add(new Wait(queried, (int) arguments[1], (long) arguments[2]));
                            if (waitFailure != null) {
                                throw waitFailure;
                            }
                            return result;
                        case "glDeleteSync":
                            GLFence retiring = (GLFence) arguments[0];
                            assertTrue(allocated.contains(retiring));
                            if (deleteFailures > 0) {
                                deleteFailures--;
                                throw new IllegalStateException("injected native delete failure");
                            }
                            assertTrue(deleted.add(retiring), "Native fence deleted twice");
                            deletes++;
                            return null;
                        default:
                            throw new AssertionError("Unexpected native call: " + method.getName());
                    }
                });

        OpenGLGpuCompletionTracker tracker(int capacity) {
            return new OpenGLGpuCompletionTracker(owner, gl, capacity);
        }

        void assertWait(int index, int flags, long timeout) {
            assertEquals(flags, waits.get(index).flags);
            assertEquals(timeout, waits.get(index).timeout);
        }
    }
}
