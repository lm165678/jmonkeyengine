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

import com.jme3.renderer.Renderer;
import com.jme3.texture.Image;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyRecordingStreamTest {
    @Test
    void frameCapacityWaitsForGpuRetirementRatherThanOnlyCpuReplay() throws Exception {
        var gl = new LegacyIndirectRecordingTest.Mock();
        gl.completionReady = false;
        try (var fixture = new LegacyIndirectRecordingTest.Fixture(false, gl)) {
            AtomicReference<OpenGLRecordingStream> published = new AtomicReference<>();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            CountDownLatch firstTwo = new CountDownLatch(1);
            AtomicBoolean thirdStarted = new AtomicBoolean();
            Thread producer = new Thread(() -> {
                try {
                    OpenGLRecordingStream stream = published.get();
                    Renderer renderer = stream.attachProducer();
                    for (int frame = 0; frame < 3; frame++) {
                        if (frame == 2) {
                            assertEquals(0, stream.getCompletedFrameCount());
                            firstTwo.countDown();
                        }
                        stream.beginFrame();
                        if (frame == 2) {
                            thirdStarted.set(true);
                        }
                        renderer.setViewPort(0, 0, 40, 30);
                        renderer.clearBuffers(true, true, false);
                        stream.endFrame();
                    }
                    stream.closeProducer();
                } catch (Throwable problem) {
                    failure.set(problem);
                }
            });
            OpenGLRecordingStream stream = new OpenGLRecordingStream(fixture.driver,
                    producer, null, 40, 30, 4096, 4096);
            published.set(stream);
            int callsBefore = gl.nativeCalls;
            producer.start();
            assertTrue(firstTwo.await(5, TimeUnit.SECONDS));
            assertEquals(callsBefore, gl.nativeCalls, "Producer recording must not call native GL");
            assertTrue(stream.pumpOnce());
            assertTrue(stream.pumpOnce());
            assertEquals(2, stream.getSubmittedFrameCount());
            assertEquals(0, stream.getCompletedFrameCount());
            assertFalse(thirdStarted.get(), "CPU replay does not release a pending GPU frame slot");
            assertFalse(stream.isIdle());
            assertThrows(IllegalStateException.class, stream::close);
            gl.completionReady = true;
            drain(stream, producer);
            assertNull(failure.get());
            assertTrue(thirdStarted.get());
            assertTrue(stream.isIdle());
            assertEquals(3, stream.getSubmittedFrameCount());
            assertEquals(3, stream.getCompletedFrameCount());
            stream.close();
            assertEquals(3, stream.getCompletedFrameCount());
        }
    }

    @Test
    void synchronousPrefixReusesItsFrameSlotAndFinishesBeforeProducerResumes() throws Exception {
        try (var fixture = new LegacyIndirectRecordingTest.Fixture(false)) {
            AtomicReference<OpenGLRecordingStream> published = new AtomicReference<>();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread producer = new Thread(() -> {
                try {
                    OpenGLRecordingStream stream = published.get();
                    Renderer renderer = stream.attachProducer();
                    stream.beginFrame();
                    renderer.setViewPort(0, 0, 40, 30);
                    renderer.clearBuffers(true, true, false);
                    ByteBuffer result = ByteBuffer.allocateDirect(40 * 30 * 4);
                    renderer.readFrameBufferWithFormat(null, result, Image.Format.RGBA8);
                    assertEquals(0, result.position());
                    assertEquals(0, stream.getCompletedFrameCount(), "Readback prefixes are not full frames");
                    renderer.clearBuffers(true, false, false);
                    stream.endFrame();
                    stream.closeProducer();
                } catch (Throwable problem) {
                    failure.set(problem);
                }
            });
            OpenGLRecordingStream stream = new OpenGLRecordingStream(fixture.driver,
                    producer, null, 40, 30, 4096, 4096);
            published.set(stream);
            producer.start();
            drain(stream, producer);
            assertNull(failure.get());
            assertEquals(1, stream.getSubmittedFrameCount(), "Readback prefixes must not become presented frames");
            assertEquals(1, stream.getCompletedFrameCount());
            stream.close();
        }
    }

    private static void drain(OpenGLRecordingStream stream, Thread producer) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (producer.isAlive() || !stream.isIdle()) {
            if (System.nanoTime() >= deadline) {
                producer.interrupt();
                producer.join(1000);
                fail("Producer/device stream did not drain before its deadline");
            }
            if (!stream.pumpOnce()) {
                stream.awaitWork();
            }
        }
        producer.join(1000);
    }
}
