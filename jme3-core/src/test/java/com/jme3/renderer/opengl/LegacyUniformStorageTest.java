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

import com.jme3.shader.Shader;
import com.jme3.shader.Uniform;
import com.jme3.shader.VarType;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyUniformStorageTest {
    @Test
    void growthReleasesOriginalAllocationAndCloseDoesNotReleaseSource() {
        Shader source = shader(4);
        LegacyUniformSnapshot first = LegacyUniformSnapshot.capture(source);
        Allocator allocator = new Allocator();
        Uniform[] execution = first.createExecutionUniforms(allocator);
        source.getUniform("m_Data").setValue(VarType.FloatArray, new float[8]);
        LegacyUniformSnapshot larger = LegacyUniformSnapshot.capture(source);
        larger.restoreExecutionUniforms(execution);
        assertEquals(2, allocator.allocations.size());
        assertEquals(1, allocator.released.size());
        assertSame(allocator.allocations.get(0), allocator.released.get(0));
        first.restoreExecutionUniforms(execution);
        assertEquals(2, allocator.allocations.size());
        assertEquals(4, execution[0].getMultiData().remaining());
        LegacyUniformSnapshot.releaseExecutionUniforms(execution);
        LegacyUniformSnapshot.releaseExecutionUniforms(execution);
        assertEquals(2, allocator.released.size());
        assertNotNull(source.getUniform("m_Data").getMultiData());
        assertFalse(first.matchesExecutionLayout(execution));
        assertThrows(IllegalArgumentException.class, () -> first.restoreExecutionUniforms(execution));
    }

    @Test
    void creationFailureReleasesEarlierAllocations() {
        Shader source = shader(4);
        source.getUniform("m_Second").setValue(VarType.IntArray, new int[]{1, 2, 3});
        Allocator allocator = new Allocator();
        allocator.failAllocationAt = 2;
        assertThrows(OutOfMemoryError.class,
                () -> LegacyUniformSnapshot.capture(source).createExecutionUniforms(allocator));
        assertEquals(1, allocator.allocations.size());
        assertEquals(1, allocator.released.size());
        assertNotNull(source.getUniform("m_Second").getValue());
    }

    @Test
    void failedReleasePreservesOwnershipAndDoesNotRepeatOtherSuccessfulReleases() {
        Shader source = shader(4);
        source.getUniform("m_Second").setValue(VarType.IntArray, new int[]{1, 2, 3});
        Allocator allocator = new Allocator();
        Uniform[] execution = LegacyUniformSnapshot.capture(source).createExecutionUniforms(allocator);
        allocator.failFirstRelease = true;
        assertThrows(IllegalStateException.class, () -> LegacyUniformSnapshot.releaseExecutionUniforms(execution));
        assertEquals(1, allocator.released.size());
        LegacyUniformSnapshot.releaseExecutionUniforms(execution);
        assertEquals(2, allocator.released.size());
    }

    @Test
    void foreignUniformPreflightLeavesOwnedStorageIntact() {
        Allocator allocator = new Allocator();
        Uniform[] execution = LegacyUniformSnapshot.capture(shader(4)).createExecutionUniforms(allocator);
        assertThrows(IllegalArgumentException.class, () -> LegacyUniformSnapshot.releaseExecutionUniforms(
                new Uniform[]{execution[0], new Uniform()}));
        assertTrue(allocator.released.isEmpty());
        LegacyUniformSnapshot.releaseExecutionUniforms(execution);
    }

    private static Shader shader(int size) {
        Shader source = new Shader();
        source.getUniform("m_Data").setValue(VarType.FloatArray, new float[size]);
        return source;
    }

    private static final class Allocator implements LegacyUniformSnapshot.StorageAllocator {
        final List<ByteBuffer> allocations = new ArrayList<>();
        final List<ByteBuffer> released = new ArrayList<>();
        int failAllocationAt = -1;
        boolean failFirstRelease;

        @Override
        public ByteBuffer allocate(int bytes) {
            if (allocations.size() + 1 == failAllocationAt) {
                throw new OutOfMemoryError("Injected uniform allocation failure");
            }
            ByteBuffer allocation = BufferUtils.createByteBuffer(bytes);
            allocations.add(allocation);
            return allocation;
        }

        @Override
        public void release(ByteBuffer allocation) {
            for (ByteBuffer previous : released) {
                assertNotSame(previous, allocation, "Successful release cannot repeat");
            }
            if (failFirstRelease) {
                failFirstRelease = false;
                throw new IllegalStateException("Injected pre-release failure");
            }
            BufferUtils.destroyDirectBuffer(allocation);
            released.add(allocation);
        }
    }
}
