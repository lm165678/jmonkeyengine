/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import static org.lwjgl.vulkan.VK10.*;

/** Normalized depth-aspect transfer data to the legacy native float output. */
final class VulkanDepthReadback {
    private VulkanDepthReadback() {
    }

    static int bytesPerPixel(int format) {
        switch (format) {
            case VK_FORMAT_D16_UNORM:
                return 2;
            case VK_FORMAT_X8_D24_UNORM_PACK32:
            case VK_FORMAT_D24_UNORM_S8_UINT:
            case VK_FORMAT_D32_SFLOAT:
                return 4;
            default:
                throw new UnsupportedOperationException("Unsupported native depth readback format " + format);
        }
    }

    static void copyFloats(ByteBuffer source, int format, ByteBuffer destination, int pixels) {
        ByteBuffer input = source.duplicate().order(ByteOrder.nativeOrder());
        ByteBuffer output = destination.duplicate().order(ByteOrder.nativeOrder());
        for (int i = 0; i < pixels; i++) {
            float depth;
            if (format == VK_FORMAT_D16_UNORM) {
                depth = Short.toUnsignedInt(input.getShort()) / 65535f;
            } else if (format == VK_FORMAT_D32_SFLOAT) {
                depth = input.getFloat();
            } else {
                depth = (input.getInt() & 0x00ffffff) / 16777215f;
            }
            output.putFloat(depth);
        }
    }
}
