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
package com.jme3.renderer.opengl;

import com.jme3.renderer.rgi.RGICommandContext;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIResourceRetention;
import com.jme3.renderer.rgi.RGIShaderBindings;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyUniformChainTest {
    @Test
    void completedTicketsReturnBudgetAndPrunedFailuresRemainVisible() {
        LegacyRecordingBackend.UniformChain chain = new LegacyRecordingBackend.UniformChain();
        java.util.List<RGICommandList> lists = new java.util.ArrayList<>();
        for (int i = 0; i < 1024; i++) {
            RGICommandList list = list();
            list.begin();
            list.seal();
            chain.add(i, list);
            lists.add(list);
        }
        assertThrows(IllegalStateException.class, () -> chain.check(Long.MAX_VALUE));
        lists.get(0).execute(context(false));
        assertDoesNotThrow(() -> chain.check(Long.MAX_VALUE));
        lists.get(1).discard();
        assertThrows(IllegalStateException.class, () -> chain.check(Long.MAX_VALUE));
        RGICommandList next = list();
        next.begin();
        next.seal();
        chain.add(1024, next);
        assertThrows(IllegalStateException.class, () -> chain.check(1));
        assertDoesNotThrow(() -> chain.check(0));
        next.discard();
        for (RGICommandList list : lists) {
            list.discard();
        }
    }

    @Test
    void completedHistorySurvivesDiscardAndSeveralUnrelatedReuses() {
        LegacyRecordingBackend.UniformChain chain = new LegacyRecordingBackend.UniformChain();
        RGICommandList list = list();
        list.begin();
        list.seal();
        chain.add(1, list);
        list.execute(context(false));
        list.discard();
        reuseSuccessfully(list);
        list.begin();
        assertDoesNotThrow(() -> chain.check(Long.MAX_VALUE));
        list.discard();
    }

    @Test
    void cancelledHistoryCannotBeHiddenByLaterSuccessfulReuses() {
        LegacyRecordingBackend.UniformChain chain = new LegacyRecordingBackend.UniformChain();
        RGICommandList list = list();
        list.begin();
        list.seal();
        chain.add(2, list);
        list.discard();
        reuseSuccessfully(list);
        assertThrows(IllegalStateException.class, () -> chain.check(2));
        assertThrows(IllegalStateException.class, () -> chain.check(Long.MAX_VALUE));
        assertDoesNotThrow(() -> chain.check(1));
    }

    @Test
    void failedHistoryCannotBeHiddenByDiscardAndLaterSuccessfulReuses() {
        LegacyRecordingBackend.UniformChain chain = new LegacyRecordingBackend.UniformChain();
        RGICommandList list = list();
        list.begin();
        list.RGISetShaderBindings(new RGIShaderBindings() { });
        list.RGIDispatch(1, 1, 1);
        list.seal();
        chain.add(3, list);
        assertThrows(IllegalStateException.class, () -> list.execute(context(true)));
        list.discard();
        reuseSuccessfully(list);
        assertThrows(IllegalStateException.class, () -> chain.check(3));
        assertDoesNotThrow(() -> chain.check(2));
    }

    @Test
    void historySeesWorkerCancellationAndNewEarlierDependencies() throws InterruptedException {
        LegacyRecordingBackend.UniformChain chain = new LegacyRecordingBackend.UniformChain();
        chain.requireOrdered(0);
        assertDoesNotThrow(() -> chain.check(2));
        RGICommandList earlier = list();
        earlier.begin();
        earlier.seal();
        chain.add(1, earlier);
        assertThrows(IllegalStateException.class, () -> chain.check(2));
        assertDoesNotThrow(() -> chain.check(1));
        Thread cancel = new Thread(earlier::discard, "cancel-recorded-history");
        cancel.start();
        cancel.join(5000);
        assertFalse(cancel.isAlive());
        assertThrows(IllegalStateException.class, () -> chain.check(1));
        reuseSuccessfully(earlier);
        assertThrows(IllegalStateException.class, () -> chain.check(2));
        assertDoesNotThrow(() -> chain.check(0));
    }

    @Test
    void reusedListKeepsDistinctOrderedPrefixTickets() {
        LegacyRecordingBackend.UniformChain chain = new LegacyRecordingBackend.UniformChain();
        RGICommandList list = list();
        chain.requireOrdered(1);
        list.begin();
        list.seal();
        chain.add(1, list);
        RGICommandList.RecordingStatus first = list.getRecordingStatus();
        list.execute(context(false));
        list.discard();
        list.begin();
        list.seal();
        chain.add(2, list);
        assertNotSame(first, list.getRecordingStatus());
        assertThrows(IllegalStateException.class, () -> chain.check(3));
        assertDoesNotThrow(() -> chain.check(2));
        list.execute(context(false));
        list.discard();
        assertDoesNotThrow(() -> chain.check(3));
    }

    private static void reuseSuccessfully(RGICommandList list) {
        for (int i = 0; i < 3; i++) {
            list.begin();
            list.seal();
            list.execute(context(false));
            list.discard();
        }
    }

    private static RGICommandList list() {
        return new RGICommandList(RGIResourceRetention.callerOwned());
    }

    private static RGICommandContext context(boolean failDispatch) {
        return (RGICommandContext) Proxy.newProxyInstance(LegacyUniformChainTest.class.getClassLoader(),
                new Class<?>[]{RGICommandContext.class}, (proxy, method, args) -> {
                    if (failDispatch && method.getName().equals("RGIDispatch")) {
                        throw new IllegalStateException("Injected dispatch failure");
                    }
                    return method.getReturnType() == boolean.class ? false : null;
                });
    }
}
