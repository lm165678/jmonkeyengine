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
package com.jme3.system.lwjgl;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.LongSupplier;

/** One window-thread writer; publication and caller-owned copies are synchronized. */
final class LwjglFrameTimingRecorder {
    private final LongSupplier clock;
    private final LwjglFrameTiming current = new LwjglFrameTiming();
    private final LwjglFrameTiming completed = new LwjglFrameTiming();
    private volatile boolean enabled;
    private boolean active;

    LwjglFrameTimingRecorder() {
        this(System::nanoTime);
    }

    LwjglFrameTimingRecorder(LongSupplier clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    boolean isEnabled() {
        return enabled;
    }

    void beginFrame() {
        active = enabled;
        if (active) {
            Arrays.fill(current.durations, 0);
            Arrays.fill(current.invocations, 0);
            current.startNanos = clock.getAsLong();
        }
    }

    long startSegment() {
        return active ? clock.getAsLong() : 0;
    }

    void endSegment(LwjglFrameTiming.Phase phase, long start) {
        if (active) {
            int index = phase.ordinal();
            current.durations[index] += clock.getAsLong() - start;
            current.invocations[index]++;
        }
    }

    void endFrame(boolean success, boolean hdrPresented) {
        if (!active) {
            return;
        }
        active = false;
        if (success) {
            current.endNanos = clock.getAsLong();
            current.hdrPresented = hdrPresented;
            synchronized (this) {
                current.sequence = completed.sequence + 1;
                completed.copyFrom(current);
            }
        }
    }

    synchronized boolean copyTo(LwjglFrameTiming destination) {
        Objects.requireNonNull(destination, "destination");
        if (completed.sequence == 0) {
            return false;
        }
        destination.copyFrom(completed);
        return true;
    }
}
