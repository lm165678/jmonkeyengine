/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanTimingQueriesTest {
    @Test
    void reusedQueryCannotReturnPreviousAvailableGeneration() {
        FakeNative nativeQueries = new FakeNative();
        VulkanTimingQueries timers = new VulkanTimingQueries(nativeQueries, 64, 2);
        int id = timers.generate(1)[0];
        assertFalse(timers.available(id));
        timers.start(id);
        timers.stop();
        assertFalse(timers.available(id));
        assertEquals(0, nativeQueries.waits);
        nativeQueries.completed = 1;
        assertTrue(timers.available(id));
        assertEquals(40, timers.elapsed(id));
        nativeQueries.prefix = 2;
        timers.start(id);
        assertFalse(timers.available(id));
        timers.stop();
        assertFalse(timers.available(id));
        assertEquals(1, nativeQueries.reads);
        nativeQueries.values = new long[]{100, 160};
        assertEquals(120, timers.elapsed(id));
        assertEquals(1, nativeQueries.waits);
    }

    @Test
    void deletionAndCloseKeepPendingPoolsAliveAndNeverFreeTwice() {
        FakeNative nativeQueries = new FakeNative();
        VulkanTimingQueries timers = new VulkanTimingQueries(nativeQueries, 64, 1);
        int[] ids = timers.generate(2);
        timers.start(ids[0]);
        assertThrows(IllegalStateException.class, () -> timers.delete(ids));
        assertThrows(IllegalStateException.class, () -> timers.start(ids[1]));
        timers.stop();
        timers.delete(ids[0], ids[0]);
        assertTrue(nativeQueries.destroyed.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> timers.available(ids[0]));
        nativeQueries.retirements.forEach(Runnable::run);
        assertEquals(List.of(1L), nativeQueries.destroyed);
        timers.start(ids[1]);
        timers.closeAfterIdle();
        timers.closeAfterIdle();
        nativeQueries.retirements.forEach(Runnable::run);
        assertEquals(List.of(1L, 2L), nativeQueries.destroyed);
        assertFalse(timers.isActive());
    }

    @Test
    void partialAllocationFailureReleasesUnusedPools() {
        FakeNative nativeQueries = new FakeNative();
        nativeQueries.failCreate = 2;
        VulkanTimingQueries timers = new VulkanTimingQueries(nativeQueries, 64, 1);
        assertThrows(IllegalStateException.class, () -> timers.generate(3));
        assertEquals(List.of(1L), nativeQueries.destroyed);
        timers.closeAfterIdle();
        assertEquals(List.of(1L), nativeQueries.destroyed);
    }

    @Test
    void timestampWrapAndPeriodAreAppliedBeforeReportingNanoseconds() {
        FakeNative nativeQueries = new FakeNative();
        VulkanTimingQueries timers = new VulkanTimingQueries(nativeQueries, 36, 2.5);
        int id = timers.generate(1)[0];
        nativeQueries.values = new long[]{(1L << 36) - 7, 5};
        timers.start(id);
        assertThrows(IllegalStateException.class, () -> timers.elapsed(id));
        timers.stop();
        assertEquals(30, timers.elapsed(id));
        assertThrows(IllegalArgumentException.class, () -> timers.generate(-1));
        assertThrows(IllegalArgumentException.class, () -> timers.generate(4097));
    }

    private static final class FakeNative implements VulkanTimingQueries.Native {
        long next;
        long prefix = 1;
        long completed;
        int waits;
        int reads;
        int failCreate;
        long[] values = {10, 30};
        final List<Long> destroyed = new ArrayList<>();
        final List<Runnable> retirements = new ArrayList<>();

        @Override
        public long create() {
            if (++next == failCreate) {
                throw new IllegalStateException("allocation failed");
            }
            return next;
        }

        @Override
        public void destroy(long pool) {
            destroyed.add(pool);
        }

        @Override
        public void begin(long pool) {
        }

        @Override
        public long end(long pool) {
            return prefix;
        }

        @Override
        public boolean completed(long value) {
            return completed >= value;
        }

        @Override
        public long[] read(long pool) {
            reads++;
            return values;
        }

        @Override
        public void waitForCommands() {
            waits++;
            completed = prefix;
        }

        @Override
        public void retire(Runnable release) {
            retirements.add(release);
        }
    }
}
