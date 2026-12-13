/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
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
package com.jme3.renderer.opengl;

import com.jme3.renderer.BufferReadback;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIReadback;
import java.nio.ByteBuffer;

/** A producer-visible result ticket. Native copy/fence ownership stays entirely on playback. */
final class LegacyAsyncBufferReadback implements BufferReadback, com.jme3.renderer.rgi.RGIResource {
    enum State { REQUESTED, PENDING, READY, FAILED, CLOSED }

    /** The submitted operation owns its source; the returned snapshot has an independent lifetime. */
    static final class Command implements RGIReadback {
        final LegacyAsyncBufferReadback request;

        Command(LegacyAsyncBufferReadback request) {
            this.request = request;
        }
    }

    final LegacyRecordingSession session;
    final LegacyBufferStorage buffer;
    final long offset;
    final int size;
    final LegacyRecordingBackend.UniformChain chain;
    final long sequence;
    private final Thread producer = Thread.currentThread();
    private final RGICommandList.RecordingStatus recording;
    private State state = State.REQUESTED;
    private byte[] result;
    private Throwable failure;
    private boolean attempted;

    LegacyAsyncBufferReadback(LegacyRecordingSession session, LegacyBufferStorage buffer,
            long offset, int size, LegacyRecordingBackend.UniformChain chain, long sequence,
            RGICommandList.RecordingStatus recording) {
        this.session = session;
        this.buffer = buffer;
        this.offset = offset;
        this.size = size;
        this.chain = chain;
        this.sequence = sequence;
        this.recording = recording;
    }

    private void checkProducer() {
        if (Thread.currentThread() != producer) {
            throw new IllegalStateException("Readback ticket belongs to its requesting producer");
        }
    }

    private void refreshTerminal() {
        if (state == State.CLOSED || state == State.FAILED) {
            return;
        }
        RGICommandList.State commandState = recording.getState();
        if (session.isLost()) {
            fail(new IllegalStateException("Readback context was lost"));
        } else if (commandState == RGICommandList.State.EMPTY || commandState == RGICommandList.State.FAILED) {
            fail(new IllegalStateException("Readback recording was cancelled or failed"));
        }
    }

    private void requireOpen() {
        refreshTerminal();
        if (state == State.CLOSED || state == State.FAILED) {
            throw new IllegalStateException("Readback is closed or failed", failure);
        }
    }

    @Override
    public synchronized boolean isReady() {
        checkProducer();
        requireOpen();
        return state == State.READY;
    }

    @Override
    public void read(ByteBuffer destination) {
        byte[] bytes;
        synchronized (this) {
            checkProducer();
            requireOpen();
            if (state != State.READY) {
                throw new IllegalStateException("Readback is still pending");
            }
            bytes = result;
        }
        if (destination == null || !destination.isDirect() || destination.isReadOnly()
                || destination.remaining() < size) {
            throw new IllegalArgumentException("Readback needs a sufficiently large direct writable destination");
        }
        destination.duplicate().put(bytes);
    }

    @Override
    public void close() {
        checkProducer();
        synchronized (this) {
            state = State.CLOSED;
            result = null;
        }
        // Retry metadata retirement if an earlier close failed its registry preflight.
        session.retireReadback(this);
    }

    synchronized boolean beginExecution() {
        refreshTerminal();
        if (state == State.CLOSED || state == State.FAILED) {
            return false;
        }
        if (attempted) {
            throw new IllegalStateException("Readback command was executed more than once");
        }
        attempted = true;
        state = State.PENDING;
        return true;
    }

    synchronized boolean needsCleanup() {
        refreshTerminal();
        return state == State.CLOSED || state == State.FAILED;
    }

    synchronized void publish(byte[] bytes) {
        refreshTerminal();
        if (state == State.PENDING) {
            if (bytes.length != size) {
                throw new IllegalArgumentException("Incomplete asynchronous readback result");
            }
            result = bytes;
            state = State.READY;
        }
    }

    synchronized void fail(Throwable problem) {
        if (state != State.CLOSED && state != State.FAILED) {
            failure = problem;
            result = null;
            state = State.FAILED;
        }
    }

    synchronized void destroy() {
        result = null;
        fail(new IllegalStateException("Readback owner released its resources"));
    }
}
