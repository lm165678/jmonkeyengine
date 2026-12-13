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

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RGICommandListResourceTest {
    private final RGIBuffer buffer = new RGIBuffer() { };
    private final RGIRenderTarget target = new RGIRenderTarget() { };
    private final RGIPipeline pipeline = new RGIPipeline() { };
    private final RGITexture texture = new RGITexture() { };

    @Test
    void resourcePassAndDrawContextCommandsReplayInExactOrder() {
        ScopePolicy policy = new ScopePolicy();
        RGICommandList list = new RGICommandList(policy, 1, 32);
        Device reference = new Device();
        recordResources(reference);
        list.begin();
        recordResources(list);
        list.RGIDispatch(2, 3, 4);
        list.seal();
        reference.RGIDispatch(2, 3, 4);
        assertTrue(policy.totals.containsKey(target));
        assertTrue(policy.totals.containsKey(buffer));
        Device replay = new Device();
        list.executeResources(replay);
        assertEquals(reference.calls, replay.calls);
        assertEquals(RGICommandList.State.EXECUTED, list.getState());
        assertTrue(policy.totals.isEmpty());
    }

    @Test
    void uploadsSnapshotRemainingBytesPreserveMarksAndSurviveArenaGrowth() {
        RGICommandList list = new RGICommandList(RGIResourceRetention.callerOwned(), 1, 8, 8192);
        ByteBuffer source = bytes(32);
        source.order(ByteOrder.LITTLE_ENDIAN);
        source.position(3);
        source.mark();
        source.limit(30);
        ByteBuffer readOnly = source.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
        readOnly.mark();
        ByteBuffer large = bytes(5000);
        list.begin();
        list.RGIUpdateBufferResource(buffer, (1L << 34) + 7, readOnly);
        list.RGIUpdateBufferResource(buffer, 64, large);
        assertEquals(5027, list.getUploadByteCount());
        assertEquals(3, readOnly.position());
        assertEquals(30, readOnly.limit());
        readOnly.reset();
        source.reset();
        assertEquals(3, source.position());
        source.put(3, (byte) 99);
        large.put(0, (byte) 99);
        list.seal();
        Device device = new Device();
        list.executeResources(device);
        assertEquals(Arrays.asList((1L << 34) + 7, 64L), device.offsets);
        assertArrayEquals(sequence(3, 27), device.uploads.get(0));
        assertArrayEquals(sequence(0, 5000), device.uploads.get(1));
        list.begin();
        list.RGIUpdateBufferResource(buffer, 12, ByteBuffer.allocateDirect(0));
        list.seal();
        list.executeResources(device);
        assertEquals(0, device.uploads.get(2).length);
        assertEquals(0, list.getUploadByteCount());
    }

    @Test
    void uploadFailuresAreAtomicAndBudgetResetsOnReuse() {
        ScopePolicy policy = new ScopePolicy();
        RGICommandList list = new RGICommandList(policy, 1, 3, 8);
        list.begin();
        policy.rejected = buffer;
        assertThrows(IllegalArgumentException.class,
                () -> list.RGIUpdateBufferResource(buffer, 0, bytes(4)));
        assertEquals(0, list.getCommandCount());
        assertEquals(0, list.getUploadByteCount());
        assertTrue(policy.totals.isEmpty());
        policy.rejected = null;
        list.RGIUpdateBufferResource(buffer, 0, bytes(4));
        assertThrows(IllegalStateException.class,
                () -> list.RGIUpdateBufferResource(buffer, 0, bytes(5)));
        assertThrows(IllegalArgumentException.class,
                () -> list.RGIUpdateBufferResource(buffer, -1, bytes(1)));
        assertThrows(IllegalArgumentException.class,
                () -> list.RGIUpdateBufferResource(buffer, Long.MAX_VALUE, bytes(1)));
        assertThrows(IllegalArgumentException.class,
                () -> list.RGIUpdateBufferResource(buffer, 0, ByteBuffer.allocate(1)));
        assertEquals(1, list.getCommandCount());
        assertEquals(4, list.getUploadByteCount());
        list.RGIUpdateBufferResource(buffer, 8, bytes(4));
        list.seal();
        Device device = new Device();
        list.executeResources(device);
        assertEquals(2, device.uploads.size());
        assertArrayEquals(sequence(0, 4), device.uploads.get(1));
        assertTrue(policy.totals.isEmpty());
        list.begin();
        list.RGIUpdateBufferResource(buffer, 0, bytes(8));
        list.discard();
        assertEquals(0, list.getUploadByteCount());
        assertTrue(policy.totals.isEmpty());
    }

    @Test
    void incompatibleLifetimePolicyRejectsUploadsBeforeRetaining() {
        RGIResourceRetention policy = new RGIResourceRetention() {
            @Override
            public void retain(RGIResource resource) {
                fail("Unsupported upload must not acquire a hold");
            }

            @Override
            public void release(RGIResource resource) {
                fail("Unsupported upload must not release a hold");
            }
        };
        RGICommandList list = new RGICommandList(policy);
        list.begin();
        assertThrows(UnsupportedOperationException.class,
                () -> list.RGIUpdateBufferResource(buffer, 0, bytes(8)));
        assertEquals(0, list.getCommandCount());
        assertEquals(0, list.getUploadByteCount());
        list.seal();
        list.execute(new Device());
    }

    @Test
    void passesMustBeBalancedAndOutsideCommandsCannotEnterThem() {
        RGICommandList list = new RGICommandList(RGIResourceRetention.callerOwned(), 1, 3);
        list.begin();
        assertThrows(IllegalStateException.class, list::RGIEndResourcePass);
        assertThrows(IllegalStateException.class, () -> list.RGIBindTextureResource(texture));
        list.RGIBeginResourcePass(target, 0, 0, 0, 1);
        assertThrows(IllegalStateException.class,
                () -> list.RGIBeginResourcePass(target, 0, 0, 0, 1));
        assertThrows(IllegalStateException.class,
                () -> list.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE));
        assertThrows(IllegalStateException.class,
                () -> list.RGIUpdateBufferResource(buffer, 0, bytes(1)));
        assertThrows(IllegalStateException.class, list::RGISubmitResourceCommands);
        assertThrows(IllegalStateException.class, list::RGIWaitResourceCommands);
        assertThrows(IllegalStateException.class, list::seal);
        assertEquals(1, list.getCommandCount());
        list.RGIBindTextureResource(texture);
        list.RGIEndResourcePass();
        assertThrows(IllegalStateException.class, list::RGISubmitResourceCommands);
        list.seal();
        list.executeResources(new Device());
        list.begin();
        list.RGIBeginResourcePass(target, 0, 0, 0, 1);
        list.discard();
        list.begin();
        list.RGISubmitResourceCommands();
        list.seal();
        list.executeResources(new Device());
    }

    @Test
    void missingResourceReplaySupportDoesNotConsumeSealedBatch() {
        ScopePolicy policy = new ScopePolicy();
        RGICommandList list = new RGICommandList(policy);
        list.begin();
        list.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
        list.seal();
        Device device = new Device();
        assertThrows(UnsupportedOperationException.class, () -> list.execute(device));
        assertThrows(UnsupportedOperationException.class,
                () -> list.execute(device, new RGICommands() { }));
        assertEquals(RGICommandList.State.SEALED, list.getState());
        assertEquals(1, policy.totals.get(target).intValue());
        assertTrue(device.calls.isEmpty());
        list.execute(device, device);
        assertEquals(1, device.calls.size());
        assertTrue(policy.totals.isEmpty());
    }

    @Test
    void resourceCreationReadbackAndDestructionAreNeverRecorded() {
        RGICommandList list = new RGICommandList(RGIResourceRetention.callerOwned());
        list.begin();
        assertThrows(UnsupportedOperationException.class,
                () -> list.RGICreateBufferResource(null, null));
        assertThrows(UnsupportedOperationException.class,
                () -> list.RGICreateTextureResource(null, null));
        assertThrows(UnsupportedOperationException.class,
                () -> list.RGICreateRenderTargetResource(null));
        assertThrows(UnsupportedOperationException.class,
                () -> list.RGICreatePipelineResource(null));
        assertThrows(UnsupportedOperationException.class,
                () -> list.RGIReadRenderTargetResource(target, bytes(4)));
        assertThrows(UnsupportedOperationException.class, () -> list.RGIDestroyResource(buffer));
        assertThrows(UnsupportedOperationException.class, list::RGICloseResourceCommands);
        assertEquals(0, list.getCommandCount());
        list.discard();
    }

    @Test
    void separateListsFromTheSameProviderCannotOverwriteRetainedVersions() {
        ScopePolicy policy = new ScopePolicy();
        RGICommandList first = new RGICommandList(policy);
        RGICommandList second = new RGICommandList(policy);
        assertEquals(2, policy.scopes.size());
        assertNotSame(policy.scopes.get(0), policy.scopes.get(1));
        new RGICommandList(policy.scopes.get(0));
        assertEquals(3, policy.scopes.size());
        first.begin();
        first.RGIUpdateBufferResource(buffer, 0, bytes(4));
        first.seal();
        second.begin();
        second.RGIUpdateBufferResource(buffer, 4, bytes(4));
        second.seal();
        Device device = new Device();
        assertThrows(IllegalStateException.class, () -> first.executeResources(device));
        assertEquals(RGICommandList.State.FAILED, first.getState());
        assertTrue(device.calls.isEmpty());
        assertEquals(1, policy.totals.get(buffer).intValue());
        second.executeResources(device);
        assertEquals(Arrays.asList(4L), device.offsets);
        assertTrue(policy.totals.isEmpty());
        first.begin();
        first.RGIUpdateBufferResource(buffer, 8, bytes(4));
        first.seal();
        first.executeResources(device);
        assertEquals(Arrays.asList(4L, 8L), device.offsets);
    }

    @Test
    void orderedUploadsMayShareOneScopeButNotAnUnscopedHold() {
        ScopePolicy policy = new ScopePolicy();
        RGICommandList list = new RGICommandList(policy);
        list.begin();
        list.RGIUpdateBufferResource(buffer, 0, bytes(4));
        list.RGIBeginResourcePass(target, 0, 0, 0, 1);
        list.RGIBindVertexBufferResource(buffer, 0);
        list.RGIEndResourcePass();
        list.RGIUpdateBufferResource(buffer, 4, bytes(8));
        list.seal();
        Device device = new Device();
        list.executeResources(device);
        assertEquals(Arrays.asList(0L, 4L), device.offsets);
        assertEquals("upload:0:[0, 1, 2, 3]", device.calls.get(0));
        assertEquals("end", device.calls.get(3));
        assertTrue(policy.totals.isEmpty());
        list.begin();
        list.RGIUpdateBufferResource(buffer, 0, bytes(4));
        list.seal();
        policy.retain(buffer);
        assertThrows(IllegalStateException.class, () -> list.executeResources(device));
        assertEquals(1, policy.totals.get(buffer).intValue());
        policy.release(buffer);
        assertTrue(policy.totals.isEmpty());
    }

    @Test
    void executionFailureReleasesAllPassHoldsAndRequiresExplicitRecovery() {
        ScopePolicy policy = new ScopePolicy();
        RGICommandList list = new RGICommandList(policy);
        list.begin();
        recordResources(list);
        list.seal();
        IllegalStateException failure = new IllegalStateException("native draw failed");
        Device broken = new Device() {
            @Override
            public void RGIDrawIndexedResource(int indices, int instances, int first,
                    int base, int firstInstance) {
                throw failure;
            }
        };
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> list.executeResources(broken)));
        assertEquals(RGICommandList.State.FAILED, list.getState());
        assertTrue(policy.totals.isEmpty());
        assertFalse(broken.calls.contains("end"));
        assertFalse(broken.calls.contains("submit"));
        assertThrows(IllegalStateException.class, () -> list.executeResources(broken));
        list.begin();
        list.RGISubmitResourceCommands();
        list.seal();
        Device recovered = new Device();
        list.executeResources(recovered);
        assertEquals(Arrays.asList("submit"), recovered.calls);
    }

    @Test
    void explicitWaitRunsOnlyOnExecutionThreadAndFailureDoesNotPretendCompletion() throws Exception {
        ScopePolicy policy = new ScopePolicy();
        RGICommandList list = new RGICommandList(policy);
        list.begin();
        list.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
        list.RGISubmitResourceCommands();
        list.RGIWaitResourceCommands();
        list.RGISubmitResourceCommands();
        list.seal();
        AtomicReference<Thread> waitThread = new AtomicReference<>();
        AtomicReference<Throwable> failed = new AtomicReference<>();
        Device device = new Device() {
            @Override
            public void RGIWaitResourceCommands() {
                waitThread.set(Thread.currentThread());
                throw new IllegalStateException("wait failed");
            }
        };
        assertNull(waitThread.get());
        Thread executor = new Thread(() -> {
            try {
                list.executeResources(device);
            } catch (Throwable failure) {
                failed.set(failure);
            }
        });
        executor.start();
        executor.join(5000);
        assertFalse(executor.isAlive());
        assertSame(executor, waitThread.get());
        assertEquals("wait failed", failed.get().getMessage());
        assertEquals(RGICommandList.State.FAILED, list.getState());
        assertEquals(Arrays.asList(Arrays.asList("transition", target, RGIAccess.TRANSFER_SOURCE),
                "submit"), device.calls);
        assertTrue(policy.totals.isEmpty());
    }

    private void recordResources(RGICommands commands) {
        commands.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
        commands.RGIBeginResourcePass(target, -0.0f, Float.intBitsToFloat(0x7fc01234), 0.25f, 1);
        commands.RGIBindPipelineResource(pipeline);
        commands.RGIBindTextureResource(texture);
        commands.RGIBindVertexBufferResource(buffer, (1L << 34) + 12);
        commands.RGIBindIndexBufferResource(buffer, (1L << 33) + 4, RGIIndexType.UINT32);
        commands.RGIDrawIndexedResource(12, 3, 2, -4, 5);
        commands.RGIEndResourcePass();
        commands.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
        commands.RGISubmitResourceCommands();
        commands.RGIWaitResourceCommands();
    }

    private static ByteBuffer bytes(int length) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(length);
        buffer.put(sequence(0, length));
        buffer.flip();
        return buffer;
    }

    private static byte[] sequence(int from, int length) {
        byte[] result = new byte[length];
        for (int index = 0; index < length; index++) {
            result[index] = (byte) (from + index);
        }
        return result;
    }

    private static class ScopePolicy implements RGIRecordedResourceRetention {
        final ScopePolicy root;
        final Map<RGIResource, Integer> local = new IdentityHashMap<>();
        final Map<RGIResource, Integer> totals;
        final List<ScopePolicy> scopes;
        RGIResource rejected;

        ScopePolicy() {
            root = this;
            totals = new IdentityHashMap<>();
            scopes = new ArrayList<>();
        }

        ScopePolicy(ScopePolicy parent) {
            root = parent.root;
            totals = root.totals;
            scopes = root.scopes;
        }

        @Override
        public RGIRecordedResourceRetention openRecordingScope() {
            ScopePolicy scope = new ScopePolicy(this);
            scopes.add(scope);
            return scope;
        }

        @Override
        public void retain(RGIResource resource) {
            if (resource == root.rejected) {
                throw new IllegalArgumentException("unavailable");
            }
            local.put(resource, local.getOrDefault(resource, 0) + 1);
            totals.put(resource, totals.getOrDefault(resource, 0) + 1);
        }

        @Override
        public void release(RGIResource resource) {
            decrement(local, resource);
            decrement(totals, resource);
        }

        private void decrement(Map<RGIResource, Integer> counts, RGIResource resource) {
            int remaining = counts.get(resource) - 1;
            if (remaining == 0) {
                counts.remove(resource);
            } else {
                counts.put(resource, remaining);
            }
        }

        @Override
        public void updateBuffer(RGICommands target, RGIBuffer buffer, long offset, ByteBuffer snapshot) {
            if (root == this || !local.containsKey(buffer)
                    || !local.get(buffer).equals(totals.get(buffer))) {
                throw new IllegalStateException("another scope holds this version");
            }
            target.RGIUpdateBufferResource(buffer, offset, snapshot);
        }
    }

    private static class Device implements RGIInterface, RGICommandContext {
        final List<Object> calls = new ArrayList<>();
        final List<byte[]> uploads = new ArrayList<>();
        final List<Long> offsets = new ArrayList<>();

        @Override
        public boolean RGISupportsResourceCommands() {
            return true;
        }

        @Override
        public RGICommandContext RGIGetCommandContext() {
            return this;
        }

        @Override
        public void RGIUpdateBufferResource(RGIBuffer buffer, long offset, ByteBuffer source) {
            assertTrue(source.isDirect());
            assertTrue(source.isReadOnly());
            byte[] copy = new byte[source.remaining()];
            source.duplicate().get(copy);
            uploads.add(copy);
            offsets.add(offset);
            calls.add("upload:" + offset + ":" + Arrays.toString(copy));
        }

        @Override
        public void RGIBeginResourcePass(RGIRenderTarget target, float r, float g, float b, float a) {
            calls.add(Arrays.asList("begin", target, Float.floatToRawIntBits(r),
                    Float.floatToRawIntBits(g), Float.floatToRawIntBits(b), Float.floatToRawIntBits(a)));
        }

        @Override
        public void RGIEndResourcePass() {
            calls.add("end");
        }

        @Override
        public void RGITransitionResource(RGIRenderTarget target, RGIAccess access) {
            calls.add(Arrays.asList("transition", target, access));
        }

        @Override
        public void RGIBindPipelineResource(RGIPipeline pipeline) {
            calls.add(pipeline);
        }

        @Override
        public void RGIBindTextureResource(RGITexture texture) {
            calls.add(texture);
        }

        @Override
        public void RGIBindVertexBufferResource(RGIBuffer buffer, long offset) {
            calls.add(Arrays.asList("vertex", buffer, offset));
        }

        @Override
        public void RGIBindIndexBufferResource(RGIBuffer buffer, long offset, RGIIndexType type) {
            calls.add(Arrays.asList("index", buffer, offset, type));
        }

        @Override
        public void RGIDrawIndexedResource(int indices, int instances, int first, int base, int firstInstance) {
            calls.add(Arrays.asList("resourceDraw", indices, instances, first, base, firstInstance));
        }

        @Override
        public void RGISubmitResourceCommands() {
            calls.add("submit");
        }

        @Override
        public void RGIWaitResourceCommands() {
            calls.add("wait");
        }

        @Override
        public void RGISetGraphicsPipeline(RGIGraphicsPipeline pipeline) {
            calls.add(pipeline);
        }

        @Override
        public void RGISetShaderBindings(RGIShaderBindings bindings) {
            calls.add(bindings);
        }

        @Override
        public void RGISetVertexInput(RGIVertexInput input) {
            calls.add(input);
        }

        @Override
        public void RGIDrawPrimitive(int first, int count, int instances) {
            calls.add(Arrays.asList("draw", first, count, instances));
        }

        @Override
        public void RGIDrawIndexedPrimitive(int first, int count, int base, int instances,
                int firstInstance, int maxVertex) {
            calls.add(Arrays.asList("indexed", first, count, base, instances, firstInstance, maxVertex));
        }

        @Override
        public void RGIDrawIndexedIndirect(RGIBuffer commands, long offset, int draws,
                RGIBuffer countBuffer, long countOffset, RGIBuffer statistics,
                int[] vertexCounts, int maxVertex) {
            calls.add(Arrays.asList("indirect", commands, offset, draws, countBuffer, countOffset,
                    statistics, Arrays.toString(vertexCounts), maxVertex));
        }

        @Override
        public void RGIDispatch(int x, int y, int z) {
            calls.add(Arrays.asList("dispatch", x, y, z));
        }
    }
}
