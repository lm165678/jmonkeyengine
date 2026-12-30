package com.jme3.vt;

import com.jme3.texture.Image;
import com.jme3.environment.gi.LightmapImage;
import com.jme3.environment.gi.ProbeLightmapAsset;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.texture.plugins.DDSLoader;
import com.jme3.texture.plugins.DXTFlipper;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.io.BufferedInputStream;
import java.io.DataOutputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.zip.CRC32;

/**
 * Seekable GPU-native pages. HDR lightmaps use independent lossless frames
 * with a length table at EOF. Only the requested tile is decoded on the
 * streaming worker. DDS pages keep their existing fixed stride.
 * Rebuilding a version 1 pack upgrades it atomically to include any supplied
 * BC mip tail. Old packs remain readable until rebuilt.
 * <pre>{@code
 * // 第一步：在后台为已有 Lightmap 创建或升级 .j3o.vt，原文件不变。
 * PagePack.build(assets.resolve("GI/Lightmaps/floor.j3o"));
 * // 第二步：普通 DDS 继续按原格式打包。
 * PagePack.build(assets.resolve("Textures/road.dds"));
 * // 第三步：验证粗 mip，运行时由 VirtualTextures 管理读取和释放。
 * try (PagePack pack = PagePack.open(assets.resolve("Textures/road.dds"))) {
 *     PageLayout layout = pack.layout();
 *     pack.read(layout.count - 1, ByteBuffer.allocateDirect(layout.bytes));
 * }
 * }</pre>
 */
public final class PagePack implements PageSource {
    private static final long ORIGINAL = 0x4a4d455654000001L;
    private static final long FIXED = 0x4a4d455654000002L;
    private static final long MAGIC = 0x4a4d455654000003L;
    private static final long LIGHTMAP = 0x4a4d455654000004L;
    private final long[] pageOffsets;
    private static final int HEADER = 64;
    private final FileChannel channel;
    private final PageLayout layout;
    private final boolean original;
    private final boolean normalVariance;
    final int storedLevels;

    private PagePack(FileChannel channel, PageLayout layout, int storedLevels, boolean original,
            boolean normalVariance, long[] pageOffsets) {
        this.pageOffsets = pageOffsets;
        this.channel = channel;
        this.layout = layout;
        this.storedLevels = storedLevels;
        this.original = original;
        this.normalVariance = normalVariance;
    }

    public static Path path(Path source) {
        return source.resolveSibling(source.getFileName() + ".vt");
    }

