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
package com.jme3.system.lwjgl;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Pure CPU lifecycle checks; no native callback, GL library or window is loaded. */
class LwjglDebugCallbackLifecycleTest {
    @Test
    void disabledOrUnavailableDebuggingPerformsNoBridgeWork() {
        LwjglDebugCallbackLifecycle<Object> lifecycle = new LwjglDebugCallbackLifecycle<>();
        Bridge bridge = new Bridge();
        lifecycle.install(false, true, bridge);
        lifecycle.install(true, false, bridge);
        lifecycle.close();
        lifecycle.contextDestroyed();
        assertTrue(bridge.events.isEmpty());
    }

    @Test
    void enablesSynchronizationBeforeRegisteringAndUnregistersBeforeFreeing() {
        LwjglDebugCallbackLifecycle<Object> lifecycle = new LwjglDebugCallbackLifecycle<>();
        Bridge bridge = new Bridge();
        lifecycle.install(true, true, bridge);
        assertEquals(List.of("sync", "create", "register"), bridge.events);
        lifecycle.close();
        lifecycle.close();
        lifecycle.contextDestroyed();
        assertEquals(List.of("sync", "create", "register", "unregister", "free"), bridge.events);
        assertSame(bridge.created, bridge.registered);
        assertSame(bridge.created, bridge.freed);
    }

    @Test
    void restartRequiresOldReleaseAndRegistersAFreshCallback() {
        LwjglDebugCallbackLifecycle<Object> lifecycle = new LwjglDebugCallbackLifecycle<>();
        Bridge first = new Bridge();
        Bridge second = new Bridge();
        lifecycle.install(true, true, first);
        assertThrows(IllegalStateException.class, () -> lifecycle.install(true, true, second));
        assertThrows(IllegalStateException.class, () -> lifecycle.install(false, false, second));
        assertTrue(second.events.isEmpty());
        lifecycle.destroyContext(() -> first.events.add("destroy"));
        lifecycle.install(true, true, second);
        lifecycle.close();
        assertEquals(List.of("sync", "create", "register", "unregister", "free", "destroy"), first.events);
        assertNotSame(first.created, second.created);
        assertSame(second.created, second.freed);
    }

    @Test
    void failedSynchronizationNeverCreatesOrRegistersACallback() {
        LwjglDebugCallbackLifecycle<Object> lifecycle = new LwjglDebugCallbackLifecycle<>();
        Bridge bridge = new Bridge();
        bridge.syncFailure = new IllegalStateException("sync");
        assertSame(bridge.syncFailure, assertThrows(IllegalStateException.class,
                () -> lifecycle.install(true, true, bridge)));
        assertEquals(List.of("sync"), bridge.events);
        lifecycle.close();
        bridge.syncFailure = null;
        lifecycle.install(true, true, bridge);
        lifecycle.close();
        assertSame(bridge.created, bridge.freed);
    }

    @Test
    void failedCreationDoesNotUnregisterOrFreeANonexistentCallback() {
        LwjglDebugCallbackLifecycle<Object> lifecycle = new LwjglDebugCallbackLifecycle<>();
        Bridge bridge = new Bridge();
        bridge.createFailure = new IllegalStateException("create");
        assertSame(bridge.createFailure, assertThrows(IllegalStateException.class,
                () -> lifecycle.install(true, true, bridge)));
        lifecycle.close();
        assertEquals(List.of("sync", "create"), bridge.events);
        assertNull(bridge.freed);
    }

    @Test
    void registrationFailureRollsBackPossibleNativeRegistrationBeforeFree() {
        LwjglDebugCallbackLifecycle<Object> lifecycle = new LwjglDebugCallbackLifecycle<>();
        Bridge bridge = new Bridge();
        bridge.registerFailure = new IllegalStateException("register");
        assertSame(bridge.registerFailure, assertThrows(IllegalStateException.class,
                () -> lifecycle.install(true, true, bridge)));
        assertEquals(List.of("sync", "create", "register", "unregister", "free"), bridge.events);
        lifecycle.close();
        assertEquals(1, bridge.frees);
    }

