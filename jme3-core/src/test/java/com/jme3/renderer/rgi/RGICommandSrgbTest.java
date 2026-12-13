/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 *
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
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RGICommandSrgbTest {
    @Test
    void retainsEpochAndReplaysBooleanStateInOrder() {
        Holds holds = new Holds();
        RGIRenderTarget output = new RGIRenderTarget() { };
        RGICommandList list = new RGICommandList(holds, 1, 16);
        list.begin();
        list.RGISetMainFrameBufferSrgb(output, false);
        list.RGISetRenderTarget(output);
        list.RGIClearAttachments(1, 0, 0, 0, 1, false, 0, 0, 1, 1);
        list.RGISetMainFrameBufferSrgb(output, true);
        list.RGIDrawPrimitive(0, 3, 1);
        list.seal();
        assertEquals(3, holds.count);
        List<String> operations = new ArrayList<>();
        list.execute(target(true, operations));
        assertEquals(List.of("srgb:false", "target", "clear", "srgb:true", "draw"), operations);
        assertEquals(0, holds.count);
    }

    @Test
    void unsupportedAdapterRejectsBeforeConsumptionAndCanBeRetried() {
        Holds holds = new Holds();
        RGICommandList list = new RGICommandList(holds);
        list.begin();
        list.RGISetMainFrameBufferSrgb(new RGIRenderTarget() { }, true);
        list.seal();
        List<String> operations = new ArrayList<>();
        assertThrows(UnsupportedOperationException.class, () -> list.execute(target(false, operations)));
        assertEquals(RGICommandList.State.SEALED, list.getState());
        assertTrue(operations.isEmpty());
        assertEquals(1, holds.count);
        list.execute(target(true, operations));
        assertEquals(List.of("srgb:true"), operations);
        assertEquals(0, holds.count);
    }

    @Test
    void discardReleasesEpochAndReuseDoesNotKeepCapabilityRequirement() {
        Holds holds = new Holds();
        RGICommandList list = new RGICommandList(holds);
        list.begin();
        list.RGISetMainFrameBufferSrgb(new RGIRenderTarget() { }, true);
        list.discard();
        assertEquals(0, holds.count);
        list.begin();
        list.RGIDrawPrimitive(0, 3, 1);
        list.seal();
        List<String> operations = new ArrayList<>();
        list.execute(target(false, operations));
        assertEquals(List.of("draw"), operations);
    }

    @Test
    void invalidEpochAndFailedRetainDoNotAppendCommands() {
        Holds holds = new Holds();
        RGICommandList list = new RGICommandList(holds);
        list.begin();
        assertThrows(NullPointerException.class, () -> list.RGISetMainFrameBufferSrgb(null, true));
        holds.fail = true;
        assertThrows(IllegalStateException.class,
                () -> list.RGISetMainFrameBufferSrgb(new RGIRenderTarget() { }, true));
        assertEquals(0, list.getCommandCount());
        assertEquals(0, holds.count);
        list.discard();
    }

    @Test
    void executorBatchForwardsStateAndPreservesLifecycleGuard() {
        Holds holds = new Holds();
        List<String> operations = new ArrayList<>();
        try (RGICommandExecutor executor = new RGICommandExecutor(Thread.currentThread(), Thread.currentThread(),
                target(true, operations), null, holds, 1)) {
            RGICommandExecutor.Batch batch = executor.tryAcquire();
            assertTrue(batch.RGISupportsMainFrameBufferSrgb());
            batch.RGISetMainFrameBufferSrgb(new RGIRenderTarget() { }, false);
            executor.submit(batch);
            assertThrows(IllegalStateException.class,
                    () -> batch.RGISetMainFrameBufferSrgb(new RGIRenderTarget() { }, true));
            assertTrue(executor.pumpOnce());
            assertEquals(List.of("srgb:false"), operations);
            assertEquals(0, holds.count);
            executor.recycle(batch);
        }
    }

    private static RGICommandContext target(boolean supportsSrgb, List<String> operations) {
        return (RGICommandContext) Proxy.newProxyInstance(RGICommandContext.class.getClassLoader(),
                new Class<?>[]{RGICommandContext.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "RGISupportsMainFrameBufferSrgb":
                            return supportsSrgb;
                        case "RGISupportsRenderTargetCommands":
                            return true;
                        case "RGISetMainFrameBufferSrgb":
                            operations.add("srgb:" + args[1]);
                            return null;
                        case "RGISetRenderTarget":
                            operations.add("target");
                            return null;
                        case "RGIClearAttachments":
                            operations.add("clear");
                            return null;
                        case "RGIDrawPrimitive":
                            operations.add("draw");
                            return null;
                        default:
                            throw new AssertionError(method.getName());
                    }
                });
    }

    private static final class Holds implements RGIResourceRetention {
        int count;
        boolean fail;

        @Override
        public void retain(RGIResource resource) {
            if (fail) {
                throw new IllegalStateException("Injected retention failure");
            }
            count++;
        }

        @Override
        public void release(RGIResource resource) {
            count--;
        }
    }
}