    /**
     * Reject stale, truncated and incompatible packs before registering a material.
     * The sibling path locates the pack. Freshness uses source size and modification
     * time, not a content hash. Bakers replacing a file must update its timestamp.
     */
    public static PagePack open(Path source) throws IOException {
        FileChannel channel = FileChannel.open(path(source));
        try {
            ByteBuffer header = ByteBuffer.allocate(HEADER);
            load(channel, 0, header);
            header.flip();
            long magic = header.getLong();
            boolean packed = magic == LIGHTMAP;
            boolean variablePageSize = packed || magic == MAGIC;
            if ((!packed && magic != MAGIC && magic != FIXED && magic != ORIGINAL) || header.getLong() != Files.size(source)
                    || !matchesTimestamp(source, header.getLong())) {
                throw new IOException("Obsolete VT pack for " + source);
            }
            int width = header.getInt();
            int height = header.getInt();
            int length = header.getInt();
            if (length <= 0 || length > (variablePageSize ? 52 : 56) - header.position()) {
                throw new IOException("Invalid VT format length");
            }
            byte[] name = new byte[length];
            header.get(name);
            int tailMips = magic == ORIGINAL ? 0 : header.getInt(56);
            PageLayout layout = new PageLayout(width, height, Image.Format.valueOf(
                    new String(name, java.nio.charset.StandardCharsets.US_ASCII)), tailMips,
                    variablePageSize ? header.getInt(52) : PageLayout.TILE);
            int levels = header.getInt(60);
            if (levels == 0) {
                levels = layout.levels;
            }
            if (levels < 1 || levels > layout.levels || tailMips > 0 && levels != layout.levels) {
                throw new IOException("Invalid VT mip count");
            }
            int stored = levels == layout.levels ? layout.count : layout.index(levels, 0, 0);
            long[] offsets = null;
            if (packed) {
                if (!isLightmap(source) || layout.format != Image.Format.RGBA16F || tailMips != 0
                        || width > 16384 || height > 16384) {
                    throw new IOException("Invalid packed lightmap header");
                }
                long end = channel.size() - (long) stored * Integer.BYTES;
                if (end < HEADER + 5L * stored) {
                    throw new IOException("Truncated lightmap page table");
                }
                ByteBuffer lengths = ByteBuffer.allocate(stored * Integer.BYTES);
                load(channel, end, lengths);
                lengths.flip();
                offsets = new long[stored + 1];
                offsets[0] = HEADER;
                for (int i = 0; i < stored; i++) {
                    int lengthBytes = lengths.getInt();
                    if (lengthBytes <= 0 || lengthBytes > layout.bytes) {
                        throw new IOException("Invalid lightmap page size");
                    }
                    offsets[i + 1] = offsets[i] + lengthBytes + Integer.BYTES;
                }
                if (offsets[stored] != end) {
                    throw new IOException("Inconsistent lightmap offsets");
                }
            } else if (channel.size() != HEADER + (long) stored * (layout.bytes + 4)) {
                throw new IOException("Wrong VT pack length for " + source);
            }
            return new PagePack(channel, layout, levels, magic == ORIGINAL,
                    magic == MAGIC && layout.format == Image.Format.DXT5 && header.getInt(48) == 0x31564e4a, offsets);
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw new IOException("Cannot open VT pack for " + source, e);
        }
    }

    private static boolean matchesTimestamp(Path source, long stamp) throws IOException {
        long stored = Files.getLastModifiedTime(source).toMillis();
        // ZIP's DOS timestamps may round down to a two-second boundary.
        return stamp == stored || ("jar".equals(source.getFileSystem().provider().getScheme())
                && stored == stamp - Math.floorMod(stamp, 2000L));
    }

    private static void load(FileChannel channel, long offset, ByteBuffer dst) throws IOException {
        while (dst.hasRemaining()) {
            int n = channel.read(dst, offset);
            if (n <= 0) {
                throw new IOException("Short VT page");
            }
            offset += n;
        }
    }

    @Override
    public PageLayout layout() {
        return layout;
    }

    // Use only the interior of the coarsest regular tile as a temporary
    // ordinary texture. The page atlas itself always keeps its original rows.
    Image preview(boolean flipY) throws IOException {
        if (storedLevels != layout.levels || !layout.format.isCompressed()) {
            throw new IOException("Expected a complete BC mip chain");
        }
        int level = layout.levels - (layout.tailMips > 0 ? 2 : 1);
        int width = Math.max(1, layout.width >> level);
        int height = Math.max(1, layout.height >> level);
        int rows = (height + 3) / 4;
        int stride = layout.stride / 4 * layout.unit;
        int length = (width + 3) / 4 * layout.unit;
        ByteBuffer data = BufferUtils.createByteBuffer(rows * length);
        ByteBuffer tile = ByteBuffer.allocate(layout.bytes);
        read(layout.index(level, 0, 0), tile);
        for (int row = 0; row < rows; row++) {
            int offset = (row + 1) * stride + layout.unit;
            tile.limit(offset + length).position(offset);
            data.put(tile);
        }
        data.flip();
        if (flipY) {
            data = DXTFlipper.flipDXT(data, width, height, layout.format);
            if (data == null) {
                throw new IOException("Cannot flip this BC format");
            }
        }
        Image image = new Image(layout.format, width, height, data,
                normalVariance ? ColorSpace.Linear : ColorSpace.sRGB);
        image.setNormalVariance(normalVariance);
        return image;
    }

