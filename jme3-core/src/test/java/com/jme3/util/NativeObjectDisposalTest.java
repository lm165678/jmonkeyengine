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
package com.jme3.util;

import com.jme3.scene.VertexBuffer;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeObjectDisposalTest {
    @Test
    void unuploadedSourceNotifiesOncePerIdentityAndCloneDoesNotInherit() {
        VertexBuffer source = new VertexBuffer(VertexBuffer.Type.Position);
        AtomicInteger calls = new AtomicInteger();
        Consumer<NativeObject> observer = disposed -> {
            assertSame(source, disposed);
            calls.incrementAndGet();
        };
        source.addDisposeListener(observer);
        source.addDisposeListener(observer);
        source.clone().dispose();
        source.createDestructableClone().dispose();
        assertEquals(0, calls.get());
        source.dispose();
        source.dispose();
        assertEquals(2, calls.get());
        assertEquals(-1, source.getId());
        source.removeDisposeListener(observer);
        source.dispose();
        assertEquals(2, calls.get());
    }

    @Test
    void weakSubscriptionDoesNotKeepObserversAlive() throws ReflectiveOperationException {
        VertexBuffer source = new VertexBuffer(VertexBuffer.Type.Position);
        AtomicInteger calls = new AtomicInteger();
        Consumer<NativeObject> observer = ignored -> calls.incrementAndGet();
        source.addDisposeListener(observer);
        Field field = NativeObject.class.getDeclaredField("disposeListeners");
        field.setAccessible(true);
        List<?> observers = (List<?>) field.get(source);
        ((WeakReference<?>) observers.get(0)).clear();
        source.dispose();
        assertEquals(0, calls.get());
        assertTrue(observers.isEmpty());
    }

    @Test
    void observersRunOnDisposingThreadAndDoNotSuppressOtherNotifications() throws InterruptedException {
        VertexBuffer source = new VertexBuffer(VertexBuffer.Type.Position);
        IllegalStateException failure = new IllegalStateException("observer failure");
        AtomicReference<Thread> calledBy = new AtomicReference<>();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Consumer<NativeObject> first = ignored -> {
            throw failure;
        };
        Consumer<NativeObject> second = ignored -> calledBy.set(Thread.currentThread());
        source.addDisposeListener(first);
        source.addDisposeListener(second);
        Thread disposer = new Thread(() -> {
            try {
                source.dispose();
            } catch (Throwable problem) {
                thrown.set(problem);
            }
        });
        disposer.start();
        disposer.join();
        assertSame(disposer, calledBy.get());
        assertSame(failure, thrown.get());
    }

    @Test
    void ordinaryManagerStillReceivesRequestWhenObserverFails() {
        VertexBuffer source = new VertexBuffer(VertexBuffer.Type.Position);
        AtomicInteger calls = new AtomicInteger();
        source.objectManager = new NativeObjectManager() {
            @Override
            void enqueueUnusedObject(NativeObject disposed) {
                assertSame(source, disposed);
                calls.incrementAndGet();
            }
        };
        Consumer<NativeObject> observer = ignored -> {
            throw new IllegalStateException("observer failure");
        };
        source.addDisposeListener(observer);
        assertThrows(IllegalStateException.class, source::dispose);
        assertEquals(1, calls.get());
    }
}
