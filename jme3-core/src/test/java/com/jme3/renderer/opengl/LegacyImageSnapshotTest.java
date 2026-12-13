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
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyImageSnapshotTest {
    private final List<Image> executionImages = new ArrayList<>();

    @AfterEach
    void releaseUnuploadedExecutionBuffers() {
        for (Image image : executionImages) {
            for (ByteBuffer buffer : image.getData()) {
                if (buffer != null) {
                    BufferUtils.destroyDirectBuffer(buffer);
                }
            }
        }
    }

    @Test
    void capturesFullCapacityWithoutChangingPositionLimitMarkOrderOrNativeState() {
        ByteBuffer backing = sequence(32, 0).order(ByteOrder.LITTLE_ENDIAN);
        backing.position(5).mark().position(7).limit(9);
        ByteBuffer sourceBytes = backing.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
        sourceBytes.position(5).mark().position(7);
        Image source = image(Image.Format.RGBA8, 2, 2, 0, null, sourceBytes);
        source.setColorSpace(ColorSpace.sRGB);
        source.setId(77);
        source.setMipmapsGenerated(true);
        source.clearUpdateNeeded();
        source.getLastTextureState().sWrap = Texture.WrapMode.Repeat;
        long revision = source.getContentRevision();
        LegacyImageSnapshot snapshot = LegacyImageSnapshot.capture(source, Texture.Type.TwoDimensional, 32);
        assertEquals(7, sourceBytes.position());
        assertEquals(9, sourceBytes.limit());
        assertEquals(ByteOrder.LITTLE_ENDIAN, sourceBytes.order());
        sourceBytes.reset();
        assertEquals(5, sourceBytes.position());
        assertEquals(revision, source.getContentRevision());
        assertEquals(77, source.getId());
        assertFalse(source.isUpdateNeeded());
        assertTrue(source.isMipmapsGenerated());
        assertEquals(Texture.WrapMode.Repeat, source.getLastTextureState().sWrap);
        Image execution = execution(snapshot);
        assertEquals(-1, execution.getId());
        assertTrue(execution.isUpdateNeeded());
        assertFalse(execution.isMipmapsGenerated());
        assertNull(execution.getLastTextureState().sWrap);
        assertEquals(ColorSpace.sRGB, execution.getColorSpace());
        assertEquals(ByteOrder.LITTLE_ENDIAN, execution.getData(0).order());
        assertEquals(32, execution.getData(0).remaining());
        assertTrue(execution.getData(0).isDirect());
        assertFalse(execution.getData(0).isReadOnly());
        assertArrayEquals(bytes(sequence(32, 0)), bytes(execution.getData(0)));
    }

    @Test
    void directReadOnlySliceCopiesOnlyItsOwnCapacityAndOutlivesSourceRelease() {
        ByteBuffer allocation = BufferUtils.createByteBuffer(64);
        allocation.put(bytes(sequence(64, 0))).position(16).limit(32);
        ByteBuffer slice = allocation.slice().asReadOnlyBuffer();
        slice.position(2).mark().position(3).limit(5);
        LegacyImageSnapshot snapshot;
        try {
            snapshot = LegacyImageSnapshot.capture(image(Image.Format.RGBA8, 2, 2, 0, null, slice),
                    Texture.Type.TwoDimensional, 16);
            assertEquals(3, slice.position());
            assertEquals(5, slice.limit());
            slice.reset();
            assertEquals(2, slice.position());
            assertEquals(16, allocation.position());
            assertEquals(32, allocation.limit());
        } finally {
            BufferUtils.destroyDirectBuffer(allocation);
        }
        assertArrayEquals(bytes(sequence(16, 16)), bytes(execution(snapshot).getData(0)));
    }

    @Test
    void sourceAndExecutionChangesCannotModifyCapturedMetadataOrPixelBytes() {
        int[] mips = {64, 16, 4};
        ByteBuffer sourceBytes = sequence(84, 3);
        Image source = image(Image.Format.RGBA8, 4, 4, 0, mips, sourceBytes);
        LegacyImageSnapshot snapshot = LegacyImageSnapshot.capture(source, Texture.Type.TwoDimensional, 84);
        long revision = snapshot.sourceRevision();
        mips[0] = 1;
        sourceBytes.put(0, (byte) 99);
        source.getData().set(0, sequence(4, 60));
        source.setWidth(1);
        source.setHeight(1);
        source.setFormat(Image.Format.Alpha8);
        source.setColorSpace(ColorSpace.sRGB);
        source.setUpdateNeeded();
        Image first = execution(snapshot);
        first.getMipMapSizes()[0] = 2;
        first.getData(0).put(0, (byte) 88);
        first.setWidth(2);
        Image second = execution(snapshot);
        assertEquals(Texture.Type.TwoDimensional, snapshot.type());
        assertEquals(Image.Format.RGBA8, snapshot.format());
        assertEquals(4, snapshot.width());
        assertEquals(4, snapshot.height());
        assertEquals(0, snapshot.depth());
        assertEquals(ColorSpace.Linear, snapshot.colorSpace());
        assertEquals(revision, snapshot.sourceRevision());
        assertTrue(source.getContentRevision() > revision);
        assertEquals(4, second.getWidth());
        assertArrayEquals(new int[]{64, 16, 4}, second.getMipMapSizes());
        assertArrayEquals(bytes(sequence(84, 3)), bytes(second.getData(0)));
        assertNotSame(first.getData(0), second.getData(0));
    }

    @Test
    void preservesCubeFaceOrderAndPerFaceMipDirectories() {
        ByteBuffer[] faces = new ByteBuffer[6];
        for (int face = 0; face < faces.length; face++) {
            faces[face] = sequence(20, face * 20);
        }
        LegacyImageSnapshot snapshot = LegacyImageSnapshot.capture(
                image(Image.Format.RGBA8, 2, 2, 0, new int[]{16, 4}, faces), Texture.Type.CubeMap, 120);
        assertEquals(6, snapshot.planeCount());
        assertEquals(1, snapshot.arrayLayerCount());
        assertEquals(120, snapshot.byteSize());
        Image execution = execution(snapshot);
        for (int face = 0; face < 6; face++) {
            assertEquals(TextureCubeMap.Face.values()[face], snapshot.face(face));
            assertArrayEquals(bytes(faces[face]), bytes(execution.getData(face)));
            assertEquals(4, snapshot.mipByteLength(face, 1));
        }
        assertEquals(16, snapshot.mipByteOffset(1));
    }

    @Test
    void arrayLayersStayConstantAcrossMipsAndMissingLayersStayAbsent() {
        LegacyImageSnapshot snapshot = LegacyImageSnapshot.capture(image(Image.Format.RGBA8, 2, 2, 0,
                new int[]{16, 4}, sequence(20, 1), null, sequence(20, 40)), Texture.Type.TwoDimensionalArray, 40);
        assertEquals(3, snapshot.arrayLayerCount());
        assertEquals(3, snapshot.planeCount());
        assertEquals(1, snapshot.mipDepth(0));
        assertEquals(1, snapshot.mipDepth(1));
        assertTrue(snapshot.hasData(0));
        assertFalse(snapshot.hasData(1));
        assertEquals(0, snapshot.mipByteLength(1, 0));
        assertNull(snapshot.face(2));
        Image execution = execution(snapshot);
        assertNull(execution.getData(1));
        assertEquals(3, execution.getData().size());
    }

    @Test
    void volumeMipDimensionsShrinkInAllThreeAxes() {
        LegacyImageSnapshot snapshot = LegacyImageSnapshot.capture(image(Image.Format.Luminance8, 4, 2, 4,
                new int[]{32, 4, 1}, sequence(37, 0)), Texture.Type.ThreeDimensional, 37);
        assertEquals(1, snapshot.planeCount());
        assertEquals(4, snapshot.depth());
        assertEquals(3, snapshot.mipCount());
        assertEquals(4, snapshot.mipWidth(0));
        assertEquals(2, snapshot.mipHeight(0));
        assertEquals(4, snapshot.mipDepth(0));
        assertEquals(2, snapshot.mipWidth(1));
        assertEquals(1, snapshot.mipHeight(1));
        assertEquals(2, snapshot.mipDepth(1));
        assertEquals(1, snapshot.mipDepth(2));
        assertEquals(32, snapshot.mipByteOffset(1));
        assertEquals(36, snapshot.mipByteOffset(2));
        assertEquals(4, snapshot.mipByteLength(0, 1));
        assertArrayEquals(bytes(sequence(37, 0)), bytes(execution(snapshot).getData(0)));
    }

    @Test
    void compressedFormatsKeepRawBlocksIncludingSmallAndNpotMips() {
        for (Image.Format format : Image.Format.values()) {
            if (format.isCompressed()) {
                int block = format.getBitsPerPixel() * 2;
                ByteBuffer data = sequence(block * 3, 10);
                LegacyImageSnapshot snapshot = LegacyImageSnapshot.capture(image(format, 4, 4, 0,
                        new int[]{block, block, block}, data), Texture.Type.TwoDimensional, data.capacity());
                assertEquals(format, snapshot.format());
                assertEquals(block, snapshot.mipByteLength(0, 2));
                assertArrayEquals(bytes(data), bytes(execution(snapshot).getData(0)));
            }
        }
        LegacyImageSnapshot npot = LegacyImageSnapshot.capture(image(Image.Format.DXT1, 7, 5, 0,
                new int[]{32, 8, 8}, sequence(48, 0)), Texture.Type.TwoDimensional, 48);
        assertEquals(3, npot.mipWidth(1));
        assertEquals(2, npot.mipHeight(1));
        assertEquals(40, npot.mipByteOffset(2));
        LegacyImageSnapshot volume = LegacyImageSnapshot.capture(image(Image.Format.DXT1, 4, 4, 2,
                new int[]{16, 8, 8}, sequence(32, 0)), Texture.Type.ThreeDimensional, 32);
        assertEquals(16, volume.mipByteLength(0, 0));
        assertEquals(1, volume.mipDepth(1));
    }

    @Test
    void packedConversionFormatsKeepTheirSourceByteRepresentation() {
        for (Image.Format format : new Image.Format[]{Image.Format.RGB565,
            Image.Format.RGB16F_to_RGB111110F, Image.Format.RGB16F_to_RGB9E5}) {
            int size = 4 * format.getBitsPerPixel() / 8;
            Image source = image(format, 2, 2, 0, null, sequence(size, 15));
            LegacyImageSnapshot snapshot = LegacyImageSnapshot.capture(source, Texture.Type.TwoDimensional, size);
            Image execution = execution(snapshot);
            assertEquals(format, execution.getFormat());
            assertArrayEquals(bytes(source.getData(0)), bytes(execution.getData(0)));
        }
        assertThrows(IllegalArgumentException.class, () -> LegacyImageSnapshot.capture(
                image(Image.Format.RGB16F_to_RGB111110F, 2, 2, 0, null, sequence(16, 0)),
                Texture.Type.TwoDimensional, 16));
    }

    @Test
    void depth24UsesExistingUnsignedIntTransferWidthWhileGenericDepthStaysUnresolved() {
        Image source = image(Image.Format.Depth24, 2, 2, 0, null, sequence(16, 5));
        LegacyImageSnapshot snapshot = LegacyImageSnapshot.capture(source, Texture.Type.TwoDimensional, 16);
        assertEquals(Image.Format.Depth24, execution(snapshot).getFormat());
        assertArrayEquals(bytes(source.getData(0)), bytes(execution(snapshot).getData(0)));
        reject(image(Image.Format.Depth24, 2, 2, 0, null, sequence(12, 0)), Texture.Type.TwoDimensional);
        // Generic Depth maps to byte/ushort/uint depending on backend caps; this helper does not invent a mapping.
        for (int transferBytes : new int[]{4, 8, 16}) {
            LegacyImageSnapshot generic = LegacyImageSnapshot.capture(
                    image(Image.Format.Depth, 2, 2, 0, null, sequence(transferBytes, 0)),
                    Texture.Type.TwoDimensional, transferBytes);
            assertEquals(transferBytes, execution(generic).getData(0).capacity());
        }
    }

    @Test
    void allocationOnlyInputsDoNotInventPixelsOrCopyGpuMipState() {
        Image source = new Image(Image.Format.RGBA8, 4, 4, (ByteBuffer) null, ColorSpace.Linear);
        Texture2D texture = new Texture2D(source);
        texture.setMinFilter(Texture.MinFilter.Trilinear);
        source.setMipmapsGenerated(true);
        source.setId(99);
        LegacyImageSnapshot snapshot = LegacyImageSnapshot.capture(source, Texture.Type.TwoDimensional, 0);
        assertEquals(0, snapshot.byteSize());
        assertFalse(snapshot.hasData(0));
        assertTrue(snapshot.generatedMipsRequested());
        Image execution = execution(snapshot);
        assertNull(execution.getData(0));
        assertEquals(-1, execution.getId());
        assertFalse(execution.isMipmapsGenerated());
        assertTrue(execution.isGeneratedMipmapsRequired());
        assertTrue(source.isMipmapsGenerated());
        Image volume = new Image(Image.Format.R32F, 4, 4, 4, null, ColorSpace.Linear);
        LegacyImageSnapshot absent = LegacyImageSnapshot.capture(volume, Texture.Type.ThreeDimensional, 0);
        assertNull(volume.getData());
        assertNull(execution(absent).getData(0));
        Image multisample = new Image(Image.Format.RGBA8, 4, 4, (ByteBuffer) null, ColorSpace.Linear);
        multisample.setMultiSamples(4);
        LegacyImageSnapshot multi = LegacyImageSnapshot.capture(multisample, Texture.Type.TwoDimensional, 0);
        assertEquals(4, multi.samples());
        assertEquals(4, execution(multi).getMultiSamples());
    }

    @Test
    void payloadBudgetIncludesUnusedCapacityAndFailureDoesNotChangeSource() {
        ByteBuffer data = sequence(32, 0);
        data.position(3).mark().position(5).limit(6);
        Image source = image(Image.Format.RGBA8, 2, 2, 0, null, data);
        source.clearUpdateNeeded();
        long revision = source.getContentRevision();
        assertThrows(IllegalArgumentException.class,
                () -> LegacyImageSnapshot.capture(source, Texture.Type.TwoDimensional, 31));
        assertThrows(IllegalArgumentException.class,
                () -> LegacyImageSnapshot.capture(source, Texture.Type.TwoDimensional, -1));
        assertEquals(5, data.position());
        assertEquals(6, data.limit());
        data.reset();
        assertEquals(3, data.position());
        assertEquals(revision, source.getContentRevision());
        assertFalse(source.isUpdateNeeded());
        LegacyImageSnapshot snapshot = LegacyImageSnapshot.capture(source, Texture.Type.TwoDimensional, 32);
        assertEquals(32, snapshot.byteSize());
        assertEquals(32, snapshot.mipByteLength(0, 0));
        LegacyImageSnapshot padded = LegacyImageSnapshot.capture(image(Image.Format.RGBA8, 2, 2, 0,
                new int[]{16, 4}, sequence(32, 0)), Texture.Type.TwoDimensional, 32);
        assertEquals(32, padded.byteSize());
        assertEquals(4, padded.mipByteLength(0, 1));
        assertEquals(32, execution(padded).getData(0).capacity());
    }

    @Test
    void rejectsMalformedShapesMipDirectoriesAndByteRanges() {
        assertThrows(IllegalArgumentException.class,
                () -> LegacyImageSnapshot.capture(null, Texture.Type.TwoDimensional, 0));
        assertThrows(IllegalArgumentException.class,
                () -> LegacyImageSnapshot.capture(new Image(), Texture.Type.TwoDimensional, 0));
        reject(image(Image.Format.RGBA8, 2, 2, 0, null, sequence(16, 0)), Texture.Type.ThreeDimensional);
        reject(image(Image.Format.RGBA8, 2, 2, 0, null, sequence(16, 0), sequence(16, 0)), Texture.Type.TwoDimensional);
        reject(image(Image.Format.RGBA8, 2, 2, 0, null), Texture.Type.TwoDimensionalArray);
        reject(image(Image.Format.RGBA8, 2, 2, 0, null, null, null, null, null, null), Texture.Type.CubeMap);
        reject(image(Image.Format.RGBA8, 2, 3, 0, null, null, null, null, null, null, null), Texture.Type.CubeMap);
        reject(image(Image.Format.RGBA8, 2, 2, 0, new int[]{16, 4, 4}, sequence(24, 0)), Texture.Type.TwoDimensional);
        reject(image(Image.Format.RGBA8, 2, 2, 0, new int[]{15, 4}, sequence(20, 0)), Texture.Type.TwoDimensional);
        reject(image(Image.Format.RGBA8, 2, 2, 0, new int[]{16, 0}, sequence(20, 0)), Texture.Type.TwoDimensional);
        reject(image(Image.Format.RGBA8, 2, 2, 0, new int[]{16, 4}, sequence(19, 0)), Texture.Type.TwoDimensional);
        reject(image(Image.Format.DXT1, 4, 4, 0, null, sequence(12, 0)), Texture.Type.TwoDimensional);
        reject(image(Image.Format.RGBA32F, Integer.MAX_VALUE, Integer.MAX_VALUE, 0,
                null, sequence(4, 0)), Texture.Type.TwoDimensional);
        Image multisample = image(Image.Format.RGBA8, 2, 2, 0, null);
        multisample.setMultiSamples(4);
        multisample.setData(sequence(16, 0));
        reject(multisample, Texture.Type.TwoDimensional);
    }

    @Test
    void unusedDepthMetadataIsPreservedWithoutChangingPlanarUploadSizes() {
        Image plane = image(Image.Format.RGBA8, 2, 2, 4, null, sequence(16, 0));
        LegacyImageSnapshot planar = LegacyImageSnapshot.capture(plane, Texture.Type.TwoDimensional, 16);
        assertEquals(4, execution(planar).getDepth());
        assertEquals(1, planar.mipDepth(0));
        Image array = image(Image.Format.RGBA8, 2, 2, 4, null,
                sequence(16, 0), sequence(16, 16), sequence(16, 32), sequence(16, 48));
        LegacyImageSnapshot layered = LegacyImageSnapshot.capture(array, Texture.Type.TwoDimensionalArray, 64);
        assertEquals(4, execution(layered).getDepth());
        assertEquals(4, layered.arrayLayerCount());
        assertEquals(1, layered.mipDepth(0));
        Image cube = image(Image.Format.RGBA8, 2, 2, 6, null,
                sequence(16, 0), sequence(16, 16), sequence(16, 32),
                sequence(16, 48), sequence(16, 64), sequence(16, 80));
        LegacyImageSnapshot faces = LegacyImageSnapshot.capture(cube, Texture.Type.CubeMap, 96);
        assertEquals(6, execution(faces).getDepth());
        assertEquals(1, faces.mipDepth(0));
    }

    @Test
    void imagePublicConstructorsAndSetterNormalizeSingleMipDirectory() {
        Image source = image(Image.Format.RGBA8, 2, 2, 0, new int[]{16}, sequence(16, 0));
        assertNull(source.getMipMapSizes());
        source.setMipMapSizes(new int[]{16});
        assertNull(source.getMipMapSizes());
        LegacyImageSnapshot snapshot = LegacyImageSnapshot.capture(source, Texture.Type.TwoDimensional, 16);
        assertEquals(1, snapshot.mipCount());
        assertNull(execution(snapshot).getMipMapSizes());
    }

    @Test
    void metadataDirectoriesAreBoundedBeforePayloadAllocation() {
        ArrayList<ByteBuffer> planes = new ArrayList<>(Collections.nCopies(65_537, null));
        Image source = new Image(Image.Format.RGBA8, 1, 1, 0, planes, ColorSpace.Linear);
        assertThrows(IllegalArgumentException.class,
                () -> LegacyImageSnapshot.capture(source, Texture.Type.TwoDimensionalArray, 0));
        Image manyMips = image(Image.Format.RGBA8, 2, 2, 0, new int[1000]);
        assertThrows(IllegalArgumentException.class,
                () -> LegacyImageSnapshot.capture(manyMips, Texture.Type.TwoDimensional, 0));
    }

    @Test
    void snapshotCanBePublishedAndExecutedOnAnotherThread() throws InterruptedException {
        ByteBuffer input = sequence(16, 2);
        LegacyImageSnapshot snapshot = LegacyImageSnapshot.capture(
                image(Image.Format.RGBA8, 2, 2, 0, null, input), Texture.Type.TwoDimensional, 16);
        input.put(0, (byte) 90);
        AtomicReference<Image> image = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread executor = new Thread(() -> {
            try {
                image.set(snapshot.createExecutionImage());
            } catch (Throwable problem) {
                failure.set(problem);
            }
        });
        executor.start();
        executor.join();
        assertNull(failure.get());
        executionImages.add(image.get());
        assertArrayEquals(bytes(sequence(16, 2)), bytes(image.get().getData(0)));
        assertEquals(-1, image.get().getId());
    }

    @Test
    void metadataAccessorsRejectInvalidPlaneAndMipIndices() {
        LegacyImageSnapshot snapshot = LegacyImageSnapshot.capture(
                image(Image.Format.RGBA8, 1, 1, 0, null, sequence(4, 0)), Texture.Type.TwoDimensional, 4);
        assertThrows(IllegalArgumentException.class, () -> snapshot.hasData(-1));
        assertThrows(IllegalArgumentException.class, () -> snapshot.face(1));
        assertThrows(IllegalArgumentException.class, () -> snapshot.mipWidth(-1));
        assertThrows(IllegalArgumentException.class, () -> snapshot.mipByteOffset(1));
        assertThrows(IllegalArgumentException.class, () -> snapshot.mipByteLength(0, 1));
    }

    private void reject(Image source, Texture.Type type) {
        assertThrows(IllegalArgumentException.class, () -> LegacyImageSnapshot.capture(source, type, Long.MAX_VALUE));
    }

    private Image execution(LegacyImageSnapshot snapshot) {
        Image result = snapshot.createExecutionImage();
        executionImages.add(result);
        return result;
    }

    private static Image image(Image.Format format, int width, int height, int depth,
            int[] mips, ByteBuffer... data) {
        return new Image(format, width, height, depth, new ArrayList<>(Arrays.asList(data)), mips, ColorSpace.Linear);
    }

    private static ByteBuffer sequence(int count, int start) {
        ByteBuffer result = ByteBuffer.allocate(count);
        for (int i = 0; i < count; i++) {
            result.put((byte) (start + i));
        }
        return result.flip();
    }

    private static byte[] bytes(ByteBuffer source) {
        ByteBuffer cursor = source.duplicate();
        cursor.clear();
        byte[] result = new byte[cursor.remaining()];
        cursor.get(result);
        return result;
    }
}
