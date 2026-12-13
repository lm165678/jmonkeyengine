/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanBufferContentsTest {
    @Test
    void comparesBytesWithoutConsumingSourceOrDependingOnByteOrder() {
        VulkanBufferContents mirror = new VulkanBufferContents(32);
        ByteBuffer data = ByteBuffer.allocateDirect(24).order(ByteOrder.LITTLE_ENDIAN);
        data.putLong(8, 0x0102030405060708L).position(8).limit(16);
        mirror.remember(4, data);
        assertTrue(mirror.matches(4, data.order(ByteOrder.BIG_ENDIAN)));
        assertEquals(8, data.position());
        assertEquals(16, data.limit());
        data.put(10, (byte) 99);
        assertFalse(mirror.matches(4, data));
    }

    @Test
    void partialWritesEstablishOnlyTheWrittenRangeAfterGpuInvalidation() {
        VulkanBufferContents mirror = new VulkanBufferContents(32);
        ByteBuffer full = ByteBuffer.allocateDirect(32);
        mirror.remember(0, full);
        mirror.invalidate();
        assertFalse(mirror.matches(0, full));
        ByteBuffer patch = ByteBuffer.allocateDirect(8);
        mirror.remember(12, patch);
        assertTrue(mirror.matches(12, patch));
        assertFalse(mirror.matches(0, full));
        assertFalse(mirror.matches(11, patch));
        assertFalse(mirror.matches(13, patch));
    }

    @Test
    void detectsChangesInASubrangeAndDoesNotMutateSavedBytes() {
        VulkanBufferContents mirror = new VulkanBufferContents(64);
        ByteBuffer data = ByteBuffer.allocateDirect(32);
        data.putInt(8, 42);
        mirror.remember(100, data);
        ByteBuffer part = data.duplicate().position(8).limit(12);
        assertTrue(mirror.matches(108, part));
        assertTrue(mirror.matches(100, data));
        data.putInt(8, 43);
        assertFalse(mirror.matches(108, part));
        assertFalse(mirror.matches(Long.MAX_VALUE, part));
        assertFalse(mirror.matches(99, part));
    }
}
