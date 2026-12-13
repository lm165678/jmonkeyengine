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

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RGICommandListProfilingTest {
    private static final class Query implements RGIProfilingQuery {
    }

    @Test
    void preservesMeasurementAroundPassAndResetsCapabilityOnReuse() {
        Holds holds = new Holds();
        RGICommandList list = new RGICommandList(holds);
        Query query = new Query();
        list.begin();
        list.RGIBeginResourcePass(new RGIRenderTarget() { }, 0, 0, 0, 1);
        list.RGIBeginProfilingQuery(query);
        list.RGIDrawIndexedResource(3, 1, 0, 0, 0);
        list.RGIEndProfilingQuery(query);
        list.RGIEndResourcePass();
        list.seal();
        Trace trace = new Trace();
        list.execute(trace.context, trace.resources);
        assertEquals(List.of("pass", "begin", "draw", "end", "endPass"), trace.events);
        assertSame(query, trace.begun);
        assertSame(query, trace.ended);
        assertTrue(holds.live.isEmpty());
        list.begin();
        list.RGIDrawPrimitive(0, 3, 1);
        list.seal();
        trace.supported = false;
        list.execute(trace.context);
        assertEquals("draw", trace.events.get(5));
    }

    @Test
    void missingCapabilityRejectsBeforeAnyDrawAndPreservesRetryHolds() {
        Holds holds = new Holds();
        RGICommandList list = new RGICommandList(holds);
        Query query = new Query();
        list.begin();
        list.RGIDrawPrimitive(0, 3, 1);
        list.RGIBeginProfilingQuery(query);
        list.RGIEndProfilingQuery(query);
        list.seal();
        Trace trace = new Trace();
        trace.supported = false;
        assertThrows(UnsupportedOperationException.class, () -> list.execute(trace.context));
        assertEquals(RGICommandList.State.SEALED, list.getState());
        assertTrue(trace.events.isEmpty());
        assertEquals(2, holds.live.get(query));
        trace.supported = true;
        list.execute(trace.context);
        assertTrue(holds.live.isEmpty());
    }

    @Test
    void failedEndCannotReplayThePartialMeasurement() {
        Holds holds = new Holds();
        RGICommandList list = new RGICommandList(holds);
        Query query = new Query();
        list.begin();
        list.RGIBeginProfilingQuery(query);
        list.RGIEndProfilingQuery(query);
        list.seal();
        Trace trace = new Trace();
        trace.failure = new IllegalStateException("Injected query end failure");
        assertSame(trace.failure, assertThrows(IllegalStateException.class, () -> list.execute(trace.context)));
        assertEquals(RGICommandList.State.FAILED, list.getState());
        assertTrue(holds.live.isEmpty());
        assertThrows(IllegalStateException.class, () -> list.execute(trace.context));
    }

    @Test
    void invalidArgumentsAndCapacityDoNotAcquireAdditionalHolds() {
        Holds holds = new Holds();
        RGICommandList list = new RGICommandList(holds, 1, 1);
        Query query = new Query();
        list.begin();
        assertThrows(NullPointerException.class, () -> list.RGIBeginProfilingQuery(null));
        list.RGIBeginProfilingQuery(query);
        assertThrows(IllegalStateException.class, () -> list.RGIEndProfilingQuery(query));
        assertEquals(1, holds.live.get(query));
        list.discard();
        assertTrue(holds.live.isEmpty());
    }

    @Test
    void executorForwardsProfilingAndRejectsRecycledBatch() {
        Holds holds = new Holds();
        Trace trace = new Trace();
        Query query = new Query();
        try (RGICommandExecutor executor = new RGICommandExecutor(Thread.currentThread(),
                Thread.currentThread(), trace.context, null, holds, 1)) {
            RGICommandExecutor.Batch batch = executor.tryAcquire();
            batch.RGIBeginProfilingQuery(query);
            batch.RGIDrawPrimitive(0, 3, 1);
            batch.RGIEndProfilingQuery(query);
            executor.submit(batch);
            assertTrue(executor.pumpOnce());
            assertEquals(List.of("begin", "draw", "end"), trace.events);
            assertTrue(holds.live.isEmpty());
            executor.recycle(batch);
            assertThrows(IllegalStateException.class, () -> batch.RGIBeginProfilingQuery(query));
        }
    }

    private static final class Holds implements RGIResourceRetention {
        final IdentityHashMap<RGIResource, Integer> live = new IdentityHashMap<>();

        @Override
        public void retain(RGIResource resource) {
            live.merge(resource, 1, Integer::sum);
        }

        @Override
        public void release(RGIResource resource) {
            int count = live.get(resource);
            if (count == 1) {
                live.remove(resource);
            } else {
                live.put(resource, count - 1);
            }
        }
    }

    private static final class Trace {
        final List<String> events = new ArrayList<>();
        boolean supported = true;
        RuntimeException failure;
        RGIProfilingQuery begun;
        RGIProfilingQuery ended;
        final Object proxy = Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{RGICommandContext.class, RGICommands.class}, (object, method, args) -> {
                    switch (method.getName()) {
                        case "RGISupportsProfilingQueries":
                            return supported;
                        case "RGISupportsResourceCommands":
                            return true;
                        case "RGIBeginProfilingQuery":
                            begun = (RGIProfilingQuery) args[0];
                            events.add("begin");
                            return null;
                        case "RGIEndProfilingQuery":
                            ended = (RGIProfilingQuery) args[0];
                            events.add("end");
                            if (failure != null) {
                                throw failure;
                            }
                            return null;
                        case "RGIBeginResourcePass":
                            events.add("pass");
                            return null;
                        case "RGIEndResourcePass":
                            events.add("endPass");
                            return null;
                        case "RGIDrawPrimitive":
                        case "RGIDrawIndexedResource":
                            events.add("draw");
                            return null;
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
        final RGICommandContext context = (RGICommandContext) proxy;
        final RGICommands resources = (RGICommands) proxy;
    }
}
