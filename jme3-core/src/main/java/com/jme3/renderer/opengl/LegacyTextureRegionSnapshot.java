/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 *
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
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Objects;

/**
 * Immutable CPU pixels for one level-zero, two-dimensional texture patch.
 * Capturing does not issue GL calls, retain an Image/native handle, allocate
 * destination storage, or replace its version. The command owner must resolve
 * the destination's stable storage identity and replay patches in order on that
 * same storage, including when sampling wrappers or framebuffer attachments
 * alias it. Initial contents, GPU completion and storage retirement belong to
 * that owner. Replaying a full-image upload for each patch would lose preceding
 * writes and is not an equivalent implementation.
 *
 * <p>Source rows are tightly packed at source width, as required by Image and
 * TextureUtil. Capture copies only the requested rectangle, starting at image
 * byte zero regardless of the buffer's position. Its final byte must be within
 * the buffer's limit. Position, limit, mark and byte order are left unchanged.
 * No gamma conversion, component expansion, swizzle or vertical flip is applied;
 * TextureUtil still resolves the source format against destination color space
 * and device capabilities. Packed RGB565/RGB5A1 use raw two-byte source pixels.
 * Some device-specific packed expansion paths accept bytes beyond source limit;
 * this diagnostic helper deliberately requires the limit to cover the patch.</p>
 *
 * <p>Capture requires exclusive access to source metadata and pixels. Revision
 * and metadata checks cannot detect all concurrent or unannounced raw writes.
 * Only one non-null data plane, positive-area 2D color regions, one sample and
 * no explicit source mip directory are accepted. Compressed/depth/unsized
 * formats reject. A frontend may treat a validated zero-area request as a no-op
 * without capturing it. Destination formats need not equal source formats;
 * actual supported transfer conversions remain the existing driver's decision.
 * The patch does not regenerate or replace destination mip levels.</p>
 *
 * <p>The byte budget bounds the private heap payload, not the complete source
 * atlas. Each execution image additionally owns one equally sized direct buffer.
 * Release that upload-only image after the existing synchronous client-memory
 * upload returns; this does not release the destination texture or its GPU use.
 * The execution image must never become a sampled texture, native-owned image,
 * cloned alias or serialized asset. Its original allocation remains owned even
 * if mutable Image metadata is replaced. Release failures may be retried.</p>
 *
 * <pre>{@code
 * // 第一步：生产线程独占源数据，只冻结本次矩形；预算按 w*h*源像素字节数计算。
 * LegacyTextureRegionSnapshot patch = LegacyTextureRegionSnapshot.capture(
 *         source, srcX, srcY, w, h, 8L * 1024 * 1024);
 * patch.validateDestination(destination.getImage(), dstX, dstY);
 * // 第二步：将 patch、dstX/dstY 和目标稳定存储版本一起安全发布。
 * // 源 Image 可以随后修改；目标的 sampler/FBO 别名必须仍解析同一执行存储。
 * // 第三步：设备线程按命令顺序解析 executionDestination，然后上传紧密矩形。
 * Image upload = patch.createExecutionImage();
 * try {
 *     driver.RGIModifyTexture(executionDestination, upload, dstX, dstY,
 *             0, 0, patch.getWidth(), patch.getHeight());
 * } finally {
 *     // 第四步：源上传内存已被 GL 消费；目标 GPU 资源仍由其原有生命周期管理。
 *     LegacyTextureRegionSnapshot.releaseExecutionImage(upload);
 * }
 * // cleanup 抛异常时保留 upload 引用重试；不能把它记为已经释放。
 * }</pre>
 */
final class LegacyTextureRegionSnapshot {
    /** Allocates an independently owned, writable direct buffer of exactly the requested size. */
    interface ExecutionAllocator {
        ByteBuffer allocate(int bytes);

        void release(ByteBuffer allocation);
    }

    private static final ExecutionAllocator DIRECT_ALLOCATOR = new ExecutionAllocator() {
        @Override
        public ByteBuffer allocate(int bytes) {
            return BufferUtils.createByteBuffer(bytes);
        }

        @Override
        public void release(ByteBuffer allocation) {
            BufferUtils.destroyDirectBuffer(allocation);
        }
    };

    private final Image.Format format;
    private final ColorSpace colorSpace;
    private final ByteOrder byteOrder;
    private final int width;
    private final int height;
    private final byte[] bytes;

    private LegacyTextureRegionSnapshot(Image.Format format, ColorSpace colorSpace,
            ByteOrder byteOrder, int width, int height, byte[] bytes) {
        this.format = format;
        this.colorSpace = colorSpace;
        this.byteOrder = byteOrder;
        this.width = width;
        this.height = height;
        this.bytes = bytes;
    }

