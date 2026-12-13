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
package com.jme3.renderer.opengl;

import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Independent CPU input for one legacy whole-image upload. This internal adapter
 * preserves source-format bytes, dimensions, face/layer ordering and mip offsets;
 * it does not resolve device formats, swizzles, sRGB fallback, NPOT conversion,
 * mip generation or GPU capabilities. Existing TextureUtil/Material paths do not
 * automatically use it. It is not a GPU resource version or a render-target copy.
 *
 * <p>Capture requires exclusive access to the source metadata and pixel memory.
 * Revision checks detect some concurrent changes, not unannounced raw writes.
 * As in TextureUtil's whole-image upload, each present buffer is read from zero
 * through capacity, regardless of position/limit, without changing its mark or
 * byte order. Null data is retained as allocation-only input, never invented as
 * zero pixels. Compressed bytes are copied without decompression or conversion.</p>
 *
 * <p>The snapshot owns private heap bytes, allowing safe publication and repeated
 * execution-image creation. Each execution image owns separate direct buffers,
 * has no native ID and starts dirty with a fresh LastTextureState. In particular,
 * generated GPU mip contents cannot be recovered from a CPU snapshot. The byte
 * budget bounds one payload; a live snapshot plus one execution copy costs up to
 * twice that payload, in addition to bounded metadata. Callers budget the number
 * of retained snapshots/execution copies. No copy belongs on the per-draw path.</p>
 *
 * <pre>{@code
 * // 第一步：仅在准备上传某个内容版本时，独占源数据并给出明确字节预算。
 * LegacyImageSnapshot frozen = LegacyImageSnapshot.capture(
 *         sourceImage, texture.getType(), 64L * 1024 * 1024);
 * // 第二步：此后可以修改或释放源图像；snapshot 不借用原始像素缓冲。
 * // 通过队列安全发布 frozen，不读取或传播 sourceImage 的原生 ID。
 * // 第三步：执行线程生成自有 Image，使用 frozen.type() 决定面/层/3D 上传路径。
 * Image executionImage = frozen.createExecutionImage();
 * // 后续上传适配器仍须解析设备格式、pixel-store、mip 策略与资源版本；本类不执行 GL。
 * // 第四步：执行 Image 上传后归设备生命周期管理；未上传的直接缓冲由调用者释放。
 * // 不把这些缓冲交给 sourceImage，不把 GPU-only 目标当成已复制的像素内容。
 * }</pre>
 */
final class LegacyImageSnapshot {
    private static final int MAX_PLANES = 65_536;

    private final Texture.Type type;
    private final Image.Format format;
    private final int width;
    private final int height;
    private final int depth;
    private final int samples;
    private final ColorSpace colorSpace;
    private final int[] mipSizes;
    private final boolean generatedMipsRequested;
    private final long sourceRevision;
    private final byte[][] planes;
    private final ByteOrder[] orders;
    private final long byteSize;

    private LegacyImageSnapshot(Texture.Type type, Image.Format format, int width, int height,
            int depth, int samples, ColorSpace colorSpace, int[] mipSizes,
            boolean generatedMipsRequested, long sourceRevision, byte[][] planes,
            ByteOrder[] orders, long byteSize) {
        this.type = type;
        this.format = format;
        this.width = width;
        this.height = height;
        this.depth = depth;
        this.samples = samples;
        this.colorSpace = colorSpace;
        this.mipSizes = mipSizes;
        this.generatedMipsRequested = generatedMipsRequested;
        this.sourceRevision = sourceRevision;
        this.planes = planes;
        this.orders = orders;
        this.byteSize = byteSize;
    }

