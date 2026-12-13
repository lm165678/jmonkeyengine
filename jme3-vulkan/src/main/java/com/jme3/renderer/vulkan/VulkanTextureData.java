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
import com.jme3.math.FastMath;
import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryUtil;
import java.nio.ByteOrder;
import static org.lwjgl.vulkan.VK10.*;

/** Validated image upload data with aligned mip offsets, without mutating the source. */
final class VulkanTextureData implements AutoCloseable {
    final int width;
    final int height;
    final int depth;
    final boolean volume;
    final int levels;
    final int uploadedLevels;
    final boolean generate;
    final int[] offsets;
    final ByteBuffer bytes;
    final int format;
    final int texelBytes;
    private final boolean allocated;

    VulkanTextureData(Image image, boolean mipmaps) {
        this(image, mipmaps, 0, 1);
    }

    VulkanTextureData(Image image, boolean mipmaps, boolean volume) {
        this(image, mipmaps, 0, 1, volume);
    }

    VulkanTextureData(Image image, boolean mipmaps, int layer, int layers) {
        this(image, mipmaps, layer, layers, false);
    }

    private VulkanTextureData(Image image, boolean mipmaps, int layer, int layers, boolean volume) {
        if (image == null || image.getData().size() != layers || layer < 0 || layer >= layers || image.getData(layer) == null
                || image.getWidth() < 1 || image.getHeight() < 1 || image.getMultiSamples() > 1
                || (volume ? image.getDepth() < 1 || layers != 1
                        : image.getDepth() > 1 && (layers == 1 || image.getDepth() != layers))) {
            throw new IllegalArgumentException("Expected populated single-sample image data matching the texture dimensions");
        }
        width = image.getWidth();
        height = image.getHeight();
        // DDSLoader stores the cube face count in depth as well as separate
        // buffers. These are 2D layers, not slices of a volume upload.
        this.volume = volume;
        depth = volume ? image.getDepth() : 1;
        int compressedFormat = compressedFormat(image.getFormat());
        if (compressedFormat != 0) {
            if (volume) {
                throw new UnsupportedOperationException("Compressed 3D uploads are not implemented");
            }
            int maximumLevels = 32 - Integer.numberOfLeadingZeros(Math.max(width, height));
            int[] sizes = image.getMipMapSizes();
            uploadedLevels = sizes == null ? 1 : sizes.length;
            if (uploadedLevels < 1 || uploadedLevels > maximumLevels) {
                throw new IllegalArgumentException("Invalid compressed mip level count");
            }
            if (mipmaps && sizes == null && maximumLevels > 1) {
                throw new UnsupportedOperationException("Compressed mip filtering requires a supplied mip chain");
            }
            format = compressedFormat;
            texelBytes = 0;
            generate = false;
            levels = uploadedLevels;
            offsets = new int[levels];
            int blockBytes = image.getFormat().getBitsPerPixel() * 2;
            int length = 0;
            for (int level = 0; level < levels; level++) {
                int columns = (Math.max(1, width >> level) + 3) / 4;
                int rows = (Math.max(1, height >> level) + 3) / 4;
                int size = Math.multiplyExact(Math.multiplyExact(columns, rows), blockBytes);
                if (sizes != null && sizes[level] != size) {
                    throw new IllegalArgumentException("Compressed mip size does not match its block extent");
                }
                offsets[level] = length;
                length = Math.addExact(length, size);
            }
            ByteBuffer source = image.getData(layer).duplicate();
            source.position(0);
            if (source.limit() < length) {
                throw new IllegalArgumentException("Compressed data is shorter than its declared mip levels");
            }
            source.limit(length);
            allocated = !source.isDirect();
            bytes = allocated ? MemoryUtil.memAlloc(length).put(source).flip() : source;
            return;
        }
        int[] channels;
        int componentBytes = 1;
        int sourceComponents = 0;
        int packedFloat = 0;
        int packedUnorm = 0;
        boolean convertPackedFloat = false;
        switch (image.getFormat()) {
            case Luminance8:
                sourceComponents = 1;
                channels = new int[]{0, 0, 0};
                break;
            case Luminance8Alpha8:
                sourceComponents = 2;
                channels = new int[]{0, 0, 0, 1};
                break;
            case Luminance16F:
            case Luminance32F:
                componentBytes = image.getFormat() == Image.Format.Luminance16F ? 2 : 4;
                sourceComponents = 1;
                channels = new int[]{0, 0, 0};
                break;
            case Luminance16FAlpha16F:
                componentBytes = 2;
                sourceComponents = 2;
                channels = new int[]{0, 0, 0, 1};
                break;
            case RGB565:
            case RGB5A1:
                componentBytes = 2;
                channels = new int[]{0};
                packedUnorm = image.getFormat() == Image.Format.RGB565 ? 565 : 5551;
                break;
            case RGBA8:
                channels = new int[]{0, 1, 2, 3};
                break;
            case RGB8:
                channels = new int[]{0, 1, 2};
                break;
            case BGR8:
                channels = new int[]{2, 1, 0};
                break;
            case ABGR8:
                channels = new int[]{3, 2, 1, 0};
                break;
            case ARGB8:
                channels = new int[]{1, 2, 3, 0};
                break;
            case BGRA8:
                channels = new int[]{2, 1, 0, 3};
                break;
            case RGB16F_to_RGB9E5:
            case RGB16F_to_RGB111110F:
                componentBytes = 2;
                channels = new int[]{0, 1, 2};
                convertPackedFloat = true;
                packedFloat = image.getFormat() == Image.Format.RGB16F_to_RGB9E5
                        ? VK_FORMAT_E5B9G9R9_UFLOAT_PACK32 : VK_FORMAT_B10G11R11_UFLOAT_PACK32;
                break;
            case RGB9E5:
            case RGB111110F:
                componentBytes = 4;
                channels = new int[]{0};
                packedFloat = image.getFormat() == Image.Format.RGB9E5
                        ? VK_FORMAT_E5B9G9R9_UFLOAT_PACK32 : VK_FORMAT_B10G11R11_UFLOAT_PACK32;
                break;
            case R16F:
            case RG16F:
            case RGB16F:
            case RGBA16F:
                componentBytes = 2;
                channels = sequential(image.getFormat().getBitsPerPixel() / 16);
                break;
            case Depth32F:
                if (volume) {
                    throw new UnsupportedOperationException("3D depth images are not supported");
                }
                componentBytes = 4;
                channels = new int[]{0};
                break;
            case R32F:
            case RG32F:
            case RGB32F:
            case RGBA32F:
                componentBytes = 4;
                channels = sequential(image.getFormat().getBitsPerPixel() / 32);
                break;
            default:
                throw new UnsupportedOperationException("Unsupported Vulkan material image format " + image.getFormat());
        }
        int sourceChannels = sourceComponents == 0 ? channels.length : sourceComponents;
        int components = componentBytes == 1 || channels.length == 3 ? 4 : channels.length;
        texelBytes = packedFloat != 0 || packedUnorm != 0 ? 4 : components * componentBytes;
        format = image.getFormat() == Image.Format.Depth32F ? VK_FORMAT_D32_SFLOAT
                : packedUnorm != 0 ? VK_FORMAT_R8G8B8A8_UNORM : packedFloat != 0 ? packedFloat : componentBytes == 1 ? VK_FORMAT_R8G8B8A8_UNORM
                : componentBytes == 2 ? components == 1 ? VK_FORMAT_R16_SFLOAT
                : components == 2 ? VK_FORMAT_R16G16_SFLOAT : VK_FORMAT_R16G16B16A16_SFLOAT
                : components == 1 ? VK_FORMAT_R32_SFLOAT
                : components == 2 ? VK_FORMAT_R32G32_SFLOAT : VK_FORMAT_R32G32B32A32_SFLOAT;
        int maximumLevels = 32 - Integer.numberOfLeadingZeros(Math.max(depth, Math.max(width, height)));
        int[] sizes = image.getMipMapSizes();
        uploadedLevels = sizes == null ? 1 : sizes.length;
        if (uploadedLevels < 1 || uploadedLevels > maximumLevels) {
            throw new IllegalArgumentException("Invalid mip level count");
        }
        generate = mipmaps && sizes == null && maximumLevels > 1;
        if (generate && format == VK_FORMAT_D32_SFLOAT) {
            throw new UnsupportedOperationException("Depth mip filtering requires a supplied mip chain");
        }
        levels = generate ? maximumLevels : uploadedLevels;
        offsets = new int[uploadedLevels];
        int sourceSize = 0;
        int destinationSize = 0;
        int[] sourceOffsets = new int[uploadedLevels];
        for (int level = 0; level < uploadedLevels; level++) {
            int pixels = texels(level);
            int levelSize = Math.multiplyExact(pixels, sourceChannels * componentBytes);
            if (sizes != null && sizes[level] != levelSize) {
                throw new IllegalArgumentException("Mip size does not match image dimensions and format");
            }
            sourceOffsets[level] = sourceSize;
            sourceSize = Math.addExact(sourceSize, levelSize);
            offsets[level] = destinationSize;
            destinationSize = Math.addExact(destinationSize, Math.multiplyExact(pixels, texelBytes));
            destinationSize = Math.addExact(destinationSize, 3) & ~3;
        }
        ByteBuffer source = image.getData(layer).duplicate().order(ByteOrder.nativeOrder());
        source.position(0);
        if (source.limit() < sourceSize) {
            throw new IllegalArgumentException("Image data is shorter than its declared mip levels");
        }
        source.limit(sourceSize);
        allocated = packedUnorm != 0 || convertPackedFloat || componentBytes == 1 && image.getFormat() != Image.Format.RGBA8
                || sourceChannels != components || destinationSize != sourceSize || !source.isDirect();
        if (allocated) {
            bytes = MemoryUtil.memCalloc(destinationSize).order(ByteOrder.nativeOrder());
            for (int level = 0; level < uploadedLevels; level++) {
                bytes.position(offsets[level]);
                int pixels = texels(level);
                for (int pixel = 0; pixel < pixels; pixel++) {
                    int start = sourceOffsets[level] + pixel * sourceChannels * componentBytes;
                    if (packedUnorm != 0) {
                        int value = Short.toUnsignedInt(source.getShort(start));
                        bytes.put(unormByte(value >>> 11, 31));
                        bytes.put(unormByte(value >>> (packedUnorm == 565 ? 5 : 6),
                                packedUnorm == 565 ? 63 : 31));
                        bytes.put(unormByte(value >>> (packedUnorm == 565 ? 0 : 1), 31));
                        bytes.put((byte) (packedUnorm == 565 || (value & 1) != 0 ? 255 : 0));
                        continue;
                    }
                    if (convertPackedFloat) {
                        short red = source.getShort(start);
                        short green = source.getShort(start + 2);
                        short blue = source.getShort(start + 4);
                        int value = packedFloat == VK_FORMAT_E5B9G9R9_UFLOAT_PACK32
                                ? sharedExponent(red, green, blue)
                                : unsignedFloat(red, 6) | (unsignedFloat(green, 6) << 11)
                                | (unsignedFloat(blue, 5) << 22);
                        bytes.putInt(value);
                        continue;
                    }
                    for (int channel : channels) {
                        for (int part = 0; part < componentBytes; part++) {
                            bytes.put(source.get(start + channel * componentBytes + part));
                        }
                    }
                    if (channels.length != components) {
                        if (componentBytes == 1) {
                            bytes.put((byte) 255);
                        } else if (componentBytes == 2) {
                            bytes.putShort((short) 0x3c00);
                        } else {
                            bytes.putFloat(1);
                        }
                    }
                }
            }
            bytes.clear();
        } else {
            bytes = source;
        }
    }

