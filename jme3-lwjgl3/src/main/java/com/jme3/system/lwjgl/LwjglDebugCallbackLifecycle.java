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

import java.util.Objects;

/**
 * Owns one context's synchronous native debug callback without depending on GL.
 * All native work belongs to the installing thread. A failed unregister retains
 * the callback until a retry or confirmed context destruction; freeing a possibly
 * registered function pointer would leave the driver with a dangling callback.
 */
final class LwjglDebugCallbackLifecycle<C> {
    interface Bridge<C> {
        void enableSynchronous();
        C create();
        void register(C callback);
        void unregister();
        void free(C callback);
    }

    private C callback;
    private Bridge<C> bridge;
    private Thread owner;
    private boolean registrationAttempted;
    private boolean destroyed;
    private boolean busy;

    void install(boolean enabled, boolean supported, Bridge<C> bridge) {
        checkIdle();
        if (callback != null) {
            throw new IllegalStateException("Release the previous context debug callback first");
        }
        if (!enabled || !supported) {
            return;
        }
        this.bridge = Objects.requireNonNull(bridge, "bridge");
        owner = Thread.currentThread();
        busy = true;
        try {
            bridge.enableSynchronous();
            callback = Objects.requireNonNull(bridge.create(), "callback");
            registrationAttempted = true;
            bridge.register(callback);
        } catch (RuntimeException | Error failure) {
            try {
                release();
            } catch (RuntimeException | Error cleanup) {
                suppress(failure, cleanup);
            }
            throw failure;
        } finally {
            busy = false;
        }
    }

    /** Unregisters while the context is current, then frees the detached callback. */
    void close() {
        checkIdle();
        checkOwner();
        busy = true;
        try {
            release();
        } finally {
            busy = false;
        }
    }

    /** Called only after native context destruction succeeds; performs no GL work. */
    void contextDestroyed() {
        checkIdle();
        checkOwner();
        busy = true;
        try {
            destroyed = true;
            registrationAttempted = false;
            release();
        } finally {
            busy = false;
        }
    }

    /**
     * Attempts callback detachment even when later context destruction fails.
     * Successful native destruction permits releasing a callback whose native
     * unregister failed. The first failure is preserved and later failures are
     * suppressed. The action must return only once its context is destroyed.
     */
    void destroyContext(Runnable nativeDestroy) {
        Objects.requireNonNull(nativeDestroy, "nativeDestroy");
        checkIdle();
        checkOwner();
        busy = true;
        Throwable failure = null;
        try {
            try {
                release();
            } catch (RuntimeException | Error problem) {
                failure = problem;
            }
            boolean gone = false;
            try {
                nativeDestroy.run();
                gone = true;
            } catch (RuntimeException | Error problem) {
                failure = combine(failure, problem);
            }
            if (gone) {
                destroyed = true;
                registrationAttempted = false;
                try {
                    release();
                } catch (RuntimeException | Error problem) {
                    failure = combine(failure, problem);
                }
            }
            rethrow(failure);
        } finally {
            busy = false;
        }
    }

    private void release() {
        if (callback == null) {
            clear();
            return;
        }
        if (registrationAttempted && !destroyed) {
            bridge.unregister();
            registrationAttempted = false;
        }
        bridge.free(callback);
        callback = null;
        clear();
    }

    private void clear() {
        bridge = null;
        owner = null;
        registrationAttempted = false;
        destroyed = false;
    }

    private void checkIdle() {
        if (busy) {
            throw new IllegalStateException("Debug callback lifecycle cannot be reentered");
        }
    }

    private void checkOwner() {
        if (owner != null && owner != Thread.currentThread()) {
            throw new IllegalStateException("Debug callback belongs to its context thread");
        }
    }

    private static Throwable combine(Throwable primary, Throwable failure) {
        if (primary == null) {
            return failure;
        }
        suppress(primary, failure);
        return primary;
    }

    private static void suppress(Throwable primary, Throwable failure) {
        if (failure != primary) {
            primary.addSuppressed(failure);
        }
    }

    private static void rethrow(Throwable failure) {
        if (failure instanceof Error) {
            throw (Error) failure;
        }
        if (failure != null) {
            throw (RuntimeException) failure;
        }
    }
}
