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

import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.renderer.rgi.RGIShaderBindings.BufferBinding;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OpenGLShaderBufferBindingsTest {
    private final RGIBuffer buffer = new RGIBuffer() { };

    @Test
    void bindsBothKindsWithCapturedRangesWithoutReflectionDuringReplay() {
        MockGL mock = new MockGL(1, 1);
        BufferBinding[] descriptions = {
            range(BufferBinding.Kind.UNIFORM, "Frame", 2, 256, 64),
            range(BufferBinding.Kind.STORAGE, "Records", 2, 128, 128)
        };
        RGIBuffer.Descriptor[] allocations = {allocation(RGIBuffer.Descriptor.Usage.UNIFORM),
            allocation(RGIBuffer.Descriptor.Usage.STORAGE)};
        int[] ids = {7, 8};
        OpenGLShaderBufferBindings bindings = create(mock, descriptions, allocations, ids);
        descriptions[0] = null;
        allocations[0] = null;
        ids[0] = 100;
        int queries = mock.queries;
        bindings.bind(mock.gl);
        assertEquals(Arrays.asList("uniform:17:0:2", "range:35345:2:7:256:64",
                "storage:17:0:2", "range:37074:2:8:128:128"), mock.binds);
        mock.binds.clear();
        bindings.bind(mock.gl);
        assertEquals(queries, mock.queries);
        assertEquals(4, mock.binds.size());
    }

    @Test
    void emptyDescriptorsStillRejectMissingActiveBlocks() {
        assertThrows(IllegalArgumentException.class, () -> empty(new MockGL(1, 0)));
        assertThrows(IllegalArgumentException.class, () -> empty(new MockGL(0, 1)));
        MockGL mock = new MockGL(0, 0);
        OpenGLShaderBufferBindings empty = empty(mock);
        assertTrue(empty.isEmpty());
        assertEquals(3, mock.queries);
        empty.bind(mock.gl);
        assertEquals(0, mock.binds.size());
        assertEquals(3, mock.queries);
    }

    @Test
    void validatesAllocationUsageCapacityAlignmentAndBindingLimits() {
        MockGL mock = new MockGL(1, 0);
        BufferBinding valid = range(BufferBinding.Kind.UNIFORM, "Frame", 0, 256, 64);
        assertThrows(IllegalArgumentException.class, () -> create(mock, new BufferBinding[]{valid},
                new RGIBuffer.Descriptor[]{allocation(RGIBuffer.Descriptor.Usage.INDEX)}, new int[]{7}));
        for (BufferBinding invalid : new BufferBinding[]{
            range(BufferBinding.Kind.UNIFORM, "Frame", 0, 1024, 64),
            range(BufferBinding.Kind.UNIFORM, "Frame", 0, 255, 64),
            range(BufferBinding.Kind.UNIFORM, "Frame", 8, 256, 64),
            range(BufferBinding.Kind.UNIFORM, "Frame", 0, 256, 15),
            range(BufferBinding.Kind.STORAGE, "Records", 0, 0, 64)
        }) {
            assertThrows(IllegalArgumentException.class, () -> uniform(mock, invalid));
        }
        assertEquals(0, mock.binds.size());
    }

    @Test
    void rejectsMissingNativeMetadataInsteadOfTreatingItAsZero() {
        MockGL mock = new MockGL(1, 0);
        BufferBinding valid = range(BufferBinding.Kind.UNIFORM, "Frame", 0, 0, 64);
        mock.linked = false;
        assertThrows(IllegalArgumentException.class, () -> uniform(mock, valid));
        mock.linked = true;
        mock.writeCounts = false;
        assertThrows(IllegalArgumentException.class, () -> uniform(mock, valid));
        mock.writeCounts = true;
        mock.alignment = 0;
        assertThrows(IllegalArgumentException.class, () -> uniform(mock, valid));
        mock.alignment = 16;
        mock.minimumSize = -1;
        assertThrows(IllegalArgumentException.class, () -> uniform(mock, valid));
        mock.minimumSize = 16;
        mock.blockIndex = -1;
        assertThrows(IllegalArgumentException.class, () -> uniform(mock, valid));
        mock.blockIndex = 1;
        assertThrows(IllegalArgumentException.class, () -> uniform(mock, valid));
        assertEquals(0, mock.binds.size());
    }

    @Test
    void rejectsNativeBlockAliasesAndDuplicateBindingPoints() {
        MockGL mock = new MockGL(2, 0);
        BufferBinding first = range(BufferBinding.Kind.UNIFORM, "Frame", 0, 0, 64);
        BufferBinding alias = range(BufferBinding.Kind.UNIFORM, "Frame[0]", 1, 256, 64);
        RGIBuffer.Descriptor[] allocations = {allocation(RGIBuffer.Descriptor.Usage.UNIFORM),
            allocation(RGIBuffer.Descriptor.Usage.UNIFORM)};
        assertThrows(IllegalArgumentException.class,
                () -> create(mock, new BufferBinding[]{first, alias}, allocations, new int[]{7, 7}));
        mock.secondBlockIndex = 1;
        BufferBinding repeatedPoint = range(BufferBinding.Kind.UNIFORM, "Frame[0]", 0, 256, 64);
        assertThrows(IllegalArgumentException.class,
                () -> create(mock, new BufferBinding[]{first, repeatedPoint}, allocations, new int[]{7, 7}));
        assertEquals(0, mock.binds.size());
    }

    @Test
    void allowsDistinctBlocksToUseDifferentRangesOfOneBuffer() {
        MockGL mock = new MockGL(2, 0);
        mock.secondBlockIndex = 1;
        OpenGLShaderBufferBindings bindings = create(mock, new BufferBinding[]{
            range(BufferBinding.Kind.UNIFORM, "Frame", 0, 0, 64),
            range(BufferBinding.Kind.UNIFORM, "Frame[0]", 1, 256, 64)
        }, new RGIBuffer.Descriptor[]{allocation(RGIBuffer.Descriptor.Usage.UNIFORM),
            allocation(RGIBuffer.Descriptor.Usage.UNIFORM)}, new int[]{7, 7});
        bindings.bind(mock.gl);
        assertEquals("range:35345:1:7:256:64", mock.binds.get(3));
    }

    @Test
    void rejectsWrongDeviceAndThreadBeforeAnyNativeBinding() throws InterruptedException {
        MockGL mock = new MockGL(1, 0);
        OpenGLShaderBufferBindings bindings = uniform(mock,
                range(BufferBinding.Kind.UNIFORM, "Frame", 0, 0, 64));
        assertThrows(IllegalStateException.class, () -> bindings.bind(new MockGL(1, 0).gl));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread other = new Thread(() -> {
            try {
                bindings.bind(mock.gl);
            } catch (Throwable expected) {
                failure.set(expected);
            }
        });
        other.start();
        other.join();
        assertTrue(failure.get() instanceof IllegalStateException);
        assertEquals(0, mock.binds.size());
    }

    @Test
    void rejectsUnresolvedAllocationArraysAndDeadBufferNames() {
        MockGL mock = new MockGL(1, 0);
        BufferBinding[] bindings = {range(BufferBinding.Kind.UNIFORM, "Frame", 0, 0, 64)};
        RGIBuffer.Descriptor[] allocations = {allocation(RGIBuffer.Descriptor.Usage.UNIFORM)};
        assertThrows(IllegalArgumentException.class, () -> create(mock, bindings, allocations, new int[0]));
        assertThrows(IllegalArgumentException.class, () -> create(mock, bindings, allocations, new int[]{0}));
        assertThrows(IllegalArgumentException.class, () -> create(mock, bindings, allocations, new int[]{-1}));
        assertThrows(IllegalArgumentException.class, () -> create(mock, bindings,
                new RGIBuffer.Descriptor[]{null}, new int[]{7}));
        assertThrows(IllegalArgumentException.class, () -> create(mock,
                new BufferBinding[]{null}, allocations, new int[]{7}));
    }

    @Test
    void optionalGlMethodsKeepUnsupportedBindingsSourceCompatible() throws NoSuchMethodException {
        GL gl = (GL) Proxy.newProxyInstance(GL.class.getClassLoader(), new Class<?>[]{GL.class},
                (proxy, method, args) -> MethodHandles.privateLookupIn(GL.class, MethodHandles.lookup())
                        .unreflectSpecial(method, GL.class).bindTo(proxy).invokeWithArguments(args));
        assertTrue(GL.class.getMethod("glBindBufferRange", int.class, int.class,
                int.class, long.class, long.class).isDefault());
        assertTrue(GL.class.getMethod("glGetProgramResource", int.class, int.class,
                int.class, IntBuffer.class, IntBuffer.class).isDefault());
        assertThrows(UnsupportedOperationException.class,
                () -> gl.glBindBufferRange(GL3.GL_UNIFORM_BUFFER, 0, 7, 0, 16));
        assertThrows(UnsupportedOperationException.class,
                () -> gl.glGetProgramResource(17, GL4.GL_UNIFORM_BLOCK, 0, null, null));
    }

    private OpenGLShaderBufferBindings uniform(MockGL mock, BufferBinding binding) {
        return create(mock, new BufferBinding[]{binding},
                new RGIBuffer.Descriptor[]{allocation(RGIBuffer.Descriptor.Usage.UNIFORM)}, new int[]{7});
    }

    private OpenGLShaderBufferBindings empty(MockGL mock) {
        return create(mock, new BufferBinding[0], new RGIBuffer.Descriptor[0], new int[0]);
    }

    private OpenGLShaderBufferBindings create(MockGL mock, BufferBinding[] bindings,
            RGIBuffer.Descriptor[] allocations, int[] ids) {
        return OpenGLShaderBufferBindings.create(mock.gl, 17, bindings, allocations, ids);
    }

    private BufferBinding range(BufferBinding.Kind kind, String name, int point, long offset, long size) {
        return new BufferBinding(kind, name, point, buffer, offset, size);
    }

    private RGIBuffer.Descriptor allocation(RGIBuffer.Descriptor.Usage usage) {
        return new RGIBuffer.Descriptor(1024, usage);
    }

    private static final class MockGL implements InvocationHandler {
        final GL4 gl = (GL4) Proxy.newProxyInstance(GL4.class.getClassLoader(),
                new Class<?>[]{GL4.class}, this);
        final int uniforms;
        final int storage;
        final List<String> binds = new ArrayList<>();
        int queries;
        int alignment = 16;
        int minimumSize = 16;
        int blockIndex;
        int secondBlockIndex;
        boolean linked = true;
        boolean writeCounts = true;

        MockGL(int uniforms, int storage) {
            this.uniforms = uniforms;
            this.storage = storage;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "glGetProgram":
                    queries++;
                    assertEquals(GL.GL_LINK_STATUS, args[1]);
                    put(args[2], linked ? GL.GL_TRUE : GL.GL_FALSE);
                    return null;
                case "glGetProgramInterface":
                    queries++;
                    assertEquals(GL.GL_ACTIVE_RESOURCES, args[2]);
                    if (writeCounts) {
                        put(args[3], (int) args[1] == GL4.GL_UNIFORM_BLOCK ? uniforms : storage);
                    }
                    return null;
                case "glGetInteger":
                    queries++;
                    int pname = (int) args[0];
                    put(args[1], pname == GL3.GL_MAX_UNIFORM_BUFFER_BINDINGS
                            || pname == GL4.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS ? 8 : alignment);
                    return null;
                case "glGetProgramResourceIndex":
                    queries++;
                    return "Frame[0]".equals(args[2]) ? secondBlockIndex : blockIndex;
                case "glGetProgramResource":
                    queries++;
                    assertEquals(GL4.GL_BUFFER_DATA_SIZE, ((IntBuffer) args[3]).get(0));
                    if (minimumSize >= 0) {
                        put(args[4], minimumSize);
                    }
                    return null;
                case "glUniformBlockBinding":
                    binds.add("uniform:" + args[0] + ":" + args[1] + ":" + args[2]);
                    return null;
                case "glShaderStorageBlockBinding":
                    binds.add("storage:" + args[0] + ":" + args[1] + ":" + args[2]);
                    return null;
                case "glBindBufferRange":
                    binds.add("range:" + args[0] + ":" + args[1] + ":" + args[2] + ":" + args[3] + ":" + args[4]);
                    return null;
                default:
                    throw new AssertionError("Unexpected GL call: " + method.getName());
            }
        }

        private void put(Object buffer, int value) {
            IntBuffer output = (IntBuffer) buffer;
            assertTrue(output.isDirect());
            output.put(output.position(), value);
        }
    }
}
