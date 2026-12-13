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

import com.jme3.system.lwjgl.LwjglFrameTiming.Phase;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Deterministic clock tests without loading SDL or creating a graphics context. */
class LwjglFrameTimingTest {
    private static final class Clock implements LongSupplier {
        long nanos;
        int reads;

        @Override
        public long getAsLong() {
            reads++;
            return nanos;
        }
    }

    @Test
    void disabledTimingNeverReadsTheClockOrPublishesASample() {
        Clock clock = new Clock();
        LwjglFrameTimingRecorder recorder = new LwjglFrameTimingRecorder(clock);
        LwjglFrameTiming sample = new LwjglFrameTiming();
        assertFalse(recorder.isEnabled());
        for (int frame = 0; frame < 5; frame++) {
            recorder.beginFrame();
            long start = recorder.startSegment();
            recorder.endSegment(Phase.APPLICATION, start);
            recorder.endFrame(true, false);
        }
        assertEquals(0, clock.reads);
        assertFalse(recorder.copyTo(sample));
        assertEquals(0, sample.getSequence());
    }

    @Test
    void accumulatesRepeatedPhasesAndKeepsHdrChildrenInsideFinalBlit() {
        Clock clock = new Clock();
        LwjglFrameTimingRecorder recorder = new LwjglFrameTimingRecorder(clock);
        recorder.setEnabled(true);
        clock.nanos = 1;
        recorder.beginFrame();
        record(recorder, clock, Phase.APPLICATION, 10, 30);
        clock.nanos = 40;
        long blit = recorder.startSegment();
        record(recorder, clock, Phase.HDR_LOCK, 45, 50);
        record(recorder, clock, Phase.HDR_UNLOCK, 52, 55);
        record(recorder, clock, Phase.HDR_PRESENT, 58, 65);
        clock.nanos = 70;
        recorder.endSegment(Phase.FINAL_RESOLVE_BLIT, blit);
        record(recorder, clock, Phase.EVENTS, 80, 85);
        record(recorder, clock, Phase.EVENTS, 90, 95);
        clock.nanos = 100;
        recorder.endFrame(true, true);

        LwjglFrameTiming sample = new LwjglFrameTiming();
        assertTrue(recorder.copyTo(sample));
        assertEquals(1, sample.getSequence());
        assertEquals(99, sample.getTotalNanos());
        assertEquals(20, sample.getDurationNanos(Phase.APPLICATION));
        assertEquals(30, sample.getDurationNanos(Phase.FINAL_RESOLVE_BLIT));
        assertEquals(5, sample.getDurationNanos(Phase.HDR_LOCK));
        assertEquals(3, sample.getDurationNanos(Phase.HDR_UNLOCK));
        assertEquals(7, sample.getDurationNanos(Phase.HDR_PRESENT));
        assertEquals(10, sample.getDurationNanos(Phase.EVENTS));
        assertEquals(2, sample.getInvocationCount(Phase.EVENTS));
        assertEquals(0, sample.getInvocationCount(Phase.SWAP));
        assertTrue(sample.isHdrPresented());
    }

    @Test
    void publicationWaitsForCompletionAndReusesCallerStorage() {
        Clock clock = new Clock();
        LwjglFrameTimingRecorder recorder = new LwjglFrameTimingRecorder(clock);
        recorder.setEnabled(true);
        LwjglFrameTiming sample = new LwjglFrameTiming();
        long[] durations = sample.durations;
        int[] invocations = sample.invocations;
        recorder.beginFrame();
        record(recorder, clock, Phase.SWAP, 2, 8);
        assertFalse(recorder.copyTo(sample));
        clock.nanos = 10;
        recorder.endFrame(true, false);
        assertTrue(recorder.copyTo(sample));
        assertEquals(6, sample.getDurationNanos(Phase.SWAP));

        recorder.beginFrame();
        record(recorder, clock, Phase.FRAME_LIMIT, 12, 19);
        assertTrue(recorder.copyTo(sample));
        assertEquals(1, sample.getSequence());
        assertEquals(0, sample.getInvocationCount(Phase.FRAME_LIMIT));
        clock.nanos = 20;
        recorder.endFrame(true, false);
        assertTrue(recorder.copyTo(sample));
        assertEquals(2, sample.getSequence());
        assertEquals(0, sample.getInvocationCount(Phase.SWAP));
        assertEquals(7, sample.getDurationNanos(Phase.FRAME_LIMIT));
        assertSame(durations, sample.durations);
        assertSame(invocations, sample.invocations);
    }