    static LegacyImageSnapshot capture(Image source, Texture.Type type, long maximumBytes) {
        if (source == null || type == null || maximumBytes < 0) {
            throw new IllegalArgumentException("Source, texture type and nonnegative payload budget are required");
        }
        long revision = source.getContentRevision();
        Image.Format format = source.getFormat();
        int width = source.getWidth();
        int height = source.getHeight();
        int depth = source.getDepth();
        int samples = source.getMultiSamples();
        ColorSpace colorSpace = source.getColorSpace();
        boolean generate = source.isGeneratedMipmapsRequired();
        int[] sourceMips = source.getMipMapSizes();
        List<ByteBuffer> sourceData = source.getData();
        int sourcePlanes = sourceData == null ? 0 : sourceData.size();
        if (format == null || width <= 0 || height <= 0 || depth < 0 || samples <= 0
                || sourcePlanes > MAX_PLANES) {
            throw new IllegalArgumentException("Invalid image dimensions, format, samples or data-plane count");
        }
        int count;
        switch (type) {
            case TwoDimensional:
                if (sourcePlanes > 1) {
                    throw new IllegalArgumentException("2D images have at most one data plane");
                }
                count = 1;
                break;
            case ThreeDimensional:
                if (depth <= 0 || sourcePlanes > 1) {
                    throw new IllegalArgumentException("3D images need a positive depth and one volume data plane");
                }
                count = 1;
                break;
            case CubeMap:
                if (width != height || sourcePlanes != 6) {
                    throw new IllegalArgumentException("Cubemaps need six square face planes");
                }
                count = 6;
                break;
            case TwoDimensionalArray:
                if (sourcePlanes == 0) {
                    throw new IllegalArgumentException("2D arrays need a nonempty layer directory");
                }
                count = sourcePlanes;
                break;
            default:
                throw new IllegalArgumentException("Unsupported legacy texture dimension");
        }
        int maxDimension = Math.max(width, height);
        if (type == Texture.Type.ThreeDimensional) {
            maxDimension = Math.max(maxDimension, depth);
        }
        int maximumMips = Integer.SIZE - Integer.numberOfLeadingZeros(maxDimension);
        if (sourceMips != null && (sourceMips.length < 2 || sourceMips.length > maximumMips)) {
            throw new IllegalArgumentException("Mip directory exceeds the image dimensions");
        }
        int[] mipSizes = sourceMips == null ? null : sourceMips.clone();
        long declaredBytes = 0;
        if (mipSizes != null) {
            for (int level = 0; level < mipSizes.length; level++) {
                if (mipSizes[level] <= 0) {
                    throw new IllegalArgumentException("Mip byte lengths must be positive");
                }
                declaredBytes += mipSizes[level];
                validateMipLength(format, width, height, depth, type, level, mipSizes[level]);
            }
        }
        ByteBuffer[] inputs = new ByteBuffer[count];
        long total = 0;
        for (int plane = 0; plane < count; plane++) {
            ByteBuffer input = plane < sourcePlanes ? sourceData.get(plane) : null;
            inputs[plane] = input;
            if (input == null) {
                continue;
            }
            if (samples > 1) {
                throw new IllegalArgumentException("Multisample images cannot contain CPU upload data");
            }
            if (mipSizes == null) {
                validateMipLength(format, width, height, depth, type, 0, input.capacity());
            } else if (declaredBytes > input.capacity()) {
                throw new IllegalArgumentException("Mip directory exceeds the source data capacity");
            }
            if (input.capacity() > maximumBytes - total) {
                throw new IllegalArgumentException("Image snapshot exceeds its payload budget: type=" + type
                        + " size=" + width + "x" + height + "x" + depth + " format=" + format
                        + " source=" + Integer.toHexString(System.identityHashCode(source)) + " revision=" + revision
                        + " plane=" + plane + " planeBytes=" + input.capacity() + " capturedBytes=" + total
                        + " maximumBytes=" + maximumBytes + " remainingBytes=" + (maximumBytes - total));
            }
            total += input.capacity();
        }
        if (samples > 1 && mipSizes != null) {
            throw new IllegalArgumentException("Multisample images cannot contain mip levels");
        }
        byte[][] payload = new byte[count][];
        ByteOrder[] orders = new ByteOrder[count];
        for (int plane = 0; plane < count; plane++) {
            ByteBuffer input = inputs[plane];
            if (input != null) {
                orders[plane] = input.order();
                payload[plane] = new byte[input.capacity()];
                ByteBuffer cursor = input.duplicate();
                cursor.clear();
                cursor.get(payload[plane]);
            }
        }
        if (source.getContentRevision() != revision) {
            throw new IllegalStateException("Image changed while its CPU upload was being captured");
        }
        return new LegacyImageSnapshot(type, format, width, height, depth, samples,
                colorSpace, mipSizes, generate, revision, payload, orders, total);
    }