    @Test
    void failedRegistrationAndUnregisterKeepPointerAliveUntilConfirmedContextDestruction() {
        LwjglDebugCallbackLifecycle<Object> lifecycle = new LwjglDebugCallbackLifecycle<>();
        Bridge bridge = new Bridge();
        bridge.registerFailure = new IllegalStateException("register");
        bridge.unregisterFailure = new IllegalStateException("unregister");
        Throwable failure = assertThrows(IllegalStateException.class, () -> lifecycle.install(true, true, bridge));
        assertSame(bridge.registerFailure, failure);
        assertArrayEquals(new Throwable[]{bridge.unregisterFailure}, failure.getSuppressed());
        assertNull(bridge.freed);
        assertThrows(IllegalStateException.class, () -> lifecycle.install(true, true, new Bridge()));
        int callsBefore = bridge.events.size();
        lifecycle.contextDestroyed();
        assertEquals(List.of("free"), bridge.events.subList(callsBefore, bridge.events.size()),
                "Confirmed destruction must not call the old GL context");
        assertSame(bridge.created, bridge.freed);
        lifecycle.close();
        assertEquals(1, bridge.frees);
    }

    @Test
    void failedCloseRetainsCallbackAndRetryUnregistersBeforeFree() {
        LwjglDebugCallbackLifecycle<Object> lifecycle = new LwjglDebugCallbackLifecycle<>();
        Bridge bridge = new Bridge();
        lifecycle.install(true, true, bridge);
        bridge.unregisterFailure = new IllegalStateException("unregister");
        assertSame(bridge.unregisterFailure, assertThrows(IllegalStateException.class, lifecycle::close));
        assertNull(bridge.freed);
        bridge.unregisterFailure = null;
        lifecycle.close();
        assertEquals(List.of("sync", "create", "register", "unregister", "unregister", "free"), bridge.events);
    }

    @Test
    void failedFreeRetriesWithoutCallingGlAgain() {
        LwjglDebugCallbackLifecycle<Object> lifecycle = new LwjglDebugCallbackLifecycle<>();
        Bridge bridge = new Bridge();
        lifecycle.install(true, true, bridge);
        bridge.freeFailure = new IllegalStateException("free");
        assertSame(bridge.freeFailure, assertThrows(IllegalStateException.class, lifecycle::close));
        assertNull(bridge.freed);
        assertThrows(IllegalStateException.class, () -> lifecycle.install(true, true, new Bridge()));
        bridge.freeFailure = null;
        lifecycle.close();
        assertEquals(List.of("sync", "create", "register", "unregister", "free", "free"), bridge.events);
        assertEquals(1, bridge.frees);
    }

    @Test
    void successfulNativeDestructionAllowsFreeEvenIfUnregisterFailed() {
        LwjglDebugCallbackLifecycle<Object> lifecycle = new LwjglDebugCallbackLifecycle<>();
        Bridge bridge = new Bridge();
        lifecycle.install(true, true, bridge);
        bridge.unregisterFailure = new IllegalStateException("unregister");
        assertSame(bridge.unregisterFailure, assertThrows(IllegalStateException.class,
                () -> lifecycle.destroyContext(() -> bridge.events.add("destroy"))));
        assertEquals(List.of("sync", "create", "register", "unregister", "destroy", "free"), bridge.events);
        lifecycle.close();
        assertEquals(1, bridge.frees);
    }

    @Test
    void failedNativeDestructionDoesNotFreePossiblyRegisteredCallback() {
        LwjglDebugCallbackLifecycle<Object> lifecycle = new LwjglDebugCallbackLifecycle<>();
        Bridge bridge = new Bridge();
        lifecycle.install(true, true, bridge);
        bridge.unregisterFailure = new IllegalStateException("unregister");
        IllegalStateException destroyFailure = new IllegalStateException("destroy");
        Throwable failure = assertThrows(IllegalStateException.class,
                () -> lifecycle.destroyContext(() -> { throw destroyFailure; }));
        assertSame(bridge.unregisterFailure, failure);
        assertArrayEquals(new Throwable[]{destroyFailure}, failure.getSuppressed());
        assertNull(bridge.freed);
        lifecycle.contextDestroyed();
        assertSame(bridge.created, bridge.freed);
    }

    @Test
    void successfulDestructionWithFailedFreeCanRetryWithoutOldContext() {
        LwjglDebugCallbackLifecycle<Object> lifecycle = new LwjglDebugCallbackLifecycle<>();
        Bridge bridge = new Bridge();
        lifecycle.install(true, true, bridge);
        bridge.unregisterFailure = new IllegalStateException("unregister");
        bridge.freeFailure = new IllegalStateException("free");
        Throwable failure = assertThrows(IllegalStateException.class,
                () -> lifecycle.destroyContext(() -> bridge.events.add("destroy")));
        assertSame(bridge.unregisterFailure, failure);
        assertArrayEquals(new Throwable[]{bridge.freeFailure}, failure.getSuppressed());
        int callsBefore = bridge.events.size();
        bridge.freeFailure = null;
        lifecycle.close();
        assertEquals(List.of("free"), bridge.events.subList(callsBefore, bridge.events.size()));
    }

