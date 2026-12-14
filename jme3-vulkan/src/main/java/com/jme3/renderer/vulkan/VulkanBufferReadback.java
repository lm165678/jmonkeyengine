/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.BufferReadback;
import java.nio.ByteBuffer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Owner-thread ticket; polling only observes submitted work, never flushes it. */
final class VulkanBufferReadback implements BufferReadback {
    private final Thread owner = Thread.currentThread();
    private final int size;
    private final BooleanSupplier valid;
    private final BooleanSupplier ready;
    private final Consumer<ByteBuffer> copy;
    private final Runnable release;
    private final Runnable repeat;
    private boolean closed;

    VulkanBufferReadback(int size, BooleanSupplier valid, BooleanSupplier ready,
            Consumer<ByteBuffer> copy, Runnable release) {
        this(size, valid, ready, copy, release, null);
    }

    VulkanBufferReadback(int size, BooleanSupplier valid, BooleanSupplier ready,
            Consumer<ByteBuffer> copy, Runnable release, Runnable repeat) {
        this.repeat = repeat;
        this.size = size;
        this.valid = valid;
        this.ready = ready;
        this.copy = copy;
        this.release = release;
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("Buffer snapshot belongs to its requesting thread");
        }
    }

    @Override
    public boolean isReady() {
        checkOwner();
        if (closed || !valid.getAsBoolean()) {
            throw new IllegalStateException("Buffer snapshot is closed or its device was lost");
        }
        return ready.getAsBoolean();
    }

    @Override
    public void read(ByteBuffer destination) {
        if (!isReady()) {
            throw new IllegalStateException("Buffer snapshot is still pending");
        }
        if (destination == null || !destination.isDirect() || destination.isReadOnly()
                || destination.remaining() < size) {
            throw new IllegalArgumentException("Direct writable destination is too small");
        }
        ByteBuffer range = destination.duplicate();
        range.limit(range.position() + size);
        copy.accept(range);
    }

    @Override
    public boolean resubmit() {
        if (repeat == null) {
            return false;
        }
        if (!isReady()) {
            throw new IllegalStateException("Snapshot is still pending");
        }
        repeat.run();
        return true;
    }

    @Override
    public void close() {
        checkOwner();
        if (closed) {
            return;
        }
        closed = true;
        if (valid.getAsBoolean()) {
            release.run();
        }
    }
}