    private static byte unormByte(int value, int mask) {
        return (byte) Math.round((value & mask) * (255f / mask));
    }

    // Packed uploads use the same unsigned floating-point storage as the GL internal format.
    // Quantization is performed once at upload, without changing the source image or shader.
    private static int unsignedFloat(short half, int mantissaBits) {
        int bits = Short.toUnsignedInt(half);
        int shift = 10 - mantissaBits;
        if ((bits & 0x7c00) == 0x7c00) {
            return (bits & 0x03ff) != 0 ? (31 << mantissaBits) | 1
                    : (bits & 0x8000) != 0 ? 0 : 31 << mantissaBits;
        }
        if ((bits & 0x8000) != 0) {
            return 0;
        }
        return (bits + ((1 << (shift - 1)) - 1) + ((bits >>> shift) & 1)) >>> shift;
    }

    private static int sharedExponent(short red, short green, short blue) {
        double r = sharedComponent(red);
        double g = sharedComponent(green);
        double b = sharedComponent(blue);
        double largest = Math.max(r, Math.max(g, b));
        int exponent = Math.max(0, Math.getExponent(largest) + 16);
        double scale = Math.scalb(1.0, exponent - 24);
        if (Math.floor(largest / scale + .5) == 512) {
            exponent++;
            scale *= 2;
        }
        return (int) Math.floor(r / scale + .5)
                | ((int) Math.floor(g / scale + .5) << 9)
                | ((int) Math.floor(b / scale + .5) << 18) | (exponent << 27);
    }