    @Override
    public void read(int index, ByteBuffer destination) throws IOException {
        read(index, destination, false);
    }

    void read(int index, ByteBuffer destination, boolean scratch) throws IOException {
        if (layout.level(index) >= storedLevels) {
            throw new IOException("No authored mip at " + index);
        }
        long address = HEADER + (long) index * (layout.bytes + 4);
        ByteBuffer data = destination.slice();
        if (data.remaining() < layout.bytes) {
            throw new java.nio.BufferOverflowException();
        }
        if (pageOffsets != null) {
            int length = (int) (pageOffsets[index + 1] - pageOffsets[index]) - Integer.BYTES;
            byte[] payload = new byte[length];
            load(channel, pageOffsets[index], ByteBuffer.wrap(payload));
            ByteBuffer checksum = ByteBuffer.allocate(Integer.BYTES);
            load(channel, pageOffsets[index] + length, checksum);
            byte[] raw = LightmapImage.unpack(payload, layout.bytes);
            CRC32 crc = new CRC32();
            crc.update(raw);
            if (checksum.getInt(0) != (int) crc.getValue()) {
                throw new IOException("Checksum failed for lightmap page " + index);
            }
            destination.put(raw);
            return;
        }
        // The worker buffer reserves a trailing word to fetch the CRC in the same IO.
        boolean combined = scratch && data.remaining() >= layout.bytes + 4;
        data.limit(layout.bytes + (combined ? 4 : 0));
        load(channel, address, data);
        data.flip();
        int expected;
        if (combined) {
            expected = data.getInt(layout.bytes);
            data.limit(layout.bytes);
        } else {
            ByteBuffer check = ByteBuffer.allocate(4);
            load(channel, address + layout.bytes, check);
            expected = check.getInt(0);
        }
        CRC32 crc = new CRC32();
        crc.update(data);
        if (expected != (int) crc.getValue()) {
            throw new IOException("Checksum failed for VT page " + index);
        }
        destination.position(destination.position() + layout.bytes);
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }

    /** Verify all pages before skipping an existing file in an offline build. */
    public static boolean build(Path dds) throws IOException {
        return build(dds, PageLayout.TILE);
    }

    /**
     * Build a page pack with 64, 128 (default) or 256 interior pixels.
     * Changing the size requires repacking. Existing v1/v2 files use 128.
     * <pre>{@code
     * // 第一步：在工作线程为源 DDS 构建 64 像素页。
     * PagePack.build(source, 64);
     * // 第二步：打开页包，运行时从文件头读取实际布局。
     * try (PagePack pack = PagePack.open(source)) {
     *     int size = pack.layout().pageSize;
     * }
     * }</pre>
     */
    public static boolean build(Path dds, int pageSize) throws IOException {
        PageLayout.checkSize(pageSize);
        if (Files.isRegularFile(path(dds))) {
            try (PagePack existing = open(dds)) {
                if (existing.original || existing.layout.pageSize != pageSize
                        || (isLightmap(dds) && existing.pageOffsets == null)) {
                    throw new IOException("Repack using the current mip layout");
                }
                PageLayout layout = existing.layout;
                ByteBuffer page = ByteBuffer.allocateDirect(layout.bytes + 4);
                int count = existing.storedLevels == layout.levels ? layout.count
                        : layout.index(existing.storedLevels, 0, 0);
                for (int i = 0; i < count; i++) {
                    page.clear();
                    existing.read(i, page, true);
                }
                return false;
            } catch (IOException stale) {
                // Replace only after a complete build.
            }
        }
        convert(dds, path(dds), pageSize);
        return true;
    }

