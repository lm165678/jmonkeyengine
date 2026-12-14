package com.jme3.vt;

import com.jme3.renderer.Renderer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;

/** Allocate fine indirection rows only for regions represented in a pool. */
final class PageTable {
    private final Map<Integer, Integer> leaves = new HashMap<>();
    private final ArrayDeque<Integer> free = new ArrayDeque<>();
    private final BitSet dirty = new BitSet();
    private final int[] refs;
    private final ByteBuffer pixels;
    final AtlasTexture texture;
    final boolean direct;

    PageTable(int pages, int slots) {
        // Up to 1 MiB, use one fetch instead of two dependent texture reads.
        direct = pages <= 262144;
        int directory = direct ? 0 : (pages + 65535) >> 16;
        int rows = direct ? (pages + 255) >> 8 : directory + Math.min(slots, (pages + 255) >> 8);
        if (pages <= 0 || pages > (1 << 24) || rows > 16384) {
            throw new IllegalArgumentException("VT table exceeds capacity");
        }
        refs = new int[rows];
        for (int i = directory; !direct && i < rows; i++) {
            free.add(i);
        }
        pixels = BufferUtils.createByteBuffer(rows * 1024);
        texture = new AtlasTexture(new Image(Image.Format.RGBA8, 256, rows, pixels, ColorSpace.Linear));
        texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        texture.setMagFilter(Texture.MagFilter.Nearest);
    }

    void map(int page, int x, int y) {
        if (direct) {
            put(page, x, y, 255);
            return;
        }
        int region = page >> 8;
        Integer row = leaves.get(region);
        if (row == null) {
            row = free.removeFirst();
            leaves.put(region, row);
            put(region, row, row >> 8, 255);
        }
        put(row * 256 + (page & 255), x, y, 255);
        refs[row]++;
    }

    void remove(int page) {
        if (direct) {
            put(page, 0, 0, 0);
            return;
        }
        int region = page >> 8;
        int row = leaves.get(region);
        put(row * 256 + (page & 255), 0, 0, 0);
        if (--refs[row] == 0) {
            leaves.remove(region);
            free.addLast(row);
            put(region, 0, 0, 0);
        }
    }

    private void put(int id, int x, int y, int valid) {
        int offset = id * 4;
        pixels.put(offset, (byte) x);
        pixels.put(offset + 1, (byte) y);
        pixels.put(offset + 3, (byte) valid);
        dirty.set(id >> 8);
    }

    void publish(Renderer renderer) {
        for (int row = dirty.nextSetBit(0); row >= 0; ) {
            int end = dirty.nextClearBit(row);
            renderer.modifyTexture(texture, texture.getImage(), 0, row, 0, row, 256, end - row);
            row = dirty.nextSetBit(end);
        }
        dirty.clear();
    }
}
