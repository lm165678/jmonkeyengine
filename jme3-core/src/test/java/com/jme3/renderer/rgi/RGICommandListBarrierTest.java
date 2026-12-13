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
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RGICommandListBarrierTest {
    @Test
    void barrierStaysBetweenProducerAndConsumerCommands() {
        Recording device = new Recording();
        RGICommandList list = new RGICommandList(RGIResourceRetention.callerOwned());
        list.begin();
        list.RGIDispatch(2, 1, 1);
        int domains = RGIBarrier.VERTEX_BUFFER | RGIBarrier.INDIRECT_COMMAND;
        list.RGIResourceBarrier(domains);
        list.RGIDrawPrimitive(0, 3, 1);
        list.seal();
        list.executeResources(device);
        assertEquals(List.of("RGIDispatch[2, 1, 1]", "barrier:" + domains,
                "RGIDrawPrimitive[0, 3, 1]"), device.calls);
    }

    @Test
    void missingDeviceIsRejectedBeforeDispatchAndListCanStillExecute() {
        Recording device = new Recording();
        RGICommands resources = new RGICommands() {
            @Override
            public boolean RGISupportsResourceCommands() {
                return true;
            }
        };
        RGICommandList list = new RGICommandList(RGIResourceRetention.callerOwned());
        list.begin();
        list.RGIDispatch(1, 1, 1);
        list.RGIResourceBarrier(RGIBarrier.ALL);
        list.seal();
        assertThrows(UnsupportedOperationException.class, () -> list.execute(device.context, resources));
        assertEquals(RGICommandList.State.SEALED, list.getState());
        assertTrue(device.calls.isEmpty());
        list.execute(device.context, device);
        assertEquals(List.of("RGIDispatch[1, 1, 1]", "barrier:" + RGIBarrier.ALL), device.calls);
    }

    @Test
    void invalidDomainsLeaveRecordedCommandsIntactAndZeroIsANoop() {
        RGICommandList list = new RGICommandList(RGIResourceRetention.callerOwned());
        assertThrows(IllegalStateException.class, () -> list.RGIResourceBarrier(0));
        list.begin();
        list.RGIDispatch(1, 1, 1);
        list.RGIResourceBarrier(0);
        assertThrows(IllegalArgumentException.class, () -> list.RGIResourceBarrier(1 << 29));
        assertEquals(1, list.getCommandCount());
        list.seal();
        Recording device = new Recording();
        list.execute(device.context);
        assertEquals(List.of("RGIDispatch[1, 1, 1]"), device.calls);
    }

    private static final class Recording implements RGIInterface {
        final List<String> calls = new ArrayList<>();
        final RGICommandContext context = (RGICommandContext) Proxy.newProxyInstance(
                RGICommandContext.class.getClassLoader(), new Class<?>[]{RGICommandContext.class},
                (proxy, method, arguments) -> {
                    calls.add(method.getName() + Arrays.toString(arguments));
                    return null;
                });

        @Override
        public RGICommandContext RGIGetCommandContext() {
            return context;
        }

        @Override
        public boolean RGISupportsResourceCommands() {
            return true;
        }

        @Override
        public void RGIResourceBarrier(int domains) {
            calls.add("barrier:" + domains);
        }
    }
}
