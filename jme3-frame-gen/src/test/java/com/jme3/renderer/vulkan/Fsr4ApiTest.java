/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.VulkanNativeCompute.Image;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.*;

/** Win64 descriptor checks without a native loader or a GPU. */
class Fsr4ApiTest {
    @Test
    void providerSelectionRequiresAnActualFourSeriesVersion() {
        assertTrue(Fsr4Api.mlVersion("FSR 4.1.2 *") > Fsr4Api.mlVersion("4.0.9"));
        assertTrue(Fsr4Api.mlVersion("4.10.0") > Fsr4Api.mlVersion("FSR 4.9.1"));
        assertTrue(Fsr4Api.mlVersion("4.0.0") >= 0);
        assertEquals(-1, Fsr4Api.mlVersion("FSR 3.1.6"));
        assertEquals(-1, Fsr4Api.mlVersion("3.1.4.1"));
        assertEquals(-1, Fsr4Api.mlVersion("14.1.2"));
        assertEquals(-1, Fsr4Api.mlVersion("3.1.6 (SDK 4.1.2)"));
        assertEquals(-1, Fsr4Api.mlVersion(null));
    }

    @Test
    void resourceLayoutMatchesFidelityFxWin64() {
        ByteBuffer desc = ByteBuffer.allocate(432).order(ByteOrder.LITTLE_ENDIAN);
        int usage = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        Image rgba = new Image(0x1122334455667788L, 11, VK_FORMAT_R16G16B16A16_SFLOAT, usage, 160, 90);
        Fsr4Api.resource(desc, 312, rgba, true);
        assertEquals(rgba.image, desc.getLong(312));
        assertEquals(2, desc.getInt(320)); // Texture2D
        assertEquals(4, desc.getInt(324)); // RGBA16F
        assertEquals(160, desc.getInt(328));
        assertEquals(90, desc.getInt(332));
        assertEquals(1, desc.getInt(336)); // one layer
        assertEquals(1, desc.getInt(340)); // one mip
        assertEquals(0, desc.getInt(344)); // flags
        assertEquals(2, desc.getInt(348)); // UAV
        assertEquals(2, desc.getInt(352)); // unordered access
        assertEquals(0, desc.getLong(356)); // padding and next field
        Fsr4Api.resource(desc, 24, rgba, false);
        assertEquals(2, desc.getInt(60)); // storage-capable input
        assertEquals(4, desc.getInt(64)); // compute read
    }

    @Test
    void depthEncodingUsesTheRealImageFormatAndDepthUsage() {
        ByteBuffer desc = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN);
        int[] formats = {VK_FORMAT_X8_D24_UNORM_PACK32, VK_FORMAT_D32_SFLOAT, VK_FORMAT_D16_UNORM};
        int[] expected = {8, 28, 23};
        for (int i = 0; i < formats.length; i++) {
            Image depth = new Image(1, 2, formats[i], VK_IMAGE_USAGE_SAMPLED_BIT, 80, 45);
            Fsr4Api.resource(desc, 0, depth, false);
            assertEquals(expected[i], desc.getInt(12));
            assertEquals(4, desc.getInt(36));
            assertEquals(4, desc.getInt(40));
        }
        Image packed = new Image(1, 2, VK_FORMAT_D24_UNORM_S8_UINT, VK_IMAGE_USAGE_SAMPLED_BIT, 80, 45);
        assertThrows(IllegalArgumentException.class, () -> Fsr4Api.resource(desc, 0, packed, false));
    }
}
