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
package com.jme3.renderer.rgi.pso;

import com.jme3.material.RenderState;
import com.jme3.renderer.rgi.RGIGraphicsPipeline;
import com.jme3.renderer.rgi.RGIShaderProgram;
import com.jme3.renderer.rgi.RGIVertexLayout;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.texture.Image.Format;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class RGIPSOManagerTest {
    private static final RGIPSODescriptor.Program PROGRAM = RGIPSODescriptor.program(
            new RGIShaderProgram.Descriptor(
                    new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430",
                            "void main(){gl_Position=vec4(0,0,0,1);}", ""),
                    new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430",
                            "layout(location=0) out vec4 color; void main(){color=vec4(1);}", "")),
            RGIPSODescriptor.ProgramMode.EXPLICIT);
    private static final RGIPSODescriptor SDR = graphics(Format.RGBA8);
    private static final RGIPSODescriptor HDR = graphics(Format.RGBA16F);
    private static final RGIPSODescriptor RGB = graphics(Format.RGB8);
    private static final RGIPSODescriptor COMPUTE = RGIPSODescriptor.compute(new RGIShaderProgram.Descriptor(
            new RGIShaderProgram.Stage(ShaderType.Compute, "GLSL430",
                    "layout(local_size_x=1) in; void main(){}", "")), RGIPSODescriptor.ProgramMode.EXPLICIT);

    @TempDir
    Path root;
    private final Backend backend = new Backend();

    private static final class Backend implements RGIPSOBackend {
        final Thread owner = Thread.currentThread();
        final Set<String> ready = new HashSet<>();
        final List<String> attempts = new ArrayList<>();
        final List<String> discarded = new ArrayList<>();
        String unsupported;
        boolean inPass;
        boolean canCollect = true;
        String discardFailure;

        @Override
        public boolean supportsCollection() {
            return canCollect;
        }

        @Override
        public boolean isPrepared(String key) {
            return ready.contains(key);
        }

        @Override
        public void prepare(RGIPSODescriptor description) {
            assertSame(owner, Thread.currentThread());
            if (inPass) {
                throw new IllegalStateException("Cannot preload inside a render pass");
            }
            String key = description.key();
            attempts.add(key);
            if (key.equals(unsupported)) {
                throw new UnsupportedOperationException("Device cannot prepare this variant");
            }
            assertTrue(ready.add(key), "Duplicate preparation of " + key);
        }

        @Override
        public void discard(String key) {
            assertSame(owner, Thread.currentThread());
            assertTrue(ready.remove(key), "Discard of unprepared entry " + key);
            discarded.add(key);
            if (key.equals(discardFailure)) {
                throw new IllegalStateException("Simulated release failure");
            }
        }
    }

    @Test
    void captureDeduplicatesWithinAndAcrossListsAndOrdersKeysConsistently() throws IOException {
        try (RGIPSOManager manager = new RGIPSOManager(root, backend, 0)) {
            manager.record(HDR);
            assertFalse(manager.isCollecting());
            assertEquals(0, manager.finishCollection());
            manager.beginCollection("Scenes/First.psolist");
            assertTrue(manager.isCollecting());
            assertThrows(IllegalStateException.class, () -> manager.beginCollection("Other"));
            manager.record(SDR);
            manager.record(COMPUTE);
            manager.record(graphics(Format.RGBA8));
            assertEquals(2, manager.finishCollection());
            assertFalse(manager.isCollecting());
            capture(manager, "Scenes/Second", COMPUTE, SDR);
            assertArrayEquals(Files.readAllBytes(root.resolve("Scenes/First.psolist")),
                    Files.readAllBytes(root.resolve("Scenes/Second.psolist")));
            try (Stream<Path> objects = Files.list(root.resolve("objects"))) {
                assertEquals(2, objects.count());
            }
            assertArrayEquals(SDR.encode(), Files.readAllBytes(object(SDR)));
            assertArrayEquals(COMPUTE.encode(), Files.readAllBytes(object(COMPUTE)));
            assertTrue(backend.attempts.isEmpty());
        }
    }

    @Test
    void onlyDistinctListsHoldReferencesAndTheLastReleaseRetiresSharedEntries() throws IOException {
        try (RGIPSOManager manager = new RGIPSOManager(root, backend, 0)) {
            capture(manager, "A", SDR, COMPUTE);
            capture(manager, "B", HDR, COMPUTE);
            assertEquals(2, manager.preloadPSOList("A"));
            assertEquals(0, manager.preloadPSOList("A.psolist"));
            assertEquals(1, manager.preloadPSOList("B"));
            assertEquals(3, backend.attempts.size());
            manager.releasePSOList("A.psolist");
            manager.releasePSOList("A");
            assertEquals(List.of(SDR.key()), backend.discarded);
            assertEquals(Set.of(HDR.key(), COMPUTE.key()), backend.ready);
            manager.releasePSOList("B");
            assertTrue(backend.ready.isEmpty());
            assertEquals(2, manager.preloadPSOList("B"));
        }
        assertEquals(5, backend.discarded.size());
        assertTrue(backend.ready.isEmpty());
    }

    @Test
    void queuedWorkHonorsBudgetsCancelsUnreferencedEntriesAndCanBeDrainedTogether() throws IOException {
        try (RGIPSOManager manager = new RGIPSOManager(root, backend, 0)) {
            capture(manager, "A", SDR, COMPUTE);
            capture(manager, "B", HDR, COMPUTE);
            capture(manager, "C", RGB);
            assertEquals(2, manager.queuePSOList("A"));
            assertEquals(0, manager.queuePSOList("A"));
            assertEquals(1, manager.queuePSOList("B"));
            manager.releasePSOList("A");
            assertEquals(2, manager.pendingCount());
            assertThrows(IllegalArgumentException.class, () -> manager.preparePending(-1));
            assertEquals(0, manager.preparePending(0));
            assertTrue(backend.attempts.isEmpty());
            assertEquals(1, manager.preparePending(1));
            assertEquals(1, manager.pendingCount());
            assertEquals(2, manager.preloadPSOList("C"));
            assertEquals(Set.of(HDR.key(), COMPUTE.key(), RGB.key()), backend.ready);
            assertEquals(0, manager.pendingCount());
            assertEquals(0, manager.preparePending(8));
            assertEquals(0, manager.failureCount());
        }
    }

    @Test
    void idleEvictionFollowsLastReleaseAndNeverEvictsAPinnedEntry() throws IOException {
        try (RGIPSOManager manager = new RGIPSOManager(root, backend, 2)) {
            capture(manager, "A", SDR);
            capture(manager, "B", HDR);
            capture(manager, "C", RGB);
            capture(manager, "Pinned", COMPUTE);
            manager.preloadPSOList("Pinned");
            manager.preloadPSOList("A");
            manager.releasePSOList("A");
            manager.preloadPSOList("B");
            manager.releasePSOList("B");
            assertEquals(0, manager.preloadPSOList("A"));
            manager.releasePSOList("A");
            assertTrue(backend.discarded.isEmpty());
            manager.preloadPSOList("C");
            manager.releasePSOList("C");
            assertEquals(List.of(HDR.key()), backend.discarded);
            assertEquals(1, manager.preloadPSOList("B"));
            manager.releasePSOList("B");
            assertEquals(List.of(HDR.key(), SDR.key()), backend.discarded);
            assertEquals(Set.of(HDR.key(), RGB.key(), COMPUTE.key()), backend.ready);
        }
        assertTrue(backend.ready.isEmpty());
    }

    @Test
    void missingCorruptAndMismatchedObjectsAreSkippedAndRecaptureRepairsThem() throws IOException {
        try (RGIPSOManager manager = new RGIPSOManager(root, backend, 0)) {
            capture(manager, "Scene", SDR, HDR, RGB, COMPUTE);
            Files.delete(object(SDR));
            Files.write(object(HDR), new byte[]{1, 2});
            Files.write(object(RGB), SDR.encode());
            assertEquals(1, manager.preloadPSOList("Scene"));
            assertEquals(3, manager.failureCount());
            assertEquals(List.of(COMPUTE.key()), backend.attempts);
            manager.releasePSOList("Scene");
            assertEquals(List.of(COMPUTE.key()), backend.discarded);
            capture(manager, "Scene", SDR, HDR, RGB, COMPUTE);
            assertEquals(4, manager.preloadPSOList("Scene"));
            assertEquals(3, manager.failureCount());
        }
    }

    @Test
    void unsupportedEntriesConsumeOneAttemptAndRemainEligibleForALaterLoad() throws IOException {
        try (RGIPSOManager manager = new RGIPSOManager(root, backend, 0)) {
            capture(manager, "Unsupported", HDR);
            capture(manager, "Supported", SDR);
            backend.unsupported = HDR.key();
            manager.queuePSOList("Unsupported");
            manager.queuePSOList("Supported");
            assertEquals(0, manager.preparePending(1));
            assertEquals(1, manager.failureCount());
            assertEquals(1, manager.pendingCount());
            assertEquals(List.of(HDR.key()), backend.attempts);
            assertEquals(1, manager.preparePending(1));
            manager.releasePSOList("Unsupported");
            assertTrue(backend.discarded.isEmpty());
            backend.unsupported = null;
            assertEquals(1, manager.preloadPSOList("Unsupported"));
            assertEquals(Set.of(SDR.key(), HDR.key()), backend.ready);
        }
    }

    @Test
    void missingOrInvalidListsAreRejectedBeforeReferencesAreChanged() throws IOException {
        try (RGIPSOManager manager = new RGIPSOManager(root, backend, 0)) {
            assertThrows(IOException.class, () -> manager.queuePSOList("Broken"));
            capture(manager, "Broken", SDR, COMPUTE);
            Path list = root.resolve("Broken.psolist");
            byte[] valid = Files.readAllBytes(list);
            for (byte[] malformed : new byte[][]{
                    ByteBuffer.wrap(valid.clone()).putInt(0, 0).array(),
                    ByteBuffer.wrap(valid.clone()).putInt(4, -1).array(),
                    ByteBuffer.wrap(valid.clone()).putInt(4, Integer.MAX_VALUE).array(),
                    Arrays.copyOf(valid, valid.length - 1),
                    Arrays.copyOf(valid, valid.length + 1)}) {
                Files.write(list, malformed);
                assertThrows(IOException.class, () -> manager.queuePSOList("Broken"));
            }
            for (String invalid : new String[]{SDR.key(), "f".repeat(63), "g".repeat(64), "../object"}) {
                try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(list))) {
                    out.write(valid, 0, 2 * Integer.BYTES);
                    out.writeUTF(SDR.key());
                    out.writeUTF(invalid);
                }
                assertThrows(IOException.class, () -> manager.queuePSOList("Broken"));
            }
            assertEquals(0, manager.pendingCount());
            Files.write(list, valid);
            assertEquals(2, manager.preloadPSOList("Broken"));
            manager.releasePSOList("Broken");
            assertTrue(backend.ready.isEmpty());
        }
    }

    @Test
    void listIdsMustRemainRelativeAndUseNonemptySegments() {
        assertThrows(IllegalArgumentException.class, () -> new RGIPSOManager(root, backend, -1));
        try (RGIPSOManager manager = new RGIPSOManager(root, backend, 0)) {
            for (String id : new String[]{null, "", " ", ".", "..", "A/../B", "A/./B", "./B", "A//B",
                    "A/", "/B", "C:/B", "A:B", "A\\B", "A/ /B", "a".repeat(513)}) {
                assertThrows(IllegalArgumentException.class, () -> manager.beginCollection(id), id);
                assertThrows(IllegalArgumentException.class, () -> manager.queuePSOList(id), id);
                assertThrows(IllegalArgumentException.class, () -> manager.releasePSOList(id), id);
            }
            assertFalse(manager.isCollecting());
        }
    }

    @Test
    void failedObjectWriteKeepsPreviousListAndAllowsRetry() throws IOException {
        try (RGIPSOManager manager = new RGIPSOManager(root, backend, 0)) {
            capture(manager, "Scene", SDR);
            Path list = root.resolve("Scene.psolist");
            byte[] previous = Files.readAllBytes(list);
            // A nonempty directory blocks replacement even on a writable test volume.
            Path blocker = Files.createDirectories(object(HDR).resolve("blocker"));
            manager.beginCollection("Scene");
            manager.record(HDR);
            assertThrows(IOException.class, manager::finishCollection);
            assertTrue(manager.isCollecting());
            assertArrayEquals(previous, Files.readAllBytes(list));
            Files.delete(blocker);
            Files.delete(object(HDR));
            assertEquals(1, manager.finishCollection());
            assertEquals(1, manager.preloadPSOList("Scene"));
            assertEquals(Set.of(HDR.key()), backend.ready);
        }
    }

    @Test
    void closePublishesCaptureReleasesReadyObjectsAndAbandonsPendingWork() throws IOException {
        RGIPSOManager manager = new RGIPSOManager(root, backend, 1);
        capture(manager, "Ready", SDR);
        capture(manager, "Pending", HDR);
        manager.preloadPSOList("Ready");
        manager.queuePSOList("Pending");
        manager.beginCollection("OnClose");
        manager.record(COMPUTE);
        manager.close();
        manager.close();
        assertEquals(List.of(SDR.key()), backend.attempts);
        assertEquals(List.of(SDR.key()), backend.discarded);
        assertInaccessible(manager);
        try (RGIPSOManager next = new RGIPSOManager(root, backend, 0)) {
            assertEquals(1, next.preloadPSOList("OnClose"));
            assertEquals(Set.of(COMPUTE.key()), backend.ready);
        }
    }

    @Test
    void closeStillRetiresReadyObjectsWhenSavingFails() throws IOException {
        RGIPSOManager manager = new RGIPSOManager(root, backend, 0);
        capture(manager, "Ready", SDR);
        manager.preloadPSOList("Ready");
        Files.createFile(root.resolve("Blocker"));
        manager.beginCollection("Blocker/Scene");
        manager.record(HDR);
        manager.close();
        assertEquals(List.of(SDR.key()), backend.discarded);
        assertInaccessible(manager);
    }

    @Test
    void preparingDuringAPassDoesNotLoseTheQueuedObject() throws IOException {
        try (RGIPSOManager manager = new RGIPSOManager(root, backend, 0)) {
            capture(manager, "Scene", SDR);
            backend.inPass = true;
            assertThrows(IllegalStateException.class, () -> manager.preloadPSOList("Scene"));
            assertEquals(1, manager.pendingCount());
            backend.inPass = false;
            assertEquals(1, manager.preparePending(1));
            assertEquals(0, manager.failureCount());
        }
    }

    @Test
    void abortedCaptureDoesNotPublishAPartialList() throws IOException {
        try (RGIPSOManager manager = new RGIPSOManager(root, backend, 0)) {
            capture(manager, "Scene", SDR);
            manager.beginCollection("Scene");
            manager.record(HDR);
            manager.cancelCollection();
            backend.canCollect = false;
            assertThrows(IllegalStateException.class, () -> manager.beginCollection("Other"));
            assertEquals(1, manager.preloadPSOList("Scene"));
            assertEquals(Set.of(SDR.key()), backend.ready);
        }
    }

    @Test
    void rendererRetirementCanInvalidateAnActiveOrIdleEntry() throws IOException {
        try (RGIPSOManager manager = new RGIPSOManager(root, backend, 2)) {
            capture(manager, "A", SDR, COMPUTE);
            capture(manager, "B", SDR);
            assertEquals(2, manager.preloadPSOList("A"));
            backend.ready.remove(COMPUTE.key());
            assertEquals(1, manager.preloadPSOList("A"));
            manager.releasePSOList("A");
            backend.ready.remove(SDR.key());
            assertEquals(1, manager.preloadPSOList("B"));
            assertEquals(Set.of(SDR.key(), COMPUTE.key()), backend.ready);
        }
    }

    @Test
    void failedDiscardDoesNotPreventOtherDeviceCleanup() throws IOException {
        RGIPSOManager manager = new RGIPSOManager(root, backend, 0);
        capture(manager, "A", SDR, COMPUTE);
        manager.preloadPSOList("A");
        backend.discardFailure = backend.attempts.get(0);
        manager.close();
        assertTrue(manager.isClosed());
        assertEquals(2, backend.discarded.size());
        assertTrue(backend.ready.isEmpty());
    }

    @Test
    void onlyTheDeviceThreadCanUseOrCloseAnOpenManager() throws Exception {
        try (RGIPSOManager manager = new RGIPSOManager(root, backend, 0)) {
            capture(manager, "Scene", SDR);
            manager.queuePSOList("Scene");
            FutureTask<Void> probe = new FutureTask<>(() -> {
                assertInaccessible(manager);
                assertThrows(IllegalStateException.class, manager::close);
                return null;
            });
            new Thread(probe, "PSO ownership probe").start();
            probe.get(10, TimeUnit.SECONDS);
            assertEquals(1, manager.preparePending(1));
            assertEquals(Set.of(SDR.key()), backend.ready);
        }
    }

    private static void assertInaccessible(RGIPSOManager manager) {
        assertThrows(IllegalStateException.class, () -> manager.beginCollection("Other"));
        assertThrows(IllegalStateException.class, () -> manager.record(SDR));
        assertThrows(IllegalStateException.class, manager::isCollecting);
        assertThrows(IllegalStateException.class, manager::finishCollection);
        assertThrows(IllegalStateException.class, manager::cancelCollection);
        assertThrows(IllegalStateException.class, () -> manager.queuePSOList("Scene"));
        assertThrows(IllegalStateException.class, () -> manager.preloadPSOList("Scene"));
        assertThrows(IllegalStateException.class, () -> manager.preparePending(1));
        assertThrows(IllegalStateException.class, manager::pendingCount);
        assertThrows(IllegalStateException.class, manager::failureCount);
        assertThrows(IllegalStateException.class, () -> manager.releasePSOList("Scene"));
    }

    private static RGIPSODescriptor graphics(Format format) {
        RGIGraphicsPipeline.Descriptor state = new RGIGraphicsPipeline.Descriptor(null, new RGIVertexLayout(),
                new RenderState(), RGIGraphicsPipeline.Topology.TRIANGLES, 0, new Format[]{format}, null, 1);
        return RGIPSODescriptor.graphics(PROGRAM, state, false, false);
    }

    private static void capture(RGIPSOManager manager, String name, RGIPSODescriptor... entries) throws IOException {
        manager.beginCollection(name);
        for (RGIPSODescriptor entry : entries) {
            manager.record(entry);
        }
        assertEquals(entries.length, manager.finishCollection());
    }

    private Path object(RGIPSODescriptor description) {
        return root.resolve("objects").resolve(description.key() + ".pso");
    }
}
