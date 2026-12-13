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

import com.jme3.util.BufferUtils;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.IntBuffer;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GLProgramReflectionTest {
    @Test
    void defaultUniformViewKeepsBlockResourcesInTheOriginalReflection() {
        MockGL mock = new MockGL(new Row("m_Value", GL.GL_FLOAT, 1, 2, -1),
                new Row("Data.tint", 0x8B52, 1, -1, 0));
        mock.uniformBlocks = 1;
        mock.storageBlocks = 2;
        GLProgramReflection original = GLProgramReflection.capture(mock.gl, 17);
        int queries = mock.calls;
        GLProgramReflection defaults = original.defaultBlockUniforms();
        assertEquals(1, defaults.uniforms().size());
        assertEquals("m_Value", defaults.uniforms().get(0).name);
        assertEquals(0, defaults.uniformBlockCount());
        assertEquals(0, defaults.storageBlockCount());
        assertEquals(2, original.uniforms().size());
        assertEquals(1, original.uniformBlockCount());
        assertEquals(2, original.storageBlockCount());
        assertEquals(queries, mock.calls);
    }

    @Test
    void temporaryNativeStorageIsReleasedAfterSuccessfulReflection() {
        CountingStorage storage = new CountingStorage();
        MockGL mock = new MockGL(new Row("m_Value", GL.GL_FLOAT, 1, 2, -1));
        GLProgramReflection result = GLProgramReflection.capture(mock.gl, 17, storage);
        assertEquals(1, result.uniforms().size());
        assertEquals(2, storage.allocated.size());
        assertEquals(2, storage.released.size());
        assertSame(storage.allocated.get(0), storage.released.get(0));
        assertSame(storage.allocated.get(1), storage.released.get(1));
    }

    @Test
    void incompleteReflectionReleasesAllOriginalAllocations() {
        CountingStorage storage = new CountingStorage();
        MockGL mock = new MockGL(new Row("m_Value", GL.GL_FLOAT, 1, 2, -1));
        mock.omitted = "name";
        assertThrows(IllegalStateException.class, () -> GLProgramReflection.capture(mock.gl, 17, storage));
        assertEquals(2, storage.released.size());
    }

    @Test
    void allocationFailureReleasesEarlierScratchWithoutMaskingFailure() {
        CountingStorage storage = new CountingStorage();
        storage.failSecondAllocation = true;
        MockGL mock = new MockGL(new Row("m_Value", GL.GL_FLOAT, 1, 2, -1));
        assertSame(storage.allocationFailure,
                assertThrows(OutOfMemoryError.class, () -> GLProgramReflection.capture(mock.gl, 17, storage)));
        assertEquals(1, storage.released.size());
    }

    @Test
    void excessiveDriverCountIsRejectedBeforeAllocatingResourceArrays() {
        CountingStorage storage = new CountingStorage();
        MockGL mock = new MockGL();
        mock.countOverride = 65537;
        assertThrows(IllegalStateException.class, () -> GLProgramReflection.capture(mock.gl, 17, storage));
        assertEquals(1, storage.allocated.size());
        assertEquals(1, storage.released.size());
        assertEquals(0, mock.blockQueries);
    }

    @Test
    void cleanupFailurePreservesReflectionFailureAndAttemptsRemainingReleases() {
        CountingStorage storage = new CountingStorage();
        storage.failFirstRelease = true;
        MockGL mock = new MockGL(new Row("m_Value", GL.GL_FLOAT, 1, 2, -1));
        mock.omitted = "name";
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> GLProgramReflection.capture(mock.gl, 17, storage));
        assertTrue(failure.getMessage().contains("Incomplete active uniform"));
        assertEquals(1, failure.getSuppressed().length);
        assertSame(storage.releaseFailure, failure.getSuppressed()[0]);
        assertEquals(2, storage.released.size());
    }

    private static final class CountingStorage implements GLProgramReflection.StorageAllocator {
        final List<ByteBuffer> allocated = new ArrayList<>();
        final List<ByteBuffer> released = new ArrayList<>();
        final OutOfMemoryError allocationFailure = new OutOfMemoryError("injected allocation failure");
        final IllegalStateException releaseFailure = new IllegalStateException("injected release failure");
        boolean failSecondAllocation;
        boolean failFirstRelease;

        @Override
        public ByteBuffer allocate(int bytes) {
            if (failSecondAllocation && allocated.size() == 1) {
                throw allocationFailure;
            }
            ByteBuffer storage = BufferUtils.createByteBuffer(bytes);
            allocated.add(storage);
            return storage;
        }

        @Override
        public void release(ByteBuffer storage) {
            released.add(storage);
            BufferUtils.destroyDirectBuffer(storage);
            if (failFirstRelease && released.size() == 1) {
                throw releaseFailure;
            }
        }
    }

    @Test
    void preservesNativeTypesArraySpansNamesLocationsAndBlockMembership() {
        MockGL mock = new MockGL(
                new Row("m_Integer", GL.GL_INT, 1, 7, -1),
                new Row("m_Weights[0]", GL.GL_FLOAT, 3, 10, -1),
                new Row("m_Texture", 0x8B5E, 1, 20, -1), // GL_SAMPLER_2D
                new Row("m_Image", 0x904D, 1, 21, -1), // GL_IMAGE_2D
                new Row("Settings.tint", 0x8B52, 1, -1, 0), // GL_FLOAT_VEC4
                new Row("m_Unknown", 0x7ffffffe, 2, 30, -1),
                new Row("m_Counter", 0x92DB, 1, -1, -1)); // GL_UNSIGNED_INT_ATOMIC_COUNTER
        mock.uniformBlocks = 1;
        mock.storageBlocks = 2;
        GLProgramReflection result = GLProgramReflection.capture(mock.gl, 17);
        assertEquals(7, result.uniforms().size());
        assertEquals(1, result.uniformBlockCount());
        assertEquals(2, result.storageBlockCount());
        for (int index = 0; index < mock.rows.length; index++) {
            Row expected = mock.rows[index];
            GLProgramReflection.UniformInfo actual = result.uniforms().get(index);
            assertEquals(index, actual.index);
            assertEquals(expected.name, actual.name);
            assertEquals(expected.type, actual.type);
            assertEquals(expected.size, actual.arraySize);
            assertEquals(expected.location, actual.location);
            assertEquals(expected.block, actual.blockIndex);
            assertEquals(expected.block >= 0, actual.isBlockMember());
        }
        assertNotEquals(result.uniforms().get(0).type, result.uniforms().get(2).type);
        assertNotEquals(result.uniforms().get(0).type, result.uniforms().get(3).type);
        assertEquals(1, mock.blockQueries);
        assertEquals(7, mock.uniformQueries);
        assertEquals(7, mock.locationQueries);
    }

    @Test
    void metadataIsImmutableAndReadingItDoesNotQueryTheDriverAgain() {
        MockGL mock = new MockGL(new Row("m_Value", GL.GL_FLOAT, 1, 2, -1));
        GLProgramReflection result = GLProgramReflection.capture(mock.gl, 17);
        int calls = mock.calls;
        for (int repeat = 0; repeat < 100; repeat++) {
            assertEquals("m_Value", result.uniforms().get(0).name);
            assertEquals(0, result.uniformBlockCount());
            assertEquals(0, result.storageBlockCount());
        }
        assertEquals(calls, mock.calls);
        assertThrows(UnsupportedOperationException.class, () -> result.uniforms().clear());
    }

    @Test
    void sizeOneArraysAndStructureNamesAreNotCollapsedToScalars() {
        MockGL mock = new MockGL(
                new Row("m_Array[0]", GL.GL_FLOAT, 1, 1, -1),
                new Row("m_Lights[0].position", 0x8B51, 2, 4, -1));
        GLProgramReflection result = GLProgramReflection.capture(mock.gl, 17);
        assertEquals("m_Array[0]", result.uniforms().get(0).name);
        assertEquals(1, result.uniforms().get(0).arraySize);
        assertEquals("m_Lights[0].position", result.uniforms().get(1).name);
        assertEquals(2, result.uniforms().get(1).arraySize);
    }

    @Test
    void storageBlocksAreReportedEvenWithoutAnyOrdinaryUniforms() {
        MockGL mock = new MockGL();
        mock.storageBlocks = 3;
        GLProgramReflection result = GLProgramReflection.capture(mock.gl, 17);
        assertTrue(result.uniforms().isEmpty());
        assertEquals(3, result.storageBlockCount());
        assertEquals(0, mock.blockQueries);
        assertEquals(0, mock.uniformQueries);
    }

    @Test
    void missingNativeOutputsAreRejectedInsteadOfBecomingPlausibleDefaults() {
        for (String omitted : new String[]{"link", "count", "uniformBlocks", "storageBlocks",
            "blocks", "size", "type", "name"}) {
            MockGL mock = new MockGL(new Row("m_Value", GL.GL_FLOAT, 1, 2, -1));
            mock.omitted = omitted;
            assertThrows(IllegalStateException.class, () -> GLProgramReflection.capture(mock.gl, 17), omitted);
        }
    }

    @Test
    void inconsistentRowsAndDuplicateNamesAreRejected() {
        Row[] invalidRows = {
            new Row("", GL.GL_FLOAT, 1, 2, -1),
            new Row("m_Bad\0suffix", GL.GL_FLOAT, 1, 2, -1),
            new Row("m_Value", 0, 1, 2, -1),
            new Row("m_Value", GL.GL_FLOAT, 0, 2, -1),
            new Row("m_Value", GL.GL_FLOAT, -3, 2, -1),
            new Row("m_Value", GL.GL_FLOAT, 1, 2, -2),
            new Row("m_Value", GL.GL_FLOAT, 1, -1, 1),
            new Row("m_Value", GL.GL_FLOAT, 1, 2, 0),
            new Row("m_Value", GL.GL_FLOAT, 1, -2, -1)
        };
        for (Row row : invalidRows) {
            MockGL mock = new MockGL(row);
            mock.uniformBlocks = 1;
            assertThrows(IllegalStateException.class, () -> GLProgramReflection.capture(mock.gl, 17));
        }
        Row duplicate = new Row("m_Value", GL.GL_FLOAT, 1, 2, -1);
        MockGL mock = new MockGL(duplicate, duplicate);
        assertThrows(IllegalStateException.class, () -> GLProgramReflection.capture(mock.gl, 17));
    }

    @Test
    void failedLinkAndInvalidCountsCannotProduceAReflectionSnapshot() {
        MockGL mock = new MockGL();
        assertThrows(IllegalArgumentException.class, () -> GLProgramReflection.capture(mock.gl, 0));
        assertEquals(0, mock.calls);
        mock.linked = GL.GL_FALSE;
        assertThrows(IllegalStateException.class, () -> GLProgramReflection.capture(mock.gl, 17));
        assertEquals(1, mock.calls);
        mock.linked = GL.GL_TRUE;
        mock.countOverride = -1;
        assertThrows(IllegalStateException.class, () -> GLProgramReflection.capture(mock.gl, 17));
        mock.countOverride = Integer.MAX_VALUE;
        assertThrows(IllegalStateException.class, () -> GLProgramReflection.capture(mock.gl, 17));
        mock.countOverride = null;
        mock.storageBlocks = -2;
        assertThrows(IllegalStateException.class, () -> GLProgramReflection.capture(mock.gl, 17));
    }

    @Test
    void optionalMethodsRemainDefaultAndUnsupportedBindingsFailExplicitly() throws Throwable {
        for (String unsupported : new String[]{"glGetActiveUniform", "glGetActiveUniforms", "glGetProgramInterface"}) {
            MockGL mock = new MockGL(new Row("m_Value", GL.GL_FLOAT, 1, 2, -1));
            mock.unsupported = unsupported;
            assertThrows(UnsupportedOperationException.class,
                    () -> GLProgramReflection.capture(mock.gl, 17), unsupported);
        }
        assertTrue(GL.class.getMethod("glGetActiveUniform", int.class, int.class,
                IntBuffer.class, IntBuffer.class).isDefault());
        assertTrue(GL.class.getMethod("glGetActiveUniforms", int.class, IntBuffer.class,
                int.class, IntBuffer.class).isDefault());
        assertTrue(GL.class.getMethod("glGetProgramInterface", int.class, int.class,
                int.class, IntBuffer.class).isDefault());
    }

    private static final class Row {
        final String name;
        final int type;
        final int size;
        final int location;
        final int block;

        Row(String name, int type, int size, int location, int block) {
            this.name = name;
            this.type = type;
            this.size = size;
            this.location = location;
            this.block = block;
        }
    }

    private static final class MockGL implements InvocationHandler {
        final GL gl = (GL) Proxy.newProxyInstance(GL.class.getClassLoader(), new Class<?>[]{GL.class}, this);
        final Row[] rows;
        String omitted;
        String unsupported;
        int linked = GL.GL_TRUE;
        Integer countOverride;
        int uniformBlocks;
        int storageBlocks;
        int calls;
        int blockQueries;
        int uniformQueries;
        int locationQueries;

        MockGL(Row... rows) {
            this.rows = rows;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] arguments) throws Throwable {
            calls++;
            assertEquals(17, arguments[0]);
            if (method.getName().equals(unsupported)) {
                return MethodHandles.privateLookupIn(GL.class, MethodHandles.lookup())
                        .unreflectSpecial(method, GL.class).bindTo(proxy).invokeWithArguments(arguments);
            }
            switch (method.getName()) {
                case "glGetProgram":
                    int property = (Integer) arguments[1];
                    if (property == GL.GL_LINK_STATUS && !"link".equals(omitted)) {
                        write(arguments[2], linked);
                    } else if (property == GL.GL_ACTIVE_UNIFORMS && !"count".equals(omitted)) {
                        write(arguments[2], countOverride == null ? rows.length : countOverride);
                    } else if (property == GL.GL_ACTIVE_UNIFORM_BLOCKS && !"uniformBlocks".equals(omitted)) {
                        write(arguments[2], uniformBlocks);
                    }
                    return null;
                case "glGetProgramInterface":
                    assertEquals(GL4.GL_SHADER_STORAGE_BLOCK, arguments[1]);
                    assertEquals(GL.GL_ACTIVE_RESOURCES, arguments[2]);
                    if (!"storageBlocks".equals(omitted)) {
                        write(arguments[3], storageBlocks);
                    }
                    return null;
                case "glGetActiveUniforms":
                    blockQueries++;
                    assertEquals(GL.GL_UNIFORM_BLOCK_INDEX, arguments[2]);
                    IntBuffer indices = (IntBuffer) arguments[1];
                    IntBuffer values = (IntBuffer) arguments[3];
                    assertTrue(indices.isDirect());
                    assertTrue(values.isDirect());
                    assertEquals(rows.length, indices.remaining());
                    if (!"blocks".equals(omitted)) {
                        for (int index = 0; index < rows.length; index++) {
                            assertEquals(index, indices.get(index));
                            values.put(index, rows[index].block);
                        }
                    }
                    return null;
                case "glGetActiveUniform":
                    uniformQueries++;
                    Row row = rows[(Integer) arguments[1]];
                    if (!"size".equals(omitted)) {
                        write(arguments[2], row.size);
                    }
                    if (!"type".equals(omitted)) {
                        write(arguments[3], row.type);
                    }
                    return "name".equals(omitted) ? null : row.name;
                case "glGetUniformLocation":
                    locationQueries++;
                    for (Row candidate : rows) {
                        if (candidate.name.equals(arguments[1])) {
                            return candidate.location;
                        }
                    }
                    throw new AssertionError("Unknown reflected name " + arguments[1]);
                default:
                    throw new AssertionError("Unexpected native query " + method.getName());
            }
        }

        private void write(Object output, int value) {
            IntBuffer buffer = (IntBuffer) output;
            assertTrue(buffer.isDirect());
            assertFalse(buffer.isReadOnly());
            assertTrue(buffer.hasRemaining());
            buffer.put(buffer.position(), value);
        }
    }
}
