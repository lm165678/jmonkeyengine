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

import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.renderer.rgi.RGIGpuCompletion.Status;
import com.jme3.util.NativeObject;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.Collections;

/**
 * Device-thread GPU completions for one OpenGL context generation. The private
 * sync objects are deliberately not registered with NativeObjectManager: this
 * tracker owns their deletion exactly once. Producer readers receive only tokens.
 * Recreate the tracker after abandon; never carry native syncs across contexts.
 */
final class OpenGLGpuCompletionTracker {
    static final int DEFAULT_MAX_LIVE = 256;
    private static final int FLUSH_COMMANDS_BIT = 0x00000001;

    private final Thread owner;
    private final GL4 gl;
    private final int maxLive;
    private final Object generation = new Object();
    private final IdentityHashMap<Token, GLFence> live = new IdentityHashMap<>();
    private final Set<Reservation> reservations = Collections.newSetFromMap(new IdentityHashMap<>());
    private int reservedCapacity;
    private long nextSequence;
    private Throwable failure;
    private boolean operation;
    private boolean closing;
    private boolean closed;
    private boolean abandoned;

    /** A CPU-only reservation for a future completion; never visible to producers. */
    static final class Reservation {
        private final Object generation;
        private ReservationState state = ReservationState.RESERVED;
        private Token token;

        private Reservation(Object generation) {
            this.generation = generation;
        }
    }

    private enum ReservationState {
        RESERVED, SUBMITTING, SUBMITTED, CANCELLED, QUARANTINED, ABANDONED
    }

    private static final class Token implements RGIGpuCompletion {
        final Object generation;
        final long sequence;
        private Throwable failure;
        private volatile Status status = Status.PENDING;
        boolean retired;

        Token(Object generation, long sequence) {
            this.generation = generation;
            this.sequence = sequence;
        }

        @Override
        public Status getStatus() {
            return status;
        }

        @Override
        public Throwable getFailure() {
            // Read the release-published outcome before the associated cause.
            return status == Status.FAILED ? failure : null;
        }

        @Override
        public long getSequence() {
            return sequence;
        }

        void fail(Throwable cause) {
            if (status == Status.PENDING) {
                failure = cause;
                status = Status.FAILED;
            }
        }
    }

    OpenGLGpuCompletionTracker(Thread owner, GL4 gl) {
        this(owner, gl, DEFAULT_MAX_LIVE);
    }

    OpenGLGpuCompletionTracker(Thread owner, GL4 gl, int maxLive) {
        this.owner = Objects.requireNonNull(owner, "owner");
        this.gl = Objects.requireNonNull(gl, "gl");
        if (maxLive < 1) {
            throw new IllegalArgumentException("A positive live-completion budget is required");
        }
        this.maxLive = maxLive;
    }

    RGIGpuCompletion submit() {
        checkOwner();
        requireActive();
        if (live.size() + reservedCapacity == maxLive) {
            throw new IllegalStateException("Retire GPU completions before submitting more");
        }
        return submitNative(null);
    }

    /** Reserves capacity without native calls; null means the finite budget is full. */
    Reservation tryReserve() {
        checkOwner();
        requireActive();
        if (live.size() + reservedCapacity == maxLive) {
            return null;
        }
        Reservation reservation = new Reservation(generation);
        reservations.add(reservation);
        reservedCapacity++;
        return reservation;
    }

    /** Cancels only a reservation whose GPU work has not started. */
    void cancelReservation(Reservation reservation) {
        checkOwner();
        ownReservation(reservation);
        if (reservation.state == ReservationState.CANCELLED) {
            return;
        }
        if (reservation.state != ReservationState.RESERVED) {
            throw new IllegalStateException("Only unused completion reservations can be cancelled");
        }
        reservedCapacity--;
        reservation.state = ReservationState.CANCELLED;
        reservations.remove(reservation);
    }

    /** Keeps uncertain GPU work bounded and prevents normal closure/reuse. */
    void quarantineReservation(Reservation reservation, Throwable cause) {
        checkOwner();
        ownReservation(reservation);
        Objects.requireNonNull(cause, "cause");
        if (reservation.state != ReservationState.RESERVED
                && reservation.state != ReservationState.QUARANTINED) {
            throw new IllegalStateException("Completion reservation was already consumed");
        }
        reservation.state = ReservationState.QUARANTINED;
        failPending(cause);
    }

