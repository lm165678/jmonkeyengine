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

import com.jme3.renderer.rgi.RGIShaderBindings.BufferBinding;
import com.jme3.renderer.rgi.RGIShaderBindings.Descriptor;
import com.jme3.renderer.rgi.RGIShaderBindings.Value;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RGIShaderBufferBindingTest {
    private final RGIShaderProgram program = new RGIShaderProgram() { };
    private final RGIBuffer buffer = new RGIBuffer() { };

    @Test
    void descriptorsCopyRangeArraysAndKeepImmutableBufferIdentity() {
        BufferBinding original = uniform("Frame", 2, 256, 64);
        BufferBinding[] source = {original};
        Descriptor descriptor = new Descriptor(program, new Value[0], source);
        source[0] = uniform("Changed", 7, 0, 16);
        assertSame(original, descriptor.RGIBufferBindings()[0]);
        descriptor.RGIBufferBindings()[0] = null;
        BufferBinding captured = descriptor.RGIBufferBindings()[0];
        assertSame(buffer, captured.buffer);
        assertEquals("Frame", captured.blockName);
        assertEquals(2, captured.bindingPoint);
        assertEquals(256, captured.byteOffset);
        assertEquals(64, captured.byteSize);
    }

    @Test
    void oldConstructorRemainsUnambiguousAndHasNoBufferRanges() {
        assertEquals(0, new Descriptor(program).RGIBufferBindings().length);
        assertThrows(IllegalArgumentException.class, () -> new Descriptor(program, (Value[]) null));
        assertThrows(IllegalArgumentException.class,
                () -> new Descriptor(program, new Value[0], null));
    }

    @Test
    void malformedNamesHandlesOffsetsAndSizesFailBeforeDeviceCreation() {
        assertThrows(IllegalArgumentException.class,
                () -> new BufferBinding(null, "Frame", 0, buffer, 0, 16));
        for (String name : new String[]{null, "", "  ", "Frame\0Alias"}) {
            assertThrows(IllegalArgumentException.class, () -> uniform(name, 0, 0, 16));
        }
        assertThrows(IllegalArgumentException.class, () -> uniform("Frame", -1, 0, 16));
        assertThrows(IllegalArgumentException.class, () -> uniform("Frame", 0, -1, 16));
        assertThrows(IllegalArgumentException.class, () -> uniform("Frame", 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> uniform("Frame", 0, 0, -1));
        assertThrows(IllegalArgumentException.class, () -> uniform("Frame", 0, Long.MAX_VALUE, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new BufferBinding(BufferBinding.Kind.UNIFORM, "Frame", 0, null, 0, 16));
        assertEquals(Long.MAX_VALUE, uniform("Frame", 0, 0, Long.MAX_VALUE).byteSize);
    }

    @Test
    void duplicateNamesAndBindingPointsAreRejectedWithinEachKind() {
        BufferBinding frame = uniform("Frame", 0, 0, 16);
        assertThrows(IllegalArgumentException.class, () -> descriptor(frame, uniform("Frame", 1, 16, 16)));
        assertThrows(IllegalArgumentException.class, () -> descriptor(frame, uniform("Other", 0, 16, 16)));
        assertThrows(IllegalArgumentException.class, () -> descriptor(frame, null));
        BufferBinding storage = new BufferBinding(BufferBinding.Kind.STORAGE, "Frame", 0, buffer, 0, 16);
        assertEquals(2, descriptor(frame, storage).RGIBufferBindings().length);
    }

    private BufferBinding uniform(String name, int point, long offset, long size) {
        return new BufferBinding(BufferBinding.Kind.UNIFORM, name, point, buffer, offset, size);
    }

    private Descriptor descriptor(BufferBinding... bindings) {
        return new Descriptor(program, new Value[0], bindings);
    }
}
