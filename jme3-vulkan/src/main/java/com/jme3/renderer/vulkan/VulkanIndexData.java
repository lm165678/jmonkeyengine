/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.lwjgl.system.MemoryUtil;

/** Portable upload conversion for devices without optional 8-bit index support. */
final class VulkanIndexData {
    private VulkanIndexData() {
    }

    /** Caller owns the native result; the source position and limit are unchanged. */
    static ByteBuffer expandUnsignedBytes(ByteBuffer source) {
        ByteBuffer result = MemoryUtil.memAlloc(Math.multiplyExact(source.limit(), 2))
                .order(ByteOrder.nativeOrder());
        for (int i = 0; i < source.limit(); i++) {
            result.putShort((short) Byte.toUnsignedInt(source.get(i)));
        }
        result.flip();
        return result;
    }
}
