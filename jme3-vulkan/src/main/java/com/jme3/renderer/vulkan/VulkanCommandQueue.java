/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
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
package com.jme3.renderer.vulkan;

import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.renderer.rgi.RGIGpuCompletion.Status;
import java.util.Collections;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;

/** Device-thread submission slots. Tokens never own or expose a reusable native fence. */
final class VulkanCommandQueue {
    interface NativeQueue {
        void begin(int slot);

        void submit(int slot);

        /** Zero polls; -1 is an internal blocking drain, not a public token wait. */
        boolean await(int slot, long timeoutNanos);
    }

    private static final class Slot {
        final int index;
        long sequence;
        boolean pending;

        Slot(int index) {
            this.index = index;
        }
    }

    private static final class Retirement {
        final long sequence;
        final Runnable release;

        Retirement(long sequence, Runnable release) {
            this.sequence = sequence;
            this.release = release;
        }
    }

    private static final class Token implements RGIGpuCompletion {
        final Object generation;
        final long sequence;
        final long coveredSubmission;
        private Throwable failure;
        private volatile Status status = Status.PENDING;

        Token(Object generation, long sequence, long coveredSubmission) {
            this.generation = generation;
            this.sequence = sequence;
            this.coveredSubmission = coveredSubmission;
        }

        @Override
        public Status getStatus() {
            return status;
        }

        @Override
        public Throwable getFailure() {
            return status == Status.FAILED ? failure : null;
        }

        @Override
        public long getSequence() {
            return sequence;
        }

        void fail(Throwable problem) {
            if (status == Status.PENDING) {
                failure = problem;
                status = Status.FAILED;
            }
        }
    }

    private final Thread owner = Thread.currentThread();
    private final Object generation = new Object();
    private final NativeQueue nativeQueue;
    private final Slot[] slots;
    private final int maxTokens;
    private final Set<Token> tokens = Collections.newSetFromMap(new IdentityHashMap<>());
    private final ArrayDeque<Retirement> retirements = new ArrayDeque<>();
    private int nextSlot;
    private int recording = -1;
    private long submitted;
    private long completed;
    private long tokenSequence;
    private Throwable failure;
    private boolean closed;

    VulkanCommandQueue(NativeQueue nativeQueue, int slotCount, int maxTokens) {
        this.nativeQueue = Objects.requireNonNull(nativeQueue, "nativeQueue");
        if (slotCount < 1 || maxTokens < 1) {
            throw new IllegalArgumentException("Positive submission and token budgets are required");
        }
        slots = new Slot[slotCount];
        for (int i = 0; i < slots.length; i++) {
            slots[i] = new Slot(i);
        }
        this.maxTokens = maxTokens;
    }

