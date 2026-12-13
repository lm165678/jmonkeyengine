/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.rgi.RGIVertexLayout;
import com.jme3.scene.VertexBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanVertexLayoutTest {
    private static RGIVertexLayout.Attribute attribute(int location, int binding, VertexBuffer.Type semantic,
            int components, int stride, int offset, int span) {
        return new RGIVertexLayout.Attribute(location, binding, semantic, VertexBuffer.Format.Float,
                components, stride, offset, span, false);
    }

    @Test
    void absentLegacyInputsShareOneZeroStrideStreamWithoutChangingTheMeshLayout() {
        RGIVertexLayout.Attribute[] mesh = {
            attribute(0, 0, VertexBuffer.Type.Position, 3, 0, 0, 0),
            attribute(2, 2, VertexBuffer.Type.InstanceData, 16, 0, 0, 1)
        };
        Map<Integer, Integer> inputs = new LinkedHashMap<>();
        for (int i = 0; i < 6; i++) {
            inputs.put(i, VulkanVertexLayout.defaultFormat("vec4"));
        }
        inputs.put(6, VulkanVertexLayout.defaultFormat("uvec2"));
        VulkanVertexLayout layout = new VulkanVertexLayout(mesh, inputs);
        assertEquals(2, layout.defaultStream);
        assertEquals(3, layout.streams.size());
        assertEquals(7, layout.nativeAttributes.size());
        assertEquals(2, layout.attributes.length);
        assertEquals(1, layout.streams.get(layout.defaultStream).binding);
        assertEquals(0, layout.streams.get(layout.defaultStream).stride);
        assertEquals(1, layout.nativeAttributes.get(5).location);
        assertEquals(1, layout.nativeAttributes.get(5).binding);
        assertEquals(1, layout.nativeAttributes.get(6).binding);
        assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_R32_SFLOAT, layout.nativeAttributes.get(5).format);
        assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_R32_UINT, layout.nativeAttributes.get(6).format);
        inputs.remove(1);
        inputs.remove(6);
        assertEquals(-1, new VulkanVertexLayout(mesh, inputs).defaultStream);
        assertEquals(-1, new VulkanVertexLayout(mesh).defaultStream);
    }

    @Test
    void matrixColumnsShareOneStreamAndReserveAllLocations() {
        RGIVertexLayout.Attribute matrix = attribute(2, 1, VertexBuffer.Type.InstanceData, 16, 0, 0, 1);
        VulkanVertexLayout layout = new VulkanVertexLayout(new RGIVertexLayout.Attribute[]{matrix});
        assertEquals(64, layout.streams.get(0).stride);
        assertEquals(4, layout.nativeAttributes.size());
        assertEquals(5, layout.nativeAttributes.get(3).location);
        assertEquals(48, layout.nativeAttributes.get(3).offset);
        assertThrows(IllegalArgumentException.class, () -> new VulkanVertexLayout(new RGIVertexLayout.Attribute[]{matrix,
            attribute(4, 2, VertexBuffer.Type.Position, 3, 0, 0, 0)}));
        assertThrows(IllegalArgumentException.class, () -> new VulkanVertexLayout(new RGIVertexLayout.Attribute[]{
            attribute(0, 0, VertexBuffer.Type.InstanceData, 9, 0, 0, 1)}));
    }

    @Test
    void zeroStrideUsesElementSizeAndKeepsSparseInstanceBinding() {
        VulkanVertexLayout layout = new VulkanVertexLayout(new RGIVertexLayout.Attribute[]{
            attribute(0, 3, VertexBuffer.Type.Position, 3, 0, 0, 0),
            attribute(1, 7, VertexBuffer.Type.TexCoord, 2, 0, 0, 1)});
        assertEquals(12, layout.streams.get(0).stride);
        assertEquals(8, layout.streams.get(1).stride);
        assertEquals(7, layout.streams.get(1).binding);
        assertTrue(layout.streams.get(1).instance);
    }

    @Test
    void oneStreamCannotMixStridesOrInstanceRates() {
        RGIVertexLayout.Attribute position = attribute(0, 3, VertexBuffer.Type.Position, 2, 16, 0, 0);
        assertThrows(IllegalArgumentException.class, () -> new VulkanVertexLayout(new RGIVertexLayout.Attribute[]{position,
            attribute(1, 3, VertexBuffer.Type.TexCoord, 2, 12, 0, 0)}));
        assertThrows(IllegalArgumentException.class, () -> new VulkanVertexLayout(new RGIVertexLayout.Attribute[]{position,
            attribute(1, 3, VertexBuffer.Type.TexCoord, 2, 16, 8, 1)}));
    }

    @Test
    void rejectsDuplicateSemanticsAndLocations() {
        RGIVertexLayout.Attribute position = attribute(0, 0, VertexBuffer.Type.Position, 2, 8, 0, 0);
        assertThrows(IllegalArgumentException.class, () -> new VulkanVertexLayout(new RGIVertexLayout.Attribute[]{position,
            attribute(1, 1, VertexBuffer.Type.Position, 2, 8, 0, 0)}));
        assertThrows(IllegalArgumentException.class, () -> new VulkanVertexLayout(new RGIVertexLayout.Attribute[]{position,
            attribute(0, 1, VertexBuffer.Type.Color, 2, 8, 0, 0)}));
    }

    @Test
    void rejectsOutOfStrideAndUnsupportedIntegerToFloatConversion() {
        assertThrows(IllegalArgumentException.class, () -> new VulkanVertexLayout(new RGIVertexLayout.Attribute[]{
            attribute(0, 0, VertexBuffer.Type.Position, 3, 8, 0, 0)}));
        assertThrows(UnsupportedOperationException.class, () -> new VulkanVertexLayout(new RGIVertexLayout.Attribute[]{
            new RGIVertexLayout.Attribute(0, 0, VertexBuffer.Type.Position, VertexBuffer.Format.UnsignedInt, 2, 0, 0, 0, false)}));
        assertThrows(UnsupportedOperationException.class, () -> new VulkanVertexLayout(new RGIVertexLayout.Attribute[]{
            attribute(0, 0, VertexBuffer.Type.Position, 2, 8, 0, 2)}));
    }
}