    /**
     * Creates independently owned direct upload buffers and fresh mutable image
     * metadata. It neither borrows snapshot bytes nor copies native IDs, manager
     * registrations, dirty-cache state or generated GPU mip contents. The returned
     * image must be uploaded/retired only by its execution owner. Allocation-only
     * 2D/3D inputs normalize a missing directory to one null data plane.
     *
     * @return a fresh dirty Image with no native resource
     */
    Image createExecutionImage() {
        ArrayList<ByteBuffer> data = new ArrayList<>(planes.length);
        try {
            for (int plane = 0; plane < planes.length; plane++) {
                byte[] payload = planes[plane];
                if (payload == null) {
                    data.add(null);
                } else {
                    ByteBuffer buffer = BufferUtils.createByteBuffer(payload.length);
                    data.add(buffer);
                    buffer.order(orders[plane]);
                    buffer.put(payload).flip();
                }
            }
            Image image = new Image(format, width, height, depth, data,
                    mipSizes == null ? null : mipSizes.clone(), colorSpace);
            if (mipSizes == null && generatedMipsRequested) {
                image.setMipMapSizes(null);
            }
            image.setMultiSamples(samples);
            image.setMipmapsGenerated(false);
            return image;
        } catch (RuntimeException | Error failure) {
            for (ByteBuffer buffer : data) {
                if (buffer != null) {
                    try {
                        BufferUtils.destroyDirectBuffer(buffer);
                    } catch (RuntimeException | Error cleanupFailure) {
                        if (cleanupFailure != failure) {
                            failure.addSuppressed(cleanupFailure);
                        }
                    }
                }
            }
            throw failure;
        }
    }

    private static void validateMipLength(Image.Format format, int width, int height, int depth,
            Texture.Type type, int level, long length) {
        int mipWidth = Math.max(1, width >> level);
        int mipHeight = Math.max(1, height >> level);
        int mipDepth = type == Texture.Type.ThreeDimensional ? Math.max(1, depth >> level) : 1;
        long required;
        try {
            if (format.isCompressed()) {
                long blocks = Math.multiplyExact((mipWidth + 3L) / 4, (mipHeight + 3L) / 4);
                required = Math.multiplyExact(Math.multiplyExact(blocks, mipDepth), compressedBlockBytes(format));
                if (length != required) {
                    throw new IllegalArgumentException("Compressed mip data must contain exactly its encoded blocks");
                }
            } else if (format.getBitsPerPixel() > 0) {
                long pixels = Math.multiplyExact(Math.multiplyExact((long) mipWidth, mipHeight), mipDepth);
                // GLImageFormats transfers Depth24 as GL_UNSIGNED_INT, not packed 24-bit values.
                int sourceBytes = format == Image.Format.Depth24 ? Integer.BYTES : format.getBitsPerPixel() / 8;
                required = Math.multiplyExact(pixels, sourceBytes);
                if (length < required) {
                    throw new IllegalArgumentException("Image data is too small for its source format and dimensions");
                }
            }
            // Generic Depth has a device-selected transfer size; native format resolution validates it later.
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Image transfer byte size overflows", overflow);
        }
    }

