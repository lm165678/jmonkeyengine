package com.jme3.scene.plugins.sdf;

import com.jme3.math.Vector3f;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.RendererException;
import com.jme3.renderer.TextureUnitException;
import com.jme3.scene.Spatial;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture3D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Near-field refinement for the nearest eight distinct bakes.
 * One sampler. Slot edges are clamped to texel centers in SdfGiTrace.
 * Limit each axis to 64 samples, preserving endpoints. The decimated grid
 * includes a half-source-cell diagonal allowance for nearest sample placement.
 */
final class SdfGiLocalPool {
    static final int SLOT = 64;
    static final int EDGE = 2 * SLOT;
    private static final int PAGE_COUNT = 8;
    private static final int UPLOAD_LIMIT = 2;
    private final Map<SdfVolume, Integer> pages = new IdentityHashMap<>();
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(EDGE * EDGE * EDGE * 4);
    private final ByteBuffer block = BufferUtils.createByteBuffer(SLOT * SLOT * SLOT * 4);
    final Texture3D texture;
    private Renderer submittedTo;
    private long revision;
    boolean pending;

    SdfGiLocalPool() {
        ArrayList<ByteBuffer> buffers = new ArrayList<>();
        buffers.add(pixels);
        texture = new Texture3D(new Image(Image.Format.R32F, EDGE, EDGE, EDGE, buffers, ColorSpace.Linear));
        texture.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        texture.setMagFilter(Texture.MagFilter.Bilinear);
        texture.setWrap(Texture.WrapMode.EdgeClamp);
    }

    int slot(SdfVolume volume) {
        return pages.getOrDefault(volume, -1);
    }

    static int intervals(int samples) {
        return Math.min(SLOT, samples) - 1;
    }

    static float margin(SdfVolume volume) {
        float margin = volume.getInterpolationMargin();
        if (volume.getSizeX() > SLOT || volume.getSizeY() > SLOT || volume.getSizeZ() > SLOT) {
            Vector3f spacing = volume.getMax().subtractLocal(volume.getMin());
            spacing.x /= intervals(volume.getSizeX());
            spacing.y /= intervals(volume.getSizeY());
            spacing.z /= intervals(volume.getSizeZ());
            margin += .5f * spacing.length();
        }
        return margin;
    }

    private static int[] indices(int samples) {
        int intervals = intervals(samples);
        int[] source = new int[intervals + 1];
        for (int i = 0; i <= intervals; i++) {
            source[i] = (i * (samples - 1) + intervals / 2) / intervals;
        }
        return source;
    }

    long update(Renderer renderer, List<Spatial> ordered) {
        List<SdfVolume> wanted = new ArrayList<>(PAGE_COUNT);
        for (Spatial spatial : ordered) {
            SdfVolume volume = spatial.getUserData(SdfVolume.USER_DATA_KEY);
            if (!wanted.contains(volume)) {
                wanted.add(volume);
                if (wanted.size() == PAGE_COUNT) {
                    break;
                }
            }
        }
        pages.keySet().retainAll(wanted);
        BitSet used = new BitSet(PAGE_COUNT);
        pages.values().forEach(used::set);
        int admitted = 0;
        pending = false;
        long bytes = 0;
        Image image = texture.getImage();
        boolean whole = renderer != submittedTo || revision != image.getContentRevision();
        for (SdfVolume volume : wanted) {
            if (pages.containsKey(volume)) {
                continue;
            }
            if (admitted >= UPLOAD_LIMIT) {
                pending = true;
                break;
            }
            int slot = used.nextClearBit(0);
            int x = (slot & 1) * SLOT;
            int y = ((slot >> 1) & 1) * SLOT;
            int z = (slot >> 2) * SLOT;
            int[] columns = indices(volume.getSizeX());
            int[] rows = indices(volume.getSizeY());
            int[] slices = indices(volume.getSizeZ());
            int w = columns.length;
            int h = rows.length;
            int d = slices.length;
            block.clear();
            for (int k = 0; k < d; k++) {
                for (int j = 0; j < h; j++) {
                    int offset = 4 * (x + EDGE * (y + j + EDGE * (z + k)));
                    for (int i = 0; i < w; i++) {
                        float value = volume.getDistance(columns[i], rows[j], slices[k]);
                        block.putFloat(value);
                        pixels.putFloat(offset + i * 4, value);
                    }
                }
            }
            block.flip();
            if (!whole) {
                try {
                    renderer.updateTexture3DRegion(texture, x, y, z, w, h, d, block);
                    bytes += (long) w * h * d * 4;
                } catch (UnsupportedOperationException unsupported) {
                    whole = true;
                }
            }
            used.set(slot);
            pages.put(volume, slot);
            admitted++;
        }
        if (whole) {
            image.setUpdateNeeded();
            try {
                renderer.setTexture(0, texture);
            } catch (TextureUnitException failure) {
                throw new RendererException(failure);
            }
            submittedTo = renderer;
            revision = image.getContentRevision();
            bytes += pixels.capacity();
        }
        return bytes;
    }
}
