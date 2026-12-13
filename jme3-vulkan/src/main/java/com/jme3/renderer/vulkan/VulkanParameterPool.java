/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/** Device-thread size classes for completed allocations; active GPU storage never enters this pool. */
final class VulkanParameterPool<T extends VulkanParameterPool.Allocation> {
    interface Allocation {
        int capacity();

        long allocationBytes();
    }

    private final long maximumBytes;
    private final int maximumAllocations;
    private final Map<Integer, ArrayDeque<T>> available = new HashMap<>();
    private long retainedBytes;
    private int retainedCount;

    VulkanParameterPool(long maximumBytes, int maximumAllocations) {
        if (maximumBytes < 0 || maximumAllocations < 0) {
            throw new IllegalArgumentException("Nonnegative cache budgets required");
        }
        this.maximumBytes = maximumBytes;
        this.maximumAllocations = maximumAllocations;
    }

    static int capacityFor(int bytes) {
        if (bytes < 1 || bytes > 1 << 30) {
            throw new IllegalArgumentException("Invalid pooled allocation size");
        }
        return bytes <= 256 ? 256 : Integer.highestOneBit(bytes - 1) << 1;
    }

    T take(int capacity) {
        ArrayDeque<T> bucket = available.get(capacity);
        if (bucket == null || bucket.isEmpty()) {
            return null;
        }
        T value = bucket.removeLast();
        retainedBytes -= value.allocationBytes();
        retainedCount--;
        return value;
    }

    /** False leaves ownership with the caller, which must free the completed allocation. */
    boolean retain(T value) {
        long bytes = value.allocationBytes();
        if (value.capacity() < 1 || bytes < value.capacity()) {
            throw new IllegalArgumentException("Invalid native allocation accounting");
        }
        if (retainedCount >= maximumAllocations || bytes > maximumBytes - retainedBytes) {
            return false;
        }
        available.computeIfAbsent(value.capacity(), ignored -> new ArrayDeque<>()).addLast(value);
        retainedBytes += bytes;
        retainedCount++;
        return true;
    }

    void clear(Consumer<T> release) {
        for (ArrayDeque<T> bucket : available.values()) {
            while (!bucket.isEmpty()) {
                T value = bucket.peekLast();
                release.accept(value);
                bucket.removeLast();
                retainedBytes -= value.allocationBytes();
                retainedCount--;
            }
        }
        available.clear();
    }
}