    /** Consumes reserved capacity after replay; failure retains a quarantine slot. */
    RGIGpuCompletion submitReserved(Reservation reservation) {
        checkOwner();
        ownReservation(reservation);
        requireActive();
        if (reservation.state != ReservationState.RESERVED) {
            throw new IllegalStateException("Completion reservation cannot be submitted twice");
        }
        reservation.state = ReservationState.SUBMITTING;
        reservedCapacity--;
        try {
            RGIGpuCompletion completion = submitNative(reservation);
            reservation.state = ReservationState.SUBMITTED;
            reservations.remove(reservation);
            return completion;
        } catch (RuntimeException | Error problem) {
            reservation.state = ReservationState.QUARANTINED;
            if (reservation.token == null || !live.containsKey(reservation.token)) {
                reservedCapacity++;
            }
            throw problem;
        }
    }

    private RGIGpuCompletion submitNative(Reservation reservation) {
        Token token = new Token(generation, ++nextSequence);
        if (reservation != null) {
            reservation.token = token;
        }
        GLFence fence = null;
        boolean registered = false;
        operation = true;
        try {
            fence = gl.glFenceSync(GL4.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            if (fence == null || fence.getFenceId() == 0 || fence.getId() == NativeObject.INVALID_ID) {
                throw new IllegalStateException("OpenGL did not create a valid completion fence");
            }
            live.put(token, fence);
            registered = true;
            // Submission is the only explicit flush point. Poll/wait never use this bit.
            observe(token, gl.glClientWaitSync(fence, FLUSH_COMMANDS_BIT, 0));
            return token;
        } catch (RuntimeException | Error problem) {
            failPending(problem);
            // No caller received this token. Roll back its native allocation; if
            // deletion itself fails, retain the entry for close() to retry.
            if (fence != null && fence.getFenceId() != 0
                    && fence.getId() != NativeObject.INVALID_ID) {
                try {
                    gl.glDeleteSync(fence);
                    if (registered) {
                        live.remove(token);
                    }
                    token.retired = true;
                } catch (RuntimeException | Error cleanup) {
                    if (problem != cleanup) {
                        problem.addSuppressed(cleanup);
                    }
                    if (!registered) {
                        live.put(token, fence);
                    }
                    token.fail(problem);
                }
            }
            throw problem;
        } finally {
            operation = false;
        }
    }

    Status poll(RGIGpuCompletion completion) {
        return await(completion, 0);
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
        operation = true;
        try {
            // One finite native call only. A timeout neither flushes nor fails the token.
            return observe(token, gl.glClientWaitSync(live.get(token), 0, timeoutNanos));
        } catch (RuntimeException | Error problem) {
            failPending(problem);
            throw problem;
        } finally {
            operation = false;
        }
    }

    void retire(RGIGpuCompletion completion) {
        checkOwner();
        Token token = own(completion);
        if (token.status == Status.PENDING) {
            throw new IllegalStateException("Cannot retire a pending GPU completion");
        }
        if (token.retired) {
            return;
        }
        operation = true;
        try {
            retireNative(token);
        } catch (RuntimeException | Error problem) {
            failPending(problem);
            throw problem;
        } finally {
            operation = false;
        }
    }

    /** Must run before other device cleanup mutates resources. No native calls. */
    void checkCanClose() {
        checkOwner();
        if (abandoned) {
            return;
        }
        if (!reservations.isEmpty()) {
            throw new IllegalStateException("Completion reservations must finish or be abandoned before cleanup");
        }
        for (Token token : live.keySet()) {
            if (token.status == Status.PENDING) {
                throw new IllegalStateException("Pending GPU completions must finish before cleanup");
            }
        }
    }

    /** Rejects pending work atomically; failed native deletions remain retryable. */
    void close() {
        checkCanClose();
        if (closed) {
            return;
        }
        closing = true;
        operation = true;
        Throwable problem = null;
        try {
            for (Token token : live.keySet().toArray(new Token[0])) {
                try {
                    retireNative(token);
                } catch (RuntimeException | Error cleanup) {
                    failPending(cleanup);
                    if (problem == null) {
                        problem = cleanup;
                    } else if (problem != cleanup) {
                        problem.addSuppressed(cleanup);
                    }
                }
            }
            closed = live.isEmpty();
        } finally {
            operation = false;
        }
        if (problem instanceof Error) {
            throw (Error) problem;
        }
        if (problem != null) {
            throw (RuntimeException) problem;
        }
    }

    /** Publishes failure without native calls; signaled results are never rewritten. */
    void failAll(Throwable cause) {
        checkOwner();
        Objects.requireNonNull(cause, "cause");
        failPending(cause);
    }

    /** Pure owner/reentry preflight; pending tokens do not prevent context loss. */
    void checkCanAbandon() {
        checkOwner();
    }

    /**
     * Ends this context generation without GL calls. The host must already be
     * tearing down/loss-handling that context. FAILED does not authorize recycling
     * native resources into a new context. Producer token getters remain usable.
     */
    void abandon(Throwable cause) {
        checkOwner();
        Objects.requireNonNull(cause, "cause");
        failPending(cause);
        for (Token token : live.keySet()) {
            token.retired = true;
        }
        live.clear();
        for (Reservation reservation : reservations) {
            reservation.state = ReservationState.ABANDONED;
        }
        reservations.clear();
        reservedCapacity = 0;
        abandoned = true;
        closing = true;
        closed = true;
    }

    /** Owner-thread diagnostic; includes terminal but unretired sync objects. */
    int liveCount() {
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("GPU completion tracker belongs to its device thread");
        }
        return live.size();
    }