    @Test
    void nativeDestructionFailureAfterSuccessfulCloseDoesNotDoubleFree() {
        LwjglDebugCallbackLifecycle<Object> lifecycle = new LwjglDebugCallbackLifecycle<>();
        Bridge bridge = new Bridge();
        lifecycle.install(true, true, bridge);
        AssertionError failure = new AssertionError("native destruction");
        assertSame(failure, assertThrows(AssertionError.class,
                () -> lifecycle.destroyContext(() -> { throw failure; })));
        lifecycle.contextDestroyed();
        lifecycle.close();
        assertEquals(1, bridge.frees);
    }

    @Test
    void contextOwnerIsRequiredBeforeAnyCleanupNativeWork() throws InterruptedException {
        LwjglDebugCallbackLifecycle<Object> lifecycle = new LwjglDebugCallbackLifecycle<>();
        Bridge bridge = new Bridge();
        lifecycle.install(true, true, bridge);
        AtomicReference<Throwable> problem = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try {
                assertThrows(IllegalStateException.class, lifecycle::close);
                assertThrows(IllegalStateException.class, lifecycle::contextDestroyed);
                assertThrows(IllegalStateException.class,
                        () -> lifecycle.destroyContext(() -> fail("Wrong thread destroyed context")));
                assertThrows(IllegalStateException.class, () -> lifecycle.install(true, true, new Bridge()));
            } catch (Throwable failure) {
                problem.set(failure);
            }
        });
        thread.start();
        thread.join(5000);
        assertFalse(thread.isAlive());
        assertNull(problem.get());
        assertEquals(List.of("sync", "create", "register"), bridge.events);
        lifecycle.close();
    }

    @Test
    void nativeBridgeCannotReenterAnyLifecycleMutation() {
        LwjglDebugCallbackLifecycle<Object> lifecycle = new LwjglDebugCallbackLifecycle<>();
        Bridge bridge = new Bridge();
        Runnable attempts = () -> {
            assertThrows(IllegalStateException.class, lifecycle::close);
            assertThrows(IllegalStateException.class, lifecycle::contextDestroyed);
            assertThrows(IllegalStateException.class, () -> lifecycle.install(true, true, new Bridge()));
            assertThrows(IllegalStateException.class,
                    () -> lifecycle.destroyContext(() -> fail("Reentrant native destruction")));
        };
        bridge.hook = attempts;
        lifecycle.install(true, true, bridge);
        lifecycle.destroyContext(attempts);
        assertEquals(1, bridge.frees);
    }

    private static final class Bridge implements LwjglDebugCallbackLifecycle.Bridge<Object> {
        final List<String> events = new ArrayList<>();
        Object created;
        Object registered;
        Object freed;
        int frees;
        RuntimeException syncFailure;
        RuntimeException createFailure;
        RuntimeException registerFailure;
        RuntimeException unregisterFailure;
        RuntimeException freeFailure;
        Runnable hook;

        @Override
        public void enableSynchronous() {
            events.add("sync");
            invokeHook();
            if (syncFailure != null) {
                throw syncFailure;
            }
        }

        @Override
        public Object create() {
            events.add("create");
            invokeHook();
            if (createFailure != null) {
                throw createFailure;
            }
            created = new Object();
            return created;
        }

        @Override
        public void register(Object callback) {
            events.add("register");
            invokeHook();
            registered = callback;
            if (registerFailure != null) {
                throw registerFailure;
            }
        }

        @Override
        public void unregister() {
            events.add("unregister");
            invokeHook();
            if (unregisterFailure != null) {
                throw unregisterFailure;
            }
        }

        @Override
        public void free(Object callback) {
            events.add("free");
            invokeHook();
            if (freeFailure != null) {
                throw freeFailure;
            }
            assertNull(freed, "Callback freed twice");
            freed = callback;
            frees++;
        }

        private void invokeHook() {
            if (hook != null) {
                hook.run();
            }
        }
    }
}
