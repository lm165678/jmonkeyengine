/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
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

import com.jme3.renderer.BufferReadback;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.shader.bufferobject.BufferObject;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyAsyncBufferReadbackTest {
    @Test
    void multipleDiagnosticGroupsUseIndependentBoundedAsyncPool() {
        Mock gl = new Mock();
        try (var f = new LegacyIndirectRecordingTest.Fixture(false, gl)) {
            RGICommandList list = f.begin();
            BufferObject source = f.buffer(20);
            java.util.List<BufferReadback> requests = new java.util.ArrayList<>();
            for (int index = 0; index < 18; index++) {
                requests.add(f.renderer.requestBufferReadback(source, 0, 20));
            }
            assertEquals(18, f.session.count(LegacyRecordingSession.Kind.ASYNC_READBACK));
            assertEquals(1080, f.session.used(LegacyRecordingSession.Kind.ASYNC_READBACK));
            assertEquals(0, f.session.count(LegacyRecordingSession.Kind.READBACK));
            assertEquals(0, gl.copies);
            f.backend.end();
            list.discard();
            for (BufferReadback request : requests) {
                request.close();
            }
            f.playback.drainRetiredResources();
            assertEquals(0, f.session.used(LegacyRecordingSession.Kind.ASYNC_READBACK));
            assertEquals(0, f.session.count(LegacyRecordingSession.Kind.ASYNC_READBACK));
        }
    }

    @Test
    void commandSnapshotsGpuContentsBeforeLaterWritesAndSourceDeletion() {
        Mock gl = new Mock();
        try (var f = new LegacyIndirectRecordingTest.Fixture(false, gl)) {
            BufferObject source = f.buffer(20);
            BufferObject matrices = f.buffer(64);
            RGICommandList list = f.begin();
            f.compute(matrices, source);
            BufferReadback first = f.renderer.requestBufferReadback(source, 0, 20);
            f.compute(matrices, source);
            BufferReadback second = f.renderer.requestBufferReadback(source, 0, 20);
            f.backend.end();
            int calls = gl.nativeCalls;
            for (int i = 0; i < 100; i++) {
                assertFalse(first.isReady());
            }
            assertThrows(IllegalStateException.class, () -> first.read(ByteBuffer.allocateDirect(20)));
            assertEquals(calls, gl.nativeCalls);
            f.backend.RGIDeleteBuffer(source);
            source.getData().putInt(0, 999);
            f.execute(list);
            assertFalse(first.isReady());
            gl.readReady = true;
            f.playback.drainRetiredResources();
            assertTrue(first.isReady());
            ByteBuffer output = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder());
            output.position(4).limit(24).mark();
            calls = gl.nativeCalls;
            first.read(output);
            assertEquals(41, output.getInt(4));
            assertEquals(4, output.position());
            assertEquals(24, output.limit());
            output.reset();
            second.read(output);
            assertEquals(99, output.getInt(4));
            assertThrows(IllegalArgumentException.class, () -> first.read(ByteBuffer.allocate(20)));
            assertThrows(IllegalArgumentException.class, () -> first.read(ByteBuffer.allocateDirect(19)));
            assertThrows(IllegalArgumentException.class, () -> first.read(output.asReadOnlyBuffer()));
            first.close();
            second.close();
            assertEquals(calls, gl.nativeCalls);
            f.playback.drainRetiredResources();
            assertEquals(0, f.session.used(LegacyRecordingSession.Kind.ASYNC_READBACK));
        }
    }

    @Test
    void closeBeforeExecutionSkipsNativeSnapshotAndCancelledListNeverStaysPending() {
        Mock gl = new Mock();
        try (var f = new LegacyIndirectRecordingTest.Fixture(false, gl)) {
            BufferObject source = f.buffer(20);
            RGICommandList list = f.begin();
            BufferReadback closed = f.renderer.requestBufferReadback(source, 0, 20);
            closed.close();
            f.backend.end();
            f.execute(list);
            assertEquals(0, gl.copies);
            assertThrows(IllegalStateException.class, closed::isReady);
            list = f.begin();
            BufferReadback cancelled = f.renderer.requestBufferReadback(source, 0, 20);
            f.backend.end();
            list.discard();
            int calls = gl.nativeCalls;
            assertThrows(IllegalStateException.class, cancelled::isReady);
            cancelled.close();
            assertEquals(calls, gl.nativeCalls);
            f.playback.drainRetiredResources();
            assertEquals(0, f.session.used(LegacyRecordingSession.Kind.ASYNC_READBACK));
        }
    }

    @Test
    void nativeCleanupFailureRetriesWithoutDeletingFenceTwice() {
        Mock gl = new Mock();
        try (var f = new LegacyIndirectRecordingTest.Fixture(false, gl)) {
            RGICommandList list = f.begin();
            BufferReadback request = f.renderer.requestBufferReadback(f.buffer(20), 0, 20);
            f.backend.end();
            f.execute(list);
            gl.readReady = true;
            gl.failedDeletes = 1;
            assertThrows(IllegalStateException.class, f.playback::drainRetiredResources);
            assertEquals(1, gl.readFenceDeletes);
            assertThrows(IllegalStateException.class, request::isReady);
            request.close();
            f.playback.drainRetiredResources();
            assertEquals(1, gl.readFenceDeletes);
            assertEquals(1, gl.snapshotIds.stream().mapToInt(id -> gl.deletes.getOrDefault(id, 0)).sum());
            assertEquals(0, f.session.used(LegacyRecordingSession.Kind.ASYNC_READBACK));
        }
    }

    @Test
    void failedFencePublishesFailureInsteadOfPermanentPending() {
        Mock gl = new Mock();
        try (var f = new LegacyIndirectRecordingTest.Fixture(false, gl)) {
            RGICommandList list = f.begin();
            BufferReadback request = f.renderer.requestBufferReadback(f.buffer(20), 0, 20);
            f.backend.end();
            f.execute(list);
            gl.waitFailed = true;
            assertThrows(IllegalStateException.class, f.playback::drainRetiredResources);
            IllegalStateException failure = assertThrows(IllegalStateException.class, request::isReady);
            assertTrue(failure.getCause().getMessage().contains("GL_WAIT_FAILED"));
            request.close();
            f.playback.drainRetiredResources();
        }
    }

    @Test
    void contextLossInvalidatesPendingCopyWithoutDeletingOldNativeNames() {
        Mock gl = new Mock();
        try (var f = new LegacyIndirectRecordingTest.Fixture(false, gl)) {
            RGICommandList list = f.begin();
            BufferReadback request = f.renderer.requestBufferReadback(f.buffer(20), 0, 20);
            f.backend.end();
            f.execute(list);
            int nativeDeletes = gl.readFenceDeletes;
            assertDoesNotThrow(f.driver::RGIResetGLObjects);
            assertThrows(IllegalStateException.class, request::isReady);
            request.close();
            f.backend.close();
            f.producerClosed = true;
            f.driver.RGIResetGLObjects();
            assertEquals(nativeDeletes, gl.readFenceDeletes);
            assertTrue(gl.snapshotIds.stream().allMatch(id -> gl.deletes.getOrDefault(id, 0) == 0));
        }
    }

    @Test
    void invalidRangesAndBudgetFailBeforeNativeWorkOrRequestPublication() throws Exception {
        Mock gl = new Mock();
        try (var f = new LegacyIndirectRecordingTest.Fixture(false, gl)) {
            f.begin();
            BufferObject source = f.buffer(20);
            assertThrows(IllegalArgumentException.class, () -> f.renderer.requestBufferReadback(source, -1, 4));
            assertThrows(IllegalArgumentException.class, () -> f.renderer.requestBufferReadback(source, 16, 8));
            var budgetField = LegacyRecordingSession.class.getDeclaredField("budget");
            budgetField.setAccessible(true);
            Object budget = budgetField.get(f.session);
            var maximumField = budget.getClass().getDeclaredField("maximumBytes");
            maximumField.setAccessible(true);
            ((long[]) maximumField.get(budget))[LegacyRecordingSession.Kind.ASYNC_READBACK.ordinal()] = 59;
            int calls = gl.nativeCalls;
            assertThrows(IllegalStateException.class, () -> f.renderer.requestBufferReadback(source, 0, 20));
            assertEquals(calls, gl.nativeCalls);
            assertEquals(0, f.session.used(LegacyRecordingSession.Kind.ASYNC_READBACK));
            assertEquals(0, f.session.count(LegacyRecordingSession.Kind.STORAGE_BUFFER));
            f.backend.end();
        }
    }

    static class Mock extends LegacyIndirectRecordingTest.Mock {
        final Set<Integer> snapshotIds = new HashSet<>();
        boolean readReady;
        boolean waitFailed;
        int copies;
        int readFenceDeletes;
        int failedDeletes;

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "glGetInteger":
                    if ((Integer) args[0] == 0x8F36 || (Integer) args[0] == 0x8F37) {
                        ((IntBuffer) args[1]).put(0, bound.getOrDefault((Integer) args[0], 0));
                        nativeCalls++;
                        return null;
                    }
                    break;
                case "glGetBufferParameter":
                    nativeCalls++;
                    return gpu.get(bound.get((Integer) args[0])).capacity();
                case "glBufferData":
                    if (args[1] instanceof Long && (Integer) args[0] == 0x8F37) {
                        int id = bound.get(0x8F37);
                        gpu.put(id, ByteBuffer.allocate(((Long) args[1]).intValue()).order(ByteOrder.nativeOrder()));
                        snapshotIds.add(id);
                    }
                    break;
                case "glCopyBufferSubData":
                    ByteBuffer input = gpu.get(bound.get((Integer) args[0])).duplicate();
                    ByteBuffer output = gpu.get(bound.get((Integer) args[1])).duplicate();
                    input.position(((Long) args[2]).intValue());
                    input.limit(input.position() + ((Long) args[4]).intValue());
                    output.position(((Long) args[3]).intValue()).put(input);
                    copies++;
                    break;
                case "glGetBufferSubData":
                    ByteBuffer bytes = gpu.get(bound.get((Integer) args[0])).duplicate();
                    ByteBuffer destination = (ByteBuffer) args[2];
                    bytes.position(((Number) args[1]).intValue());
                    bytes.limit(bytes.position() + destination.remaining());
                    destination.put(bytes);
                    break;
                case "glClientWaitSync":
                    if (method.getParameterTypes()[0] == Object.class) {
                        nativeCalls++;
                        return waitFailed ? 0x911D : readReady ? GL4.GL_ALREADY_SIGNALED : GL4.GL_TIMEOUT_EXPIRED;
                    }
                    break;
                case "glDeleteSync":
                    if (method.getParameterTypes()[0] == Object.class) {
                        readFenceDeletes++;
                    }
                    break;
                case "glDeleteBuffers":
                    if (snapshotIds.contains(((IntBuffer) args[0]).get(0)) && failedDeletes-- > 0) {
                        nativeCalls++;
                        throw new IllegalStateException("Injected readback-buffer deletion failure");
                    }
                    break;
                default:
                    break;
            }
            Object result = super.invoke(proxy, method, args);
            if (method.getName().equals("glDispatchCompute")) {
                gpu.get(computeCommands).putInt(0, dispatches == 1 ? 41 : 99);
            }
            return result;
        }
    }
}
