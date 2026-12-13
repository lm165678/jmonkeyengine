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
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RGICommandListRenderTargetTest {
    @Test
    void preservesOrderSignedCoordinatesAndExactFloatBitsWithoutResourcePasses() {
        Holds holds = new Holds();
        RGICommandList list = new RGICommandList(holds, 1, 16);
        RGIRenderTarget first = new RGIRenderTarget() { };
        RGIRenderTarget second = new RGIRenderTarget() { };
        Trace direct = new Trace();
        sequence(direct.context, first, second);
        list.begin();
        sequence(list, first, second);
        list.seal();
        Trace replay = new Trace();
        list.execute(replay.context);
        assertEquals(direct.calls, replay.calls);
        assertEquals(6, list.getCommandCount());
        assertTrue(holds.counts.isEmpty());
        assertEquals(holds.retained, holds.released);
        list.begin();
        list.RGIDrawPrimitive(0, 3, 1);
        list.seal();
        replay.supported = false;
        list.execute(replay.context);
        assertEquals(RGICommandList.State.EXECUTED, list.getState());
    }

    private static void sequence(RGICommandContext context, RGIRenderTarget first, RGIRenderTarget second) {
        context.RGISetRenderTarget(first);
        context.RGISetScissor(true, Integer.MIN_VALUE, -7, 0, Integer.MAX_VALUE);
        context.RGIClearAttachments(7, -0.0f, Float.MIN_VALUE, 3.25f, 1.0f, true, -4, 5, 6, 7);
        context.RGICopyRenderTarget(first, second, Integer.MIN_VALUE, 3, 4, Integer.MAX_VALUE, -8, 9, 0, -11, 3);
        context.RGISetScissor(false, 0, 0, 0, 0);
        context.RGISetRenderTarget(null);
    }

    @Test
    void capabilityFailureLeavesSealedBatchAndHoldsUnchanged() {
        Holds holds = new Holds();
        RGICommandList list = new RGICommandList(holds);
        RGIRenderTarget target = new RGIRenderTarget() { };
        list.begin();
        list.RGISetRenderTarget(target);
        list.seal();
        Trace replay = new Trace();
        replay.supported = false;
        assertThrows(UnsupportedOperationException.class, () -> list.execute(replay.context));
        assertEquals(RGICommandList.State.SEALED, list.getState());
        assertTrue(replay.calls.isEmpty());
        assertEquals(1, holds.counts.get(target));
        replay.supported = true;
        list.execute(replay.context);
        assertTrue(holds.counts.isEmpty());
    }

    @Test
    void failedSecondEndpointRetainRollsBackOnlyTheUnfinishedCopy() {
        Holds holds = new Holds();
        RGICommandList list = new RGICommandList(holds);
        RGIRenderTarget first = new RGIRenderTarget() { };
        RGIRenderTarget second = new RGIRenderTarget() { };
        holds.fail = second;
        list.begin();
        list.RGISetRenderTarget(first);
        assertThrows(IllegalArgumentException.class,
                () -> list.RGICopyRenderTarget(first, second, 0, 0, 10, 10, 0, 0, 10, 10, 1));
        assertEquals(1, list.getCommandCount());
        assertEquals(1, holds.counts.get(first));
        assertFalse(holds.counts.containsKey(second));
        list.discard();
        assertTrue(holds.counts.isEmpty());
        assertEquals(holds.retained, holds.released);
    }

    @Test
    void rejectsInvalidMasksRectsAndPassNestingBeforeAppending() {
        RGICommandList list = new RGICommandList(new Holds());
        RGIRenderTarget target = new RGIRenderTarget() { };
        list.begin();
        assertThrows(IllegalArgumentException.class, () -> list.RGISetScissor(true, 0, 0, -1, 2));
        assertThrows(IllegalArgumentException.class,
                () -> list.RGIClearAttachments(8, 0, 0, 0, 1, false, 0, 0, 2, 2));
        assertThrows(IllegalArgumentException.class,
                () -> list.RGIClearAttachments(1, Float.NaN, 0, 0, 1, false, 0, 0, 2, 2));
        assertThrows(IllegalArgumentException.class,
                () -> list.RGICopyRenderTarget(target, null, 0, 0, 2, 2, 0, 0, 2, 2, 4));
        assertEquals(0, list.getCommandCount());
        list.RGIBeginResourcePass(target, 0, 0, 0, 1);
        assertThrows(IllegalStateException.class, () -> list.RGISetRenderTarget(target));
        assertThrows(IllegalStateException.class, () -> list.RGISetScissor(false, 0, 0, 0, 0));
        list.RGIEndResourcePass();
        assertEquals(2, list.getCommandCount());
        list.discard();
    }

    @Test
    void failedReplayReleasesBothEndpointsAndCannotBeRetried() {
        Holds holds = new Holds();
        RGICommandList list = new RGICommandList(holds);
        RGIRenderTarget target = new RGIRenderTarget() { };
        list.begin();
        list.RGICopyRenderTarget(target, target, 0, 0, 2, 2, 0, 0, 2, 2, 1);
        list.seal();
        Trace replay = new Trace();
        replay.failCopy = true;
        assertThrows(IllegalStateException.class, () -> list.execute(replay.context));
        assertEquals(RGICommandList.State.FAILED, list.getState());
        assertTrue(holds.counts.isEmpty());
        assertEquals(holds.retained, holds.released);
        assertThrows(IllegalStateException.class, () -> list.execute(replay.context));
    }

    private static final class Holds implements RGIResourceRetention {
        final IdentityHashMap<RGIResource, Integer> counts = new IdentityHashMap<>();
        RGIResource fail;
        int retained;
        int released;

        @Override
        public void retain(RGIResource resource) {
            if (resource == fail) {
                throw new IllegalArgumentException("Injected missing target");
            }
            counts.put(resource, counts.getOrDefault(resource, 0) + 1);
            retained++;
        }

        @Override
        public void release(RGIResource resource) {
            Integer count = counts.get(resource);
            assertNotNull(count);
            if (count == 1) {
                counts.remove(resource);
            } else {
                counts.put(resource, count - 1);
            }
            released++;
        }
    }

    private static final class Trace {
        final List<List<Object>> calls = new ArrayList<>();
        boolean supported = true;
        boolean failCopy;
        final RGICommandContext context = (RGICommandContext) Proxy.newProxyInstance(
                RGICommandContext.class.getClassLoader(), new Class<?>[]{RGICommandContext.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("RGISupportsRenderTargetCommands")) {
                        return supported;
                    }
                    if (failCopy && method.getName().equals("RGICopyRenderTarget")) {
                        throw new IllegalStateException("Injected device copy failure");
                    }
                    List<Object> call = new ArrayList<>();
                    call.add(method.getName());
                    if (args != null) {
                        call.addAll(Arrays.asList(args));
                    }
                    calls.add(call);
                    return null;
                });
    }
}