    void checkHealthy() {
        checkOwner();
        if (failure != null) {
            throw new IllegalStateException("Vulkan submission generation failed; close and recreate the device", failure);
        }
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner || closed) {
            throw new IllegalStateException("Vulkan command queue is closed or accessed from another thread");
        }
    }

    int begin() {
        checkHealthy();
        if (recording >= 0) {
            return recording;
        }
        Slot slot = slots[nextSlot];
        try {
            if (slot.pending) {
                drain(slot);
            }
            nativeQueue.begin(slot.index);
            recording = slot.index;
            return recording;
        } catch (RuntimeException | Error problem) {
            fail(problem);
            throw problem;
        }
    }

    void submit() {
        checkHealthy();
        if (recording < 0) {
            return;
        }
        if (submitted == Long.MAX_VALUE) {
            throw new IllegalStateException("Submission sequence exhausted");
        }
        Slot slot = slots[recording];
        slot.sequence = ++submitted;
        slot.pending = true;
        recording = -1;
        try {
            nativeQueue.submit(slot.index);
            nextSlot = (slot.index + 1) % slots.length;
        } catch (RuntimeException | Error problem) {
            fail(problem);
            throw problem;
        }
    }

    RGIGpuCompletion submitCompletion() {
        checkHealthy();
        if (tokens.size() >= maxTokens || tokenSequence == Long.MAX_VALUE) {
            throw new IllegalStateException("Retire Vulkan GPU completion tokens before submitting more");
        }
        if (submitted == 0 && recording < 0) {
            begin();
        }
        submit();
        Token token = new Token(generation, ++tokenSequence, submitted);
        if (submitted <= completed) {
            token.status = Status.SUCCEEDED;
        }
        tokens.add(token);
        return token;
    }

    Status await(RGIGpuCompletion completion, long timeoutNanos) {
        checkOwner();
        if (timeoutNanos < 0 || timeoutNanos > RGIGpuCompletion.MAX_WAIT_NANOS) {
            throw new IllegalArgumentException("GPU wait must be between zero and one second");
        }
        Token token = own(completion);
        if (token.status != Status.PENDING) {
            return token.status;
        }
        try {
            for (Slot slot : slots) {
                if (slot.sequence == token.coveredSubmission && slot.pending) {
                    if (nativeQueue.await(slot.index, timeoutNanos)) {
                        complete(slot);
                    }
                    return token.status;
                }
            }
            throw new IllegalStateException("Pending completion lost its submission slot");
        } catch (RuntimeException | Error problem) {
            fail(problem);
            throw problem;
        }
    }

    void retire(RGIGpuCompletion completion) {
        checkOwner();
        Token token = own(completion);
        if (token.status == Status.PENDING) {
            throw new IllegalStateException("Cannot retire a pending GPU completion");
        }
        tokens.remove(token);
    }

    private Token own(RGIGpuCompletion completion) {
        if (!(completion instanceof Token) || ((Token) completion).generation != generation) {
            throw new IllegalArgumentException("GPU completion belongs to another device generation");
        }
        return (Token) completion;
    }

    void waitIdle() {
        submit();
        try {
            for (Slot slot : slots) {
                if (slot.pending) {
                    drain(slot);
                }
            }
        } catch (RuntimeException | Error problem) {
            fail(problem);
            throw problem;
        }
    }

    /** Identifies the current recorded/submitted prefix without submitting or waiting. */
    long currentPrefix() {
        checkHealthy();
        return recording >= 0 ? Math.addExact(submitted, 1) : submitted;
    }

    boolean isPrefixComplete(long prefix) {
        poll();
        return prefix <= completed;
    }

    /** Conservative completion snapshot; does not poll fences on a per-draw path. */
    boolean wasPrefixCompleted(long prefix) {
        checkHealthy();
        return prefix <= completed;
    }

    /** Retains storage through the current recorded/submitted prefix, without submitting or waiting. */
    void releaseAfterCurrentCommands(Runnable release) {
        checkHealthy();
        Objects.requireNonNull(release, "release");
        long sequence = currentPrefix();
        if (sequence <= completed) {
            release.run();
        } else {
            retirements.addLast(new Retirement(sequence, release));
        }
    }

    /** Observes submitted fences only; an unsubmitted prefix cannot release its storage. */
    void poll() {
        checkHealthy();
        try {
            for (Slot slot : slots) {
                if (slot.pending && nativeQueue.await(slot.index, 0)) {
                    complete(slot);
                }
            }
        } catch (RuntimeException | Error problem) {
            fail(problem);
            throw problem;
        }
    }

    private void releaseThrough(long sequence) {
        while (!retirements.isEmpty() && retirements.peekFirst().sequence <= sequence) {
            retirements.peekFirst().release.run();
            retirements.removeFirst();
        }
    }

    private void drain(Slot slot) {
        if (!nativeQueue.await(slot.index, -1)) {
            throw new IllegalStateException("An unlimited Vulkan fence wait timed out");
        }
        complete(slot);
    }

    private void complete(Slot slot) {
        // A later queue fence proves completion of earlier commands, but only
        // observation of this slot's own fence authorizes resetting that fence.
        slot.pending = false;
        completed = Math.max(completed, slot.sequence);
        releaseThrough(completed);
        for (Token token : tokens) {
            if (token.status == Status.PENDING && token.coveredSubmission <= completed) {
                token.status = Status.SUCCEEDED;
            }
        }
    }

    void fail(Throwable problem) {
        if (failure == null) {
            failure = Objects.requireNonNull(problem, "problem");
        }
        for (Token token : tokens) {
            token.fail(failure);
        }
    }

    boolean isHealthy() {
        return failure == null && !closed;
    }

    /** Called only after device idle or confirmed device loss, before native teardown. */
    void closeAfterDeviceIdle(Throwable deviceFailure) {
        checkOwner();
        if (deviceFailure != null) {
            fail(deviceFailure);
        } else if (failure == null) {
            for (Token token : tokens) {
                token.status = Status.SUCCEEDED;
            }
        }
        tokens.clear();
        releaseThrough(Long.MAX_VALUE);
        closed = true;
    }
}
