/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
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
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyImageVersionTest {
    @Test
    void unchangedSmallUploadsReuseOnlyAfterFullByteComparisonWithoutMutatingSourceOrSnapshot() {
        ByteBuffer pixels = ByteBuffer.allocate(16);
        pixels.put(15, (byte) 31);
        Image source = image(pixels);
        LegacyImageVersion version = LegacyImageVersion.capture(source, Texture.Type.TwoDimensional, 16);
        long frozenRevision = version.snapshot.sourceRevision();
        pixels.position(3).limit(8);
        source.setUpdateNeeded();
        assertFalse(version.matches(source, Texture.Type.TwoDimensional));
        assertTrue(version.reuseUnchangedPixels(source, Texture.Type.TwoDimensional));
        assertTrue(version.matches(source, Texture.Type.TwoDimensional));
        assertTrue(source.isUpdateNeeded());
        assertEquals(3, pixels.position());
        assertEquals(8, pixels.limit());
        assertEquals(frozenRevision, version.snapshot.sourceRevision());
        ByteBuffer whole = pixels.duplicate();
        whole.clear();
        whole.put(15, (byte) 32);
        source.setUpdateNeeded();
        assertFalse(version.reuseUnchangedPixels(source, Texture.Type.TwoDimensional));
        assertFalse(version.matches(source, Texture.Type.TwoDimensional));
        assertEquals(3, pixels.position());
        assertEquals(8, pixels.limit());
    }

    @Test
    void gpuWritesAndLargePayloadsPreventContentBasedVersionReuse() {
        Image source = image(ByteBuffer.allocate(16));
        LegacyImageVersion version = LegacyImageVersion.capture(source, Texture.Type.TwoDimensional, 16);
        version.define(0, 0, -1, -1);
        source.setUpdateNeeded();
        assertFalse(version.reuseUnchangedPixels(source, Texture.Type.TwoDimensional));
        Image large = new Image(Image.Format.RGBA8, 256, 256, ByteBuffer.allocate(256 * 256 * 4), ColorSpace.Linear);
        LegacyImageVersion big = LegacyImageVersion.capture(large, Texture.Type.TwoDimensional, 256 * 256 * 4);
        large.setUpdateNeeded();
        assertFalse(big.reuseUnchangedPixels(large, Texture.Type.TwoDimensional));
    }

    @Test
    void dirtyStateDoesNotForceCopiesAndMarkedChangesCreateIndependentPayloads() {
        ByteBuffer pixels = ByteBuffer.allocate(16);
        pixels.put(0, (byte) 23);
        Image source = image(pixels);
        LegacyImageVersion first = LegacyImageVersion.capture(source, Texture.Type.TwoDimensional, 16);
        assertTrue(source.isUpdateNeeded());
        assertTrue(first.matches(source, Texture.Type.TwoDimensional));
        source.clearUpdateNeeded();
        assertTrue(first.matches(source, Texture.Type.TwoDimensional));
        source.setId(42);
        assertTrue(first.matches(source, Texture.Type.TwoDimensional));
        pixels.put(0, (byte) 89);
        source.setUpdateNeeded();
        assertFalse(first.matches(source, Texture.Type.TwoDimensional));
        LegacyImageVersion second = LegacyImageVersion.capture(source, Texture.Type.TwoDimensional, 16);
        Image originalCopy = first.snapshot.createExecutionImage();
        Image changedCopy = second.snapshot.createExecutionImage();
        try {
            assertEquals(23, originalCopy.getData(0).get(0));
            assertEquals(89, changedCopy.getData(0).get(0));
            assertEquals(-1, originalCopy.getId());
        } finally {
            BufferUtils.destroyDirectBuffer(originalCopy.getData(0));
            BufferUtils.destroyDirectBuffer(changedCopy.getData(0));
        }
    }

    @Test
    void metadataAndDataDirectoryChangesInvalidateEvenWithoutRevisionChange() {
        Image source = image(ByteBuffer.allocate(16));
        LegacyImageVersion version = LegacyImageVersion.capture(source, Texture.Type.TwoDimensional, 16);
        long revision = source.getContentRevision();
        source.setColorSpace(ColorSpace.sRGB);
        assertEquals(revision, source.getContentRevision());
        assertFalse(version.matches(source, Texture.Type.TwoDimensional));
        source.setColorSpace(ColorSpace.Linear);
        assertTrue(version.matches(source, Texture.Type.TwoDimensional));
        source.getData().set(0, ByteBuffer.allocate(16));
        assertEquals(revision, source.getContentRevision());
        assertFalse(version.matches(source, Texture.Type.TwoDimensional));
        assertFalse(version.matches(null, Texture.Type.TwoDimensional));
    }

    @Test
    void sourceIdentityTypeAndPayloadBudgetArePartOfTheVersionContract() {
        Image source = image(ByteBuffer.allocate(16));
        LegacyImageVersion version = LegacyImageVersion.capture(source, Texture.Type.TwoDimensional, 16);
        assertFalse(version.matches(image(source.getData(0)), Texture.Type.TwoDimensional));
        assertFalse(version.matches(source, Texture.Type.TwoDimensionalArray));
        assertThrows(IllegalArgumentException.class,
                () -> LegacyImageVersion.capture(source, Texture.Type.TwoDimensional, 15));
        new com.jme3.texture.Texture2D(source).setMinFilter(Texture.MinFilter.Trilinear);
        assertFalse(version.matches(source, Texture.Type.TwoDimensional));
    }

    private static Image image(ByteBuffer pixels) {
        return new Image(Image.Format.RGBA8, 2, 2, pixels, ColorSpace.Linear);
    }
}