    private static int compressedBlockBytes(Image.Format format) {
        switch (format) {
            case DXT1:
            case DXT1A:
            case RGTC1:
            case SIGNED_RGTC1:
            case ETC1:
            case ETC2_ALPHA1:
                return 8;
            case DXT3:
            case DXT5:
            case RGTC2:
            case SIGNED_RGTC2:
            case ETC2:
            case BC6H_SF16:
            case BC6H_UF16:
            case BC7_UNORM:
            case BC7_UNORM_SRGB:
                return 16;
            default:
                throw new IllegalArgumentException("Unknown compressed source layout: " + format);
        }
    }

    Texture.Type type() {
        return type;
    }

    Image.Format format() {
        return format;
    }

    int width() {
        return width;
    }

    int height() {
        return height;
    }

    /**
     * Returns original Image depth metadata. Only 3D uploads consume it;
     * array layer counts come from the data directory, matching TextureUtil.
     * @return original depth, including unused values on 2D/array/cube images
     */
    int depth() {
        return depth;
    }

    int samples() {
        return samples;
    }

    ColorSpace colorSpace() {
        return colorSpace;
    }

    long sourceRevision() {
        return sourceRevision;
    }

    boolean generatedMipsRequested() {
        return generatedMipsRequested;
    }

    int planeCount() {
        return planes.length;
    }

    int arrayLayerCount() {
        return type == Texture.Type.TwoDimensionalArray ? planes.length : 1;
    }

    TextureCubeMap.Face face(int plane) {
        checkPlane(plane);
        return type == Texture.Type.CubeMap ? TextureCubeMap.Face.values()[plane] : null;
    }

    boolean hasData(int plane) {
        checkPlane(plane);
        return planes[plane] != null;
    }

    long byteSize() {
        return byteSize;
    }

    /** Compares the same full-capacity byte ranges used by capture, without consuming the source. */
    boolean matchesPixels(Image source) {
        List<ByteBuffer> data = source.getData();
        if (data == null || data.size() != planes.length) {
            return false;
        }
        for (int plane = 0; plane < planes.length; plane++) {
            ByteBuffer input = data.get(plane);
            byte[] expected = planes[plane];
            if (input == null || expected == null) {
                if (input != null || expected != null) {
                    return false;
                }
                continue;
            }
            if (input.capacity() != expected.length || input.order() != orders[plane]) {
                return false;
            }
            ByteBuffer cursor = input.duplicate();
            cursor.clear();
            for (int i = 0; i < expected.length; i++) {
                if (cursor.get(i) != expected[i]) {
                    return false;
                }
            }
        }
        return true;
    }

    int mipCount() {
        return mipSizes == null ? 1 : mipSizes.length;
    }

    int mipWidth(int level) {
        checkMip(level);
        return Math.max(1, width >> level);
    }

    int mipHeight(int level) {
        checkMip(level);
        return Math.max(1, height >> level);
    }

    int mipDepth(int level) {
        checkMip(level);
        return type == Texture.Type.ThreeDimensional ? Math.max(1, depth >> level) : 1;
    }

    long mipByteOffset(int level) {
        checkMip(level);
        long offset = 0;
        for (int i = 0; i < level; i++) {
            offset += mipSizes[i];
        }
        return offset;
    }

    /** @return uploaded mip bytes, or zero when that plane has no CPU data */
    int mipByteLength(int plane, int level) {
        checkPlane(plane);
        checkMip(level);
        return planes[plane] == null ? 0 : mipSizes == null ? planes[plane].length : mipSizes[level];
    }

    private void checkPlane(int plane) {
        if (plane < 0 || plane >= planes.length) {
            throw new IllegalArgumentException("Invalid data plane index");
        }
    }

    private void checkMip(int level) {
        if (level < 0 || level >= mipCount()) {
            throw new IllegalArgumentException("Invalid mip level");
        }
    }
}
