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

import com.jme3.texture.Image;
import com.jme3.texture.image.ColorSpace;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanTextureDataTest {
    @Test
    void populatedDepth32FUsesDepthStorageAndPreservesInputBytes() {
        ByteBuffer pixels = ByteBuffer.allocateDirect(8).order(java.nio.ByteOrder.nativeOrder());
        pixels.putFloat(0, .25f);
        pixels.putFloat(4, .75f);
        Image image = new Image(Image.Format.Depth32F, 2, 1, pixels, ColorSpace.Linear);
        try (VulkanTextureData data = new VulkanTextureData(image, false)) {
            assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT, data.nativeFormat(false));
            assertEquals(data.format, data.nativeFormat(true));
            assertEquals(4, data.texelBytes);
            assertEquals(pixels, data.bytes);
            assertFalse(data.generate);
        }
        assertEquals(0, pixels.position());
        assertThrows(UnsupportedOperationException.class, () -> new VulkanTextureData(image, true));
    }

    @Test
    void ddsCubeDepthMetadataDoesNotTurnFacesIntoVolumeSlices() {
        for (Image.Format format : new Image.Format[]{Image.Format.RGBA8, Image.Format.DXT5}) {
            int faceBytes = format == Image.Format.RGBA8 ? 64 : 16;
            java.util.ArrayList<ByteBuffer> faces = new java.util.ArrayList<>();
            for (int face = 0; face < 6; face++) {
                ByteBuffer pixels = ByteBuffer.allocateDirect(faceBytes);
                pixels.put(0, (byte) (face + 1));
                faces.add(pixels);
            }
            Image image = new Image(format, 4, 4, 6, faces, ColorSpace.Linear);
            for (int face = 0; face < 6; face++) {
                try (VulkanTextureData upload = new VulkanTextureData(image, false, face, 6)) {
                    assertEquals(1, upload.depth);
                    assertFalse(upload.volume);
                    assertEquals(face + 1, upload.bytes.get(0));
                    assertEquals(faceBytes, upload.bytes.remaining());
                }
            }
            assertThrows(IllegalArgumentException.class, () -> new VulkanTextureData(image, false, true));
            image.setDepth(5);
            assertThrows(IllegalArgumentException.class, () -> new VulkanTextureData(image, false, 0, 6));
        }
    }

    @Test
    void compressedMipsUseWholeBlocksWithoutMutatingSource() {
        for (Image.Format format : new Image.Format[]{Image.Format.DXT1, Image.Format.DXT1A, Image.Format.DXT3,
            Image.Format.DXT5, Image.Format.RGTC1, Image.Format.SIGNED_RGTC1, Image.Format.RGTC2,
            Image.Format.SIGNED_RGTC2, Image.Format.BC6H_SF16, Image.Format.BC6H_UF16,
            Image.Format.BC7_UNORM, Image.Format.BC7_UNORM_SRGB}) {
            int blockBytes = format.getBitsPerPixel() * 2;
            ByteBuffer source = ByteBuffer.allocate(4 * blockBytes);
            for (int i = 0; i < source.capacity(); i++) {
                source.put(i, (byte) i);
            }
            source.position(3);
            Image image = new Image(format, 7, 3, source, ColorSpace.Linear);
            image.setMipMapSizes(new int[]{2 * blockBytes, blockBytes, blockBytes});
            try (VulkanTextureData upload = new VulkanTextureData(image, true)) {
                assertArrayEquals(new int[]{0, 2 * blockBytes, 3 * blockBytes}, upload.offsets);
                assertEquals(3, upload.levels);
                assertFalse(upload.generate);
                for (int i = 0; i < source.capacity(); i++) {
                    assertEquals(source.get(i), upload.bytes.get(i));
                }
                assertEquals(3, source.position());
            }
            image.setMipMapSizes(new int[]{2 * blockBytes, blockBytes + 1});
            assertThrows(IllegalArgumentException.class, () -> new VulkanTextureData(image, true));
        }
    }

    @Test
    void bc7UsesTheExplicitFormatEvenWithSrgbImageMetadata() {
        for (Image.Format format : new Image.Format[]{Image.Format.BC7_UNORM, Image.Format.BC7_UNORM_SRGB}) {
            Image image = new Image(format, 4, 4, ByteBuffer.allocateDirect(16), ColorSpace.sRGB);
            int expected = format == Image.Format.BC7_UNORM
                    ? org.lwjgl.vulkan.VK10.VK_FORMAT_BC7_UNORM_BLOCK
                    : org.lwjgl.vulkan.VK10.VK_FORMAT_BC7_SRGB_BLOCK;
            try (VulkanTextureData upload = new VulkanTextureData(image, false)) {
                assertEquals(expected, upload.nativeFormat(false));
                assertEquals(expected, upload.nativeFormat(true));
            }
        }
    }

    @Test
    void compressedMipsRejectMissingChainAndShortData() {
        ByteBuffer source = ByteBuffer.allocateDirect(16);
        Image image = new Image(Image.Format.DXT5, 4, 4, source, ColorSpace.sRGB);
        assertThrows(UnsupportedOperationException.class, () -> new VulkanTextureData(image, true));
        try (VulkanTextureData upload = new VulkanTextureData(image, false)) {
            assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_BC3_SRGB_BLOCK, upload.nativeFormat(true));
            assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_BC3_UNORM_BLOCK, upload.nativeFormat(false));
        }
        source.limit(15);
        assertThrows(IllegalArgumentException.class, () -> new VulkanTextureData(image, false));
    }

    @Test
    void volumeMipCountIncludesDepthAndChecksCompleteSlices() {
        ByteBuffer source = ByteBuffer.allocateDirect(2 * 1 * 4 * 4);
        Image image = new Image(Image.Format.RGBA8, 2, 1, 4,
                new java.util.ArrayList<>(java.util.Collections.singletonList(source)), ColorSpace.Linear);
        try (VulkanTextureData upload = new VulkanTextureData(image, true, true)) {
            assertEquals(4, upload.depth);
            assertEquals(3, upload.levels);
            assertTrue(upload.generate);
            assertTrue(upload.volume);
        }
        assertThrows(IllegalArgumentException.class, () -> new VulkanTextureData(image, true));
        source.limit(source.limit() - 1);
        assertThrows(IllegalArgumentException.class, () -> new VulkanTextureData(image, false, true));
    }

    @Test
    void padsOddHalfFloatMipsWithoutLosingTheirSourceBytes() {
        ByteBuffer source = ByteBuffer.allocate(8).order(java.nio.ByteOrder.nativeOrder());
        source.asShortBuffer().put(new short[]{0x3800, 0x3c00, 0x4000, 0x3400});
        Image image = new Image(Image.Format.R16F, 3, 1, source, ColorSpace.Linear);
        image.setMipMapSizes(new int[]{6, 2});
        try (VulkanTextureData upload = new VulkanTextureData(image, true)) {
            assertArrayEquals(new int[]{0, 8}, upload.offsets);
            assertEquals(12, upload.bytes.remaining());
            assertEquals(0x4000, upload.bytes.getShort(4));
            assertEquals(0x3400, upload.bytes.getShort(8));
            assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_R16_SFLOAT, upload.nativeFormat(true));
            assertEquals(0, source.position());
        }
    }

    @Test
    void expandsRgbFloatAlphaWithoutQuantizingHdrValues() {
        ByteBuffer source = ByteBuffer.allocate(12).order(java.nio.ByteOrder.nativeOrder());
        source.asFloatBuffer().put(new float[]{-2, 4, .125f});
        Image image = new Image(Image.Format.RGB32F, 1, 1, source, ColorSpace.Linear);
        try (VulkanTextureData upload = new VulkanTextureData(image, false)) {
            assertEquals(16, upload.bytes.remaining());
            assertEquals(-2, upload.bytes.getFloat(0));
            assertEquals(4, upload.bytes.getFloat(4));
            assertEquals(.125f, upload.bytes.getFloat(8));
            assertEquals(1, upload.bytes.getFloat(12));
            assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_SFLOAT, upload.nativeFormat(false));
        }
    }

    @Test
    void convertsSuppliedOddMipChainWithoutChangingSourceState() {
        // A 3x2 base level plus a 1x1 mip, with BGR storage and nonzero position.
        ByteBuffer source = ByteBuffer.allocate(21);
        for (int i = 0; i < 7; i++) {
            source.put((byte) (30 + i)).put((byte) (20 + i)).put((byte) (10 + i));
        }
        source.flip();
        source.position(3);
        Image image = new Image(Image.Format.BGR8, 3, 2, source, ColorSpace.Linear);
        image.setMipMapSizes(new int[]{18, 3});
        long revision = image.getContentRevision();
        try (VulkanTextureData upload = new VulkanTextureData(image, true)) {
            assertEquals(2, upload.levels);
            assertFalse(upload.generate);
            assertArrayEquals(new int[]{0, 24}, upload.offsets);
            assertEquals(28, upload.bytes.remaining());
            assertEquals(16, upload.bytes.get(24));
            assertEquals(26, upload.bytes.get(25));
            assertEquals(36, upload.bytes.get(26));
            assertEquals(255, Byte.toUnsignedInt(upload.bytes.get(27)));
            assertEquals(3, source.position());
            assertEquals(revision, image.getContentRevision());
        }
    }

    @Test
    void plansCompleteRectangularMipChainAndBorrowsDirectRgba() {
        ByteBuffer source = ByteBuffer.allocateDirect(8 * 2 * 4);
        Image image = new Image(Image.Format.RGBA8, 8, 2, source, ColorSpace.sRGB);
        try (VulkanTextureData upload = new VulkanTextureData(image, true)) {
            assertEquals(4, upload.levels);
            assertEquals(1, upload.uploadedLevels);
            assertTrue(upload.generate);
            source.put(0, (byte) 42);
            assertEquals(42, upload.bytes.get(0));
        }
        try (VulkanTextureData upload = new VulkanTextureData(image, false)) {
            assertEquals(1, upload.levels);
            assertFalse(upload.generate);
        }
    }

    @Test
    void rejectsTruncatedAndMalformedMipChainsBeforeAllocating() {
        Image image = new Image(Image.Format.RGBA8, 4, 4, ByteBuffer.allocate(64), ColorSpace.Linear);
        image.setMipMapSizes(new int[]{64, 16});
        assertThrows(IllegalArgumentException.class, () -> new VulkanTextureData(image, true));
        image.setMipMapSizes(new int[]{63, 16});
        assertThrows(IllegalArgumentException.class, () -> new VulkanTextureData(image, true));
        image.setMipMapSizes(new int[]{64, 16, 4, 4});
        assertThrows(IllegalArgumentException.class, () -> new VulkanTextureData(image, true));
    }
    @Test
    void expandsLuminanceAndAlphaAcrossSuppliedMips() {
        ByteBuffer source = ByteBuffer.allocate(6);
        source.put(new byte[]{17, 31, 67, 101, (byte) 211, (byte) 239});
        source.position(2);
        Image image = new Image(Image.Format.Luminance8Alpha8, 2, 1, source, ColorSpace.Linear);
        image.setMipMapSizes(new int[]{4, 2});
        try (VulkanTextureData upload = new VulkanTextureData(image, true)) {
            assertArrayEquals(new int[]{0, 8}, upload.offsets);
            assertEquals(12, upload.bytes.remaining());
            assertEquals(17, upload.bytes.get(0));
            assertEquals(17, upload.bytes.get(1));
            assertEquals(17, upload.bytes.get(2));
            assertEquals(31, upload.bytes.get(3));
            assertEquals(211, Byte.toUnsignedInt(upload.bytes.get(8)));
            assertEquals(239, Byte.toUnsignedInt(upload.bytes.get(11)));
            assertEquals(2, source.position());
        }
    }

    @Test
    void expandsHalfLuminanceWithoutClampingHdr() {
        ByteBuffer source = ByteBuffer.allocate(2).order(java.nio.ByteOrder.nativeOrder());
        source.putShort(0, (short) 0x4400);
        Image image = new Image(Image.Format.Luminance16F, 1, 1, source, ColorSpace.Linear);
        try (VulkanTextureData upload = new VulkanTextureData(image, false)) {
            assertEquals(8, upload.bytes.remaining());
            assertEquals(0x4400, upload.bytes.getShort(0));
            assertEquals(0x4400, upload.bytes.getShort(2));
            assertEquals(0x4400, upload.bytes.getShort(4));
            assertEquals(0x3c00, upload.bytes.getShort(6));
        }
    }

    @Test
    void packsHdrHalfInputAtUploadAndPreservesSuppliedMips() {
        ByteBuffer source = ByteBuffer.allocate(18).order(java.nio.ByteOrder.nativeOrder());
        for (int i = 0; i < 3; i++) {
            source.putShort((short) 0x3c00).putShort((short) 0x4000).putShort((short) 0x4400);
        }
        source.position(6);
        Image image = new Image(Image.Format.RGB16F_to_RGB9E5, 2, 1, source, ColorSpace.Linear);
        image.setMipMapSizes(new int[]{12, 6});
        try (VulkanTextureData upload = new VulkanTextureData(image, true)) {
            assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_E5B9G9R9_UFLOAT_PACK32, upload.format);
            assertArrayEquals(new int[]{0, 8}, upload.offsets);
            assertEquals(12, upload.bytes.remaining());
            assertEquals(64 | (128 << 9) | (256 << 18) | (18 << 27), upload.bytes.getInt(8));
            assertEquals(6, source.position());
        }
        image.setFormat(Image.Format.RGB16F_to_RGB111110F);
        try (VulkanTextureData upload = new VulkanTextureData(image, true)) {
            assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_B10G11R11_UFLOAT_PACK32, upload.format);
            assertEquals((15 << 6) | ((16 << 6) << 11) | ((17 << 5) << 22), upload.bytes.getInt(0));
        }
    }

    @Test
    void packedSharedExponentClampsNegativeAndExcessiveHalfValues() {
        ByteBuffer source = ByteBuffer.allocate(6).order(java.nio.ByteOrder.nativeOrder());
        source.putShort((short) 0xbc00).putShort((short) 0x7bff).putShort((short) 0x7c00);
        Image image = new Image(Image.Format.RGB16F_to_RGB9E5, 1, 1, source, ColorSpace.Linear);
        try (VulkanTextureData upload = new VulkanTextureData(image, false)) {
            assertEquals((511 << 9) | (511 << 18) | (31 << 27), upload.bytes.getInt(0));
        }
    }

    @Test
    void expandsPackedUnormWithoutLosingAlphaOrSourcePosition() {
        ByteBuffer source = ByteBuffer.allocate(4).order(java.nio.ByteOrder.nativeOrder());
        source.putShort(0, (short) 0xfc01);
        source.putShort(2, (short) 0x003e);
        source.position(2);
        Image image = new Image(Image.Format.RGB5A1, 2, 1, source, ColorSpace.sRGB);
        try (VulkanTextureData upload = new VulkanTextureData(image, false)) {
            assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_SRGB, upload.nativeFormat(true));
            assertEquals(8, upload.bytes.remaining());
            assertEquals(255, Byte.toUnsignedInt(upload.bytes.get(0)));
            assertEquals(132, Byte.toUnsignedInt(upload.bytes.get(1)));
            assertEquals(0, upload.bytes.get(2));
            assertEquals(255, Byte.toUnsignedInt(upload.bytes.get(3)));
            assertEquals(255, Byte.toUnsignedInt(upload.bytes.get(6)));
            assertEquals(0, upload.bytes.get(7));
            assertEquals(2, source.position());
        }
        source.putShort(0, (short) 0xfc00);
        image.setFormat(Image.Format.RGB565);
        try (VulkanTextureData upload = new VulkanTextureData(image, false)) {
            assertEquals(130, Byte.toUnsignedInt(upload.bytes.get(1)));
            assertEquals(255, Byte.toUnsignedInt(upload.bytes.get(3)));
        }
    }

}
