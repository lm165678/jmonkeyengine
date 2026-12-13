/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.nio.ByteBuffer;
import org.junit.Test;
import org.lwjgl.system.MemoryUtil;
import static org.junit.Assert.assertEquals;

public class VulkanIndexDataTest {
    @Test
    public void unsignedRangeAndSourceBoundsSurviveConversion() {
        ByteBuffer source = ByteBuffer.wrap(new byte[]{0, 127, (byte) 128, (byte) 255, 42});
        source.limit(4);
        source.position(2);
        ByteBuffer expanded = VulkanIndexData.expandUnsignedBytes(source);
        try {
            assertEquals(8, expanded.remaining());
            assertEquals(0, Short.toUnsignedInt(expanded.getShort()));
            assertEquals(127, Short.toUnsignedInt(expanded.getShort()));
            assertEquals(128, Short.toUnsignedInt(expanded.getShort()));
            assertEquals(255, Short.toUnsignedInt(expanded.getShort()));
            assertEquals(2, source.position());
            assertEquals(4, source.limit());
        } finally {
            MemoryUtil.memFree(expanded);
        }
    }
}
