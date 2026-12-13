/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntFunction;

/** Device-thread uniform suballocation. A page is reusable only after every lease retires. */
final class VulkanParameterArena<T extends VulkanParameterPool.Allocation> {
    private static final class Page<T> implements VulkanParameterPool.Allocation {
        final T buffer;
        final int capacity;
        final long bytes;
        int cursor;
        int users;

        Page(T buffer, int capacity, long bytes) {
            this.buffer = buffer;
            this.capacity = capacity;
            this.bytes = bytes;
        }

        @Override
        public int capacity() {
            return capacity;
        }

        @Override
        public long allocationBytes() {
            return bytes;
        }
    }

    static final class Slice<T> {
        final T buffer;
        final int offset;
        private final Page<T> page;
        private final Object owner;
        private boolean released;

        Slice(Page<T> page, int offset, Object owner) {
            this.buffer = page.buffer;
            this.page = page;
            this.offset = offset;
            this.owner = owner;
        }
    }

    private final IntFunction<T> allocate;
    private final Consumer<T> free;
    private final int alignment;
    private final int pageSize;
    private final VulkanParameterPool<Page<T>> available;
    private final Set<Page<T>> pages = Collections.newSetFromMap(new IdentityHashMap<>());
    private Page<T> current;
    private boolean closed;

    VulkanParameterArena(int alignment, int pageSize, long cachedBytes, int cachedPages,
            IntFunction<T> allocate, Consumer<T> free) {
        if (alignment < 1 || Integer.bitCount(alignment) != 1 || pageSize < alignment) {
            throw new IllegalArgumentException("Uniform alignment must be a positive power of two within the page size");
        }
        this.alignment = alignment;
        this.pageSize = pageSize;
        this.allocate = allocate;
        this.free = free;
        available = new VulkanParameterPool<>(cachedBytes, cachedPages);
    }

    Slice<T> allocate(int bytes) {
        if (closed || bytes < 1) {
            throw new IllegalStateException("Closed arena or empty uniform allocation");
        }
        long aligned = ((long) bytes + alignment - 1) & -(long) alignment;
        if (aligned > 1 << 30) {
            throw new IllegalArgumentException("Uniform suballocation is too large");
        }
        int size = (int) aligned;
        if (current == null || size > current.capacity - current.cursor) {
            int capacity = VulkanParameterPool.capacityFor(Math.max(pageSize, size));
            current = available.take(capacity);
            if (current == null) {
                T buffer = allocate.apply(capacity);
                if (buffer.capacity() < capacity || buffer.allocationBytes() < buffer.capacity()) {
                    free.accept(buffer);
                    throw new IllegalStateException("Uniform page allocation is smaller than requested");
                }
                current = new Page<>(buffer, buffer.capacity(), buffer.allocationBytes());
                pages.add(current);
            }
        }
        Slice<T> result = new Slice<>(current, current.cursor, this);
        current.cursor += size;
        current.users++;
        return result;
    }

    /** Called after this binding's GPU prefix completes, never merely at submit. */
    void release(Slice<T> slice) {
        if (closed || slice.owner != this || slice.released) {
            throw new IllegalStateException("Foreign, released or closed uniform slice");
        }
        Page<T> page = slice.page;
        slice.released = true;
        if (--page.users == 0) {
            if (current == page) {
                current = null;
            }
            page.cursor = 0;
            if (!available.retain(page)) {
                free.accept(page.buffer);
                pages.remove(page);
            }
        }
    }

    /** The device has drained; all ordinary bindings should already be retired. */
    void closeAfterIdle() {
        if (closed) {
            return;
        }
        available.clear(page -> {
            free.accept(page.buffer);
            pages.remove(page);
        });
        for (Page<T> page : pages) {
            free.accept(page.buffer);
        }
        pages.clear();
        current = null;
        closed = true;
    }
}
