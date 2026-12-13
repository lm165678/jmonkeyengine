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

import com.jme3.renderer.rgi.RGIResource;
import com.jme3.shader.Shader;
import com.jme3.shader.ShaderBufferBlock.BufferType;
import com.jme3.shader.bufferobject.BufferObject;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyStorageBufferBindingsTest {
    private static final class Storage implements RGIResource {
        long bytes;

        Storage(long bytes) {
            this.bytes = bytes;
        }
    }

    private static BufferObject buffer(int binding) {
        BufferObject buffer = new BufferObject() {
            @Override
            public int getId() {
                throw new AssertionError("Capture must not read native IDs");
            }

            @Override
            public ByteBuffer getData() {
                throw new AssertionError("Capture must not read CPU payload");
            }

            @Override
            public int getDataSize() {
                throw new AssertionError("Capacity belongs to the storage view");
            }
        };
        buffer.setBinding(binding);
        return buffer;
    }

    private static final class Inputs {
        final Shader shader = new Shader();
        final Map<BufferObject, Storage> storage = new IdentityHashMap<>();

        BufferObject add(String name, int binding, long size) {
            BufferObject source = buffer(binding);
            storage.put(source, new Storage(size));
            shader.getBufferBlock(name).setBufferObject(BufferType.ShaderStorageBufferObject, source);
            return source;
        }

        LegacyStorageBufferBindings<Storage> capture() {
            return LegacyStorageBufferBindings.capture(shader, storage::get, view -> view.bytes);
        }
    }

    @Test
    void freezesNamesSlotsCapacityAndCanonicalStorageWithoutReadingCpuOrNativeData() {
        Inputs inputs = new Inputs();
        BufferObject source = inputs.add("m_A", 3, 32);
        inputs.shader.getBufferBlock("m_Uniform").setBufferObject(BufferType.UniformBufferObject, buffer(123));
        Storage storage = inputs.storage.get(source);
        var frozen = inputs.capture();
        source.setBinding(5);
        storage.bytes = 4;
        inputs.shader.getBufferBlockMap().clear();
        assertEquals(1, frozen.entries().size());
        var entry = frozen.entries().get(0);
        assertEquals("m_A", entry.name);
        assertEquals(3, entry.binding);
        assertSame(storage, entry.storage);
        assertEquals(32, entry.byteSize);
        assertThrows(UnsupportedOperationException.class, () -> frozen.entries().clear());
    }

    @Test
    void ignoresUboEntriesWithoutResolvingThem() {
        Shader shader = new Shader();
        shader.getBufferBlock("m_Uniform").setBufferObject(BufferType.UniformBufferObject, buffer(-1));
        var frozen = LegacyStorageBufferBindings.capture(shader, source -> {
            throw new AssertionError("UBO must use its own resolver");
        }, view -> {
            throw new AssertionError("UBO must not query SSBO capacity");
        });
        assertTrue(frozen.entries().isEmpty());
        MockGL mock = new MockGL();
        mock.count = 0;
        new LegacyStorageBufferBindings.Layout(mock.gl, 5, mock.allocations).validate(frozen);
        mock.allocations.assertReleased();
    }

    @Test
    void requiresEveryActiveBlockAndRevalidatesNewFrozenCapacityWithoutRepeatingQueries() {
        MockGL mock = new MockGL();
        mock.count = 2;
        mock.indices.put("m_B", 1);
        var layout = new LegacyStorageBufferBindings.Layout(mock.gl, 5, mock.allocations);
        Inputs inputs = new Inputs();
        inputs.add("m_A", 0, 32);
        assertThrows(IllegalArgumentException.class, () -> layout.validate(inputs.capture()));
        assertThrows(IllegalStateException.class, () -> layout.blockIndex("m_A"));
        BufferObject second = inputs.add("m_B", 1, 16);
        layout.validate(inputs.capture());
        assertEquals(0, layout.blockIndex("m_A"));
        assertEquals(1, layout.blockIndex("m_B"));
        int queries = mock.queries;
        inputs.storage.get(second).bytes = 15;
        assertThrows(IllegalArgumentException.class, () -> layout.validate(inputs.capture()));
        inputs.storage.get(second).bytes = 16;
        layout.validate(inputs.capture());
        assertEquals(queries, mock.queries);
        mock.allocations.assertReleased();
    }

    @Test
    void sharedSlotUsesLastStorageEvenWhenItsBlockIsInactive() {
        MockGL mock = new MockGL();
        var layout = new LegacyStorageBufferBindings.Layout(mock.gl, 5, mock.allocations);
        Inputs inputs = new Inputs();
        inputs.add("m_A", 0, 64);
        BufferObject inactive = inputs.add("m_Inactive", 0, 4);
        assertThrows(IllegalArgumentException.class, () -> layout.validate(inputs.capture()));
        inputs.storage.get(inactive).bytes = 32;
        layout.validate(inputs.capture());
        assertEquals(-1, layout.blockIndex("m_Inactive"));
        assertEquals(1, mock.sizeQueries);
        mock.allocations.assertReleased();
    }

    @Test
    void aliasesFollowFinalProgramBindingAndDoNotCountAsTwoActiveBlocks() {
        MockGL mock = new MockGL();
        mock.indices.put("m_Alias", 0);
        var layout = new LegacyStorageBufferBindings.Layout(mock.gl, 5, mock.allocations);
        Inputs inputs = new Inputs();
        inputs.add("m_A", 0, 1);
        inputs.add("m_Alias", 1, 32);
        layout.validate(inputs.capture());
        assertEquals(0, layout.blockIndex("m_Alias"));
        mock.count = 2;
        var incomplete = new LegacyStorageBufferBindings.Layout(mock.gl, 5, mock.allocations);
        assertThrows(IllegalArgumentException.class, () -> incomplete.validate(inputs.capture()));
        mock.allocations.assertReleased();
    }

    @Test
    void honorsBothNativeLimitAndEightRealDriverSlots() {
        MockGL mock = new MockGL();
        mock.bindingLimit = 2;
        var layout = new LegacyStorageBufferBindings.Layout(mock.gl, 5, mock.allocations);
        Inputs inputs = new Inputs();
        inputs.add("m_A", 2, 32);
        assertThrows(IllegalArgumentException.class, () -> layout.validate(inputs.capture()));
        inputs.shader.getBufferBlock("m_A").getBufferObject().setBinding(1);
        layout.validate(inputs.capture());
        mock.bindingLimit = 32;
        inputs.shader.getBufferBlock("m_A").getBufferObject().setBinding(8);
        assertThrows(IllegalArgumentException.class, inputs::capture);
        mock.allocations.assertReleased();
    }

    @Test
    void rejectsUntypedInvalidNamedNegativeCapacityAndMissingStorage() {
        Inputs inputs = new Inputs();
        inputs.shader.getBufferBlock("m_Unset");
        assertThrows(IllegalArgumentException.class, inputs::capture);
        inputs.shader.getBufferBlockMap().clear();
        inputs.add("m_A", -1, 16);
        assertThrows(IllegalArgumentException.class, inputs::capture);
        inputs.shader.getBufferBlockMap().clear();
        inputs.add("m_bad\0name", 0, 16);
        assertThrows(IllegalArgumentException.class, inputs::capture);
        inputs.shader.getBufferBlockMap().clear();
        BufferObject source = inputs.add("m_A", 0, -1);
        assertThrows(IllegalArgumentException.class, inputs::capture);
        inputs.storage.remove(source);
        assertThrows(NullPointerException.class, inputs::capture);
    }

    @Test
    void rejectsMetadataMutationByResolverAndDuplicateNames() {
        Inputs inputs = new Inputs();
        inputs.add("m_A", 0, 32);
        assertThrows(IllegalStateException.class, () -> LegacyStorageBufferBindings.capture(inputs.shader,
                source -> {
                    source.setBinding(1);
                    return new Storage(32);
                }, storage -> storage.bytes));
        inputs.add("m_B", 0, 32);
        inputs.shader.getBufferBlock("m_B").setName("m_A");
        assertThrows(IllegalArgumentException.class, inputs::capture);
    }

    @Test
    void boundsCaptureAndReflectionNameCaches() {
        Inputs inputs = new Inputs();
        for (int i = 0; i < 257; i++) {
            inputs.add("m_" + i, 0, 32);
        }
        assertThrows(IllegalArgumentException.class, inputs::capture);
        Inputs oversizedName = new Inputs();
        oversizedName.add("m_" + "x".repeat(65537), 0, 32);
        assertThrows(IllegalArgumentException.class, oversizedName::capture);
        MockGL mock = new MockGL();
        mock.count = 0;
        var layout = new LegacyStorageBufferBindings.Layout(mock.gl, 5, mock.allocations);
        for (int i = 0; i < 256; i++) {
            Inputs single = new Inputs();
            single.add("m_inactive_" + i, 0, 0);
            layout.validate(single.capture());
        }
        Inputs extra = new Inputs();
        extra.add("m_extra", 0, 0);
        assertThrows(IllegalStateException.class, () -> layout.validate(extra.capture()));
        mock.allocations.assertReleased();
    }

    @Test
    void rejectsUnlinkedInvalidCountsAndMissingNativeLimitAndReleasesOriginalScratch() {
        MockGL mock = new MockGL();
        mock.linked = false;
        assertThrows(IllegalStateException.class, () -> new LegacyStorageBufferBindings.Layout(mock.gl, 5, mock.allocations));
        mock.linked = true;
        for (int count : new int[]{-1, 257}) {
            mock.count = count;
            assertThrows(IllegalStateException.class, () -> new LegacyStorageBufferBindings.Layout(mock.gl, 5, mock.allocations));
        }
        mock.count = 1;
        mock.bindingLimit = 0;
        assertThrows(IllegalStateException.class, () -> new LegacyStorageBufferBindings.Layout(mock.gl, 5, mock.allocations));
        mock.allocations.assertReleased();
    }

    @Test
    void rejectsInvalidNativeIndicesAndMissingSizeThenAllowsReflectionRetry() {
        MockGL mock = new MockGL();
        var layout = new LegacyStorageBufferBindings.Layout(mock.gl, 5, mock.allocations);
        Inputs inputs = new Inputs();
        inputs.add("m_A", 0, 32);
        for (int index : new int[]{-2, 1}) {
            mock.indices.put("m_A", index);
            assertThrows(IllegalStateException.class, () -> layout.validate(inputs.capture()));
        }
        mock.indices.put("m_A", 0);
        mock.minimum = -1;
        assertThrows(IllegalStateException.class, () -> layout.validate(inputs.capture()));
        mock.minimum = 16;
        layout.validate(inputs.capture());
        mock.allocations.assertReleased();
    }

    @Test
    void nativeQueryFailureReleasesScratchAndPreservesPrimaryErrorOverCleanupFailure() {
        MockGL mock = new MockGL();
        mock.failMethod = "glGetProgramInterface";
        mock.allocations.failRelease = true;
        RuntimeException failure = assertThrows(RuntimeException.class,
                () -> new LegacyStorageBufferBindings.Layout(mock.gl, 5, mock.allocations));
        assertSame(mock.failure, failure);
        assertEquals(1, failure.getSuppressed().length);
        assertSame(mock.allocations.releaseFailure, failure.getSuppressed()[0]);
        mock.allocations.assertReleased();
    }

    @Test
    void reflectedSizeQueryFailureReleasesScratchAndDoesNotPublishBinding() {
        MockGL mock = new MockGL();
        var layout = new LegacyStorageBufferBindings.Layout(mock.gl, 5, mock.allocations);
        Inputs inputs = new Inputs();
        inputs.add("m_A", 0, 32);
        mock.failMethod = "glGetProgramResource";
        assertSame(mock.failure, assertThrows(RuntimeException.class, () -> layout.validate(inputs.capture())));
        assertThrows(IllegalStateException.class, () -> layout.blockIndex("m_A"));
        mock.failMethod = null;
        layout.validate(inputs.capture());
        mock.allocations.assertReleased();
    }

    @Test
    void rejectsBadScratchAllocatorAndReleasesReturnedOriginal() {
        MockGL mock = new MockGL();
        mock.allocations.heap = true;
        assertThrows(IllegalArgumentException.class, () -> new LegacyStorageBufferBindings.Layout(mock.gl, 5, mock.allocations));
        assertEquals(0, mock.queries);
        mock.allocations.assertReleased();
    }

    @Test
    void layoutValidationAndIndexLookupRequireItsDeviceOwner() throws Exception {
        MockGL mock = new MockGL();
        var layout = new LegacyStorageBufferBindings.Layout(mock.gl, 5, mock.allocations);
        Inputs inputs = new Inputs();
        inputs.add("m_A", 0, 32);
        layout.validate(inputs.capture());
        AtomicReference<Throwable> problem = new AtomicReference<>();
        Thread other = new Thread(() -> {
            try {
                assertThrows(IllegalStateException.class, () -> layout.validate(inputs.capture()));
                assertThrows(IllegalStateException.class, () -> layout.blockIndex("m_A"));
            } catch (Throwable failure) {
                problem.set(failure);
            }
        });
        other.start();
        other.join(2000);
        assertFalse(other.isAlive());
        assertNull(problem.get());
        mock.allocations.assertReleased();
    }

    private static final class Allocations implements LegacyStorageBufferBindings.ScratchAllocator {
        final Set<ByteBuffer> live = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        final RuntimeException releaseFailure = new IllegalStateException("Injected scratch cleanup failure");
        final List<ByteBuffer> originals = new ArrayList<>();
        boolean failRelease;
        boolean heap;

        @Override
        public ByteBuffer allocate(int bytes) {
            assertEquals(8, bytes);
            ByteBuffer allocation = (heap ? ByteBuffer.allocate(bytes) : ByteBuffer.allocateDirect(bytes))
                    .order(ByteOrder.nativeOrder());
            live.add(allocation);
            originals.add(allocation);
            return allocation;
        }

        @Override
        public void release(ByteBuffer allocation) {
            assertTrue(originals.stream().anyMatch(original -> original == allocation));
            assertTrue(live.remove(allocation), "Never release the same allocation twice");
            if (failRelease) {
                throw releaseFailure;
            }
        }

        void assertReleased() {
            assertTrue(live.isEmpty());
        }
    }

    private static final class MockGL {
        final Allocations allocations = new Allocations();
        final Map<String, Integer> indices = new HashMap<>();
        final RuntimeException failure = new IllegalStateException("Injected GL query failure");
        int count = 1;
        int bindingLimit = 8;
        int minimum = 16;
        int queries;
        int sizeQueries;
        boolean linked = true;
        String failMethod;

        MockGL() {
            indices.put("m_A", 0);
        }

        final GL4 gl = (GL4) Proxy.newProxyInstance(GL4.class.getClassLoader(), new Class<?>[]{GL4.class},
                (proxy, method, args) -> {
                    queries++;
                    if (method.getName().equals(failMethod)) {
                        throw failure;
                    }
                    switch (method.getName()) {
                        case "glGetProgram":
                            assertEquals(GL.GL_LINK_STATUS, args[1]);
                            ((IntBuffer) args[2]).put(0, linked ? GL.GL_TRUE : GL.GL_FALSE);
                            return null;
                        case "glGetProgramInterface":
                            assertEquals(GL4.GL_SHADER_STORAGE_BLOCK, args[1]);
                            assertEquals(GL.GL_ACTIVE_RESOURCES, args[2]);
                            ((IntBuffer) args[3]).put(0, count);
                            return null;
                        case "glGetInteger":
                            assertEquals(GL4.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS, args[0]);
                            ((IntBuffer) args[1]).put(0, bindingLimit);
                            return null;
                        case "glGetProgramResourceIndex":
                            assertEquals(GL4.GL_SHADER_STORAGE_BLOCK, args[1]);
                            return indices.getOrDefault((String) args[2], -1);
                        case "glGetProgramResource":
                            sizeQueries++;
                            assertEquals(GL4.GL_SHADER_STORAGE_BLOCK, args[1]);
                            assertEquals(GL4.GL_BUFFER_DATA_SIZE, ((IntBuffer) args[3]).get(0));
                            assertEquals(1, ((IntBuffer) args[3]).remaining());
                            assertEquals(1, ((IntBuffer) args[4]).remaining());
                            ((IntBuffer) args[4]).put(0, minimum);
                            return null;
                        default:
                            throw new AssertionError(method.getName());
                    }
                });
    }
}
