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

import com.jme3.renderer.rgi.RGICommandContext;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIResourceRetention;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyProfilingQueriesTest {
    @Test
    void cancelledActiveRecordingCanCloseAndReleaseWithoutNativeWork() {
        Fake bridge = new Fake();
        var timers = timers(bridge, 1, 1);
        int id = timers.generateTasks(1)[0];
        var list = recording();
        var measurement = timers.start(id, list.getRecordingStatus());
        list.discard();
        assertArrayEquals(new LegacyProfilingQueries.Measurement[]{measurement}, timers.closeProducer());
        timers.finishDeviceCleanup();
        assertEquals(0, timers.liveMeasurements());
        assertEquals(0, bridge.calls);
    }

    @Test
    void producerPollingAndReadingOnlyUsePublishedResultsWithoutNativeCalls() {
        Fake bridge = new Fake();
        var timers = timers(bridge, 2, 4);
        int id = timers.generateTasks(1)[0];
        var list = recording();
        var measurement = timers.start(id, list.getRecordingStatus());
        assertTrue(timers.isActive());
        assertSame(measurement, timers.stop(list.getRecordingStatus()));
        assertFalse(timers.isActive());
        for (int i = 0; i < 1000; i++) {
            assertFalse(timers.isReady(id));
        }
        assertThrows(IllegalStateException.class, () -> timers.time(id));
        assertEquals(0, bridge.calls);
        timers.begin(measurement);
        timers.end(measurement);
        complete(list);
        timers.poll();
        assertEquals(0, bridge.timeReads);
        bridge.ready = true;
        timers.poll();
        int callsBefore = bridge.calls;
        for (int i = 0; i < 1000; i++) {
            assertTrue(timers.isReady(id));
            assertEquals(123, timers.time(id));
        }
        assertFalse(timers.consumeDisjoint());
        assertEquals(callsBefore, bridge.calls);
        timers.destroy(measurement);
    }

    @Test
    void gpuRetirementBeforeQueryAvailabilityDoesNotDiscardTheNormalResultOrRefundCapacity() {
        Fake bridge = new Fake();
        var timers = timers(bridge, 1, 1);
        int id = timers.generateTasks(1)[0];
        var list = recording();
        var measurement = timers.start(id, list.getRecordingStatus());
        timers.stop(list.getRecordingStatus());
        timers.begin(measurement);
        timers.end(measurement);
        complete(list);
        timers.destroy(measurement);
        assertEquals(1, timers.liveMeasurements());
        assertEquals(0, bridge.deleted.size());
        timers.poll();
        assertFalse(timers.isReady(id));
        bridge.ready = true;
        timers.poll();
        assertEquals(0, timers.liveMeasurements());
        assertEquals(List.of(1), bridge.deleted);
        assertEquals(123, timers.time(id));
        var next = recording();
        var replacement = timers.start(id, next.getRecordingStatus());
        timers.stop(next.getRecordingStatus());
        timers.begin(replacement);
        timers.end(replacement);
        complete(next);
        timers.poll();
        assertEquals(List.of(1, 2), bridge.created, "Native IDs belong to individual measurements");
        timers.destroy(replacement);
    }

    @Test
    void virtualDeletionPreservesSealedCommandsAndDoesNotReuseIdsOrLiveQueryCapacity() {
        Fake bridge = new Fake();
        var timers = timers(bridge, 1, 1);
        int id = timers.generateTasks(1)[0];
        var list = recording();
        var measurement = timers.start(id, list.getRecordingStatus());
        timers.stop(list.getRecordingStatus());
        list.seal();
        assertArrayEquals(new LegacyProfilingQueries.Measurement[]{measurement}, timers.deleteTasks(id, id));
        assertThrows(IllegalArgumentException.class, () -> timers.isReady(id));
        assertEquals(0, bridge.calls);
        int nextId = timers.generateTasks(1)[0];
        assertNotEquals(id, nextId);
        var next = recording();
        assertThrows(IllegalStateException.class, () -> timers.start(nextId, next.getRecordingStatus()));
        timers.begin(measurement);
        timers.end(measurement);
        timers.destroy(measurement);
        assertEquals(0, timers.liveMeasurements());
        assertEquals(List.of(1), bridge.deleted, "Deleting a task permits dropping its unread result");
        list.discard();
        next.discard();
    }

    @Test
    void logicalAndDeviceQueriesCannotNestAndUnfinishedTasksCannotBeReused() {
        Fake bridge = new Fake();
        var timers = timers(bridge, 2, 4);
        int[] ids = timers.generateTasks(2);
        var list = recording();
        var first = timers.start(ids[0], list.getRecordingStatus());
        assertThrows(IllegalStateException.class, () -> timers.start(ids[1], list.getRecordingStatus()));
        assertThrows(IllegalStateException.class, () -> timers.deleteTasks(ids[0]));
        timers.stop(list.getRecordingStatus());
        assertNull(timers.stop(list.getRecordingStatus()));
        assertThrows(IllegalStateException.class, () -> timers.start(ids[0], list.getRecordingStatus()));
        var second = timers.start(ids[1], list.getRecordingStatus());
        timers.stop(list.getRecordingStatus());
        timers.begin(first);
        assertThrows(IllegalStateException.class, () -> timers.begin(second));
        assertEquals(List.of(1), bridge.created);
        timers.end(first);
        timers.begin(second);
        timers.end(second);
        complete(list);
        bridge.ready = true;
        timers.poll();
        timers.destroy(first);
        timers.destroy(second);
        assertEquals(2, bridge.ends);
    }

    @Test
    void stableCancelledStatusCannotBeResurrectedByListReuseAndNeverCreatesAQuery() {
        Fake bridge = new Fake();
        var timers = timers(bridge, 1, 1);
        int id = timers.generateTasks(1)[0];
        var list = recording();
        var measurement = timers.start(id, list.getRecordingStatus());
        timers.stop(list.getRecordingStatus());
        list.discard();
        list.begin();
        assertThrows(IllegalStateException.class, () -> timers.isReady(id));
        assertThrows(IllegalStateException.class, () -> timers.begin(measurement));
        timers.destroy(measurement);
        assertEquals(0, timers.liveMeasurements());
        assertEquals(0, bridge.calls);
        list.discard();
    }

    @Test
    void failedExecutionEndsAnActiveQueryAndDeletesOnlyAfterSuccessfulRetry() {
        Fake bridge = new Fake();
        var timers = timers(bridge, 1, 1);
        int id = timers.generateTasks(1)[0];
        var list = recording();
        var measurement = timers.start(id, list.getRecordingStatus());
        timers.stop(list.getRecordingStatus());
        list.RGIDispatch(1, 1, 1);
        list.seal();
        timers.begin(measurement);
        assertThrows(IllegalStateException.class, () -> list.execute(context(true)));
        timers.poll();
        assertEquals(1, bridge.ends);
        assertThrows(IllegalStateException.class, () -> timers.isReady(id));
        bridge.deleteFailures = 1;
        assertThrows(IllegalStateException.class, () -> timers.destroy(measurement));
        assertEquals(1, timers.liveMeasurements());
        timers.destroy(measurement);
        timers.destroy(measurement);
        assertEquals(0, timers.liveMeasurements());
        assertEquals(List.of(1), bridge.deleted);
        assertEquals(1, bridge.ends);
    }

    @Test
    void resultDeletionFailureKeepsTheQueryAndMeasurementLimitUntilRetrySucceeds() {
        Fake bridge = new Fake();
        bridge.ready = true;
        var timers = timers(bridge, 1, 1);
        int id = timers.generateTasks(1)[0];
        var list = recording();
        var measurement = timers.start(id, list.getRecordingStatus());
        timers.stop(list.getRecordingStatus());
        timers.begin(measurement);
        timers.end(measurement);
        complete(list);
        timers.poll();
        bridge.deleteFailures = 1;
        assertThrows(IllegalStateException.class, () -> timers.destroy(measurement));
        var next = recording();
        assertThrows(IllegalStateException.class, () -> timers.start(id, next.getRecordingStatus()));
        assertEquals(123, timers.time(id));
        timers.poll();
        assertEquals(0, timers.liveMeasurements());
        assertEquals(List.of(1), bridge.deleted);
        next.discard();
    }

    @Test
    void nativeEndFailureKeepsActiveOwnershipUntilCleanupRetriesTheEnd() {
        Fake bridge = new Fake();
        var timers = timers(bridge, 1, 1);
        int id = timers.generateTasks(1)[0];
        var list = recording();
        var measurement = timers.start(id, list.getRecordingStatus());
        timers.stop(list.getRecordingStatus());
        timers.begin(measurement);
        bridge.endFailures = 1;
        assertThrows(IllegalStateException.class, () -> timers.end(measurement));
        assertThrows(IllegalStateException.class, () -> timers.isReady(id));
        assertEquals(1, bridge.active);
        timers.destroy(measurement);
        assertEquals(1, bridge.ends);
        assertEquals(List.of(1), bridge.deleted);
        assertEquals(0, timers.liveMeasurements());
        list.discard();
    }

    @Test
    void invalidNativeResultCannotStrandAQueryAfterGpuRetirement() {
        Fake bridge = new Fake();
        bridge.ready = true;
        bridge.result = -1;
        var timers = timers(bridge, 1, 1);
        int id = timers.generateTasks(1)[0];
        var list = recording();
        var measurement = timers.start(id, list.getRecordingStatus());
        timers.stop(list.getRecordingStatus());
        timers.begin(measurement);
        timers.end(measurement);
        complete(list);
        timers.destroy(measurement);
        assertThrows(IllegalStateException.class, timers::poll);
        assertThrows(IllegalStateException.class, () -> timers.time(id));
        timers.poll();
        assertEquals(0, timers.liveMeasurements());
        assertEquals(List.of(1), bridge.deleted);
    }

    @Test
    void contextLossAbandonsActiveAndCompletedQueriesWithoutTouchingTheReplacementContext() {
        Fake bridge = new Fake();
        var timers = timers(bridge, 2, 2);
        int[] ids = timers.generateTasks(2);
        var list = recording();
        var first = timers.start(ids[0], list.getRecordingStatus());
        timers.stop(list.getRecordingStatus());
        var second = timers.start(ids[1], list.getRecordingStatus());
        timers.stop(list.getRecordingStatus());
        timers.begin(first);
        timers.end(first);
        bridge.ready = true;
        timers.poll();
        timers.begin(second);
        int callsBefore = bridge.calls;
        timers.abandonContext();
        assertThrows(IllegalStateException.class, () -> timers.isReady(ids[0]));
        assertThrows(IllegalStateException.class, () -> timers.time(ids[0]));
        assertThrows(IllegalStateException.class, () -> timers.generateTasks(1));
        timers.destroy(first);
        timers.destroy(second);
        timers.poll();
        assertEquals(callsBefore, bridge.calls);
        assertEquals(0, timers.liveMeasurements());
        timers.closeProducer();
        list.discard();
    }

    @Test
    void glesDisjointInvalidatesReleasedResultsAndPendingTicketsButAllowsANewInterval() {
        Fake bridge = new Fake();
        var timers = timers(bridge, 2, 3);
        int[] ids = timers.generateTasks(2);
        var list = recording();
        var first = timers.start(ids[0], list.getRecordingStatus());
        timers.stop(list.getRecordingStatus());
        timers.begin(first);
        timers.end(first);
        bridge.ready = true;
        timers.poll();
        timers.destroy(first);
        var second = timers.start(ids[1], list.getRecordingStatus());
        timers.stop(list.getRecordingStatus());
        timers.begin(second);
        timers.end(second);
        bridge.ready = false;
        bridge.disjoint = true;
        timers.poll();
        assertThrows(IllegalStateException.class, () -> timers.time(ids[0]));
        assertThrows(IllegalStateException.class, () -> timers.isReady(ids[1]));
        int callsBefore = bridge.calls;
        assertTrue(timers.consumeDisjoint());
        assertFalse(timers.consumeDisjoint());
        assertEquals(callsBefore, bridge.calls);
        timers.destroy(second);
        var replacement = timers.start(ids[0], list.getRecordingStatus());
        timers.stop(list.getRecordingStatus());
        timers.begin(replacement);
        timers.end(replacement);
        bridge.ready = true;
        timers.poll();
        assertEquals(123, timers.time(ids[0]));
        timers.destroy(replacement);
        complete(list);
    }

    @Test
    void glesDisjointInsideAnActiveIntervalDoesNotConsumeItsRecordedEnd() {
        Fake bridge = new Fake();
        var timers = timers(bridge, 1, 1);
        int id = timers.generateTasks(1)[0];
        var prefix = recording();
        var measurement = timers.start(id, prefix.getRecordingStatus());
        timers.begin(measurement);
        complete(prefix);
        bridge.disjoint = true;
        timers.poll();
        assertEquals(0, bridge.ends);
        assertEquals(1, bridge.active);
        var suffix = recording();
        assertSame(measurement, timers.stop(suffix.getRecordingStatus()));
        timers.end(measurement);
        complete(suffix);
        assertThrows(IllegalStateException.class, () -> timers.time(id));
        timers.destroy(measurement);
        assertEquals(1, bridge.ends);
        assertEquals(List.of(1), bridge.deleted);
    }

    @Test
    void producerCloseRetainsTicketsForDeviceCleanupAndIsRetrySafe() {
        Fake bridge = new Fake();
        var timers = timers(bridge, 1, 1);
        int id = timers.generateTasks(1)[0];
        var list = recording();
        var measurement = timers.start(id, list.getRecordingStatus());
        assertThrows(IllegalStateException.class, timers::closeProducer);
        timers.stop(list.getRecordingStatus());
        timers.begin(measurement);
        assertArrayEquals(new LegacyProfilingQueries.Measurement[]{measurement}, timers.closeProducer());
        assertThrows(IllegalStateException.class, () -> timers.isReady(id));
        timers.destroy(measurement);
        assertEquals(1, bridge.ends);
        assertEquals(List.of(1), bridge.deleted);
        assertEquals(0, timers.closeProducer().length);
        list.discard();
    }

    @Test
    void ownerChecksBridgeReentryAndTaskBoundsFailBeforeNativeWork() throws Exception {
        Fake bridge = new Fake();
        var timers = timers(bridge, 1, 1);
        assertThrows(IllegalArgumentException.class, () -> timers.generateTasks(-1));
        assertEquals(0, timers.generateTasks(0).length);
        int id = timers.generateTasks(1)[0];
        assertThrows(IllegalArgumentException.class, () -> timers.generateTasks(1));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread other = new Thread(() -> {
            try {
                timers.isReady(id);
            } catch (Throwable problem) {
                failure.set(problem);
            }
        });
        other.start();
        other.join(2000);
        assertFalse(other.isAlive());
        assertInstanceOf(IllegalStateException.class, failure.get());
        assertEquals(0, bridge.calls);
        var list = recording();
        var measurement = timers.start(id, list.getRecordingStatus());
        timers.stop(list.getRecordingStatus());
        bridge.onBegin = () -> {
            assertThrows(IllegalStateException.class, timers::poll);
            assertThrows(IllegalStateException.class, () -> timers.deleteTasks(id));
        };
        timers.begin(measurement);
        timers.end(measurement);
        timers.deleteTasks(id);
        timers.destroy(measurement);
        list.discard();
    }

    @Test
    void unsupportedTimerCapabilityAndVirtualIdExhaustionAreExplicit() throws Exception {
        Fake bridge = new Fake();
        var unsupported = new LegacyProfilingQueries(Thread.currentThread(), Thread.currentThread(), bridge, false, 1, 1);
        assertThrows(UnsupportedOperationException.class, () -> unsupported.generateTasks(1));
        var timers = timers(bridge, 2, 2);
        var nextId = LegacyProfilingQueries.class.getDeclaredField("nextId");
        nextId.setAccessible(true);
        nextId.setLong(timers, Integer.MAX_VALUE);
        assertEquals(Integer.MAX_VALUE, timers.generateTasks(1)[0]);
        assertThrows(IllegalArgumentException.class, () -> timers.generateTasks(1));
        assertEquals(0, bridge.calls);
    }

    private static LegacyProfilingQueries timers(Fake bridge, int tasks, int measurements) {
        return new LegacyProfilingQueries(Thread.currentThread(), Thread.currentThread(), bridge, true, tasks, measurements);
    }

    private static RGICommandList recording() {
        var list = new RGICommandList(RGIResourceRetention.callerOwned());
        list.begin();
        return list;
    }

    private static void complete(RGICommandList list) {
        list.seal();
        list.execute(context(false));
    }

    private static RGICommandContext context(boolean fail) {
        return (RGICommandContext) Proxy.newProxyInstance(RGICommandContext.class.getClassLoader(),
                new Class<?>[]{RGICommandContext.class}, (proxy, method, args) -> {
                    if (fail && method.getName().equals("RGIDispatch")) {
                        throw new IllegalStateException("Injected dispatch failure");
                    }
                    return method.getReturnType() == boolean.class ? true : null;
                });
    }

    private static final class Fake implements LegacyProfilingQueries.Bridge {
        int calls;
        int timeReads;
        int ends;
        int next = 1;
        int active;
        int deleteFailures;
        int endFailures;
        long result = 123;
        boolean ready;
        boolean disjoint;
        Runnable onBegin;
        final List<Integer> created = new ArrayList<>();
        final List<Integer> deleted = new ArrayList<>();
        final Set<Integer> live = new HashSet<>();

        @Override
        public int create() {
            calls++;
            int id = next++;
            created.add(id);
            live.add(id);
            return id;
        }

        @Override
        public void begin(int id) {
            calls++;
            assertEquals(0, active);
            assertTrue(live.contains(id));
            active = id;
            if (onBegin != null) {
                onBegin.run();
            }
        }

        @Override
        public void end() {
            calls++;
            assertNotEquals(0, active);
            if (endFailures-- > 0) {
                throw new IllegalStateException("Injected query end failure");
            }
            active = 0;
            ends++;
        }

        @Override
        public boolean available(int id) {
            calls++;
            assertTrue(live.contains(id));
            return ready;
        }

        @Override
        public long time(int id) {
            calls++;
            assertTrue(ready);
            assertTrue(live.contains(id));
            timeReads++;
            return result;
        }

        @Override
        public void delete(int id) {
            calls++;
            assertNotEquals(active, id);
            if (deleteFailures-- > 0) {
                throw new IllegalStateException("Injected query deletion failure");
            }
            assertTrue(live.remove(id));
            deleted.add(id);
        }

        @Override
        public boolean consumeDisjoint() {
            calls++;
            boolean value = disjoint;
            disjoint = false;
            return value;
        }
    }
}
