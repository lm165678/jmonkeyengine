/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Device-thread elapsed timestamps, guarded against stale availability after queued reset. */
final class VulkanTimingQueries {
    interface Native {
        long create();
        void destroy(long pool);
        void begin(long pool);
        long end(long pool);
        boolean completed(long prefix);
        long[] read(long pool);
        void waitForCommands();
        void retire(Runnable release);
    }

    private static final class Entry {
        final long pool;
        long prefix = -1;

        Entry(long pool) {
            this.pool = pool;
        }
    }

    private final Native nativeQueries;
    private final int validBits;
    private final double period;
    private final Map<Integer, Entry> entries = new HashMap<>();
    private final Set<Long> livePools = new HashSet<>();
    private int nextId = 1;
    private Entry active;

    VulkanTimingQueries(Native nativeQueries, int validBits, double period) {
        if (validBits < 1 || validBits > 64 || !Double.isFinite(period) || period <= 0) {
            throw new IllegalArgumentException("Invalid Vulkan timestamp support");
        }
        this.nativeQueries = nativeQueries;
        this.validBits = validBits;
        this.period = period;
    }

    int[] generate(int count) {
        if (count < 0 || count > 4096 - livePools.size() || (long) nextId + count > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Vulkan timer budget exceeded (4096 live query pairs)");
        }
        int[] ids = new int[count];
        int allocated = 0;
        try {
            for (; allocated < count; allocated++) {
                long pool = nativeQueries.create();
                livePools.add(pool);
                ids[allocated] = nextId++;
                entries.put(ids[allocated], new Entry(pool));
            }
            return ids;
        } catch (RuntimeException | Error failure) {
            for (int i = 0; i < allocated; i++) {
                destroy(entries.remove(ids[i]).pool);
            }
            throw failure;
        }
    }

    private Entry entry(int id) {
        Entry result = entries.get(id);
        if (result == null) {
            throw new IllegalArgumentException("Unknown Vulkan profiling task " + id);
        }
        return result;
    }

    void start(int id) {
        if (active != null) {
            throw new IllegalStateException("Elapsed-time queries cannot nest");
        }
        Entry next = entry(id);
        nativeQueries.begin(next.pool);
        next.prefix = -1;
        active = next;
    }

    void stop() {
        if (active != null) {
            active.prefix = nativeQueries.end(active.pool);
            active = null;
        }
    }

    boolean isActive() {
        return active != null;
    }

    boolean available(int id) {
        Entry query = entry(id);
        return query.prefix >= 0 && nativeQueries.completed(query.prefix);
    }

    long elapsed(int id) {
        Entry query = entry(id);
        if (query.prefix < 0) {
            throw new IllegalStateException("End the profiling task before reading it");
        }
        if (!nativeQueries.completed(query.prefix)) {
            nativeQueries.waitForCommands();
        }
        long[] values = nativeQueries.read(query.pool);
        long delta = values[1] - values[0];
        if (validBits < 64) {
            delta &= -1L >>> (64 - validBits);
        }
        // Even a 64-bit clock can wrap. Convert an unsigned difference without losing its high bit.
        double ticks = delta >= 0 ? delta : (double) (delta >>> 1) * 2 + (delta & 1);
        return Math.round(ticks * period);
    }

    void delete(int... ids) {
        for (int id : ids) {
            if (entries.get(id) == active && active != null) {
                throw new IllegalStateException("Stop the profiling task before deleting it");
            }
        }
        for (int id : ids) {
            Entry query = entries.remove(id);
            if (query != null) {
                nativeQueries.retire(() -> destroy(query.pool));
            }
        }
    }

    private void destroy(long pool) {
        if (livePools.remove(pool)) {
            nativeQueries.destroy(pool);
        }
    }

    void closeAfterIdle() {
        for (long pool : new HashSet<>(livePools)) {
            destroy(pool);
        }
        entries.clear();
        active = null;
    }
}
