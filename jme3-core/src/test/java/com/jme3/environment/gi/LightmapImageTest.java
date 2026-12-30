package com.jme3.environment.gi;

import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public class LightmapImageTest {
    @Test
    public void blocksAreIndependentAndRejectBadPayloads() throws Exception {
        byte[] pattern = new byte[136 * 136 * 8];
        byte[] packed = LightmapImage.pack(pattern);
        assertTrue(packed.length < pattern.length);
        assertArrayEquals(pattern, LightmapImage.unpack(packed, pattern.length));
        assertThrows(IOException.class, () -> LightmapImage.unpack(packed, pattern.length - 8));
        assertThrows(IOException.class, () -> LightmapImage.unpack(Arrays.copyOf(packed, packed.length - 1), pattern.length));
        assertThrows(IOException.class, () -> LightmapImage.unpack(Arrays.copyOf(packed, packed.length + 1), pattern.length));
        new Random(19).nextBytes(pattern);
        assertSame(pattern, LightmapImage.pack(pattern));
        assertArrayEquals(pattern, LightmapImage.unpack(pattern, pattern.length));
    }

    @Test
    public void exportPreservesPartialMipChainsAndDoesNotChangeTheResidentTexture() throws Exception {
        int[] sizes = {512 * 256 * 8, 256 * 128 * 8};
        byte[] bytes = new byte[sizes[0] + sizes[1]];
        new Random(81).nextBytes(bytes);
        Arrays.fill(bytes, 32, sizes[0], (byte) 123);
        Image original = new Image(Image.Format.RGBA16F, 256, 512, BufferUtils.createByteBuffer(bytes), sizes, ColorSpace.Linear);
        Texture2D source = new Texture2D(original);
        original.getData(0).position(8);
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        new BinaryExporter().save(new ProbeLightmapAsset(source, true), stream);
        assertTrue(stream.size() < bytes.length / 2);
        assertSame(original, source.getImage());
        assertEquals(8, original.getData(0).position());
        ProbeLightmapAsset restored = (ProbeLightmapAsset) new BinaryImporter().load(stream.toByteArray());
        assertTrue(restored.hasSkyBand());
        Image result = restored.getTexture().getImage();
        assertEquals(Image.Format.RGBA16F, result.getFormat());
        assertEquals(ColorSpace.Linear, result.getColorSpace());
        assertArrayEquals(sizes, result.getMipMapSizes());
        assertEquals(BufferUtils.createByteBuffer(bytes), result.getData(0));
    }
}
