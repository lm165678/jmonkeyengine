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
import com.jme3.texture.Texture2D;
import com.jme3.texture.Texture3D;
import com.jme3.texture.TextureArray;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.image.ColorSpace;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyTextureSnapshotTest {
    @Test
    void samplingStateIsFrozenAndStorageIsResolvedWithoutSourceObjects() {
        Image original = image(1);
        Texture source = new Texture2D(original);
        source.setName("captured");
        source.setMinFilter(Texture.MinFilter.Trilinear);
        source.setMagFilter(Texture.MagFilter.Nearest);
        source.setShadowCompareMode(Texture.ShadowCompareMode.GreaterOrEqual);
        source.setAnisotropicFilter(8);
        source.setWrap(Texture.WrapAxis.S, Texture.WrapMode.Repeat);
        source.setWrap(Texture.WrapAxis.T, Texture.WrapMode.MirroredRepeat);
        Object version = new Object();
        LegacyTextureSnapshot<Object> frozen = LegacyTextureSnapshot.capture(source, (value, type) -> {
            assertSame(original, value);
            assertEquals(Texture.Type.TwoDimensional, type);
            return version;
        });
        assertTrue(frozen.matches(source, version));
        assertFalse(frozen.matches(source, new Object()));
        source.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        assertFalse(frozen.matches(source, version));
        source.setMagFilter(Texture.MagFilter.Bilinear);
        source.setShadowCompareMode(Texture.ShadowCompareMode.Off);
        source.setAnisotropicFilter(1);
        source.setWrap(Texture.WrapMode.EdgeClamp);
        source.setName("changed");
        source.setImage(image(1));
        Image execution = image(1);
        Texture restored = frozen.createExecutionTexture(value -> {
            assertSame(version, value);
            return execution;
        });
        assertSame(execution, restored.getImage());
        assertNotSame(original, restored.getImage());
        assertEquals(-1, execution.getId());
        assertEquals("captured", restored.getName());
        assertEquals(Texture.MinFilter.Trilinear, restored.getMinFilter());
        assertEquals(Texture.MagFilter.Nearest, restored.getMagFilter());
        assertEquals(Texture.ShadowCompareMode.GreaterOrEqual, restored.getShadowCompareMode());
        assertEquals(8, restored.getAnisotropicFilter());
        assertEquals(Texture.WrapMode.Repeat, restored.getWrap(Texture.WrapAxis.S));
        assertEquals(Texture.WrapMode.MirroredRepeat, restored.getWrap(Texture.WrapAxis.T));
        assertTrue(execution.isGeneratedMipmapsRequired());
    }

    @Test
    void allLegacyTextureDimensionsKeepIndependentWrappersAndSharedStorage() {
        Texture[] sources = {new Texture2D(), new Texture3D(), new TextureCubeMap(), new TextureArray()};
        for (Texture source : sources) {
            Image storage = image(source.getType() == Texture.Type.CubeMap ? 6
                    : source.getType() == Texture.Type.TwoDimensionalArray ? 4 : 1);
            source.setImage(storage);
            source.setWrap(Texture.WrapAxis.S, Texture.WrapMode.Repeat);
            boolean threeAxes = source instanceof Texture3D || source instanceof TextureCubeMap;
            if (threeAxes) {
                source.setWrap(Texture.WrapAxis.R, Texture.WrapMode.MirroredRepeat);
            }
            LegacyTextureSnapshot<Image> frozen = LegacyTextureSnapshot.capture(source, (value, type) -> value);
            Texture first = frozen.createExecutionTexture(value -> value);
            Texture second = frozen.createExecutionTexture(value -> value);
            assertEquals(source.getClass(), first.getClass());
            assertNotSame(source, first);
            assertNotSame(first, second);
            assertSame(storage, first.getImage());
            assertSame(storage, second.getImage());
            if (threeAxes) {
                assertEquals(Texture.WrapMode.MirroredRepeat, first.getWrap(Texture.WrapAxis.R));
            }
        }
    }

    @Test
    void resolverRejectsIncompatibleStorageIncludingArrayLayersAndColorSpace() {
        TextureArray source = new TextureArray();
        source.setImage(image(4));
        LegacyTextureSnapshot<Integer> frozen = LegacyTextureSnapshot.capture(source, (value, type) -> 7);
        assertThrows(IllegalArgumentException.class, () -> frozen.createExecutionTexture(value -> image(1)));
        Image wrongWidth = image(4);
        wrongWidth.setWidth(8);
        assertThrows(IllegalArgumentException.class, () -> frozen.createExecutionTexture(value -> wrongWidth));
        Image wrongColor = image(4);
        wrongColor.setColorSpace(ColorSpace.sRGB);
        assertThrows(IllegalArgumentException.class, () -> frozen.createExecutionTexture(value -> wrongColor));
        assertThrows(NullPointerException.class, () -> frozen.createExecutionTexture(value -> null));
        assertThrows(NullPointerException.class, () -> LegacyTextureSnapshot.capture(source, (value, type) -> null));
    }

    private static Image image(int planes) {
        ArrayList<ByteBuffer> data = new ArrayList<>();
        for (int i = 0; i < planes; i++) {
            data.add(null);
        }
        return new Image(Image.Format.RGBA8, 2, 2, 2, data, ColorSpace.Linear);
    }
}
