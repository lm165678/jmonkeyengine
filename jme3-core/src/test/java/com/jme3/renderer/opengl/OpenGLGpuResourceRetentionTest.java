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

import com.jme3.renderer.rgi.*;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** CPU-only regression for the public-resource CPU/GPU ownership boundary. */
class OpenGLGpuResourceRetentionTest {
    @Test
    void resolvingAdapterKeepsGpuOwnershipOnTheRealDevice() {
        Fixture f = new Fixture(2, 8, 2);
        RGICommandList list = f.record();
        int[] resolved = {0};
        RGICommandContext adapter = (RGICommandContext) Proxy.newProxyInstance(
                RGICommandContext.class.getClassLoader(), new Class<?>[]{RGICommandContext.class},
                (proxy, method, args) -> {
                    resolved[0]++;
                    return method.invoke(f.device, args);
                });
        f.retention.requestDestroy(f.input);
        f.retention.requestDestroy(f.buffer);
        f.onFence = () -> assertEquals(2, resolved[0]);
        RGIGpuCompletion completion = list.tryExecuteTrackedResources(f.device, adapter);
        assertEquals(2, f.commands);
        assertEquals(1, f.fences);
        f.retention.drain();
        assertTrue(f.destroyed.isEmpty());
        f.finish(completion);
        f.retention.drain();
        assertEquals(2, f.destroyed.size());
    }

    @Test
    void adapterCapabilityRejectionDoesNotReserveGpuUseOrConsumeTheList() {
        Fixture f = new Fixture(2, 8, 2);
        RGICommandList list = new RGICommandList(f.retention);
        list.begin();
        list.RGISetScissor(true, 1, 2, 3, 4);
        list.seal();
        RGICommandContext unsupported = (RGICommandContext) Proxy.newProxyInstance(
                RGICommandContext.class.getClassLoader(), new Class<?>[]{RGICommandContext.class},
                (proxy, method, args) -> {
                    assertEquals("RGISupportsRenderTargetCommands", method.getName());
                    return false;
                });
        assertThrows(UnsupportedOperationException.class,
                () -> list.tryExecuteTrackedResources(f.device, unsupported));
        assertEquals(RGICommandList.State.SEALED, list.getState());
        assertEquals(0, f.fences);
        assertEquals(0, f.retention.gpuUseCount());
        assertEquals(0, f.tracker.reservationCount());
        list.discard();
    }

