/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.lwjgl.vulkan.VK10.*;

public class VulkanDepthReadbackTest {
    @Test
    public void packedDepthIgnoresUnusedByteAndPreservesBounds() {
        ByteBuffer source = ByteBuffer.allocate(12).order(ByteOrder.nativeOrder());
        source.putInt(0, 0x7f000000);
        source.putInt(4, 0x7fffffff);
        source.putInt(8, 0x00800000);
        ByteBuffer output = ByteBuffer.allocate(20).order(ByteOrder.nativeOrder());
        output.putInt(0, 73);
        output.putInt(16, 91);
        output.position(4);
        VulkanDepthReadback.copyFloats(source, VK_FORMAT_X8_D24_UNORM_PACK32, output, 3);
        assertEquals(0f, output.getFloat(4), 0f);
        assertEquals(1f, output.getFloat(8), 0f);
        assertEquals(0.5f, output.getFloat(12), 0.000001f);
        assertEquals(73, output.getInt(0));
        assertEquals(91, output.getInt(16));
        assertEquals(4, output.position());
        assertEquals(0, source.position());
    }

    @Test
    public void sixteenBitAndFloatDepthAreDecoded() {
        ByteBuffer source = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder());
        ByteBuffer output = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder());
        source.putShort(0, (short) 0);
        source.putShort(2, (short) 65535);
        VulkanDepthReadback.copyFloats(source, VK_FORMAT_D16_UNORM, output, 2);
        assertEquals(0f, output.getFloat(0), 0f);
        assertEquals(1f, output.getFloat(4), 0f);
        source.putFloat(0, 0.125f);
        source.putFloat(4, 0.75f);
        VulkanDepthReadback.copyFloats(source, VK_FORMAT_D32_SFLOAT, output, 2);
        assertEquals(0.125f, output.getFloat(0), 0f);
        assertEquals(0.75f, output.getFloat(4), 0f);
        assertEquals(2, VulkanDepthReadback.bytesPerPixel(VK_FORMAT_D16_UNORM));
        assertEquals(4, VulkanDepthReadback.bytesPerPixel(VK_FORMAT_D24_UNORM_S8_UINT));
        assertThrows(UnsupportedOperationException.class, () -> VulkanDepthReadback.bytesPerPixel(VK_FORMAT_R8_UNORM));
    }
}
