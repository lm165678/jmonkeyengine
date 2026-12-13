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

/**
 * Caller-owned snapshot of one completed SDL window-loop iteration. All values
 * are elapsed wall-clock nanoseconds, including driver waits and scheduling;
 * they are not GPU timestamps or current-thread CPU time. Reuse an instance with
 * {@link LwjglWindow#copyFrameTiming(LwjglFrameTiming)} to avoid per-frame allocation.
 * A snapshot must not be read while another thread copies into that same instance.
 *
 * <p>Top-level phases do not overlap. FINAL_RESOLVE_BLIT includes its HDR child
 * phases; do not add HDR values again when summing top-level costs. Window setup,
 * restart, and teardown are not part of a completed sample. Framebuffer rebuild
 * and other unclassified work within the loop remain in the total duration.</p>
 */
public final class LwjglFrameTiming {
    /** Timing domains; HDR entries are children of FINAL_RESOLVE_BLIT. */
    public enum Phase {
        /** SystemListener.update, including game logic and rendering submissions. */
        APPLICATION,
        /** Final MSAA resolve, composition blit, HDR output and state restoration. */
        FINAL_RESOLVE_BLIT,
        /** The SDL_GL_SwapWindow call, including any VSync/driver wait. */
        SWAP,
        /** Renderer.postFrame, including cleanup and driver waits. */
        POST_FRAME,
        /** Sync.sync frame limiting, including sleep/spin time. */
        FRAME_LIMIT,
        /** SDL polling, input/window event dispatch and resulting size updates. */
        EVENTS,
        /** HDR shared-resource wglDXLockObjectsNV call. */
        HDR_LOCK,
        /** HDR shared-resource wglDXUnlockObjectsNV call. */
        HDR_UNLOCK,
        /** SDL_RenderPresent call; excludes the preceding SDL texture draw call. */
        HDR_PRESENT
    }

    static final int PHASE_COUNT = Phase.values().length;
    final long[] durations = new long[PHASE_COUNT];
    final int[] invocations = new int[PHASE_COUNT];
    long sequence;
    long startNanos;
    long endNanos;
    boolean hdrPresented;

    /** Creates reusable storage; it does not enable timing. */
    public LwjglFrameTiming() {
    }

    /** @return completed timing-sample sequence, or zero before the first copy */
    public long getSequence() {
        return sequence;
    }

    /** @return frame-start System.nanoTime value, meaningful only as a monotonic timestamp */
    public long getStartNanos() {
        return startNanos;
    }

    /** @return frame-end System.nanoTime value, meaningful only as a monotonic timestamp */
    public long getEndNanos() {
        return endNanos;
    }

    /** @return complete measured loop duration, including unclassified work */
    public long getTotalNanos() {
        return endNanos - startNanos;
    }

    /**
     * @param phase the requested timing domain
     * @return accumulated elapsed wall-clock nanoseconds in that domain
     */
    public long getDurationNanos(Phase phase) {
        return durations[phase.ordinal()];
    }

    /**
     * @param phase the requested timing domain
     * @return calls in this frame, or zero if the phase was not used
     */
    public int getInvocationCount(Phase phase) {
        return invocations[phase.ordinal()];
    }

    /** @return whether the completed frame successfully used native HDR presentation */
    public boolean isHdrPresented() {
        return hdrPresented;
    }

    void copyFrom(LwjglFrameTiming source) {
        System.arraycopy(source.durations, 0, durations, 0, PHASE_COUNT);
        System.arraycopy(source.invocations, 0, invocations, 0, PHASE_COUNT);
        sequence = source.sequence;
        startNanos = source.startNanos;
        endNanos = source.endNanos;
        hdrPresented = source.hdrPresented;
    }
}