    static void convert(Path dds, Path target, int pageSize) throws IOException {
        long stamp = Files.getLastModifiedTime(dds).toMillis();
        long size = Files.size(dds);
        try (InputStream input = new BufferedInputStream(Files.newInputStream(dds))) {
            Image image = isLightmap(dds)
                    ? ProbeLightmapAsset.fromSaved(new BinaryImporter().load(input)).getTexture().getImage()
                    : new DDSLoader().load(input);
            write(dds, image, stamp, size, target, pageSize);
        }
    }

    private static boolean isLightmap(Path source) {
        return source.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".j3o");
    }

    /**
     * Repack the previous converter's square ABGR8 levels (64 pixels with a
     * one-pixel border). Recover the original row order and rebuild gutters
     * from neighboring pages. The original source file identifies the pack.
     * <pre>{@code
     * // 第一步：指定旧目录、对应源图和最细层编号。
     * PagePack.importLegacy(mossPages, mossImage, 3);
     * // 第二步：手动绑定迁移后的 RGBA8 页包，保留普通纹理回退。
     * vt.bind(ground, "ColorMap", PagePack.open(mossImage), ColorSpace.sRGB);
     * }</pre>
     */
    public static void importLegacy(Path folder, Path source, int finest) throws IOException {
        if (finest < 0 || finest > 8) {
            throw new IllegalArgumentException("Expected legacy level 0..8");
        }
        int size = 64 << finest;
        int[] sizes = new int[Math.max(1, finest)];
        int length = 0;
        for (int i = 0; i < sizes.length; i++) {
            sizes[i] = (size >> i) * (size >> i) * 4;
            length += sizes[i];
        }
        ByteBuffer data = ByteBuffer.allocate(length);
        for (int i = 0; i < sizes.length; i++) {
            int level = finest - i;
            int pages = 1 << level;
            byte[][] row = new byte[pages][];
            for (int y = 0; y < pages; y++) {
                for (int x = 0; x < pages; x++) {
                    Path path = folder.resolve("Level_" + level)
                            .resolve("level" + level + "_" + x + "_" + (pages - y - 1) + ".page");
                    if (Files.size(path) != 66 * 66 * 4) {
                        throw new IOException("Wrong legacy page size for " + path);
                    }
                    row[x] = Files.readAllBytes(path);
                }
                for (int line = 1; line <= 64; line++) {
                    for (byte[] page : row) {
                        for (int col = 1; col <= 64; col++) {
                            int p = (line * 66 + col) * 4;
                            data.put(page[p + 3]).put(page[p + 2]).put(page[p + 1]).put(page[p]);
                        }
                    }
                }
            }
        }
        data.flip();
        Image image = new Image(Image.Format.RGBA8, size, size, data, sizes,
                com.jme3.texture.image.ColorSpace.sRGB);
        write(source, image, Files.getLastModifiedTime(source).toMillis(), Files.size(source));
    }

    static void write(Path file, Image image, long stamp, long size) throws IOException {
        write(file, image, stamp, size, path(file), PageLayout.TILE);
    }

    private static void write(Path file, Image image, long stamp, long size, Path target, int pageSize) throws IOException {
        PageLayout layout = new PageLayout(image.getWidth(), image.getHeight(), image.getFormat(), 0, pageSize);
        int levels = Math.min(layout.levels, image.hasMipmaps() ? image.getMipMapSizes().length : 1);
        int tailMips = image.hasMipmaps() && image.getFormat().isCompressed() && !isLightmap(file)
                ? image.getMipMapSizes().length - levels : 0;
        if (tailMips > Math.min(layout.pageShift, Integer.numberOfTrailingZeros(Math.max(layout.width, layout.height)))) {
            throw new IOException("Unexpected number of DDS mip levels");
        }
        if (image.getData().size() != 1 || image.getDepth() > 1
                || levels < layout.levels && !isLightmap(file)) {
            throw new IOException("VT requires a single 2D image with supplied mip levels");
        }
        target = target.toAbsolutePath();
        Path tmp = Files.createTempFile(target.getParent(), "jme-vt-", ".tmp");
        try {
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
                byte[] name = layout.format.name().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                boolean packed = isLightmap(file) && layout.format == Image.Format.RGBA16F;
                int[] lengths = packed ? new int[layout.count] : null;
                int written = 0;
                ByteBuffer header = ByteBuffer.allocate(HEADER).putLong(packed ? LIGHTMAP : MAGIC)
                        .putLong(size).putLong(stamp)
                        .putInt(layout.width).putInt(layout.height).putInt(name.length).put(name)
                        .putInt(52, pageSize).putInt(56, tailMips).putInt(60, levels + (tailMips > 0 ? 1 : 0));
                // DXT5 leaves padding after its format name. Keep legacy readers compatible.
                if (image.hasNormalVariance() && layout.format == Image.Format.DXT5) {
                    header.putInt(48, 0x31564e4a);
                }
                out.write(header.array());
                ByteBuffer input = image.getData(0).duplicate();
                byte[] tile = new byte[layout.bytes];
                CRC32 crc = new CRC32();
                int start = 0;
                for (int level = 0; level < levels; level++) {
                    int w = Math.max(1, (layout.width >> level) / layout.block);
                    int h = Math.max(1, (layout.height >> level) / layout.block);
                    int length = Math.multiplyExact(Math.multiplyExact(w, h), layout.unit);
                    if (length > input.limit() - start || image.hasMipmaps() && image.getMipMapSizes()[level] != length) {
                        throw new IOException("Unexpected DDS mip stride at " + level);
                    }
                    for (int y = 0; y < layout.rows(level); y++) {
                        for (int x = 0; x < layout.columns(level); x++) {
                            extract(input, layout, start, w, h, x, y, tile);
                            crc.reset();
                            crc.update(tile);
                            byte[] payload = packed ? LightmapImage.pack(tile) : tile;
                            if (packed) {
                                lengths[written++] = payload.length;
                            }
                            out.write(payload);
                            out.writeInt((int) crc.getValue());
                        }
                    }
                    start += length;
                }
                if (packed) {
                    for (int i = 0; i < written; i++) {
                        out.writeInt(lengths[i]);
                    }
                }
                if (tailMips > 0) {
                    writeTail(out, image, layout, input, start, tailMips);
                }
            }
            if (Files.size(file) != size || Files.getLastModifiedTime(file).toMillis() != stamp) {
                throw new IOException("Source changed during VT conversion");
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    // Origins in BC blocks, excluding the one-block gutter. Keep paired
    // with vtTailOrigin in VirtualTexture.glsllib. Preserve v2's 128 layout.
    private static final int[][] TAIL_X = {
        {1, 11, 1, 5, 8, 11},
        {1, 19, 29, 1, 5, 8, 11},
        {1, 35, 53, 1, 7, 11, 14, 17}
    };
    private static final int[][] TAIL_Y = {
        {1, 1, 11, 11, 11, 11},
        {1, 1, 1, 19, 19, 19, 19},
        {1, 1, 1, 35, 35, 35, 35, 35}
    };

    // The root is already in streaming scratch. Copy just the interior of the
    // first mip at or below 32 texels, before returning the scratch page.
    Image colorMip(ByteBuffer root, ByteBuffer smallColor, ColorSpace space, boolean flip) {
        int level = layout.levels - 1;
        int x = PageLayout.BORDER / layout.block;
        int y = x;
        if (smallColor != null) {
            level = 0;
        } else if (layout.tailMips > 0) {
            int tail = 0;
            while (tail + 1 < layout.tailMips && (Math.max(layout.width, layout.height) >> level) > 32) {
                level++;
                tail++;
            }
            x = TAIL_X[layout.pageShift - 6][tail];
            y = TAIL_Y[layout.pageShift - 6][tail];
        }
        int w = Math.max(1, layout.width >> level);
        int h = Math.max(1, layout.height >> level);
        int stride = layout.stride / layout.block;
        ByteBuffer src = (smallColor == null ? root : smallColor).duplicate().clear();
        ByteBuffer data;
        if (layout.format.isCompressed()) {
            if (layout.format != Image.Format.DXT1 && layout.format != Image.Format.DXT1A
                    && layout.format != Image.Format.DXT3 && layout.format != Image.Format.DXT5) {
                return null;
            }
            int rows = Math.max(1, h / 4);
            int bytes = Math.max(1, w / 4) * layout.unit;
            data = BufferUtils.createByteBuffer(rows * bytes);
            for (int row = 0; row < rows; row++) {
                int start = ((y + row) * stride + x) * layout.unit;
                src.limit(start + bytes).position(start);
                data.put(src);
            }
            data.flip();
            if (flip) {
                data = DXTFlipper.flipDXT(data, w, h, layout.format);
            }
        } else {
            int width = Math.min(w, 32);
            int height = Math.min(h, 32);
            data = BufferUtils.createByteBuffer(width * height * layout.unit);
            for (int row = 0; row < height; row++) {
                int v = (2 * row + 1) * h / (2 * height);
                int line = y + (flip ? h - 1 - v : v);
                for (int col = 0; col < width; col++) {
                    int u = (2 * col + 1) * w / (2 * width);
                    int start = (line * stride + x + u) * layout.unit;
                    src.limit(start + layout.unit).position(start);
                    data.put(src);
                }
            }
            data.flip();
            w = width;
            h = height;
        }
        return data == null ? null : new Image(layout.format, w, h, data, space);
    }

    private static void writeTail(DataOutputStream out, Image image, PageLayout layout,
            ByteBuffer input, int start, int tailMips) throws IOException {
        byte[] tile = new byte[layout.bytes];
        int stride = layout.stride / layout.block;
        for (int i = 0; i < tailMips; i++) {
            int level = layout.levels + i;
            int w = Math.max(1, (layout.width >> level) / layout.block);
            int h = Math.max(1, (layout.height >> level) / layout.block);
            int length = w * h * layout.unit;
            if (length > input.limit() - start || image.getMipMapSizes()[level] != length) {
                throw new IOException("Unexpected DDS tail stride at " + level);
            }
            for (int y = -1; y <= h; y++) {
                int row = start + Math.floorMod(y, h) * w * layout.unit;
                int dest = ((TAIL_Y[layout.pageShift - 6][i] + y) * stride + TAIL_X[layout.pageShift - 6][i]) * layout.unit;
                input.position(row + (w - 1) * layout.unit);
                input.get(tile, dest - layout.unit, layout.unit);
                input.position(row);
                input.get(tile, dest, w * layout.unit);
                input.position(row);
                input.get(tile, dest + w * layout.unit, layout.unit);
            }
            start += length;
        }
        CRC32 crc = new CRC32();
        crc.update(tile);
        out.write(tile);
        out.writeInt((int) crc.getValue());
    }

    private static void extract(ByteBuffer input, PageLayout layout, int start, int w, int h,
            int x, int y, byte[] tile) {
        int left = (x * layout.pageSize - PageLayout.BORDER) / layout.block;
        int top = (y * layout.pageSize - PageLayout.BORDER) / layout.block;
        int edge = layout.stride / layout.block;
        int p = 0;
        for (int row = 0; row < edge; row++) {
            int v = Math.floorMod(top + row, h);
            int u = Math.floorMod(left, w);
            int remaining = edge;
            while (remaining > 0) {
                int n = Math.min(remaining, w - u);
                input.position(start + (v * w + u) * layout.unit);
                input.get(tile, p, n * layout.unit);
                p += n * layout.unit;
                remaining -= n;
                u = 0;
            }
        }
    }
}