    int reservationCount() {
        checkOwner();
        return reservations.size();
    }

    /** Used by resource retirement to prove that native retirement already succeeded. */
    boolean isRetired(RGIGpuCompletion completion) {
        checkOwner();
        return own(completion).retired;
    }

    private Status observe(Token token, int result) {
        if (result == GL4.GL_ALREADY_SIGNALED || result == GL4.GL_CONDITION_SATISFIED) {
            token.status = Status.SUCCEEDED;
        } else if (result == GL4.GL_WAIT_FAILED) {
            failPending(new IllegalStateException("OpenGL GPU completion query failed"));
        } else if (result != GL4.GL_TIMEOUT_EXPIRED) {
            failPending(new IllegalStateException("Unexpected OpenGL completion status: " + result));
        }
        return token.status;
    }

    private void retireNative(Token token) {
        gl.glDeleteSync(live.get(token));
        // Keep ownership until deletion returns successfully, so close can retry.
        live.remove(token);
        token.retired = true;
    }

    private Token own(RGIGpuCompletion completion) {
        if (!(completion instanceof Token) || ((Token) completion).generation != generation) {
            throw new IllegalArgumentException("GPU completion belongs to another device generation");
        }
        if (abandoned) {
            throw new IllegalStateException("This OpenGL context generation was abandoned");
        }
        Token token = (Token) completion;
        if (!token.retired && !live.containsKey(token)) {
            throw new IllegalArgumentException("Unknown GPU completion");
        }
        return token;
    }

    private void ownReservation(Reservation reservation) {
        if (reservation == null || reservation.generation != generation) {
            throw new IllegalArgumentException("Completion reservation belongs to another device generation");
        }
        if (abandoned) {
            throw new IllegalStateException("This OpenGL context generation was abandoned");
        }
    }

    private void requireActive() {
        if (failure != null) {
            throw new IllegalStateException("GPU completion tracker failed; recover the context", failure);
        }
        if (closing || closed || abandoned) {
            throw new IllegalStateException("GPU completion tracker is closed");
        }
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("GPU completion operation requires the device thread");
        }
        if (operation) {
            throw new IllegalStateException("Recursive GPU completion operations are not allowed");
        }
    }

    private void failPending(Throwable cause) {
        if (failure == null) {
            failure = cause;
        }
        for (Token token : live.keySet()) {
            token.fail(failure);
        }
    }
}
