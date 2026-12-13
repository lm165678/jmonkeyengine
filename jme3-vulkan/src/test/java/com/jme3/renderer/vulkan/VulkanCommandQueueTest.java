/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.renderer.rgi.RGIGpuCompletion.Status;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanCommandQueueTest {
    @Test
    void completedSnapshotNeverPollsOrAcceptsUnsubmittedUse() {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 3, 8);
        assertTrue(queue.wasPrefixCompleted(0));
        queue.begin();
        long first = queue.currentPrefix();
        assertFalse(queue.wasPrefixCompleted(first));
        queue.submit();
        nativeQueue.signaled[0] = true;
        int calls = nativeQueue.operations.size();
        assertFalse(queue.wasPrefixCompleted(first));
        assertEquals(calls, nativeQueue.operations.size());
        queue.poll();
        assertTrue(queue.wasPrefixCompleted(first));
        queue.begin();
        assertFalse(queue.wasPrefixCompleted(queue.currentPrefix()));
        queue.fail(new IllegalStateException("lost"));
        assertThrows(IllegalStateException.class, () -> queue.wasPrefixCompleted(first));
    }

    @Test
    void retirementDoesNotSubmitOrWaitAndProtectsUnsubmittedCommands() {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 3, 8);
        List<String> released = new ArrayList<>();
        queue.begin();
        queue.releaseAfterCurrentCommands(() -> released.add("first"));
        queue.poll();
        assertTrue(released.isEmpty());
        assertEquals(List.of("begin0"), nativeQueue.operations);
        queue.submit();
        queue.poll();
        assertTrue(released.isEmpty());
        nativeQueue.signaled[0] = true;
        queue.poll();
        queue.poll();
        assertEquals(List.of("first"), released);
        assertFalse(nativeQueue.operations.stream().anyMatch(op -> op.endsWith(":-1")));
    }

    @Test
    void laterRecordingDoesNotDelayEarlierRetirement() {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 3, 8);
        List<Integer> released = new ArrayList<>();
        queue.begin();
        queue.submit();
        queue.releaseAfterCurrentCommands(() -> released.add(1));
        queue.begin();
        queue.releaseAfterCurrentCommands(() -> released.add(2));
        nativeQueue.signaled[0] = true;
        queue.poll();
        assertEquals(List.of(1), released);
        queue.submit();
        nativeQueue.signaled[1] = true;
        queue.poll();
        assertEquals(List.of(1, 2), released);
    }

    @Test
    void slotBackpressureReclaimsOnlyCompletedRetirements() {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 2, 8);
        List<Integer> released = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            queue.begin();
            int value = i;
            queue.releaseAfterCurrentCommands(() -> released.add(value));
            queue.submit();
        }
        assertTrue(released.isEmpty());
        queue.begin();
        assertEquals(List.of(0), released);
        queue.waitIdle();
        assertEquals(List.of(0, 1), released);
    }

    @Test
    void unusedStorageReleasesImmediatelyButFailedQueueWaitsForConfirmedDeviceTeardown() {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 3, 8);
        List<Integer> released = new ArrayList<>();
        queue.releaseAfterCurrentCommands(() -> released.add(0));
        assertEquals(List.of(0), released);
        queue.begin();
        queue.releaseAfterCurrentCommands(() -> released.add(1));
        RuntimeException lost = new IllegalStateException("device lost");
        queue.fail(lost);
        assertThrows(IllegalStateException.class, queue::poll);
        assertEquals(List.of(0), released);
        queue.closeAfterDeviceIdle(lost);
        assertEquals(List.of(0, 1), released);
    }

    private static final class Native implements VulkanCommandQueue.NativeQueue {
        final boolean[] pending = new boolean[3];
        final boolean[] signaled = new boolean[3];
        final List<String> operations = new ArrayList<>();
        RuntimeException submitFailure;
        RuntimeException waitFailure;
        RuntimeException beginFailure;

        @Override
        public void begin(int slot) {
            assertFalse(pending[slot], "Reset while a native fence is pending");
            operations.add("begin" + slot);
            if (beginFailure != null) {
                throw beginFailure;
            }
        }

        @Override
        public void submit(int slot) {
            assertFalse(pending[slot]);
            pending[slot] = true;
            signaled[slot] = false;
            operations.add("submit" + slot);
            if (submitFailure != null) {
                throw submitFailure;
            }
        }

        @Override
        public boolean await(int slot, long timeout) {
            operations.add("wait" + slot + ":" + timeout);
            if (waitFailure != null) {
                throw waitFailure;
            }
            if (timeout == -1 || signaled[slot]) {
                pending[slot] = false;
                return true;
            }
            return false;
        }
    }

    @Test
    void threeSubmissionsOverlapAndFourthRecordingWaitsOnlyForItsSlot() {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 3, 8);
        RGIGpuCompletion first = null;
        for (int i = 0; i < 3; i++) {
            assertEquals(i, queue.begin());
            assertEquals(i, queue.begin());
            RGIGpuCompletion completion = queue.submitCompletion();
            assertEquals(Status.PENDING, completion.getStatus());
            if (first == null) {
                first = completion;
            }
        }
        assertEquals(List.of("begin0", "submit0", "begin1", "submit1", "begin2", "submit2"), nativeQueue.operations);
        assertEquals(0, queue.begin());
        assertEquals(List.of("wait0:-1", "begin0"), nativeQueue.operations.subList(6, 8));
        assertEquals(Status.SUCCEEDED, first.getStatus());
        queue.submit();
        assertEquals(Status.SUCCEEDED, first.getStatus(), "A recycled native fence cannot reset an old token");
        queue.retire(first);
        queue.retire(first);
    }

    @Test
    void laterCompletionDoesNotAuthorizeResettingAnUnobservedEarlierFence() {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 3, 8);
        queue.begin();
        RGIGpuCompletion first = queue.submitCompletion();
        queue.begin();
        RGIGpuCompletion second = queue.submitCompletion();
        nativeQueue.signaled[1] = true;
        assertEquals(Status.SUCCEEDED, queue.await(second, 0));
        assertEquals(Status.SUCCEEDED, first.getStatus());
        queue.begin();
        queue.submit();
        queue.begin();
        assertTrue(nativeQueue.operations.contains("wait0:-1"));
    }

    @Test
    void boundedPollTimeoutAndRetirementNeverSubmitOrDrain() {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 3, 8);
        RGIGpuCompletion token = queue.submitCompletion();
        assertEquals(List.of("begin0", "submit0"), nativeQueue.operations);
        assertEquals(Status.PENDING, queue.await(token, 0));
        assertEquals(Status.PENDING, queue.await(token, 1000));
        assertThrows(IllegalStateException.class, () -> queue.retire(token));
        assertThrows(IllegalArgumentException.class, () -> queue.await(token, -1));
        assertThrows(IllegalArgumentException.class, () -> queue.await(token, RGIGpuCompletion.MAX_WAIT_NANOS + 1));
        assertEquals(List.of("begin0", "submit0", "wait0:0", "wait0:1000"), nativeQueue.operations);
        nativeQueue.signaled[0] = true;
        assertEquals(Status.SUCCEEDED, queue.await(token, 0));
        int calls = nativeQueue.operations.size();
        queue.retire(token);
        assertEquals(Status.SUCCEEDED, queue.await(token, 0));
        assertEquals(calls, nativeQueue.operations.size());
    }

    @Test
    void multipleTokensCoverOneSubmittedPrefixWithoutExtraNativeSubmissions() {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 3, 8);
        RGIGpuCompletion first = queue.submitCompletion();
        RGIGpuCompletion second = queue.submitCompletion();
        assertTrue(second.getSequence() > first.getSequence());
        assertEquals(2, nativeQueue.operations.size());
        nativeQueue.signaled[0] = true;
        queue.await(second, 0);
        assertEquals(Status.SUCCEEDED, first.getStatus());
        assertEquals(Status.SUCCEEDED, second.getStatus());
    }

    @Test
    void unretiredTokensConsumeBudgetWithoutDiscardingUnsubmittedCommands() {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 3, 1);
        RGIGpuCompletion first = queue.submitCompletion();
        nativeQueue.signaled[0] = true;
        queue.await(first, 0);
        queue.begin();
        int calls = nativeQueue.operations.size();
        assertThrows(IllegalStateException.class, queue::submitCompletion);
        assertEquals(calls, nativeQueue.operations.size());
        queue.retire(first);
        RGIGpuCompletion second = queue.submitCompletion();
        assertEquals("submit1", nativeQueue.operations.get(nativeQueue.operations.size() - 1));
        assertEquals(Status.PENDING, second.getStatus());
    }

    @Test
    void waitDrainsAllPendingSlotsAndIncludesCurrentlyRecordedCommands() {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 3, 8);
        RGIGpuCompletion token = queue.submitCompletion();
        queue.begin();
        queue.submit();
        queue.begin();
        queue.waitIdle();
        assertEquals(Status.SUCCEEDED, token.getStatus());
        for (boolean pending : nativeQueue.pending) {
            assertFalse(pending);
        }
        int calls = nativeQueue.operations.size();
        queue.waitIdle();
        assertEquals(calls, nativeQueue.operations.size());
    }

    @Test
    void nativeSubmissionFailurePoisonsPendingTokensAndPreventsPoolReuse() {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 3, 8);
        RGIGpuCompletion token = queue.submitCompletion();
        queue.begin();
        nativeQueue.submitFailure = new IllegalStateException("device lost");
        assertSame(nativeQueue.submitFailure, assertThrows(IllegalStateException.class, queue::submit));
        assertEquals(Status.FAILED, token.getStatus());
        assertSame(nativeQueue.submitFailure, token.getFailure());
        int calls = nativeQueue.operations.size();
        assertThrows(IllegalStateException.class, queue::begin);
        assertThrows(IllegalStateException.class, queue::waitIdle);
        assertThrows(IllegalStateException.class, queue::submitCompletion);
        assertEquals(Status.FAILED, queue.await(token, 0));
        queue.retire(token);
        assertEquals(calls, nativeQueue.operations.size());
        queue.closeAfterDeviceIdle(null);
        assertEquals(Status.FAILED, token.getStatus());
    }

    @Test
    void queryFailurePublishesFailureWithoutFalselyCompletingOtherSlots() {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 3, 8);
        RGIGpuCompletion first = queue.submitCompletion();
        queue.begin();
        RGIGpuCompletion second = queue.submitCompletion();
        nativeQueue.waitFailure = new IllegalStateException("query failed");
        assertThrows(IllegalStateException.class, () -> queue.await(second, 0));
        assertEquals(Status.FAILED, first.getStatus());
        assertEquals(Status.FAILED, second.getStatus());
        assertTrue(nativeQueue.pending[0]);
        assertTrue(nativeQueue.pending[1]);
    }

    @Test
    void resetFailureCannotResumeTheSameGeneration() {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 3, 8);
        nativeQueue.beginFailure = new IllegalStateException("reset failed");
        assertThrows(IllegalStateException.class, queue::begin);
        nativeQueue.beginFailure = null;
        assertThrows(IllegalStateException.class, queue::begin);
        assertEquals(List.of("begin0"), nativeQueue.operations);
    }

    @Test
    void tokensAreReadOnlyAcrossThreadsAndForeignGenerationsAreRejected() throws Exception {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 3, 8);
        RGIGpuCompletion token = queue.submitCompletion();
        VulkanCommandQueue foreign = new VulkanCommandQueue(new Native(), 3, 8);
        assertThrows(IllegalArgumentException.class, () -> foreign.await(token, 0));
        assertThrows(IllegalArgumentException.class, () -> foreign.retire(token));
        assertThrows(IllegalArgumentException.class, () -> queue.await(null, 0));
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            try {
                assertTrue(token.getSequence() > 0);
                assertEquals(Status.PENDING, token.getStatus());
                assertNull(token.getFailure());
                assertThrows(IllegalStateException.class, queue::begin);
                assertThrows(IllegalStateException.class, () -> queue.await(token, 0));
                assertThrows(IllegalStateException.class, () -> queue.retire(token));
            } catch (Throwable problem) {
                error.set(problem);
            }
        });
        reader.start();
        reader.join(5000);
        assertFalse(reader.isAlive());
        assertNull(error.get());
        queue.closeAfterDeviceIdle(null);
        assertEquals(Status.SUCCEEDED, token.getStatus());
        assertThrows(IllegalStateException.class, queue::begin);
        assertThrows(IllegalStateException.class, () -> queue.await(token, 0));
    }

    @Test
    void deviceLossOnClosePreservesSuccessfulTokensAndFailsPendingTokens() {
        Native nativeQueue = new Native();
        VulkanCommandQueue queue = new VulkanCommandQueue(nativeQueue, 3, 8);
        RGIGpuCompletion first = queue.submitCompletion();
        nativeQueue.signaled[0] = true;
        queue.await(first, 0);
        queue.begin();
        RGIGpuCompletion second = queue.submitCompletion();
        RuntimeException lost = new IllegalStateException("lost");
        queue.closeAfterDeviceIdle(lost);
        assertEquals(Status.SUCCEEDED, first.getStatus());
        assertEquals(Status.FAILED, second.getStatus());
        assertSame(lost, second.getFailure());
    }
}
