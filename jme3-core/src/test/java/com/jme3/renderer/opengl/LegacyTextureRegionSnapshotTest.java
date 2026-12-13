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
import com.jme3.texture.Texture;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LegacyTextureRegionSnapshotTest {
    private final List<Image> executionImages = new ArrayList<>();

    @AfterEach
    void releaseExecutionMemory() {
        for (Image image : executionImages) {
            LegacyTextureRegionSnapshot.releaseExecutionImage(image);
        }
    }

    @Test
    void cropsStridedRowsFromImageOriginWithoutChangingCursorOrNativeMetadata() {
        ByteBuffer data = sequence(96).order(ByteOrder.LITTLE_ENDIAN);
        data.position(3).mark().position(7).limit(80);
        Image source = image(Image.Format.RGBA8, 4, 5, data);
        source.setColorSpace(ColorSpace.sRGB);
        source.setId(42);
        source.setMipmapsGenerated(true);
        source.clearUpdateNeeded();
        source.getLastTextureState().sWrap = Texture.WrapMode.Repeat;
        long revision = source.getContentRevision();

        LegacyTextureRegionSnapshot patch = capture(source, 1, 1, 2, 3, 24);

        assertEquals(24, patch.byteSize());
        assertEquals(2, patch.getWidth());
        assertEquals(3, patch.getHeight());
        assertEquals(Image.Format.RGBA8, patch.format());
        assertEquals(7, data.position());
        assertEquals(80, data.limit());
        assertEquals(ByteOrder.LITTLE_ENDIAN, data.order());
        data.reset();
        assertEquals(3, data.position());
        assertEquals(revision, source.getContentRevision());
        assertEquals(42, source.getId());
        assertFalse(source.isUpdateNeeded());
        assertTrue(source.isMipmapsGenerated());
        assertEquals(Texture.WrapMode.Repeat, source.getLastTextureState().sWrap);

        Image upload = execution(patch);
        assertArrayEquals(concat(sequenceBytes(20, 8), sequenceBytes(36, 8), sequenceBytes(52, 8)),
                contents(upload));
        assertEquals(-1, upload.getId());
        assertEquals(2, upload.getWidth());
        assertEquals(3, upload.getHeight());
        assertEquals(0, upload.getDepth());
        assertEquals(1, upload.getMultiSamples());
        assertEquals(ColorSpace.sRGB, upload.getColorSpace());
        assertNull(upload.getMipMapSizes());
        assertNull(upload.getLastTextureState().sWrap);
        assertTrue(upload.isUpdateNeeded());
        assertTrue(upload.getData(0).isDirect());
        assertEquals(ByteOrder.LITTLE_ENDIAN, upload.getData(0).order());
    }

    @Test
    void rgba32fPreservesRawNanInfinitySignedZeroAndEndiannessBits() {
        for (ByteOrder order : new ByteOrder[]{ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN}) {
            ByteBuffer data = ByteBuffer.allocate(4 * 3 * 16).order(order);
            int[] values = {0x80000000, 0x7f800000, 0xff800000, 0x7fc01234,
                0x00000001, 0x3f800000, 0xbf800000, 0x12345678};
            for (int i = 0; i < data.capacity() / 4; i++) {
                data.putInt(i * 4, values[i % values.length]);
            }
            data.position(9).mark().position(11).limit(160);
            Image source = image(Image.Format.RGBA32F, 4, 3, data);
            LegacyTextureRegionSnapshot patch = capture(source, 1, 1, 2, 1, 32);
            Image upload = execution(patch);
            byte[] expected = new byte[32];
            ByteBuffer cursor = data.duplicate();
            cursor.position(80);
            cursor.get(expected);
            assertArrayEquals(expected, contents(upload));
            assertEquals(order, upload.getData(0).order());
            assertEquals(11, data.position());
            data.reset();
            assertEquals(9, data.position());
            assertEquals(160, data.limit());
        }
    }

    @Test
    void capturesOnlyRequestedBytesRatherThanWholeAtlasOrRemainingBuffer() {
        ByteBuffer data = sequence(256);
        data.position(130).limit(220);
        LegacyTextureRegionSnapshot patch = capture(image(Image.Format.RGBA8, 8, 8, data),
                2, 3, 2, 1, 8);
        assertEquals(8, patch.byteSize());
        assertArrayEquals(sequenceBytes(104, 8), contents(execution(patch)));
        assertEquals(130, data.position(), "Current position is not the image origin");
        assertThrows(IllegalArgumentException.class, () -> capture(image(Image.Format.RGBA8, 8, 8, data),
                2, 3, 2, 1, 7));
    }

    @Test
    void sourceAndExecutionMutationCannotAlterAnotherExecutionCopy() {
        ByteBuffer data = sequence(32);
        Image source = image(Image.Format.RGBA8, 4, 2, data);
        LegacyTextureRegionSnapshot patch = capture(source, 1, 0, 2, 2, 16);
        data.put(4, (byte) 99);
        source.setWidth(1);
        source.setHeight(1);
        source.setFormat(Image.Format.Alpha8);
        source.setColorSpace(ColorSpace.sRGB);
        source.setData(ByteBuffer.allocate(1));
        Image first = execution(patch);
        first.getData(0).put(0, (byte) 88);
        first.setWidth(1);
        first.setColorSpace(ColorSpace.sRGB);
        Image second = execution(patch);
        assertArrayEquals(concat(sequenceBytes(4, 8), sequenceBytes(20, 8)), contents(second));
        assertEquals(2, second.getWidth());
        assertEquals(Image.Format.RGBA8, second.getFormat());
        assertEquals(ColorSpace.Linear, second.getColorSpace());
        assertNotSame(first.getData(0), second.getData(0));
    }

    @Test
    void directReadOnlySliceOutlivesFreedSourceAllocation() {
        ByteBuffer allocation = BufferUtils.createByteBuffer(100);
        allocation.put(sequenceBytes(0, 100)).position(16).limit(80);
        ByteBuffer sourceBytes = allocation.slice().asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
        sourceBytes.position(3).mark().position(5).limit(48);
        LegacyTextureRegionSnapshot patch;
        try {
            patch = capture(image(Image.Format.RGBA8, 4, 4, sourceBytes), 1, 1, 2, 2, 16);
            assertEquals(5, sourceBytes.position());
            assertEquals(48, sourceBytes.limit());
            sourceBytes.reset();
            assertEquals(3, sourceBytes.position());
            assertEquals(16, allocation.position());
            assertEquals(80, allocation.limit());
        } finally {
            BufferUtils.destroyDirectBuffer(allocation);
        }
        assertArrayEquals(concat(sequenceBytes(36, 8), sequenceBytes(52, 8)), contents(execution(patch)));
    }

    @Test
    void sourceLimitMustCoverRequestedRowsEvenWithExtraCapacity() {
        ByteBuffer data = sequence(64);
        data.limit(43);
        Image source = image(Image.Format.RGBA8, 4, 4, data);
        assertThrows(IllegalArgumentException.class, () -> capture(source, 1, 1, 2, 2, 16));
        data.limit(44);
        assertEquals(16, capture(source, 1, 1, 2, 2, 16).byteSize());
        ByteBuffer packed = sequence(8);
        packed.limit(3);
        assertThrows(IllegalArgumentException.class, () -> capture(
                image(Image.Format.RGB565, 2, 2, packed), 0, 0, 2, 1, 4));
    }

    @Test
    void rawColorFormatsKeepTheirSourceByteSizesIncludingPackedFloatConversions() {
        for (Image.Format format : new Image.Format[]{Image.Format.Alpha8, Image.Format.RGB8,
            Image.Format.RGBA8, Image.Format.RGB565, Image.Format.RGB5A1,
            Image.Format.RG16F, Image.Format.RGBA16F, Image.Format.RGBA32F,
            Image.Format.RGB16F_to_RGB111110F, Image.Format.RGB16F_to_RGB9E5}) {
            int pixelBytes = format.getBitsPerPixel() / 8;
            LegacyTextureRegionSnapshot patch = capture(image(format, 3, 2, sequence(6 * pixelBytes)),
                    1, 0, 1, 2, 2 * pixelBytes);
            assertEquals(2L * pixelBytes, patch.byteSize());
            Image upload = execution(patch);
            assertEquals(format, upload.getFormat());
            assertArrayEquals(concat(sequenceBytes(pixelBytes, pixelBytes),
                    sequenceBytes(4 * pixelBytes, pixelBytes)), contents(upload), format.toString());
        }
    }

    @Test
    void rejectsNegativeEmptyOutsideAndOverflowingRectanglesBeforeAllocation() {
        Image source = image(Image.Format.RGBA8, 4, 4, sequence(64));
        int[][] invalid = {{-1, 0, 1, 1}, {0, -1, 1, 1}, {0, 0, 0, 1},
            {0, 0, 1, 0}, {0, 0, -1, 1}, {4, 0, 1, 1}, {0, 4, 1, 1},
            {3, 0, 2, 1}, {0, 3, 1, 2}, {Integer.MAX_VALUE, 0, 2, 1},
            {1, 0, Integer.MAX_VALUE, 1}};
        for (int[] rectangle : invalid) {
            assertThrows(IllegalArgumentException.class, () -> capture(source,
                    rectangle[0], rectangle[1], rectangle[2], rectangle[3], 64),
                    Arrays.toString(rectangle));
        }
        Image enormous = image(Image.Format.RGBA32F, Integer.MAX_VALUE, Integer.MAX_VALUE, sequence(16));
        assertThrows(IllegalArgumentException.class, () -> capture(enormous,
                0, 0, Integer.MAX_VALUE, Integer.MAX_VALUE, Long.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> capture(enormous,
                0, Integer.MAX_VALUE - 1, 1, 1, Long.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> capture(source, 0, 0, 1, 1, -1));
        assertThrows(IllegalArgumentException.class, () -> capture(null, 0, 0, 1, 1, 4));
    }

    @Test
    @SuppressWarnings("deprecation")
    void rejectsCompressedDepthAndUnsizedFormats() {
        for (Image.Format format : new Image.Format[]{Image.Format.DXT1,
            Image.Format.BC7_UNORM, Image.Format.Depth, Image.Format.Depth24,
            Image.Format.Depth32F, Image.Format.Reserved1}) {
            assertThrows(IllegalArgumentException.class,
                    () -> capture(image(format, 2, 2, sequence(64)), 0, 0, 1, 1, 64),
                    format.toString());
        }
    }

    @Test
    void rejectsMissingPlanesMultiplePlanesMipsVolumeAndMultisampleInputs() {
        Image source = image(Image.Format.RGBA8, 4, 4, null);
        assertThrows(IllegalArgumentException.class, () -> capture(source, 0, 0, 1, 1, 64));
        source.setData(new ArrayList<>());
        assertThrows(IllegalArgumentException.class, () -> capture(source, 0, 0, 1, 1, 64));
        source.setData(new ArrayList<>(Arrays.asList((ByteBuffer) null)));
        assertThrows(IllegalArgumentException.class, () -> capture(source, 0, 0, 1, 1, 64));
        source.setData(new ArrayList<>(Arrays.asList(sequence(64), sequence(64))));
        assertThrows(IllegalArgumentException.class, () -> capture(source, 0, 0, 1, 1, 64));
        source.setData(sequence(64));
        source.setMipMapSizes(new int[]{64, 16});
        assertThrows(IllegalArgumentException.class, () -> capture(source, 0, 0, 1, 1, 64));
        source.setMipMapSizes(null);
        source.setDepth(2);
        assertThrows(IllegalArgumentException.class, () -> capture(source, 0, 0, 1, 1, 64));
        source.setDepth(0);
        source.setData((ByteBuffer) null);
        source.setMultiSamples(4);
        assertThrows(IllegalArgumentException.class, () -> capture(source, 0, 0, 1, 1, 64));
    }

    @Test
    void destinationValidationAllowsGpuOnlyDifferentColorFormatsAndExistingMips() {
        LegacyTextureRegionSnapshot patch = capture(image(Image.Format.RGBA8, 2, 2, sequence(16)),
                0, 0, 2, 2, 16);
        Image destination = image(Image.Format.RGBA32F, 8, 8, null);
        destination.setColorSpace(ColorSpace.sRGB);
        destination.setMipMapSizes(new int[]{1024, 256, 64});
        patch.validateDestination(destination, 6, 6);
        assertThrows(IllegalArgumentException.class, () -> patch.validateDestination(destination, 7, 6));
        assertThrows(IllegalArgumentException.class, () -> patch.validateDestination(destination, -1, 0));
        assertThrows(IllegalArgumentException.class,
                () -> patch.validateDestination(destination, Integer.MAX_VALUE, 0));
        assertThrows(IllegalArgumentException.class, () -> patch.validateDestination(null, 0, 0));
        destination.setMipMapSizes(null);
        destination.setMultiSamples(4);
        assertThrows(IllegalArgumentException.class, () -> patch.validateDestination(destination, 0, 0));
        destination.setMultiSamples(1);
        destination.setFormat(Image.Format.Depth24);
        assertThrows(IllegalArgumentException.class, () -> patch.validateDestination(destination, 0, 0));
    }

    @Test
    void releaseOwnsOriginalAllocationEvenAfterMutableImageDirectoryReplacement() {
        LegacyTextureRegionSnapshot patch = tinyPatch();
        Allocator allocator = new Allocator();
        Image upload = patch.createExecutionImage(allocator);
        executionImages.add(upload);
        ByteBuffer original = allocator.allocation;
        ByteBuffer replacement = ByteBuffer.allocate(16);
        upload.setData(replacement);
        upload.getData().clear();
        LegacyTextureRegionSnapshot.releaseExecutionImage(upload);
        assertSame(original, allocator.lastReleased);
        assertEquals(1, allocator.releases);
        assertThrows(IllegalStateException.class, upload::getData);
        assertThrows(IllegalStateException.class, () -> upload.getData(0));
        LegacyTextureRegionSnapshot.releaseExecutionImage(upload);
        assertEquals(1, allocator.releases);
    }

    @Test
    void failedReleaseKeepsOriginalMemoryForRetry() {
        Allocator allocator = new Allocator();
        Image upload = tinyPatch().createExecutionImage(allocator);
        executionImages.add(upload);
        allocator.failRelease = true;
        assertSame(allocator.failure, assertThrows(IllegalStateException.class,
                () -> LegacyTextureRegionSnapshot.releaseExecutionImage(upload)));
        assertSame(allocator.allocation, upload.getData(0));
        assertEquals(1, allocator.releases);
        allocator.failRelease = false;
        LegacyTextureRegionSnapshot.releaseExecutionImage(upload);
        assertEquals(2, allocator.releases);
        assertThrows(IllegalStateException.class, upload::getData);
    }

    @Test
    void executionImagesCannotAliasCloneOrReleaseForeignNativeResources() {
        Image upload = execution(tinyPatch());
        assertThrows(UnsupportedOperationException.class, upload::clone);
        assertThrows(IllegalArgumentException.class,
                () -> LegacyTextureRegionSnapshot.releaseExecutionImage(image(Image.Format.RGBA8, 2, 2, sequence(16))));
        upload.setId(7);
        try {
            assertThrows(IllegalArgumentException.class,
                    () -> LegacyTextureRegionSnapshot.releaseExecutionImage(upload));
            assertEquals(16, upload.getData(0).capacity());
        } finally {
            upload.resetObject();
        }
    }

    @Test
    void invalidAllocatorOutputRollsBackAndPreservesSuppressedCleanupFailure() {
        Allocator allocator = new Allocator();
        allocator.wrongSize = true;
        IllegalArgumentException badSize = assertThrows(IllegalArgumentException.class,
                () -> tinyPatch().createExecutionImage(allocator));
        assertEquals(1, allocator.releases);
        assertSame(allocator.allocation, allocator.lastReleased);
        assertEquals(0, badSize.getSuppressed().length);

        Allocator failing = new Allocator();
        failing.wrongSize = true;
        failing.failRelease = true;
        try {
            IllegalArgumentException primary = assertThrows(IllegalArgumentException.class,
                    () -> tinyPatch().createExecutionImage(failing));
            assertArrayEquals(new Throwable[]{failing.failure}, primary.getSuppressed());
        } finally {
            failing.failRelease = false;
            failing.release(failing.allocation);
        }
    }

    @Test
    void snapshotCanPublishToAnotherThreadWithoutSourceOrNativeOwnership() throws Exception {
        Image source = image(Image.Format.RGBA8, 2, 2, sequence(16));
        LegacyTextureRegionSnapshot patch = capture(source, 0, 0, 2, 2, 16);
        source.setData(ByteBuffer.allocate(16));
        FutureTask<byte[]> task = new FutureTask<>(() -> {
            Image upload = patch.createExecutionImage();
            try {
                return contents(upload);
            } finally {
                LegacyTextureRegionSnapshot.releaseExecutionImage(upload);
            }
        });
        Thread thread = new Thread(task, "texture-patch-execution");
        thread.start();
        assertArrayEquals(sequenceBytes(0, 16), task.get(5, TimeUnit.SECONDS));
        thread.join(5000);
        assertFalse(thread.isAlive());
    }

    private LegacyTextureRegionSnapshot tinyPatch() {
        return capture(image(Image.Format.RGBA8, 2, 2, sequence(16)), 0, 0, 2, 2, 16);
    }

    private Image execution(LegacyTextureRegionSnapshot patch) {
        Image image = patch.createExecutionImage();
        executionImages.add(image);
        return image;
    }

    private static LegacyTextureRegionSnapshot capture(Image source, int x, int y, int width, int height, long budget) {
        return LegacyTextureRegionSnapshot.capture(source, x, y, width, height, budget);
    }

    private static Image image(Image.Format format, int width, int height, ByteBuffer bytes) {
        return new Image(format, width, height, bytes, ColorSpace.Linear);
    }

    private static byte[] contents(Image image) {
        ByteBuffer data = image.getData(0).duplicate();
        byte[] result = new byte[data.remaining()];
        data.get(result);
        return result;
    }

    private static ByteBuffer sequence(int length) {
        return ByteBuffer.wrap(sequenceBytes(0, length));
    }

    private static byte[] sequenceBytes(int start, int length) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (start + i);
        }
        return bytes;
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length += part.length;
        }
        byte[] result = new byte[length];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, result, offset, part.length);
            offset += part.length;
        }
        return result;
    }

    private static final class Allocator implements LegacyTextureRegionSnapshot.ExecutionAllocator {
        final IllegalStateException failure = new IllegalStateException("release failed");
        ByteBuffer allocation;
        ByteBuffer lastReleased;
        int releases;
        boolean failRelease;
        boolean wrongSize;

        @Override
        public ByteBuffer allocate(int bytes) {
            allocation = BufferUtils.createByteBuffer(wrongSize ? bytes + 1 : bytes);
            return allocation;
        }

        @Override
        public void release(ByteBuffer buffer) {
            releases++;
            lastReleased = buffer;
            if (failRelease) {
                throw failure;
            }
            BufferUtils.destroyDirectBuffer(buffer);
        }
    }
}
