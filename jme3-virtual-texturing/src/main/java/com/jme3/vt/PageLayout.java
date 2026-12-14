package com.jme3.vt;

import com.jme3.renderer.Caps;
import com.jme3.texture.Image;
import java.util.Set;

/**
 * Dense row-major page levels, finest first. Each side has one BC block of
 * gutter. When a disk source supplies mip levels smaller than the final
 * regular tile, the last page level holds all those mips in a single tile.
 */
public final class PageLayout {
    public static final int TILE = 128;
    public static final int BORDER = 4;
    public static final int STRIDE = TILE + 2 * BORDER;
    /** Interior texels per tile. The physical stride includes two BC gutters. */
    public final int pageSize;
    public final int stride;
    final int pageShift;
    public final int width;
    public final int height;
    public final Image.Format format;
    public final int levels;
    public final int count;
    public final int bytes;
    final int block;
    final int unit;
    final int tailMips;
    private final int[] offsets;

    public PageLayout(int width, int height, Image.Format format) {
        this(width, height, format, 0);
    }

    PageLayout(int width, int height, Image.Format format, int tailMips) {
        this(width, height, format, tailMips, TILE);
    }

    static int checkSize(int size) {
        if (size != 64 && size != TILE && size != 256) {
            throw new IllegalArgumentException("Expected a VT page size of 64, 128 or 256");
        }
        return size;
    }

    PageLayout(int width, int height, Image.Format format, int tailMips, int pageSize) {
        this.pageSize = checkSize(pageSize);
        stride = pageSize + 2 * BORDER;
        pageShift = Integer.numberOfTrailingZeros(pageSize);
        if (width <= 0 || height <= 0 || Integer.bitCount(width) != 1
                || Integer.bitCount(height) != 1 || Math.max(width, height) > 262144) {
            throw new IllegalArgumentException("VT requires power-of-two dimensions up to 262144");
        }
        if (compression(format) == null && format != Image.Format.RGBA8
                && format != Image.Format.RGBA16F && format != Image.Format.RGBA32F) {
            throw new IllegalArgumentException("Unsupported tile format " + format);
        }
        this.width = width;
        this.height = height;
        this.format = format;
        block = format.isCompressed() ? 4 : 1;
        unit = block * block * format.getBitsPerPixel() / 8;
        bytes = stride / block * (stride / block) * unit;
        int lastMip = Integer.numberOfTrailingZeros(Math.max(width, height));
        if (tailMips < 0 || tailMips > Math.min(pageShift, lastMip) || tailMips > 0 && !format.isCompressed()) {
            throw new IllegalArgumentException("Invalid BC tail length");
        }
        this.tailMips = tailMips;
        levels = 1 + Math.max(0, lastMip - pageShift) + (tailMips > 0 ? 1 : 0);
        offsets = new int[levels];
        int pages = 0;
        for (int level = 0; level < levels; level++) {
            offsets[level] = pages;
            pages += columns(level) * rows(level);
        }
        count = pages;
    }

    private static Caps compression(Image.Format format) {
        switch (format) {
            case DXT1:
            case DXT1A:
            case DXT3:
            case DXT5:
                return Caps.TextureCompressionS3TC;
            case RGTC1:
            case RGTC2:
            case SIGNED_RGTC1:
            case SIGNED_RGTC2:
                return Caps.TextureCompressionRGTC;
            case BC6H_SF16:
            case BC6H_UF16:
            case BC7_UNORM:
            case BC7_UNORM_SRGB:
                return Caps.TextureCompressionBPTC;
            default:
                return null;
        }
    }

    boolean supported(Set<Caps> caps) {
        Caps required = compression(format);
        return required == null || caps.contains(required);
    }

    public int columns(int level) {
        return Math.max(1, (width >> level) / pageSize);
    }

    public int rows(int level) {
        return Math.max(1, (height >> level) / pageSize);
    }

    public int index(int level, int x, int y) {
        if (level < 0 || level >= levels || x < 0 || x >= columns(level) || y < 0 || y >= rows(level)) {
            throw new IndexOutOfBoundsException("Invalid VT coordinates");
        }
        return offsets[level] + y * columns(level) + x;
    }

    public int level(int index) {
        if (index < 0 || index >= count) {
            throw new IndexOutOfBoundsException("Invalid tile " + index);
        }
        int level = levels - 1;
        while (index < offsets[level]) {
            level--;
        }
        return level;
    }

    public int x(int index) {
        int level = level(index);
        return (index - offsets[level]) % columns(level);
    }

    public int y(int index) {
        int level = level(index);
        return (index - offsets[level]) / columns(level);
    }

    public int parent(int index) {
        int next = level(index) + 1;
        return next == levels ? index : index(next, x(index) / 2, y(index) / 2);
    }
}