    @Test
    void adapterFailureQuarantinesVersionsUntilDeviceRecovery() {
        Fixture f = new Fixture(2, 8, 2);
        RGICommandList list = f.record();
        RuntimeException failure = new IllegalStateException("Adapter failed after entering protected replay");
        RGICommandContext adapter = (RGICommandContext) Proxy.newProxyInstance(
                RGICommandContext.class.getClassLoader(), new Class<?>[]{RGICommandContext.class},
                (proxy, method, args) -> {
                    throw failure;
                });
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> list.tryExecuteTrackedResources(f.device, adapter)));
        assertEquals(RGICommandList.State.FAILED, list.getState());
        assertEquals(1, f.retention.gpuUseCount());
        assertTrue(f.destroyed.isEmpty());
        f.abandon();
        f.retention.invalidate();
        assertTrue(f.destroyed.isEmpty());
    }

    @Test
    void listReleasesCpuHoldsButProtectsTransitiveVersionsUntilNativeRetirement() {
        Fixture f = new Fixture(4, 16, 4);
        RGICommandList list = f.record();
        f.retention.requestDestroy(f.input);
        f.retention.requestDestroy(f.buffer);
        f.onCommand = () -> {
            assertEquals(1, f.retention.gpuUseCount());
            assertEquals(2, f.retention.gpuReferenceCount());
            f.retention.drain();
            assertTrue(f.destroyed.isEmpty());
        };
        RGIGpuCompletion completion = list.tryExecuteTrackedResources(f.device);
        assertEquals(RGICommandList.State.EXECUTED, list.getState());
        assertEquals(RGIGpuCompletion.Status.PENDING, completion.getStatus());
        list.begin();
        list.seal();
        list.discard();
        f.retention.drain();
        assertTrue(f.destroyed.isEmpty(), "Reusing CPU list storage must not lose GPU holds");
        assertThrows(IllegalStateException.class, f.retention::requestClose);
        assertThrows(IllegalStateException.class, f.retention::checkCanCloseGpuUses);
        f.result = GL4.GL_ALREADY_SIGNALED;
        f.tracker.poll(completion);
        assertThrows(IllegalStateException.class, () -> f.retention.completionRetired(completion));
        f.retention.drain();
        assertTrue(f.destroyed.isEmpty());
        f.retire(completion);
        f.retention.completionRetired(completion);
        f.retention.drain();
        assertEquals(2, f.destroyed.size());
        assertTrue(f.destroyed.contains(f.input));
        assertTrue(f.destroyed.contains(f.buffer));
        assertEquals(0, f.retention.gpuUseCount());
        assertEquals(0, f.retention.gpuReferenceCount());
    }

    @Test
    void activeAndCompletedUnretiredBudgetsReturnNullWithoutConsumingTheList() {
        Fixture f = new Fixture(1, 16, 4);
        RGICommandList first = f.record();
        RGICommandList second = f.record();
        RGIGpuCompletion token = first.tryExecuteTrackedResources(f.device);
        int commands = f.commands;
        assertNull(second.tryExecuteTrackedResources(f.device));
        assertEquals(RGICommandList.State.SEALED, second.getState());
        assertEquals(commands, f.commands);
        assertEquals(1, f.fences);
        f.result = GL4.GL_ALREADY_SIGNALED;
        f.tracker.poll(token);
        assertNull(second.tryExecuteTrackedResources(f.device));
        f.retire(token);
        RGIGpuCompletion next = second.tryExecuteTrackedResources(f.device);
        assertNotNull(next);
        f.retire(next);
        f.retention.requestClose();
        f.retention.drain();
        assertEquals(2, f.destroyed.size());
    }

    @Test
    void completionCapacityIsReservedBeforeCommandsAndDoesNotMutateListWhenFull() {
        Fixture f = new Fixture(4, 16, 1);
        RGIGpuCompletion standalone = f.tracker.submit();
        RGICommandList list = f.record();
        assertNull(list.tryExecuteTrackedResources(f.device));
        assertEquals(RGICommandList.State.SEALED, list.getState());
        assertEquals(0, f.commands);
        assertEquals(0, f.retention.gpuUseCount());
        f.result = GL4.GL_ALREADY_SIGNALED;
        f.tracker.poll(standalone);
        f.retire(standalone);
        f.onCommand = () -> {
            assertNull(f.tracker.tryReserve());
            assertThrows(IllegalStateException.class, f.tracker::submit);
        };
        RGIGpuCompletion token = list.tryExecuteTrackedResources(f.device);
        assertEquals(2, f.fences);
        f.retire(token);
    }

    @Test
    void resourceReferenceBudgetCountsDeduplicatedTransitiveEntriesPerUse() {
        Fixture f = new Fixture(4, 3, 4);
        RGICommandList first = f.record();
        RGICommandList second = f.record();
        RGIGpuCompletion token = first.tryExecuteTrackedResources(f.device);
        assertEquals(2, f.retention.gpuReferenceCount());
        assertNull(second.tryExecuteTrackedResources(f.device));
        assertEquals(2, f.retention.gpuReferenceCount());
        second.discard();
        f.finish(token);

        Fixture tooSmall = new Fixture(4, 1, 4);
        RGICommandList oversized = tooSmall.record();
        assertThrows(IllegalArgumentException.class, () -> oversized.tryExecuteTrackedResources(tooSmall.device));
        assertEquals(RGICommandList.State.SEALED, oversized.getState());
        assertEquals(0, tooSmall.fences);
        assertEquals(0, tooSmall.commands);
        assertEquals(0, tooSmall.retention.gpuUseCount());
        oversized.discard();
    }

    @Test
    void ownReservationAllowsOrderedUploadButOlderGpuReadsBlockMutation() {
        Fixture f = new Fixture(4, 16, 4);
        RGICommandList writer = new RGICommandList(f.retention);
        writer.begin();
        writer.RGIUpdateBufferResource(f.buffer, 0, bytes(5));
        writer.RGISetVertexInput(f.input);
        writer.seal();
        RGIGpuCompletion token = writer.tryExecuteTrackedResources(f.device);
        assertEquals(List.of(5), f.uploads);
        assertThrows(IllegalStateException.class, () -> f.retention.update(f.buffer, () -> fail("write")));
        RGIGpuResourceRetention later = f.retention.openRecordingScope();
        later.retain(f.input);
        assertThrows(IllegalStateException.class, () -> later.updateBuffer(f.device, f.buffer, 0, bytes(9)));
        f.finish(token);
        later.updateBuffer(f.device, f.buffer, 0, bytes(7));
        later.release(f.input);
        assertEquals(List.of(5, 7), f.uploads);
    }

    @Test
    void secondProtectedWriteCannotOverwriteAStillReferencedGpuVersion() {
        Fixture f = new Fixture(4, 16, 4);
        RGIGpuCompletion first = f.record().tryExecuteTrackedResources(f.device);
        RGICommandList writer = new RGICommandList(f.retention);
        writer.begin();
        writer.RGIUpdateBufferResource(f.buffer, 0, bytes(7));
        writer.seal();
        assertThrows(IllegalStateException.class, () -> writer.tryExecuteTrackedResources(f.device));
        assertEquals(RGICommandList.State.FAILED, writer.getState());
        assertTrue(f.uploads.isEmpty());
        assertEquals(2, f.retention.gpuUseCount());
        assertEquals(RGIGpuCompletion.Status.FAILED, first.getStatus());
        assertThrows(IllegalStateException.class, f.retention::checkCanCloseGpuUses);
        f.abandon();
        f.retention.invalidate();
        assertEquals(0, f.retention.gpuUseCount());
    }

    @Test
    void priorDestroyRequestStillAllowsPreviouslyCapturedProtectedUpload() {
        Fixture f = new Fixture(2, 8, 2);
        RGICommandList list = new RGICommandList(f.retention);
        list.begin();
        list.RGIUpdateBufferResource(f.buffer, 0, bytes(6));
        list.seal();
        f.retention.requestDestroy(f.buffer);
        RGIGpuCompletion token = list.tryExecuteTrackedResources(f.device);
        assertEquals(List.of(6), f.uploads);
        f.retention.drain();
        assertTrue(f.destroyed.isEmpty());
        f.finish(token);
        f.retention.drain();
        assertEquals(List.of(f.buffer), f.destroyed);
    }

    @Test
    void replayFailureQuarantinesBeforeReleasingCpuHoldsWithoutCreatingAFence() {
        Fixture f = new Fixture(4, 16, 4);
        RGICommandList list = f.record();
        RuntimeException failure = new IllegalArgumentException("draw failed");
        f.retention.requestDestroy(f.buffer);
        f.onCommand = () -> { throw failure; };
        assertSame(failure, assertThrows(IllegalArgumentException.class,
                () -> list.tryExecuteTrackedResources(f.device)));
        assertEquals(RGICommandList.State.FAILED, list.getState());
        assertEquals(0, f.fences);
        assertEquals(1, f.retention.gpuUseCount());
        assertEquals(1, f.tracker.reservationCount());
        f.retention.drain();
        assertTrue(f.destroyed.isEmpty());
        assertThrows(IllegalStateException.class, () -> f.retention.retain(f.input));
        assertThrows(IllegalStateException.class, f.tracker::close);
        list.begin();
        list.discard();
        f.abandon();
        f.retention.invalidate();
        assertEquals(0, f.syncDeletes);
        assertTrue(f.destroyed.isEmpty());
    }

    @Test
    void fenceCreationFailureKeepsGpuReferencesAndTheFiniteReservationQuarantined() {
        Fixture f = new Fixture(2, 8, 2);
        f.createFailure = new IllegalStateException("fence allocation");
        RGICommandList list = f.record();
        assertSame(f.createFailure, assertThrows(IllegalStateException.class,
                () -> list.tryExecuteTrackedResources(f.device)));
        assertEquals(RGICommandList.State.FAILED, list.getState());
        assertEquals(2, f.retention.gpuReferenceCount());
        assertEquals(1, f.tracker.reservationCount());
        assertThrows(IllegalStateException.class, f.retention::requestClose);
        assertThrows(IllegalStateException.class, f.tracker::close);
        f.abandon();
        f.retention.invalidate();
    }

    @Test
    void failedNativeCompletionRetirementDoesNotAuthorizeResourceRecycling() {
        Fixture f = new Fixture(2, 8, 2);
        RGIGpuCompletion token = f.record().tryExecuteTrackedResources(f.device);
        f.retention.requestDestroy(f.buffer);
        f.result = GL4.GL_WAIT_FAILED;
        assertEquals(RGIGpuCompletion.Status.FAILED, f.tracker.poll(token));
        f.retire(token);
        assertEquals(1, f.syncDeletes);
        assertEquals(1, f.retention.gpuUseCount());
        f.retention.drain();
        assertTrue(f.destroyed.isEmpty());
        assertThrows(IllegalStateException.class, f.retention::checkCanCloseGpuUses);
        f.abandon();
        f.retention.invalidate();
    }

    @Test
    void failedStatusDuringInitialSubmissionQuarantinesAndMarksListFailed() {
        Fixture f = new Fixture(2, 8, 2);
        f.result = GL4.GL_WAIT_FAILED;
        RGICommandList list = f.record();
        assertThrows(IllegalStateException.class, () -> list.tryExecuteTrackedResources(f.device));
        assertEquals(RGICommandList.State.FAILED, list.getState());
        assertEquals(1, f.retention.gpuUseCount());
        assertEquals(1, f.tracker.liveCount());
        assertEquals(0, f.tracker.reservationCount());
        assertThrows(IllegalStateException.class, f.retention::checkCanCloseGpuUses);
        f.abandon();
        f.retention.invalidate();
    }

    @Test
    void nativeRetirementFailureKeepsResourcesProtectedAndRetryable() {
        Fixture f = new Fixture(2, 8, 2);
        f.result = GL4.GL_ALREADY_SIGNALED;
        RGIGpuCompletion token = f.record().tryExecuteTrackedResources(f.device);
        f.retention.requestDestroy(f.buffer);
        f.deleteFailures = 1;
        assertThrows(IllegalStateException.class, () -> f.retire(token));
        assertEquals(1, f.retention.gpuUseCount());
        f.retention.drain();
        assertTrue(f.destroyed.isEmpty());
        f.retire(token);
        f.retention.drain();
        assertEquals(List.of(f.buffer), f.destroyed);
        assertEquals(1, f.syncDeletes);
    }

    @Test
    void closePreflightDoesNotRetireUntilAllCpuAndGpuUsesAreSafe() {
        Fixture f = new Fixture(2, 8, 2);
        f.result = GL4.GL_ALREADY_SIGNALED;
        RGIGpuCompletion token = f.record().tryExecuteTrackedResources(f.device);
        RGICommandList queued = f.record();
        assertThrows(IllegalStateException.class, f.retention::checkCanCloseGpuUses);
        assertEquals(0, f.syncDeletes);
        queued.discard();
        f.retention.checkCanCloseGpuUses();
        f.tracker.checkCanClose();
        assertEquals(0, f.syncDeletes);
        f.retention.retireCompletedGpuUses();
        assertEquals(1, f.syncDeletes);
        assertEquals(0, f.retention.gpuUseCount());
        f.retention.requestClose();
        f.retention.drain();
        f.tracker.close();
        assertEquals(2, f.destroyed.size());
        assertEquals(RGIGpuCompletion.Status.SUCCEEDED, token.getStatus());
    }

    @Test
    void contextLossFreezesOldGenerationWhileProducerDiscardsWithoutNativeDeletion() throws Exception {
        Fixture f = new Fixture(2, 8, 2);
        RGICommandList queued = f.record();
        RGIGpuCompletion token = f.record().tryExecuteTrackedResources(f.device);
        f.retention.requestDestroy(f.buffer);
        f.abandon();
        assertThrows(IllegalStateException.class, f.retention::invalidate);
        assertEquals(RGIGpuCompletion.Status.FAILED, token.getStatus());
        assertThrows(IllegalStateException.class, () -> f.retention.retain(f.input));
        assertThrows(IllegalStateException.class, () -> f.retention.update(f.buffer, () -> fail("old write")));
        FutureTask<Void> discard = new FutureTask<>(() -> {
            queued.discard();
            return null;
        });
        Thread producer = new Thread(discard, "Discard lost GPU generation");
        producer.start();
        discard.get(5, TimeUnit.SECONDS);
        producer.join(5000);
        assertFalse(producer.isAlive());
        f.retention.drain();
        assertTrue(f.destroyed.isEmpty());
        assertEquals(0, f.syncDeletes);
        f.retention.invalidate();
        assertThrows(IllegalStateException.class, () -> f.retention.openRecordingScope().tryBeginGpuUse(f.device));
        RGIBuffer fresh = new RGIBuffer() { };
        assertThrows(IllegalStateException.class, () -> f.retention.register(fresh));
        OpenGLResourceRetention current = new OpenGLResourceRetention(Thread.currentThread(), f.destroyed::add);
        current.register(fresh);
        current.requestDestroy(fresh);
        current.drain();
        assertEquals(List.of(fresh), f.destroyed);
        assertThrows(IllegalArgumentException.class, () -> f.retention.retain(f.buffer));
    }

    @Test
    void oldExecuteDoesNotReserveOrSubmitGpuCompletions() {
        Fixture f = new Fixture(2, 8, 2);
        f.retention.configureGpuTracking(() -> { throw new AssertionError("Opt-in only"); }, 1, 1);
        RGICommandList list = f.record();
        list.executeResources(f.device);
        assertEquals(RGICommandList.State.EXECUTED, list.getState());
        assertEquals(0, f.fences);
        assertEquals(0, f.retention.gpuUseCount());
        f.retention.update(f.buffer, () -> { });
    }

    @Test
    void preflightFailureAndForeignDeviceDoNotConsumeCommandsOrCpuHolds() {
        Fixture f = new Fixture(2, 8, 2);
        RGICommandList list = f.record();
        Fixture foreign = new Fixture(2, 8, 2);
        assertThrows(IllegalArgumentException.class, () -> list.tryExecuteTrackedResources(foreign.device));
        assertEquals(RGICommandList.State.SEALED, list.getState());
        assertEquals(0, f.commands);
        assertEquals(0, foreign.commands);
        assertThrows(IllegalStateException.class, () -> f.retention.update(f.buffer, () -> fail("hold lost")));
        list.discard();
        f.retention.update(f.buffer, () -> { });
    }

    @Test
    void wrongDeviceThreadCannotReserveSubmitRetireOrAbandon() throws Exception {
        Fixture f = new Fixture(2, 8, 2);
        RGICommandList list = f.record();
        FutureTask<Void> wrong = new FutureTask<>(() -> {
            assertThrows(IllegalStateException.class, () -> list.tryExecuteTrackedResources(f.device));
            assertEquals(RGICommandList.State.SEALED, list.getState());
            assertThrows(IllegalStateException.class, () -> f.retention.completionRetired(null));
            assertThrows(IllegalStateException.class, f.retention::retireCompletedGpuUses);
            assertThrows(IllegalStateException.class, f.retention::checkCanCloseGpuUses);
            assertThrows(IllegalStateException.class, () -> f.retention.abandonGpuGeneration(new Exception("wrong")));
            return null;
        });
        Thread worker = new Thread(wrong, "Wrong GPU owner");
        worker.start();
        wrong.get(5, TimeUnit.SECONDS);
        worker.join(5000);
        assertFalse(worker.isAlive());
        assertEquals(0, f.fences);
        list.discard();
    }

    @Test
    void trackerFactoryFailureRollsBackPreflightAndCallbackCannotDiscardExecutingList() {
        Fixture f = new Fixture(2, 8, 2);
        RGICommandList list = f.record();
        f.retention.configureGpuTracking(() -> {
            assertEquals(RGICommandList.State.EXECUTING, list.getState());
            assertThrows(IllegalStateException.class, list::discard);
            assertThrows(IllegalStateException.class, f.retention::requestClose);
            throw new IllegalStateException("factory unavailable");
        }, 2, 8);
        assertThrows(IllegalStateException.class, () -> list.tryExecuteTrackedResources(f.device));
        assertEquals(RGICommandList.State.SEALED, list.getState());
        assertEquals(0, f.retention.gpuUseCount());
        f.retention.configureGpuTracking(() -> f.tracker, 2, 8);
        f.finish(list.tryExecuteTrackedResources(f.device));
    }

    @Test
    void nativeCompletionCallbackCannotReenterDeviceMutationOrChangeActiveScope() {
        Fixture f = new Fixture(2, 8, 2);
        RGIGpuResourceRetention scope = f.retention.openRecordingScope();
        scope.retain(f.input);
        assertTrue(scope.tryBeginGpuUse(f.device));
        assertThrows(IllegalStateException.class, () -> scope.release(f.input));
        assertThrows(IllegalStateException.class, scope::tryReleaseRecordingScope);
        assertThrows(IllegalStateException.class, () -> scope.retain(f.input));
        f.onFence = () -> {
            assertThrows(IllegalStateException.class, f.retention::requestClose);
            assertThrows(IllegalStateException.class, () -> f.retention.requestDestroy(f.buffer));
            assertThrows(IllegalStateException.class, () -> scope.submitGpuUse());
            assertThrows(IllegalStateException.class, () -> scope.failGpuUse(new Exception("reentry")));
            assertThrows(IllegalStateException.class, () -> scope.tryBeginGpuUse(f.device));
            assertThrows(IllegalStateException.class, scope::tryReleaseRecordingScope);
        };
        RGIGpuCompletion token = scope.submitGpuUse();
        scope.release(f.input);
        f.finish(token);
    }

    @Test
    void anotherProducerCanRecordDuringNativeSubmissionWithoutRegistryLockBeingHeld() {
        Fixture f = new Fixture(2, 8, 2);
        RGICommandList list = f.record();
        f.onFence = () -> {
            FutureTask<Void> retain = new FutureTask<>(() -> {
                RGIGpuResourceRetention scope = f.retention.openRecordingScope();
                scope.retain(f.input);
                scope.release(f.input);
                return null;
            });
            Thread producer = new Thread(retain, "Concurrent producer during native fence");
            producer.start();
            try {
                retain.get(5, TimeUnit.SECONDS);
                producer.join(5000);
                assertFalse(producer.isAlive());
            } catch (Exception problem) {
                throw new AssertionError(problem);
            }
        };
        f.finish(list.tryExecuteTrackedResources(f.device));
    }

    @Test
    void emptyBatchStillUsesFiniteCompletionBudget() {
        Fixture f = new Fixture(1, 8, 2);
        RGICommandList first = new RGICommandList(f.retention);
        first.begin();
        first.seal();
        RGIGpuCompletion token = first.tryExecuteTrackedResources(f.device);
        assertEquals(1, f.retention.gpuUseCount());
        assertEquals(0, f.retention.gpuReferenceCount());
        RGICommandList second = new RGICommandList(f.retention);
        second.begin();
        second.seal();
        assertNull(second.tryExecuteTrackedResources(f.device));
        second.discard();
        f.finish(token);
    }

    @Test
    void unsupportedRetentionOrMissingResourceCommandsFailBeforeConsumingList() {
        Fixture f = new Fixture(2, 8, 2);
        RGICommandList plain = new RGICommandList(new RGIResourceRetention() {
            @Override
            public void retain(RGIResource resource) {
                fail("No resource commands were recorded");
            }

            @Override
            public void release(RGIResource resource) {
                fail("No resource commands were recorded");
            }
        });
        plain.begin();
        plain.RGIDrawPrimitive(0, 3, 1);
        plain.seal();
        assertThrows(UnsupportedOperationException.class, () -> plain.tryExecuteTrackedResources(f.device));
        assertEquals(RGICommandList.State.SEALED, plain.getState());
        plain.discard();
        RGICommandList upload = new RGICommandList(f.retention);
        upload.begin();
        upload.RGIUpdateBufferResource(f.buffer, 0, bytes(3));
        upload.seal();
        f.supportsResources = false;
        assertThrows(UnsupportedOperationException.class, () -> upload.tryExecuteTrackedResources(f.device));
        assertEquals(RGICommandList.State.SEALED, upload.getState());
        assertEquals(0, f.fences);
        assertEquals(0, f.commands);
        assertTrue(f.uploads.isEmpty());
        upload.discard();
    }

    @Test
    void trackerFailureBetweenReservationAndSubmissionKeepsProtectedVersions() {
        Fixture f = new Fixture(2, 8, 2);
        RGIGpuResourceRetention scope = f.retention.openRecordingScope();
        scope.retain(f.input);
        assertTrue(scope.tryBeginGpuUse(f.device));
        f.tracker.failAll(new Exception("device failure after partial replay"));
        assertThrows(IllegalStateException.class, scope::submitGpuUse);
        scope.release(f.input);
        assertEquals(1, f.retention.gpuUseCount());
        assertEquals(1, f.tracker.reservationCount());
        assertEquals(0, f.fences);
        assertThrows(IllegalStateException.class, f.retention::checkCanCloseGpuUses);
        f.abandon();
        f.retention.invalidate();
    }

    @Test
    void multipleSubmissionsShareVersionUntilEveryCompletionRetires() {
        Fixture f = new Fixture(3, 8, 3);
        RGIGpuCompletion first = f.record().tryExecuteTrackedResources(f.device);
        RGIGpuCompletion second = f.record().tryExecuteTrackedResources(f.device);
        f.retention.requestDestroy(f.input);
        f.retention.requestDestroy(f.buffer);
        assertEquals(4, f.retention.gpuReferenceCount());
        f.finish(second);
        assertEquals(2, f.retention.gpuReferenceCount());
        f.retention.drain();
        assertTrue(f.destroyed.isEmpty());
        f.finish(first);
        f.retention.drain();
        assertEquals(2, f.destroyed.size());
        assertEquals(0, f.retention.gpuUseCount());
    }

    @Test
    void gpuRetirementStillWaitsForLaterCpuReadersBeforeNativeDestruction() {
        Fixture f = new Fixture(2, 8, 2);
        RGIGpuCompletion token = f.record().tryExecuteTrackedResources(f.device);
        RGICommandList later = f.record();
        f.retention.requestDestroy(f.buffer);
        f.finish(token);
        f.retention.drain();
        assertTrue(f.destroyed.isEmpty());
        later.discard();
        f.retention.drain();
        assertEquals(List.of(f.buffer), f.destroyed);
    }

    @Test
    void providerRequiresIndependentScopesAndRejectsAbsentTrackingWithoutSideEffects() {
        Fixture f = new Fixture(2, 8, 2);
        assertThrows(IllegalStateException.class, () -> f.retention.tryBeginGpuUse(f.device));
        assertThrows(IllegalStateException.class, f.retention::submitGpuUse);
        assertThrows(IllegalStateException.class, () -> f.retention.failGpuUse(new Exception("scope required")));
        OpenGLResourceRetention absent = new OpenGLResourceRetention(Thread.currentThread(), ignored -> { }, f.device);
        RGIGpuResourceRetention scope = absent.openRecordingScope();
        assertThrows(UnsupportedOperationException.class, () -> scope.tryBeginGpuUse(f.device));
        assertThrows(IllegalStateException.class, scope::submitGpuUse);
        absent.requestClose();
        assertEquals(0, f.fences);
        assertEquals(0, f.commands);
    }

    @Test
    void devicePreflightCallbacksCannotDiscardOrRecursivelyExecuteTheSealedBatch() {
        Fixture f = new Fixture(2, 8, 2);
        RGICommandList list = new RGICommandList(f.retention);
        list.begin();
        list.RGIUpdateBufferResource(f.buffer, 0, bytes(4));
        list.seal();
        f.onPreflight = () -> {
            assertEquals(RGICommandList.State.EXECUTING, list.getState());
            assertThrows(IllegalStateException.class, list::discard);
            assertThrows(IllegalStateException.class, list::begin);
            assertThrows(IllegalStateException.class, () -> list.tryExecuteTrackedResources(f.device));
        };
        f.finish(list.tryExecuteTrackedResources(f.device));
        assertEquals(List.of(4), f.uploads);
        assertEquals(RGICommandList.State.EXECUTED, list.getState());
    }

    private static ByteBuffer bytes(int value) {
        return ByteBuffer.allocateDirect(1).put((byte) value).flip();
    }

    private static final class Fixture {
        final Thread owner = Thread.currentThread();
        final RGIBuffer buffer = new RGIBuffer() { };
        final RGIVertexInput input = new RGIVertexInput() { };
        final List<RGIResource> destroyed = new ArrayList<>();
        final List<Integer> uploads = new ArrayList<>();
        int commands;
        int fences;
        int syncDeletes;
        int deleteFailures;
        int result = GL4.GL_TIMEOUT_EXPIRED;
        boolean supportsResources = true;
        RuntimeException createFailure;
        Runnable onCommand = () -> { };
        Runnable onFence = () -> { };
        Runnable onPreflight = () -> { };
        final RGIInterface device;
        final OpenGLResourceRetention retention;
        final OpenGLGpuCompletionTracker tracker;

        Fixture(int uses, int references, int completions) {
            device = (RGIInterface) Proxy.newProxyInstance(RGIInterface.class.getClassLoader(),
                    new Class<?>[]{RGIInterface.class, RGICommandContext.class}, (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "RGIGetCommandContext":
                                onPreflight.run();
                                return proxy;
                            case "RGISupportsResourceCommands":
                                onPreflight.run();
                                return supportsResources;
                            case "RGISetVertexInput":
                            case "RGIDrawPrimitive":
                                commands++;
                                onCommand.run();
                                return null;
                            case "RGIUpdateBufferResource":
                                upload((RGIBuffer) args[0], (ByteBuffer) args[2]);
                                return null;
                            default:
                                throw new AssertionError("Unexpected device call: " + method.getName());
                        }
                    });
            retention = new OpenGLResourceRetention(owner, destroyed::add, device);
            GL4 gl = (GL4) Proxy.newProxyInstance(GL4.class.getClassLoader(),
                    new Class<?>[]{GL4.class}, (proxy, method, args) -> {
                        assertSame(owner, Thread.currentThread());
                        switch (method.getName()) {
                            case "glFenceSync":
                                onFence.run();
                                fences++;
                                if (createFailure != null) {
                                    throw createFailure;
                                }
                                return new GLFence(fences, null);
                            case "glClientWaitSync":
                                return result;
                            case "glDeleteSync":
                                if (deleteFailures-- > 0) {
                                    throw new IllegalStateException("delete failed");
                                }
                                syncDeletes++;
                                return null;
                            default:
                                throw new AssertionError("Unexpected native call: " + method.getName());
                        }
                    });
            tracker = new OpenGLGpuCompletionTracker(owner, gl, completions);
            retention.configureGpuTracking(() -> tracker, uses, references);
            retention.register(buffer);
            retention.register(input, buffer);
        }

        RGICommandList record() {
            RGICommandList list = new RGICommandList(retention);
            list.begin();
            list.RGISetVertexInput(input);
            list.RGIDrawPrimitive(0, 3, 1);
            list.seal();
            return list;
        }

        private void upload(RGIBuffer target, ByteBuffer bytes) {
            retention.update(target, () -> uploads.add((int) bytes.get(0)));
        }

        void retire(RGIGpuCompletion token) {
            tracker.retire(token);
            retention.completionRetired(token);
        }

        void finish(RGIGpuCompletion token) {
            result = GL4.GL_ALREADY_SIGNALED;
            tracker.poll(token);
            retire(token);
        }

        void abandon() {
            Exception failure = new Exception("context lost");
            retention.abandonGpuGeneration(failure);
            tracker.abandon(failure);
        }
    }
}
