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

class RGICommandListTextureUploadTest {
    private static final class Upload implements RGITextureUpload {
    }

    @Test
    void preservesUploadDrawOrderAndResetsCapabilityRequirementOnReuse() {
        Holds holds = new Holds();
        RGICommandList list = new RGICommandList(holds, 1, 8);
        Upload first = new Upload();
        Upload second = new Upload();
        list.begin();
        list.RGIUploadTexture(first);
        list.RGIDrawPrimitive(0, 3, 1);
        list.RGIUploadTexture(second);
        list.seal();
        Trace trace = new Trace();
        list.execute(trace.context);
        assertEquals(List.of(first, "draw", second), trace.commands);
        assertTrue(holds.live.isEmpty());
        assertEquals(2, holds.releases);
        list.begin();
        list.RGIDrawPrimitive(0, 3, 1);
        list.seal();
        trace.supported = false;
        list.execute(trace.context);
        assertEquals(4, trace.commands.size());
    }

    @Test
    void unsupportedUploadDoesNotConsumePrecedingDrawOrItsResourceHolds() {
        Holds holds = new Holds();
        RGICommandList list = new RGICommandList(holds);
        Upload upload = new Upload();
        list.begin();
        list.RGIDrawPrimitive(0, 3, 1);
        list.RGIUploadTexture(upload);
        list.seal();
        Trace trace = new Trace();
        trace.supported = false;
        assertThrows(UnsupportedOperationException.class, () -> list.execute(trace.context));
        assertEquals(RGICommandList.State.SEALED, list.getState());
        assertTrue(trace.commands.isEmpty());
        assertEquals(1, holds.live.get(upload));
        trace.supported = true;
        list.execute(trace.context);
        assertEquals(List.of("draw", upload), trace.commands);
        assertTrue(holds.live.isEmpty());
    }

    @Test
    void failedUploadReleasesCpuHoldsAndCannotReplayPartialBatch() {
        Holds holds = new Holds();
        RGICommandList list = new RGICommandList(holds);
        Upload upload = new Upload();
        list.begin();
        list.RGIUploadTexture(upload);
        list.RGIDrawPrimitive(0, 3, 1);
        list.seal();
        Trace trace = new Trace();
        trace.failure = new IllegalStateException("Injected upload failure");
        assertSame(trace.failure, assertThrows(IllegalStateException.class, () -> list.execute(trace.context)));
        assertEquals(RGICommandList.State.FAILED, list.getState());
        assertEquals(List.of(upload), trace.commands);
        assertTrue(holds.live.isEmpty());
        assertThrows(IllegalStateException.class, () -> list.execute(trace.context));
    }

    @Test
    void rejectsNullPassNestingAndCapacityBeforeTakingAnUploadHold() {
        Holds holds = new Holds();
        RGICommandList list = new RGICommandList(holds, 1, 2);
        Upload upload = new Upload();
        list.begin();
        assertThrows(NullPointerException.class, () -> list.RGIUploadTexture(null));
        list.RGIBeginResourcePass(new RGIRenderTarget() { }, 0, 0, 0, 1);
        assertThrows(IllegalStateException.class, () -> list.RGIUploadTexture(upload));
        list.RGIEndResourcePass();
        assertThrows(IllegalStateException.class, () -> list.RGIUploadTexture(upload));
        assertFalse(holds.live.containsKey(upload));
        list.discard();
        assertTrue(holds.live.isEmpty());
    }

    private static final class Holds implements RGIResourceRetention {
        final IdentityHashMap<RGIResource, Integer> live = new IdentityHashMap<>();
        int releases;

        @Override
        public void retain(RGIResource resource) {
            live.put(resource, live.getOrDefault(resource, 0) + 1);
        }

        @Override
        public void release(RGIResource resource) {
            Integer count = live.remove(resource);
            assertNotNull(count);
            if (count > 1) {
                live.put(resource, count - 1);
            }
            releases++;
        }
    }

    private static final class Trace {
        final List<Object> commands = new ArrayList<>();
        boolean supported = true;
        RuntimeException failure;
        final RGICommandContext context = (RGICommandContext) Proxy.newProxyInstance(
                RGICommandContext.class.getClassLoader(), new Class<?>[]{RGICommandContext.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "RGISupportsTextureUploads":
                            return supported;
                        case "RGIUploadTexture":
                            commands.add(args[0]);
                            if (failure != null) {
                                throw failure;
                            }
                            return null;
                        case "RGIDrawPrimitive":
                            commands.add("draw");
                            return null;
                        default:
                            throw new AssertionError(method.getName());
                    }
                });
    }
}
