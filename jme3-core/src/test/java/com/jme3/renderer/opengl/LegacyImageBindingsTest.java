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

import com.jme3.renderer.rgi.RGIResource;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.Texture3D;
import com.jme3.texture.TextureArray;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.TextureImage;
import com.jme3.texture.TextureImage.Access;
import com.jme3.texture.image.ColorSpace;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LegacyImageBindingsTest {
    @Test
    void fogWriteOnlyVolumeNeedsNeitherCpuPixelsNorNativeId() {
        Image image = new MetadataOnlyImage(Image.Format.RGBA16F, 160, 90, 64);
        TextureImage source = new TextureImage(new Texture3D(image), Access.WriteOnly);
        source.clearUpdateNeeded();
        Storage storage = new Storage(1);
        LegacyImageBindings<Storage> view = capture(3, source, storage);
        assertSame(storage, view.storage());
        assertEquals(3, view.unit());
        assertEquals(Texture.Type.ThreeDimensional, view.type());
        assertEquals(Image.Format.RGBA16F, view.format());
        assertEquals(160, view.mipWidth());
        assertEquals(90, view.mipHeight());
        assertEquals(64, view.mipDepth());
        assertEquals(64, view.layerCount());
        assertEquals(-1, view.layer());
        assertEquals(0, view.mip());
        assertTrue(view.layered());
        assertFalse(view.reads());
        assertTrue(view.writes());
        assertEquals(Access.WriteOnly, view.access());
        assertFalse(source.clearUpdateNeeded(), "Capture must not change the source dirty flag");
        view.validateNativeType(0x904E);
        view.validateShaderAccess(false, true);
    }

    @Test
    void frozenViewSurvivesAllSourceMetadataChanges() {
        Texture original = texture(Texture.Type.ThreeDimensional, Image.Format.RGBA32F, 16, 8, 8, 0);
        TextureImage source = new TextureImage(original, 1, 2, Access.ReadOnly);
        Storage storage = new Storage(4);
        LegacyImageBindings<Storage> view = capture(0, source, storage);
        source.setTexture(texture(Texture.Type.TwoDimensional, Image.Format.RGBA8, 2, 2, 0, 0));
        source.setLevel(0);
        source.setLayer(-1);
        source.setAccess(Access.WriteOnly);
        original.getImage().setWidth(3);
        original.getImage().setFormat(Image.Format.RGBA8);
        Texture execution = texture(Texture.Type.ThreeDimensional, Image.Format.RGBA32F, 16, 8, 8, 0);
        TextureImage result = view.createExecutionTextureImage(key -> {
            assertSame(storage, key);
            return execution;
        });
        assertSame(execution, result.getTexture());
        assertEquals(1, result.getLevel());
        assertEquals(2, result.getLayer());
        assertEquals(Access.ReadOnly, result.getAccess());
        assertEquals(8, view.mipWidth());
        assertEquals(4, view.mipHeight());
        assertEquals(4, view.mipDepth());
        view.validateNativeType(0x904D);
    }

    @Test
    void multipleViewsShareCanonicalStorageWithoutCopyingOrUploading() {
        Texture texture = texture(Texture.Type.ThreeDimensional, Image.Format.RGBA16F, 8, 4, 4, 0);
        Storage storage = new Storage(1);
        LegacyImageBindings<Storage> read = capture(0, new TextureImage(texture, 0, 2, Access.ReadOnly), storage);
        LegacyImageBindings<Storage> write = capture(1, new TextureImage(texture, Access.WriteOnly), storage);
        assertSame(read.storage(), write.storage());
        Texture device = texture(Texture.Type.ThreeDimensional, Image.Format.RGBA16F, 8, 4, 4, 0);
        TextureImage readExecution = read.createExecutionTextureImage(key -> device);
        TextureImage writeExecution = write.createExecutionTextureImage(key -> device);
        assertSame(readExecution.getImage(), writeExecution.getImage());
        assertNotSame(readExecution, writeExecution);
        assertEquals(-1, device.getImage().getId());
    }

    @Test
    void preservesSourceBuffersFlagsAndNativeIdentity() {
        ByteBuffer bytes = ByteBuffer.allocate(64);
        bytes.position(3);
        bytes.mark();
        bytes.position(6);
        bytes.limit(51);
        Image image = new Image(Image.Format.RGBA8, 4, 4, bytes, ColorSpace.Linear);
        image.setId(19);
        image.clearUpdateNeeded();
        TextureImage source = new TextureImage(new Texture2D(image), Access.ReadWrite);
        LegacyImageBindings<Storage> view = capture(0, source, new Storage(1));
        assertEquals(6, bytes.position());
        assertEquals(51, bytes.limit());
        bytes.reset();
        assertEquals(3, bytes.position());
        assertEquals(19, image.getId());
        assertFalse(image.isUpdateNeeded());
        assertTrue(source.clearUpdateNeeded(), "Capture must not consume the source dirty flag");
        bytes.put(0, (byte) 87);
        assertEquals(4, view.mipWidth());
        assertTrue(view.reads());
        assertTrue(view.writes());
    }

    @Test
    void eachExecutionWrapperIsFreshDirtyAndDoesNotMutateDeviceTexture() {
        TextureImage source = new TextureImage(texture(Texture.Type.TwoDimensional, Image.Format.R32F, 8, 8, 0, 0));
        LegacyImageBindings<Storage> view = capture(0, source, new Storage(1));
        Texture device = texture(Texture.Type.TwoDimensional, Image.Format.R32F, 8, 8, 0, 0);
        device.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        device.getImage().clearUpdateNeeded();
        TextureImage first = view.createExecutionTextureImage(key -> device);
        TextureImage second = view.createExecutionTextureImage(key -> device);
        assertNotSame(first, second);
        assertTrue(first.clearUpdateNeeded());
        assertTrue(second.clearUpdateNeeded());
        first.setAccess(Access.WriteOnly);
        first.setLayer(0);
        assertEquals(Access.ReadWrite, second.getAccess());
        assertEquals(-1, second.getLayer());
        assertEquals(Texture.MinFilter.NearestNoMipMaps, device.getMinFilter());
        assertFalse(device.getImage().isUpdateNeeded());
    }

    @Test
    void allocatedMipCountComesFromStorageRatherThanSourceIntent() {
        Texture texture = texture(Texture.Type.TwoDimensional, Image.Format.R32F, 17, 7, 0, 0);
        texture.setMinFilter(Texture.MinFilter.Trilinear);
        texture.getImage().setMipMapSizes(new int[]{476, 96, 16, 4, 4});
        TextureImage source = new TextureImage(texture, 2, -1, Access.ReadWrite);
        reject(source, new Storage(1));
        LegacyImageBindings<Storage> view = capture(0, source, new Storage(5));
        assertEquals(4, view.mipWidth());
        assertEquals(1, view.mipHeight());
        assertEquals(1, view.mipDepth());
        reject(source, new Storage(0));
        reject(source, new Storage(-1));
        reject(source, new Storage(6));
    }

    @Test
    void arrayLayerCountDoesNotShrinkAcrossMips() {
        Texture texture = texture(Texture.Type.TwoDimensionalArray, Image.Format.RGBA16F, 16, 8, 0, 7);
        LegacyImageBindings<Storage> view = capture(0, new TextureImage(texture, 3, 6), new Storage(4));
        assertEquals(7, view.layerCount());
        assertEquals(2, view.mipWidth());
        assertEquals(1, view.mipHeight());
        assertEquals(1, view.mipDepth());
        assertFalse(view.layered());
        view.validateNativeType(0x904D);
        LegacyImageBindings<Storage> all = capture(0, new TextureImage(texture, 3, -1), new Storage(4));
        all.validateNativeType(0x9053);
        reject(new TextureImage(texture, 3, 7), new Storage(4));
    }

    @Test
    void volumeLayerBoundsShrinkAtEachMip() {
        Texture texture = texture(Texture.Type.ThreeDimensional, Image.Format.R16F, 16, 8, 7, 0);
        LegacyImageBindings<Storage> view = capture(0, new TextureImage(texture, 1, 2), new Storage(4));
        assertEquals(3, view.layerCount());
        reject(new TextureImage(texture, 1, 3), new Storage(4));
        LegacyImageBindings<Storage> tail = capture(0, new TextureImage(texture, 3, 0), new Storage(4));
        assertEquals(1, tail.layerCount());
        reject(new TextureImage(texture, 3, 1), new Storage(4));
    }

    @Test
    void cubeViewsHaveSixFacesAndExactNativeShape() {
        Texture texture = texture(Texture.Type.CubeMap, Image.Format.RGBA8, 16, 16, 0, 0);
        LegacyImageBindings<Storage> cube = capture(0, new TextureImage(texture, 2, -1), new Storage(5));
        assertEquals(6, cube.layerCount());
        cube.validateNativeType(0x9050);
        LegacyImageBindings<Storage> face = capture(0, new TextureImage(texture, 2, 5), new Storage(5));
        face.validateNativeType(0x904D);
        reject(new TextureImage(texture, 2, 6), new Storage(5));
    }

    @Test
    void negativeLayerSentinelIsPreservedButTwoDimensionalShapeStaysTwoDimensional() {
        Texture texture = texture(Texture.Type.TwoDimensional, Image.Format.R32F, 4, 4, 0, 0);
        LegacyImageBindings<Storage> view = capture(0, new TextureImage(texture, 0, -7), new Storage(1));
        assertTrue(view.layered());
        assertEquals(-7, view.layer());
        view.validateNativeType(0x904D);
        assertEquals(-7, view.createExecutionTextureImage(key -> texture).getLayer());
        reject(new TextureImage(texture, 0, 1), new Storage(1));
    }

    @Test
    void multisampleTwoDimensionalAndArrayViewsRequireLevelZero() {
        Texture two = texture(Texture.Type.TwoDimensional, Image.Format.RGBA8, 16, 8, 0, 0);
        two.getImage().setMultiSamples(4);
        LegacyImageBindings<Storage> twoView = capture(0, new TextureImage(two), new Storage(1));
        twoView.validateNativeType(0x9055);
        assertThrows(IllegalArgumentException.class, () -> twoView.validateNativeType(0x904D));
        reject(new TextureImage(two, 1, -1), new Storage(2));
        reject(new TextureImage(two), new Storage(2));
        Texture array = texture(Texture.Type.TwoDimensionalArray, Image.Format.R32UI, 16, 8, 0, 3);
        array.getImage().setMultiSamples(4);
        LegacyImageBindings<Storage> all = capture(0, new TextureImage(array), new Storage(1));
        all.validateNativeType(0x906C);
        LegacyImageBindings<Storage> layer = capture(0, new TextureImage(array, 0, 2), new Storage(1));
        layer.validateNativeType(0x906B);
    }

    @Test
    void rejectsMalformedShapesBeforeResolvingStorage() {
        List<Texture> invalid = Arrays.asList(
                texture(Texture.Type.TwoDimensional, Image.Format.RGBA8, 0, 4, 0, 0),
                texture(Texture.Type.TwoDimensional, Image.Format.RGBA8, 4, -1, 0, 0),
                texture(Texture.Type.TwoDimensional, Image.Format.RGBA8, 4, 4, 2, 0),
                texture(Texture.Type.ThreeDimensional, Image.Format.RGBA16F, 4, 4, 0, 0),
                texture(Texture.Type.TwoDimensionalArray, Image.Format.RGBA8, 4, 4, 0, 0),
                texture(Texture.Type.TwoDimensionalArray, Image.Format.RGBA8, 4, 4, 2, 3),
                texture(Texture.Type.CubeMap, Image.Format.RGBA8, 4, 2, 0, 0));
        for (Texture texture : invalid) {
            assertThrows(IllegalArgumentException.class, () -> LegacyImageBindings.capture(
                    0, new TextureImage(texture), (image, type) -> {
                        fail("Invalid shape reached storage resolver");
                        return new Storage(1);
                    }, storage -> storage.mips, 8));
        }
    }

    @Test
    void rejectsMultisampleVolumeAndCube() {
        for (Texture.Type type : Arrays.asList(Texture.Type.ThreeDimensional, Texture.Type.CubeMap)) {
            Texture texture = texture(type, Image.Format.RGBA16F, 8, 8,
                    type == Texture.Type.ThreeDimensional ? 4 : 0, 0);
            texture.getImage().setMultiSamples(4);
            reject(new TextureImage(texture), new Storage(1));
        }
    }

    @Test
    void validatesPublishedImageUnitLimitWithoutCallingResolver() {
        TextureImage source = new TextureImage(texture(Texture.Type.TwoDimensional, Image.Format.R32F, 1, 1, 0, 0));
        int[][] invalid = {{-1, 8}, {8, 8}, {0, 0}, {0, -1}, {Integer.MAX_VALUE, 8}};
        for (int[] pair : invalid) {
            assertThrows(IllegalArgumentException.class, () -> LegacyImageBindings.capture(
                    pair[0], source, (image, type) -> {
                        fail("Invalid image unit reached storage resolver");
                        return new Storage(1);
                    }, storage -> storage.mips, pair[1]));
        }
        assertEquals(7, capture(7, source, new Storage(1)).unit());
    }

    @Test
    void rejectsColorConversionCompressedDepthAndUnsupportedPixelLayouts() {
        Image.Format[] invalid = {Image.Format.RGB8, Image.Format.RGB16F,
            Image.Format.RGB16F_to_RGB111110F, Image.Format.Depth32F,
            Image.Format.DXT1, Image.Format.BGRA8, Image.Format.Luminance8,
            Image.Format.RGB32UI};
        for (Image.Format format : invalid) {
            reject(new TextureImage(texture(Texture.Type.TwoDimensional, format, 8, 8, 0, 0)),
                    new Storage(1));
        }
        Texture texture = texture(Texture.Type.TwoDimensional, Image.Format.RGBA8, 8, 8, 0, 0);
        texture.getImage().setColorSpace(ColorSpace.sRGB);
        reject(new TextureImage(texture), new Storage(1));
        texture.getImage().setColorSpace(null);
        reject(new TextureImage(texture), new Storage(1));
    }

    @Test
    void acceptsAllDirectNumericFamiliesAndRejectsCrossFamilyTypes() {
        Image.Format[][] formats = {
            {Image.Format.RGBA8, Image.Format.R16F, Image.Format.RG16F, Image.Format.RGBA16F,
                Image.Format.R32F, Image.Format.RG32F, Image.Format.RGBA32F},
            {Image.Format.R8I, Image.Format.R16I, Image.Format.R32I, Image.Format.RG8I,
                Image.Format.RG16I, Image.Format.RG32I, Image.Format.RGBA8I,
                Image.Format.RGBA16I, Image.Format.RGBA32I},
            {Image.Format.R8UI, Image.Format.R16UI, Image.Format.R32UI, Image.Format.RG8UI,
                Image.Format.RG16UI, Image.Format.RG32UI, Image.Format.RGBA8UI,
                Image.Format.RGBA16UI, Image.Format.RGBA32UI}
        };
        int[] types = {0x904D, 0x9058, 0x9063};
        for (int family = 0; family < formats.length; family++) {
            for (Image.Format format : formats[family]) {
                LegacyImageBindings<Storage> view = capture(0, new TextureImage(
                        texture(Texture.Type.TwoDimensional, format, 8, 8, 0, 0)), new Storage(1));
                view.validateNativeType(types[family]);
                int wrong = types[(family + 1) % types.length];
                assertThrows(IllegalArgumentException.class, () -> view.validateNativeType(wrong));
                assertThrows(IllegalArgumentException.class, () -> view.validateNativeType(0x8B5E));
            }
        }
    }

    @Test
    void supportedNativeTypeOnlyAcceptsRepresentableImageEnums() {
        int[] bases = {0x904D, 0x904E, 0x9050, 0x9053, 0x9055, 0x9056};
        int[] offsets = {0, 0xB, 0x16};
        for (int base : bases) {
            for (int offset : offsets) {
                assertTrue(LegacyImageBindings.supportedNativeType(base + offset));
            }
        }
        int[] invalidBases = {0x904C, 0x904F, 0x9051, 0x9052, 0x9054};
        for (int base : invalidBases) {
            for (int offset : offsets) {
                assertFalse(LegacyImageBindings.supportedNativeType(base + offset));
            }
        }
        assertFalse(LegacyImageBindings.supportedNativeType(0));
        assertFalse(LegacyImageBindings.supportedNativeType(0x8B5E));
        assertFalse(LegacyImageBindings.supportedNativeType(Integer.MIN_VALUE));
        assertFalse(LegacyImageBindings.supportedNativeType(Integer.MAX_VALUE));
    }

    @Test
    void shaderAccessChecksKnownReadAndWriteRequirements() {
        Texture texture = texture(Texture.Type.TwoDimensional, Image.Format.R32F, 8, 8, 0, 0);
        for (Access access : Access.values()) {
            LegacyImageBindings<Storage> view = capture(0, new TextureImage(texture, access), new Storage(1));
            view.validateShaderAccess(false, false);
            if (access.isRead()) {
                view.validateShaderAccess(true, false);
            } else {
                assertThrows(IllegalArgumentException.class, () -> view.validateShaderAccess(true, false));
            }
            if (access.isWrite()) {
                view.validateShaderAccess(false, true);
            } else {
                assertThrows(IllegalArgumentException.class, () -> view.validateShaderAccess(false, true));
            }
            if (access != Access.ReadWrite) {
                assertThrows(IllegalArgumentException.class, () -> view.validateShaderAccess(true, true));
            } else {
                view.validateShaderAccess(true, true);
            }
        }
    }

    @Test
    void rejectsOverflowingStorageFootprint() {
        Texture huge = texture(Texture.Type.ThreeDimensional, Image.Format.RGBA32F,
                Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, 0);
        reject(new TextureImage(huge), new Storage(1));
    }

    @Test
    void rejectsDeviceStorageShapeFormatTypeAndSampleSubstitution() {
        Texture source = texture(Texture.Type.ThreeDimensional, Image.Format.RGBA16F, 8, 4, 2, 0);
        LegacyImageBindings<Storage> view = capture(0, new TextureImage(source), new Storage(1));
        List<Texture> invalid = Arrays.asList(
                texture(Texture.Type.TwoDimensional, Image.Format.RGBA16F, 8, 4, 0, 0),
                texture(Texture.Type.ThreeDimensional, Image.Format.RGBA32F, 8, 4, 2, 0),
                texture(Texture.Type.ThreeDimensional, Image.Format.RGBA16F, 9, 4, 2, 0),
                texture(Texture.Type.ThreeDimensional, Image.Format.RGBA16F, 8, 5, 2, 0),
                texture(Texture.Type.ThreeDimensional, Image.Format.RGBA16F, 8, 4, 3, 0));
        for (Texture texture : invalid) {
            assertThrows(IllegalArgumentException.class, () -> view.createExecutionTextureImage(key -> texture));
        }
        Texture device = texture(Texture.Type.ThreeDimensional, Image.Format.RGBA16F, 8, 4, 2, 0);
        device.getImage().setColorSpace(ColorSpace.sRGB);
        assertThrows(IllegalArgumentException.class, () -> view.createExecutionTextureImage(key -> device));
        device.getImage().setColorSpace(ColorSpace.Linear);
        device.getImage().setMultiSamples(4);
        assertThrows(IllegalArgumentException.class, () -> view.createExecutionTextureImage(key -> device));
    }

    @Test
    void rejectsDeviceArrayLayerSubstitutionAndNullResults() {
        Texture source = texture(Texture.Type.TwoDimensionalArray, Image.Format.RGBA8, 8, 4, 0, 3);
        LegacyImageBindings<Storage> view = capture(0, new TextureImage(source), new Storage(1));
        Texture device = texture(Texture.Type.TwoDimensionalArray, Image.Format.RGBA8, 8, 4, 0, 2);
        assertThrows(IllegalArgumentException.class, () -> view.createExecutionTextureImage(key -> device));
        assertThrows(NullPointerException.class, () -> view.createExecutionTextureImage(key -> null));
        assertThrows(NullPointerException.class, () -> view.createExecutionTextureImage(null));
        assertThrows(NullPointerException.class, () -> view.createExecutionTextureImage(key -> new TextureArray()));
    }

    @Test
    void doesNotHideResolverFailuresOrRetainPartialStorage() {
        Texture texture = texture(Texture.Type.TwoDimensional, Image.Format.R32F, 4, 4, 0, 0);
        TextureImage source = new TextureImage(texture);
        IllegalStateException failure = new IllegalStateException("reservation failed");
        assertSame(failure, assertThrows(IllegalStateException.class, () ->
                LegacyImageBindings.capture(0, source, (image, type) -> {
                    throw failure;
                }, storage -> 1, 8)));
        assertThrows(NullPointerException.class, () ->
                LegacyImageBindings.capture(0, source, (image, type) -> null, storage -> 1, 8));
        assertThrows(NullPointerException.class, () ->
                capture(0, new TextureImage(texture, 0, 0, null), new Storage(1)));
    }

    @Test
    void frozenBindingCanResolveOnDeviceThreadAfterProducerMutation() throws InterruptedException {
        Texture source = texture(Texture.Type.ThreeDimensional, Image.Format.RGBA16F, 8, 4, 2, 0);
        TextureImage sourceView = new TextureImage(source, Access.WriteOnly);
        Storage storage = new Storage(1);
        LegacyImageBindings<Storage> view = capture(2, sourceView, storage);
        sourceView.setAccess(Access.ReadOnly);
        source.setImage(null);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread device = new Thread(() -> {
            try {
                Texture execution = texture(Texture.Type.ThreeDimensional, Image.Format.RGBA16F, 8, 4, 2, 0);
                assertSame(storage, view.storage());
                assertEquals(Access.WriteOnly, view.createExecutionTextureImage(key -> execution).getAccess());
            } catch (Throwable problem) {
                failure.set(problem);
            }
        });
        device.start();
        device.join(5000);
        assertFalse(device.isAlive(), "Metadata-only resolution must complete");
        assertNull(failure.get());
    }

    private static LegacyImageBindings<Storage> capture(int unit, TextureImage source, Storage storage) {
        return LegacyImageBindings.capture(unit, source, (image, type) -> storage, key -> key.mips, 8);
    }

    private static void reject(TextureImage source, Storage storage) {
        assertThrows(IllegalArgumentException.class, () -> capture(0, source, storage));
    }

    private static Texture texture(Texture.Type type, Image.Format format,
            int width, int height, int depth, int layers) {
        ArrayList<ByteBuffer> planes = new ArrayList<>();
        for (int i = 0; i < layers; i++) {
            planes.add(null);
        }
        Image image = new Image(format, width, height, depth, planes, ColorSpace.Linear);
        Texture result;
        switch (type) {
            case ThreeDimensional:
                result = new Texture3D();
                break;
            case TwoDimensionalArray:
                result = new TextureArray();
                break;
            case CubeMap:
                result = new TextureCubeMap();
                break;
            default:
                result = new Texture2D();
                break;
        }
        result.setImage(image);
        return result;
    }

    private static final class Storage implements RGIResource {
        final int mips;

        Storage(int mips) {
            this.mips = mips;
        }
    }

    private static final class MetadataOnlyImage extends Image {
        MetadataOnlyImage(Format format, int width, int height, int depth) {
            super(format, width, height, depth, new ArrayList<>(), ColorSpace.Linear);
        }

        @Override
        public int getId() {
            throw new AssertionError("Producer native ID must not be read");
        }

        @Override
        public List<ByteBuffer> getData() {
            throw new AssertionError("Volume CPU planes must not be read");
        }

        @Override
        public ByteBuffer getData(int index) {
            throw new AssertionError("Volume CPU pixels must not be read");
        }

        @Override
        public long getContentRevision() {
            throw new AssertionError("GPU image view must not depend on a CPU content revision");
        }
    }
}