    private static double sharedComponent(short half) {
        float value = FastMath.convertHalfToFloat(half);
        return Float.isNaN(value) ? 0 : Math.max(0, Math.min(65408, value));
    }

    int nativeFormat(boolean srgb) {
        if (srgb) {
            switch (format) {
                case VK_FORMAT_R8G8B8A8_UNORM:
                    return VK_FORMAT_R8G8B8A8_SRGB;
                case VK_FORMAT_BC1_RGB_UNORM_BLOCK:
                    return VK_FORMAT_BC1_RGB_SRGB_BLOCK;
                case VK_FORMAT_BC1_RGBA_UNORM_BLOCK:
                    return VK_FORMAT_BC1_RGBA_SRGB_BLOCK;
                case VK_FORMAT_BC2_UNORM_BLOCK:
                    return VK_FORMAT_BC2_SRGB_BLOCK;
                case VK_FORMAT_BC3_UNORM_BLOCK:
                    return VK_FORMAT_BC3_SRGB_BLOCK;
                default:
                    // BC7 has distinct UNORM and UNORM_SRGB asset formats.
                    // As on GL, preserve that explicit DXGI choice even when
                    // the DDS loader also marks the image as sRGB.
                    break;
            }
        }
        return format;
    }

    private static int compressedFormat(Image.Format format) {
        switch (format) {
            case DXT1:
                return VK_FORMAT_BC1_RGB_UNORM_BLOCK;
            case DXT1A:
                return VK_FORMAT_BC1_RGBA_UNORM_BLOCK;
            case DXT3:
                return VK_FORMAT_BC2_UNORM_BLOCK;
            case DXT5:
                return VK_FORMAT_BC3_UNORM_BLOCK;
            case RGTC1:
                return VK_FORMAT_BC4_UNORM_BLOCK;
            case SIGNED_RGTC1:
                return VK_FORMAT_BC4_SNORM_BLOCK;
            case RGTC2:
                return VK_FORMAT_BC5_UNORM_BLOCK;
            case SIGNED_RGTC2:
                return VK_FORMAT_BC5_SNORM_BLOCK;
            case BC6H_SF16:
                return VK_FORMAT_BC6H_SFLOAT_BLOCK;
            case BC6H_UF16:
                return VK_FORMAT_BC6H_UFLOAT_BLOCK;
            case BC7_UNORM:
                return VK_FORMAT_BC7_UNORM_BLOCK;
            case BC7_UNORM_SRGB:
                return VK_FORMAT_BC7_SRGB_BLOCK;
            default:
                return 0;
        }
    }

    private int texels(int level) {
        return Math.multiplyExact(Math.multiplyExact(Math.max(1, width >> level), Math.max(1, height >> level)),
                Math.max(1, depth >> level));
    }

    private static int[] sequential(int count) {
        int[] result = new int[count];
        for (int i = 0; i < count; i++) {
            result[i] = i;
        }
        return result;
    }

    @Override
    public void close() {
        if (allocated) {
            MemoryUtil.memFree(bytes);
        }
    }
}
