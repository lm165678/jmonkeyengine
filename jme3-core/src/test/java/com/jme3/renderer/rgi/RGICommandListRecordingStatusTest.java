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

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RGICommandListRecordingStatusTest {
    @Test
    void ticketStartsAtSuccessfulBeginAndRejectedBeginDoesNotReplaceIt() {
        RGICommandList list = list();
        assertNull(list.getRecordingStatus());
        list.discard();
        assertNull(list.getRecordingStatus());
        list.begin();
        RGICommandList.RecordingStatus ticket = list.getRecordingStatus();
        assertEquals(RGICommandList.State.RECORDING, ticket.getState());
        assertThrows(IllegalStateException.class, list::begin);
        assertSame(ticket, list.getRecordingStatus());
        list.seal();
        assertEquals(RGICommandList.State.SEALED, ticket.getState());
        assertThrows(IllegalStateException.class, list::begin);
        assertSame(ticket, list.getRecordingStatus());
        list.discard();
    }

    @Test
    void completedDependencySurvivesDiscardAndReuseForAnotherBatch() {
        RGICommandList list = list();
        list.begin();
        RGICommandList.RecordingStatus dependency = list.getRecordingStatus();
        list.RGIDispatch(1, 1, 1);
        list.seal();
        Trace trace = new Trace();
        trace.callback = () -> assertEquals(RGICommandList.State.EXECUTING, dependency.getState());
        list.execute(trace.context);
        assertEquals(1, trace.draws);
        assertEquals(RGICommandList.State.EXECUTED, dependency.getState());
        list.discard();
        assertEquals(RGICommandList.State.EMPTY, list.getState());
        assertEquals(RGICommandList.State.EXECUTED, dependency.getState());
        assertSame(dependency, list.getRecordingStatus());
        list.begin();
        RGICommandList.RecordingStatus subsequent = list.getRecordingStatus();
        assertNotSame(dependency, subsequent);
        assertEquals(RGICommandList.State.RECORDING, subsequent.getState());
        assertEquals(RGICommandList.State.EXECUTED, dependency.getState());
        list.discard();
        assertEquals(RGICommandList.State.EMPTY, subsequent.getState());
        assertEquals(RGICommandList.State.EXECUTED, dependency.getState());
    }

    @Test
    void reuseCannotHideFailedDependencyBehindLaterSuccessfulExecution() {
        RGICommandList list = list();
        list.begin();
        RGICommandList.RecordingStatus failed = list.getRecordingStatus();
        list.RGIDispatch(1, 1, 1);
        list.seal();
        Trace trace = new Trace();
        RuntimeException failure = new IllegalStateException("device rejected dispatch");
        trace.callback = () -> {
            throw failure;
        };
        assertSame(failure, assertThrows(IllegalStateException.class, () -> list.execute(trace.context)));
        assertEquals(RGICommandList.State.FAILED, failed.getState());
        list.discard();
        list.begin();
        RGICommandList.RecordingStatus successful = list.getRecordingStatus();
        list.seal();
        list.execute(new Trace().context);
        assertEquals(RGICommandList.State.EXECUTED, successful.getState());
        assertEquals(RGICommandList.State.FAILED, failed.getState());
        list.discard();
        assertEquals(RGICommandList.State.FAILED, failed.getState());
    }

    @Test
    void discardingRecordingOrSealedBatchPermanentlyCancelsOnlyThatTicket() {
        RGICommandList list = list();
        for (boolean seal : new boolean[]{false, true}) {
            list.begin();
            RGICommandList.RecordingStatus cancelled = list.getRecordingStatus();
            list.RGIDispatch(1, 1, 1);
            if (seal) {
                list.seal();
            }
            list.discard();
            assertEquals(RGICommandList.State.EMPTY, cancelled.getState());
            list.begin();
            list.seal();
            list.execute(new Trace().context);
            assertEquals(RGICommandList.State.EMPTY, cancelled.getState());
        }
    }

    @Test
    void cpuHoldReleaseFailureMakesExecutedCommandsFailPermanently() {
        Holds holds = new Holds();
        holds.releaseFailure = new IllegalStateException("cleanup failed");
        RGICommandList list = new RGICommandList(holds);
        list.begin();
        RGICommandList.RecordingStatus status = list.getRecordingStatus();
        list.RGISetShaderBindings(new Binding());
        list.seal();
        Trace trace = new Trace();
        assertSame(holds.releaseFailure,
                assertThrows(IllegalStateException.class, () -> list.execute(trace.context)));
        assertEquals(1, trace.binds);
        assertEquals(0, holds.live);
        assertEquals(RGICommandList.State.FAILED, status.getState());
        list.discard();
        assertEquals(RGICommandList.State.FAILED, status.getState());
    }

    @Test
    void cancelledBatchStaysCancelledWhenHoldReleaseThrows() {
        Holds holds = new Holds();
        holds.releaseFailure = new IllegalStateException("discard cleanup failed");
        RGICommandList list = new RGICommandList(holds);
        list.begin();
        RGICommandList.RecordingStatus status = list.getRecordingStatus();
        list.RGISetShaderBindings(new Binding());
        list.seal();
        assertSame(holds.releaseFailure, assertThrows(IllegalStateException.class, list::discard));
        assertEquals(0, holds.live);
        assertEquals(RGICommandList.State.EMPTY, status.getState());
        holds.releaseFailure = null;
        list.begin();
        list.seal();
        list.execute(new Trace().context);
        assertEquals(RGICommandList.State.EMPTY, status.getState());
    }

    @Test
    void capabilityFailureLeavesSameSealedTicketAvailableForRetry() {
        RGICommandList list = list();
        list.begin();
        RGICommandList.RecordingStatus status = list.getRecordingStatus();
        list.RGIReadback(new RGIReadback() { });
        list.seal();
        Trace trace = new Trace();
        assertThrows(UnsupportedOperationException.class, () -> list.execute(trace.context));
        assertSame(status, list.getRecordingStatus());
        assertEquals(RGICommandList.State.SEALED, status.getState());
        trace.readbacks = true;
        list.execute(trace.context);
        assertEquals(1, trace.reads);
        assertEquals(RGICommandList.State.EXECUTED, status.getState());
    }

    @Test
    void trackedBackpressurePreservesTicketAndHoldsUntilSuccessfulRetry() {
        GpuProvider provider = new GpuProvider();
        RGICommandList list = new RGICommandList(provider);
        list.begin();
        RGICommandList.RecordingStatus status = list.getRecordingStatus();
        list.RGISetShaderBindings(new Binding());
        list.RGIDispatch(1, 1, 1);
        list.seal();
        provider.reservationCheck = () -> assertEquals(RGICommandList.State.EXECUTING, status.getState());
        Trace trace = new Trace();
        RGIInterface device = new RGIInterface() { };
        assertNull(list.tryExecuteTrackedResources(device, trace.context));
        assertSame(status, list.getRecordingStatus());
        assertEquals(RGICommandList.State.SEALED, status.getState());
        assertEquals(1, provider.holds.live);
        assertEquals(0, trace.draws);
        provider.available = true;
        assertSame(provider.completion, list.tryExecuteTrackedResources(device, trace.context));
        assertEquals(1, trace.draws);
        assertEquals(0, provider.holds.live);
        assertEquals(RGICommandList.State.EXECUTED, status.getState());
    }

    @Test
    void trackedPreflightAndReservationErrorsDoNotMisreportExecutionFailure() {
        GpuProvider provider = new GpuProvider();
        RGICommandList list = new RGICommandList(provider);
        list.begin();
        RGICommandList.RecordingStatus status = list.getRecordingStatus();
        list.RGIReadback(new RGIReadback() { });
        list.seal();
        Trace trace = new Trace();
        RGIInterface device = new RGIInterface() { };
        assertThrows(UnsupportedOperationException.class,
                () -> list.tryExecuteTrackedResources(device, trace.context));
        assertEquals(0, provider.reservations);
        assertEquals(RGICommandList.State.SEALED, status.getState());
        trace.readbacks = true;
        provider.reservationFailure = new IllegalArgumentException("wrong device");
        assertSame(provider.reservationFailure, assertThrows(IllegalArgumentException.class,
                () -> list.tryExecuteTrackedResources(device, trace.context)));
        assertEquals(RGICommandList.State.SEALED, status.getState());
        assertEquals(0, trace.reads);
        assertEquals(1, provider.holds.live);
        list.discard();
        assertEquals(RGICommandList.State.EMPTY, status.getState());
        assertEquals(0, provider.holds.live);
    }

    @Test
    void trackedSubmissionFailurePublishesFailedAfterQuarantineAndCpuCleanup() {
        GpuProvider provider = new GpuProvider();
        provider.available = true;
        provider.submissionFailure = new IllegalStateException("submit failed");
        RGICommandList list = new RGICommandList(provider);
        list.begin();
        RGICommandList.RecordingStatus status = list.getRecordingStatus();
        list.RGISetShaderBindings(new Binding());
        list.seal();
        provider.quarantineCheck = () -> assertEquals(RGICommandList.State.EXECUTING, status.getState());
        assertSame(provider.submissionFailure, assertThrows(IllegalStateException.class,
                () -> list.tryExecuteTrackedResources(new RGIInterface() { }, new Trace().context)));
        assertEquals(1, provider.quarantines);
        assertEquals(0, provider.holds.live);
        assertEquals(RGICommandList.State.FAILED, status.getState());
        list.discard();
        list.begin();
        list.discard();
        assertEquals(RGICommandList.State.FAILED, status.getState());
    }

    @Test
    void trackedCleanupFailureAlsoKeepsFailedTicket() {
        GpuProvider provider = new GpuProvider();
        provider.available = true;
        provider.holds.releaseFailure = new IllegalStateException("CPU cleanup failed");
        RGICommandList list = new RGICommandList(provider);
        list.begin();
        RGICommandList.RecordingStatus status = list.getRecordingStatus();
        list.RGISetShaderBindings(new Binding());
        list.seal();
        assertSame(provider.holds.releaseFailure, assertThrows(IllegalStateException.class,
                () -> list.tryExecuteTrackedResources(new RGIInterface() { }, new Trace().context)));
        assertEquals(RGICommandList.State.FAILED, status.getState());
        assertEquals(0, provider.holds.live);
        list.discard();
        assertEquals(RGICommandList.State.FAILED, status.getState());
    }

    @Test
    void executedTicketDoesNotClaimPendingGpuWorkHasCompleted() {
        GpuProvider provider = new GpuProvider();
        provider.available = true;
        RGICommandList list = new RGICommandList(provider);
        list.begin();
        RGICommandList.RecordingStatus old = list.getRecordingStatus();
        list.seal();
        RGIGpuCompletion completion = list.tryExecuteTrackedResources(new RGIInterface() { }, new Trace().context);
        assertEquals(RGICommandList.State.EXECUTED, old.getState());
        assertEquals(RGIGpuCompletion.Status.PENDING, completion.getStatus());
        list.begin();
        list.discard();
        assertEquals(RGICommandList.State.EXECUTED, old.getState());
        assertEquals(RGIGpuCompletion.Status.PENDING, completion.getStatus());
    }

    @Test
    void otherThreadObservesExecutingUntilResourceCleanupFinishes() throws Exception {
        CountDownLatch releasing = new CountDownLatch(1);
        CountDownLatch allowRelease = new CountDownLatch(1);
        Holds holds = new Holds();
        holds.releaseCallback = () -> {
            releasing.countDown();
            await(allowRelease);
        };
        RGICommandList list = new RGICommandList(holds);
        list.begin();
        RGICommandList.RecordingStatus status = list.getRecordingStatus();
        list.RGISetShaderBindings(new Binding());
        list.seal();
        AtomicReference<Throwable> failed = new AtomicReference<>();
        Thread consumer = new Thread(() -> {
            try {
                list.execute(new Trace().context);
            } catch (Throwable problem) {
                failed.set(problem);
            }
        });
        consumer.start();
        try {
            assertTrue(releasing.await(5, TimeUnit.SECONDS));
            assertEquals(RGICommandList.State.EXECUTING, status.getState());
            assertThrows(IllegalStateException.class, list::discard);
            assertThrows(IllegalStateException.class, list::begin);
        } finally {
            allowRelease.countDown();
            consumer.join(5000);
        }
        assertFalse(consumer.isAlive());
        assertNull(failed.get());
        assertEquals(RGICommandList.State.EXECUTED, status.getState());
        list.discard();
        assertEquals(RGICommandList.State.EXECUTED, status.getState());
    }

    @Test
    void wrongRecordingThreadCannotCancelOrReplaceTicket() throws Exception {
        RGICommandList list = list();
        list.begin();
        RGICommandList.RecordingStatus status = list.getRecordingStatus();
        AtomicReference<Throwable> failed = new AtomicReference<>();
        Thread other = new Thread(() -> {
            try {
                assertThrows(IllegalStateException.class, list::seal);
                assertThrows(IllegalStateException.class, list::discard);
                assertThrows(IllegalStateException.class, list::begin);
                assertSame(status, list.getRecordingStatus());
                assertEquals(RGICommandList.State.RECORDING, status.getState());
            } catch (Throwable problem) {
                failed.set(problem);
            }
        });
        other.start();
        other.join(5000);
        assertFalse(other.isAlive());
        assertNull(failed.get());
        list.discard();
    }

    private static RGICommandList list() {
        return new RGICommandList(RGIResourceRetention.callerOwned());
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting for CPU test handoff");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private static final class Binding implements RGIShaderBindings {
    }

    private static final class Holds implements RGIResourceRetention {
        int live;
        RuntimeException releaseFailure;
        Runnable releaseCallback = () -> { };

        @Override
        public void retain(RGIResource resource) {
            live++;
        }

        @Override
        public void release(RGIResource resource) {
            releaseCallback.run();
            live--;
            if (releaseFailure != null) {
                throw releaseFailure;
            }
        }
    }

    private static final class Trace {
        int draws;
        int reads;
        int binds;
        boolean readbacks;
        Runnable callback = () -> { };
        final RGICommandContext context = (RGICommandContext) Proxy.newProxyInstance(
                RGICommandContext.class.getClassLoader(), new Class<?>[]{RGICommandContext.class},
                (proxy, method, arguments) -> {
                    switch (method.getName()) {
                        case "RGISupportsReadbacks":
                            return readbacks;
                        case "RGIReadback":
                            reads++;
                            callback.run();
                            return null;
                        case "RGISetShaderBindings":
                            binds++;
                            callback.run();
                            return null;
                        case "RGIDispatch":
                            draws++;
                            callback.run();
                            return null;
                        default:
                            throw new AssertionError(method.getName());
                    }
                });
    }

    private static final class GpuProvider implements RGIGpuResourceRetention {
        final Holds holds = new Holds();
        final RGIGpuCompletion completion = new RGIGpuCompletion() {
            @Override
            public Status getStatus() {
                return Status.PENDING;
            }

            @Override
            public Throwable getFailure() {
                return null;
            }

            @Override
            public long getSequence() {
                return 1;
            }
        };
        boolean available;
        int reservations;
        int quarantines;
        RuntimeException reservationFailure;
        RuntimeException submissionFailure;
        Runnable reservationCheck = () -> { };
        Runnable quarantineCheck = () -> { };

        @Override
        public RGIGpuResourceRetention openRecordingScope() {
            return new Scope();
        }

        @Override
        public void retain(RGIResource resource) {
            throw new AssertionError("Global retain is not used by a scoped list");
        }

        @Override
        public void release(RGIResource resource) {
            throw new AssertionError("Global release is not used by a scoped list");
        }

        @Override
        public void updateBuffer(RGICommands target, RGIBuffer buffer, long offset, ByteBuffer snapshot) {
            throw new AssertionError("No upload expected");
        }

        @Override
        public boolean tryBeginGpuUse(RGIInterface target) {
            throw new AssertionError("Global GPU use is not used by a scoped list");
        }

        @Override
        public RGIGpuCompletion submitGpuUse() {
            throw new AssertionError("Global submission is not used by a scoped list");
        }

        @Override
        public void failGpuUse(Throwable cause) {
            throw new AssertionError("Global quarantine is not used by a scoped list");
        }

        private final class Scope implements RGIGpuResourceRetention {
            @Override
            public RGIGpuResourceRetention openRecordingScope() {
                return new Scope();
            }

            @Override
            public void retain(RGIResource resource) {
                holds.retain(resource);
            }

            @Override
            public void release(RGIResource resource) {
                holds.release(resource);
            }

            @Override
            public void updateBuffer(RGICommands target, RGIBuffer buffer, long offset, ByteBuffer snapshot) {
                throw new AssertionError("No upload expected");
            }

            @Override
            public boolean tryBeginGpuUse(RGIInterface target) {
                reservations++;
                reservationCheck.run();
                if (reservationFailure != null) {
                    throw reservationFailure;
                }
                return available;
            }

            @Override
            public RGIGpuCompletion submitGpuUse() {
                if (submissionFailure != null) {
                    throw submissionFailure;
                }
                return completion;
            }

            @Override
            public void failGpuUse(Throwable cause) {
                quarantines++;
                quarantineCheck.run();
            }
        }
    }
}
