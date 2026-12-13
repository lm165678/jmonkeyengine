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
package com.jme3.renderer.rgi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RGICommandListTest {
    @Test
    void preservesOrderArgumentsAndIndirectArraySnapshot() {
        Retention retention = new Retention();
        RGICommandList list = new RGICommandList(retention, 1, 16);
        Handles handles = new Handles();
        Capture direct = new Capture();
        Capture replay = new Capture();
        int[] counts = {3, 12, 27};
        record(direct, handles, counts);
        list.begin();
        record(list, handles, counts);
        counts[0] = 999;
        list.seal();

        list.execute(replay);

        assertEquals(direct.calls, replay.calls);
        assertEquals(RGICommandList.State.EXECUTED, list.getState());
        assertEquals(7, list.getCommandCount());
        assertTrue(retention.holds.isEmpty());
        assertEquals(6, retention.acquisitions);
        assertEquals(retention.acquisitions, retention.releases);
        assertThrows(IllegalStateException.class, () -> list.execute(replay));
    }

    @Test
    void repeatedReferencesRemainAliveUntilTheWholeBatchIsConsumed() {
        Retention retention = new Retention();
        RGICommandList list = new RGICommandList(retention);
        Handles handles = new Handles();
        list.begin();
        list.RGISetGraphicsPipeline(handles.pipeline);
        list.RGISetGraphicsPipeline(handles.pipeline);
        list.RGIDrawPrimitive(0, 3, 1);
        list.seal();
        retention.requestDestroy(handles.pipeline);
        assertFalse(retention.destroyed.contains(handles.pipeline));

        list.execute(new Capture() {
            @Override
            public void RGIDrawPrimitive(int first, int vertices, int instances) {
                assertEquals(2, retention.holds.get(handles.pipeline));
                assertFalse(retention.destroyed.contains(handles.pipeline));
            }
        });

        assertTrue(retention.destroyed.contains(handles.pipeline));
        assertTrue(retention.holds.isEmpty());
    }

    @Test
    void discardReleasesHoldsAndReusesStorageForDifferentCommands() {
        Retention retention = new Retention();
        RGICommandList list = new RGICommandList(retention, 1, 8);
        Handles handles = new Handles();
        list.begin();
        record(list, handles, new int[]{4});
        list.seal();
        list.discard();
        assertEquals(0, list.getCommandCount());
        assertTrue(retention.holds.isEmpty());
        list.begin();
        list.RGIDispatch(1, 2, 3);
        list.seal();
        Capture target = new Capture();
        list.execute(target);
        assertEquals(Arrays.asList("dispatch:1:2:3"), target.calls);
        assertEquals(retention.acquisitions, retention.releases);
    }

    @Test
    void retentionFailureRollsBackOnlyTheUnfinishedCommand() {
        Retention retention = new Retention();
        RGICommandList list = new RGICommandList(retention);
        Handles handles = new Handles();
        list.begin();
        list.RGISetGraphicsPipeline(handles.pipeline);
        retention.rejected = handles.countBuffer;
        assertThrows(IllegalArgumentException.class, () -> list.RGIDrawIndexedIndirect(
                handles.commands, 0, 1, handles.countBuffer, 0, handles.statistics, new int[]{3}, 3));
        assertEquals(1, list.getCommandCount());
        assertFalse(retention.holds.containsKey(handles.commands));
        assertEquals(1, retention.holds.get(handles.pipeline));
        retention.rejected = null;
        list.RGISetShaderBindings(handles.bindings);
        list.seal();
        Capture capture = new Capture();
        list.execute(capture);
        assertEquals(Arrays.asList(handles.pipeline, handles.bindings), capture.calls);
        assertTrue(retention.holds.isEmpty());
    }

    @Test
    void nullableBindingsAndIndirectResourcesDoNotReusePreviousValues() {
        Retention retention = new Retention();
        RGICommandList list = new RGICommandList(retention);
        Handles handles = new Handles();
        list.begin();
        list.RGISetShaderBindings(handles.bindings);
        list.RGIDrawIndexedIndirect(handles.commands, 32, 1, handles.countBuffer,
                16, handles.statistics, new int[]{3, 6}, 20);
        list.seal();
        list.execute(new Capture());
        list.begin();
        list.RGISetShaderBindings(null);
        list.RGIDrawIndexedIndirect(handles.commands, 0, 0, null, 0, null, null, 0);
        list.seal();
        Capture capture = new Capture();
        list.execute(capture);
        assertNull(capture.calls.get(0));
        assertEquals(Arrays.asList(handles.commands, 0L, 0, null, 0L, null, "null", 0),
                capture.calls.get(1));
        assertTrue(retention.holds.isEmpty());
        assertEquals(retention.acquisitions, retention.releases);
    }

    @Test
    void backendFailureReleasesResourcesAndPreventsPartialRetry() {
        Retention retention = new Retention();
        RGICommandList list = new RGICommandList(retention);
        Handles handles = new Handles();
        list.begin();
        record(list, handles, null);
        list.seal();
        RuntimeException failure = new IllegalStateException("device failed");
        Capture broken = new Capture() {
            @Override
            public void RGIDrawPrimitive(int first, int vertices, int instances) {
                throw failure;
            }
        };

        assertSame(failure, assertThrows(IllegalStateException.class, () -> list.execute(broken)));
        assertEquals(3, broken.calls.size());
        assertEquals(RGICommandList.State.FAILED, list.getState());
        assertTrue(retention.holds.isEmpty());
        assertThrows(IllegalStateException.class, () -> list.execute(new Capture()));
        list.begin();
        list.RGIDispatch(1, 1, 1);
        list.seal();
        list.execute(new Capture());
        assertEquals(RGICommandList.State.EXECUTED, list.getState());
    }

    @Test
    void cleanupFailureReleasesOtherHoldsAndPreservesOriginalError() {
        Handles handles = new Handles();
        Retention retention = new Retention() {
            @Override
            public void release(RGIResource resource) {
                super.release(resource);
                if (resource == handles.pipeline) {
                    throw new IllegalStateException("release failed");
                }
            }
        };
        RGICommandList list = new RGICommandList(retention);
        list.begin();
        record(list, handles, null);
        list.seal();
        RuntimeException failure = new IllegalStateException("draw failed");
        Capture broken = new Capture() {
            @Override
            public void RGIDrawPrimitive(int first, int vertices, int instances) {
                throw failure;
            }
        };
        assertSame(failure, assertThrows(IllegalStateException.class, () -> list.execute(broken)));
        assertEquals("release failed", failure.getSuppressed()[0].getMessage());
        assertTrue(retention.holds.isEmpty());
        assertEquals(retention.acquisitions, retention.releases);
    }

    @Test
    void rejectsWrongProducerAndSupportsConsumerHandoff() throws Exception {
        RGICommandList list = new RGICommandList(RGIResourceRetention.callerOwned());
        list.begin();
        assertTrue(onThread(() -> list.RGIDispatch(1, 1, 1)) instanceof IllegalStateException);
        assertTrue(onThread(list::seal) instanceof IllegalStateException);
        assertTrue(onThread(list::discard) instanceof IllegalStateException);
        list.RGIDispatch(2, 3, 4);
        list.seal();
        Capture capture = new Capture();
        assertNull(onThread(() -> list.execute(capture)));
        assertEquals(Arrays.asList("dispatch:2:3:4"), capture.calls);
    }

    @Test
    void cannotRecordDiscardOrExecuteAgainWhileConsumerIsRunning() throws Exception {
        RGICommandList list = new RGICommandList(RGIResourceRetention.callerOwned());
        list.begin();
        list.RGIDispatch(1, 1, 1);
        list.seal();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread consumer = new Thread(() -> {
            try {
                list.execute(new Capture() {
                    @Override
                    public void RGIDispatch(int x, int y, int z) {
                        entered.countDown();
                        try {
                            assertTrue(finish.await(5, TimeUnit.SECONDS));
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(exception);
                        }
                    }
                });
            } catch (Throwable exception) {
                failure.set(exception);
            }
        });
        consumer.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, list::begin);
            assertThrows(IllegalStateException.class, list::discard);
            assertThrows(IllegalStateException.class, () -> list.execute(new Capture()));
            assertThrows(IllegalStateException.class, () -> list.RGIDispatch(1, 1, 1));
        } finally {
            finish.countDown();
            consumer.join(5000);
        }
        assertFalse(consumer.isAlive());
        assertNull(failure.get());
    }

    @Test
    void commandLimitIsAtomicAndListCanBeReused() {
        RGICommandList list = new RGICommandList(RGIResourceRetention.callerOwned(), 1, 3);
        assertThrows(IllegalStateException.class, () -> list.RGIDispatch(1, 1, 1));
        for (int batch = 0; batch < 10; batch++) {
            list.begin();
            for (int index = 0; index < 3; index++) {
                list.RGIDispatch(index, batch, 1);
            }
            assertThrows(IllegalStateException.class, () -> list.RGIDispatch(9, 9, 9));
            list.seal();
            assertThrows(IllegalStateException.class, list::begin);
            assertThrows(IllegalArgumentException.class, () -> list.execute(list));
            Capture capture = new Capture();
            list.execute(capture);
            assertEquals(3, capture.calls.size());
        }
    }

    private static void record(RGICommandContext target, Handles handles, int[] counts) {
        target.RGISetGraphicsPipeline(handles.pipeline);
        target.RGISetShaderBindings(handles.bindings);
        target.RGISetVertexInput(handles.input);
        target.RGIDrawPrimitive(7, 11, 13);
        target.RGIDrawIndexedPrimitive(5, 6, -2, 17, 19, 23);
        target.RGIDrawIndexedIndirect(handles.commands, (1L << 33) + 32, 29,
                handles.countBuffer, (1L << 32) + 12, handles.statistics, counts, 31);
        target.RGIDispatch(2, 3, 4);
    }

    private static Throwable onThread(Runnable task) throws InterruptedException {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try {
                task.run();
            } catch (Throwable exception) {
                failure.set(exception);
            }
        });
        thread.start();
        thread.join(5000);
        assertFalse(thread.isAlive());
        return failure.get();
    }

    private static final class Handles {
        final RGIGraphicsPipeline pipeline = new RGIGraphicsPipeline() { };
        final RGIShaderBindings bindings = new RGIShaderBindings() { };
        final RGIVertexInput input = new RGIVertexInput() { };
        final RGIBuffer commands = new RGIBuffer() { };
        final RGIBuffer countBuffer = new RGIBuffer() { };
        final RGIBuffer statistics = new RGIBuffer() { };
    }

    private static class Retention implements RGIResourceRetention {
        final Map<RGIResource, Integer> holds = new IdentityHashMap<>();
        final List<RGIResource> pendingDestroy = new ArrayList<>();
        final List<RGIResource> destroyed = new ArrayList<>();
        RGIResource rejected;
        int acquisitions;
        int releases;

        @Override
        public void retain(RGIResource resource) {
            if (resource == rejected) {
                throw new IllegalArgumentException("Resource unavailable");
            }
            holds.put(resource, holds.getOrDefault(resource, 0) + 1);
            acquisitions++;
        }

        @Override
        public void release(RGIResource resource) {
            int remaining = holds.get(resource) - 1;
            if (remaining == 0) {
                holds.remove(resource);
                if (pendingDestroy.remove(resource)) {
                    destroyed.add(resource);
                }
            } else {
                holds.put(resource, remaining);
            }
            releases++;
        }

        void requestDestroy(RGIResource resource) {
            if (holds.containsKey(resource)) {
                pendingDestroy.add(resource);
            } else {
                destroyed.add(resource);
            }
        }
    }

    private static class Capture implements RGICommandContext {
        final List<Object> calls = new ArrayList<>();

        @Override
        public void RGISetGraphicsPipeline(RGIGraphicsPipeline pipeline) {
            calls.add(pipeline);
        }

        @Override
        public void RGISetShaderBindings(RGIShaderBindings bindings) {
            calls.add(bindings);
        }

        @Override
        public void RGISetVertexInput(RGIVertexInput input) {
            calls.add(input);
        }

        @Override
        public void RGIDrawPrimitive(int first, int vertices, int instances) {
            calls.add("draw:" + first + ":" + vertices + ":" + instances);
        }

        @Override
        public void RGIDrawIndexedPrimitive(int first, int count, int base, int instances,
                int firstInstance, int maxVertex) {
            calls.add("indexed:" + first + ":" + count + ":" + base + ":" + instances
                    + ":" + firstInstance + ":" + maxVertex);
        }

        @Override
        public void RGIDrawIndexedIndirect(RGIBuffer commands, long offset, int draws,
                RGIBuffer countBuffer, long countOffset, RGIBuffer statistics,
                int[] vertexCounts, int maxVertex) {
            calls.add(Arrays.asList(commands, offset, draws, countBuffer, countOffset,
                    statistics, Arrays.toString(vertexCounts), maxVertex));
        }

        @Override
        public void RGIDispatch(int x, int y, int z) {
            calls.add("dispatch:" + x + ":" + y + ":" + z);
        }
    }
}
