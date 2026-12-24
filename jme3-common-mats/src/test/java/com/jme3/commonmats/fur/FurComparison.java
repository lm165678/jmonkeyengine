package com.jme3.commonmats.fur;

import com.jme3.renderer.Camera;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import javax.imageio.ImageIO;

/** Writes adjacent snapshots from bottom-up RGBA8 framebuffer readbacks. */
final class FurComparison {
    private final int width;
    private final int height;
    private final BufferedImage strip;
    private final File output;
    private int offset;

    FurComparison(Camera camera, int columns, String name) {
        width = camera.getWidth();
        height = camera.getHeight();
        strip = new BufferedImage(columns * width, height, BufferedImage.TYPE_INT_RGB);
        output = new File("build", name);
    }

    void append(ByteBuffer pixels) {
        for (int p = 0; p < width * height; p++) {
            int i = p * 4;
            int rgb = ((pixels.get(i) & 255) << 16) | ((pixels.get(i + 1) & 255) << 8)
                    | (pixels.get(i + 2) & 255);
            strip.setRGB(offset + p % width, height - 1 - p / width, rgb);
        }
        offset += width;
        if (offset == strip.getWidth()) {
            try {
                ImageIO.write(strip, "png", output);
            } catch (IOException e) {
                throw new IllegalStateException("Cannot save fur comparison", e);
            }
        }
    }
}