    @Test
    void enableChangesTakeEffectOnlyAtFrameBoundaries() {
        Clock clock = new Clock();
        LwjglFrameTimingRecorder recorder = new LwjglFrameTimingRecorder(clock);
        recorder.beginFrame();
        recorder.setEnabled(true);
        record(recorder, clock, Phase.APPLICATION, 1, 2);
        recorder.endFrame(true, false);
        assertEquals(0, clock.reads);

        recorder.beginFrame();
        recorder.setEnabled(false);
        record(recorder, clock, Phase.APPLICATION, 3, 5);
        clock.nanos = 6;
        recorder.endFrame(true, false);
        LwjglFrameTiming sample = new LwjglFrameTiming();
        assertTrue(recorder.copyTo(sample));
        assertEquals(2, sample.getDurationNanos(Phase.APPLICATION));
        int reads = clock.reads;
        recorder.beginFrame();
        record(recorder, clock, Phase.APPLICATION, 7, 9);
        recorder.endFrame(true, false);
        assertEquals(reads, clock.reads);
        assertTrue(recorder.copyTo(sample));
        assertEquals(1, sample.getSequence());
    }

    @Test
    void abortedFramesPreservePreviousSampleAndEndActiveTiming() {
        Clock clock = new Clock();
        LwjglFrameTimingRecorder recorder = new LwjglFrameTimingRecorder(clock);
        recorder.setEnabled(true);
        recorder.beginFrame();
        record(recorder, clock, Phase.APPLICATION, 1, 3);
        clock.nanos = 4;
        recorder.endFrame(true, false);
        recorder.beginFrame();
        record(recorder, clock, Phase.APPLICATION, 5, 9);
        recorder.endFrame(false, false);
        int reads = clock.reads;
        record(recorder, clock, Phase.EVENTS, 10, 20);
        assertEquals(reads, clock.reads);
        LwjglFrameTiming sample = new LwjglFrameTiming();
        assertTrue(recorder.copyTo(sample));
        assertEquals(1, sample.getSequence());
        assertEquals(2, sample.getDurationNanos(Phase.APPLICATION));

        recorder.beginFrame();
        clock.nanos = 21;
        recorder.endFrame(true, false);
        assertTrue(recorder.copyTo(sample));
        assertEquals(2, sample.getSequence());
        assertEquals(0, sample.getInvocationCount(Phase.APPLICATION));
    }

    @Test
    void elapsedTimeSurvivesNanoTimeSignedWrap() {
        Clock clock = new Clock();
        LwjglFrameTimingRecorder recorder = new LwjglFrameTimingRecorder(clock);
        recorder.setEnabled(true);
        clock.nanos = Long.MAX_VALUE - 5;
        recorder.beginFrame();
        long start = recorder.startSegment();
        clock.nanos = Long.MIN_VALUE + 4;
        recorder.endSegment(Phase.POST_FRAME, start);
        recorder.endFrame(true, false);
        LwjglFrameTiming sample = new LwjglFrameTiming();
        assertTrue(recorder.copyTo(sample));
        assertEquals(10, sample.getTotalNanos());
        assertEquals(10, sample.getDurationNanos(Phase.POST_FRAME));
    }

    @Test
    void readersCannotObservePartiallyPublishedSamples() throws Exception {
        Clock clock = new Clock();
        LwjglFrameTimingRecorder recorder = new LwjglFrameTimingRecorder(clock);
        recorder.setEnabled(true);
        FutureTask<Void> writer = new FutureTask<>(() -> {
            for (int sequence = 1; sequence <= 1_000; sequence++) {
                long base = sequence * 10_000L;
                clock.nanos = base;
                recorder.beginFrame();
                record(recorder, clock, Phase.APPLICATION, base + 1, base + sequence + 1);
                clock.nanos = base + sequence + 2;
                recorder.endFrame(true, sequence % 2 == 0);
            }
            return null;
        });
        Thread thread = new Thread(writer, "Window timing publisher");
        thread.start();
        LwjglFrameTiming sample = new LwjglFrameTiming();
        do {
            if (recorder.copyTo(sample)) {
                assertEquals(sample.getSequence(), sample.getDurationNanos(Phase.APPLICATION));
                assertEquals(sample.getSequence() + 2, sample.getTotalNanos());
                assertEquals(sample.getSequence() % 2 == 0, sample.isHdrPresented());
            }
        } while (!writer.isDone());
        writer.get(5, TimeUnit.SECONDS);
        thread.join();
        assertTrue(recorder.copyTo(sample));
        assertEquals(1_000, sample.getSequence());
        assertThrows(NullPointerException.class, () -> recorder.copyTo(null));
    }

    private static void record(LwjglFrameTimingRecorder recorder, Clock clock,
            Phase phase, long begin, long end) {
        clock.nanos = begin;
        long start = recorder.startSegment();
        clock.nanos = end;
        recorder.endSegment(phase, start);
    }
}