    static LegacyTextureRegionSnapshot capture(Image source, int srcX, int srcY,
            int width, int height, long maximumBytes) {
        if (source == null || maximumBytes < 0) {
            throw new IllegalArgumentException("Source image and nonnegative byte budget are required");
        }
        long revision = source.getContentRevision();
        Image.Format format = source.getFormat();
        ColorSpace colorSpace = source.getColorSpace();
        int sourceWidth = source.getWidth();
        int sourceHeight = source.getHeight();
        int depth = source.getDepth();
        validateColorImage(source);
        if (source.getMipMapSizes() != null) {
            throw new IllegalArgumentException("Texture patches require a source without explicit mip levels");
        }
        validateRectangle(sourceWidth, sourceHeight, srcX, srcY, width, height);
        List<ByteBuffer> directory = source.getData();
        if (directory == null || directory.size() != 1 || directory.get(0) == null) {
            throw new IllegalArgumentException("A texture patch needs exactly one CPU data plane");
        }
        ByteBuffer input = directory.get(0);
        int limit = input.limit();
        ByteOrder order = input.order();
        int rowBytes;
        long sourceStride;
        long start;
        long requiredEnd;
        long payload;
        try {
            int pixelBytes = format.getBitsPerPixel() / Byte.SIZE;
            sourceStride = Math.multiplyExact((long) sourceWidth, pixelBytes);
            rowBytes = Math.multiplyExact(width, pixelBytes);
            start = Math.addExact(Math.multiplyExact((long) srcY, sourceStride),
                    Math.multiplyExact((long) srcX, pixelBytes));
            requiredEnd = Math.addExact(start,
                    Math.addExact(Math.multiplyExact(height - 1L, sourceStride), rowBytes));
            payload = Math.multiplyExact((long) rowBytes, height);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Texture patch byte range overflows", overflow);
        }
        if (requiredEnd > limit) {
            throw new IllegalArgumentException("Texture patch exceeds its source data limit");
        }
        if (payload > maximumBytes || payload > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Texture patch exceeds its payload budget or Java array limit");
        }
        byte[] bytes = new byte[(int) payload];
        ByteBuffer cursor = input.duplicate();
        for (int row = 0; row < height; row++) {
            cursor.position((int) (start + row * sourceStride));
            cursor.get(bytes, row * rowBytes, rowBytes);
        }
        if (source.getContentRevision() != revision || source.getFormat() != format
                || source.getWidth() != sourceWidth || source.getHeight() != sourceHeight
                || source.getDepth() != depth || source.getColorSpace() != colorSpace
                || source.getData() != directory || directory.size() != 1 || directory.get(0) != input
                || input.limit() != limit || input.order() != order) {
            throw new IllegalStateException("Source changed while its texture patch was captured");
        }
        return new LegacyTextureRegionSnapshot(format, colorSpace, order, width, height, bytes);
    }

    /** Validates destination shape without requiring CPU data or equal source/destination formats. */
    void validateDestination(Image destination, int x, int y) {
        if (destination == null) {
            throw new IllegalArgumentException("Destination image is required");
        }
        validateColorImage(destination);
        validateRectangle(destination.getWidth(), destination.getHeight(), x, y, width, height);
    }

    private static void validateColorImage(Image image) {
        Image.Format format = image.getFormat();
        if (format == null || format.isDepthFormat() || format.isCompressed()
                || format.getBitsPerPixel() <= 0 || format.getBitsPerPixel() % Byte.SIZE != 0
                || image.getWidth() <= 0 || image.getHeight() <= 0
                || image.getDepth() < 0 || image.getDepth() > 1 || image.getMultiSamples() != 1) {
            throw new IllegalArgumentException("Texture patches require a sized, single-sample 2D color format");
        }
    }

    private static void validateRectangle(int imageWidth, int imageHeight,
            int x, int y, int width, int height) {
        if (x < 0 || y < 0 || width <= 0 || height <= 0
                || (long) x + width > imageWidth || (long) y + height > imageHeight) {
            throw new IllegalArgumentException("Texture patch rectangle is outside its image");
        }
    }

    long byteSize() {
        return bytes.length;
    }

    int getWidth() {
        return width;
    }

    int getHeight() {
        return height;
    }

    Image.Format format() {
        return format;
    }

    Image createExecutionImage() {
        return createExecutionImage(DIRECT_ALLOCATOR);
    }

    Image createExecutionImage(ExecutionAllocator allocator) {
        Objects.requireNonNull(allocator, "allocator");
        ByteBuffer allocation = null;
        try {
            allocation = Objects.requireNonNull(allocator.allocate(bytes.length), "allocation");
            if (!allocation.isDirect() || allocation.isReadOnly() || allocation.capacity() != bytes.length) {
                throw new IllegalArgumentException("Execution storage must be writable direct memory of the requested size");
            }
            allocation.clear();
            allocation.order(byteOrder);
            allocation.put(bytes).flip();
            return new ExecutionImage(this, allocation, allocator);
        } catch (RuntimeException | Error failure) {
            if (allocation != null) {
                try {
                    allocator.release(allocation);
                } catch (RuntimeException | Error cleanup) {
                    if (cleanup != failure) {
                        failure.addSuppressed(cleanup);
                    }
                }
            }
            throw failure;
        }
    }

    /** Releases only this helper's original upload allocation; failures leave it available for retry. */
    static void releaseExecutionImage(Image image) {
        if (!(image instanceof ExecutionImage) || image.getId() != -1) {
            throw new IllegalArgumentException("Only unregistered patch execution images can release upload memory");
        }
        ((ExecutionImage) image).releaseData();
    }

    private static final class ExecutionImage extends Image {
        private final ExecutionAllocator allocator;
        private ByteBuffer allocation;
        private boolean released;

        ExecutionImage(LegacyTextureRegionSnapshot snapshot, ByteBuffer allocation,
                ExecutionAllocator allocator) {
            super(snapshot.format, snapshot.width, snapshot.height, allocation, snapshot.colorSpace);
            this.allocation = allocation;
            this.allocator = allocator;
        }

        @Override
        public List<ByteBuffer> getData() {
            requireLive();
            return super.getData();
        }

        @Override
        public ByteBuffer getData(int index) {
            requireLive();
            return super.getData(index);
        }

        @Override
        public Image clone() {
            throw new UnsupportedOperationException("Create another patch execution image from its snapshot");
        }

        @Override
        protected void deleteNativeBuffers() {
            releaseData();
        }

        private void requireLive() {
            if (released) {
                throw new IllegalStateException("Texture patch upload memory was released");
            }
        }

        private void releaseData() {
            if (!released) {
                allocator.release(allocation);
                allocation = null;
                data = null;
                released = true;
            }
        }
    }
}
