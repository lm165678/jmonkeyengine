package com.jme3.environment.gi;

import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Lossless disk representation of linear RGBA16F lightmaps. The resident
 * image is an ordinary, fully decoded mip chain. Compression never changes
 * the GPU format. Old Image assets remain readable without conversion.
 * Use a bake/stream worker with exclusive access to the source bytes.
 * <pre>{@code
 * // 第一步：主贴图直接保存 ProbeLightmapAsset，自动压缩。
 * new BinaryExporter().save(new ProbeLightmapAsset(indirect, true), file);
 * // 第二步：独立方向图保留 Texture2D 根类型和采样设置。
 * new BinaryExporter().save(LightmapImage.forStorage(direction), companion);
 * // 第三步：用普通 BinaryImporter 加载，旧资源和压缩资源均自动还原。
 * Texture2D restored = (Texture2D) new BinaryImporter().load(companion);
 * }</pre>
 */
public final class LightmapImage extends Image {
    private static final int VERSION = 1;
    private static final int CHUNK = 256 * 1024;
    private static final int MAX_BLOCK = 1024 * 1024;

    /** For the binary importer. */
    public LightmapImage() {
    }

    private LightmapImage(Image image) {
        super(Format.RGBA16F, image.getWidth(), image.getHeight(), image.getData(0).duplicate(),
                image.getMipMapSizes(), ColorSpace.Linear);
    }

    /**
     * Creates a shallow export copy. Externally keyed and non-lightmap
     * textures retain their normal serialization. See the class example.
     * @param source a standalone bake result or null
     * @return texture to pass to the exporter
     */
    public static Texture2D forStorage(Texture2D source) {
        if (source == null || source.getKey() != null) {
            return source;
        }
        Image image = source.getImage();
        if (image == null || image instanceof LightmapImage || image.getFormat() != Format.RGBA16F
                || image.getColorSpace() != ColorSpace.Linear || image.getData().size() != 1
                || image.getData(0) == null || image.getMultiSamples() != 1 || image.getDepth() > 1) {
            return source;
        }
        Texture2D result = (Texture2D) source.clone();
        result.setImage(new LightmapImage(image));
        return result;
    }

    // Group each byte plane separately so smooth high bytes and constant
    // alpha compress even when the low mantissa bytes are noisy.
    /**
     * Encodes one independent RGBA16F tile. A full-size result is raw.
     * <pre>{@code
     * // 第一步：在后台按页编码，记录长度和原始页 CRC。
     * byte[] packed = LightmapImage.pack(page);
     * // 第二步：仅解码需要的页，再验证 CRC。
     * byte[] restored = LightmapImage.unpack(packed, page.length);
     * }</pre>
     * @param raw complete pixel bytes, up to one MiB
     * @return encoded bytes or the original array if compression does not help
     */
    public static byte[] pack(byte[] raw) {
        if (raw.length == 0 || raw.length > MAX_BLOCK || raw.length % 8 != 0) {
            throw new IllegalArgumentException("Invalid lightmap block size");
        }
        byte[] planes = new byte[raw.length];
        int at = 0;
        for (int plane = 0; plane < 8; plane++) {
            for (int i = plane; i < raw.length; i += 8) {
                planes[at++] = raw[i];
            }
        }
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        try {
            deflater.setInput(planes);
            deflater.finish();
            byte[] encoded = new byte[raw.length];
            int size = deflater.deflate(encoded);
            return deflater.finished() && size < raw.length ? Arrays.copyOf(encoded, size) : raw;
        } finally {
            deflater.end();
        }
    }

    /**
     * Decodes one independently addressable tile. See {@link #pack}.
     * @param encoded payload without its outer checksum
     * @param size expected decoded length from the validated layout
     * @return original pixel bytes
     * @throws IOException on a malformed stream or size
     */
    public static byte[] unpack(byte[] encoded, int size) throws IOException {
        if (size <= 0 || size > MAX_BLOCK || size % 8 != 0 || encoded == null
                || encoded.length == 0 || encoded.length > size) {
            throw new IOException("Invalid lightmap block");
        }
        if (encoded.length == size) {
            return encoded;
        }
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(encoded);
            byte[] planes = new byte[size + 1];
            if (inflater.inflate(planes) != size || !inflater.finished() || inflater.getRemaining() != 0) {
                throw new IOException("Wrong decompressed lightmap length");
            }
            byte[] raw = new byte[size];
            int at = 0;
            for (int plane = 0; plane < 8; plane++) {
                for (int i = plane; i < size; i += 8) {
                    raw[i] = planes[at++];
                }
            }
            return raw;
        } catch (DataFormatException invalid) {
            throw new IOException("Corrupt lightmap block", invalid);
        } finally {
            inflater.end();
        }
    }

    private int byteCount() throws IOException {
        if (width < 1 || height < 1 || width > 16384 || height > 16384
                || (mipMapSizes != null && (mipMapSizes.length < 2 || mipMapSizes.length > 15))) {
            throw new IOException("Invalid lightmap dimensions");
        }
        long total = 0;
        int levels = mipMapSizes == null ? 1 : mipMapSizes.length;
        for (int i = 0; i < levels; i++) {
            long length = 8L * Math.max(1, width >> i) * Math.max(1, height >> i);
            if ((Math.max(width, height) >> i) == 0 || (mipMapSizes != null && mipMapSizes[i] != length)) {
                throw new IOException("Invalid lightmap mip " + i);
            }
            total += length;
        }
        if (total > 1024L * 1024 * 1024) {
            throw new IOException("Oversized lightmap");
        }
        return (int) total;
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        ByteBuffer pixels = getData(0).duplicate();
        int size = byteCount();
        if (pixels.limit() != size || format != Format.RGBA16F || colorSpace != ColorSpace.Linear) {
            throw new IOException("Inconsistent lightmap pixels");
        }
        pixels.rewind();
        byte[][] chunks = new byte[(size + CHUNK - 1) / CHUNK][];
        CRC32 crc = new CRC32();
        for (int i = 0; i < chunks.length; i++) {
            byte[] raw = new byte[Math.min(CHUNK, pixels.remaining())];
            pixels.get(raw);
            crc.update(raw);
            chunks[i] = pack(raw);
        }
        var out = exporter.getCapsule(this);
        out.write(VERSION, "codec", 0);
        out.write(width, "width", 0);
        out.write(height, "height", 0);
        out.write(mipMapSizes, "mipMapSizes", null);
        out.write(chunks, "chunks", null);
        out.write(crc.getValue(), "crc", -1L);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        var in = importer.getCapsule(this);
        if (in.readInt("codec", 0) != VERSION) {
            throw new IOException("Unknown lightmap codec");
        }
        width = in.readInt("width", 0);
        height = in.readInt("height", 0);
        mipMapSizes = in.readIntArray("mipMapSizes", null);
        int size = byteCount();
        byte[][] chunks = in.readByteArray2D("chunks", null);
        if (chunks == null || chunks.length != (size + CHUNK - 1) / CHUNK) {
            throw new IOException("Missing lightmap chunks");
        }
        ByteBuffer pixels = BufferUtils.createByteBuffer(size);
        CRC32 crc = new CRC32();
        for (byte[] chunk : chunks) {
            byte[] raw = unpack(chunk, Math.min(CHUNK, pixels.remaining()));
            crc.update(raw);
            pixels.put(raw);
        }
        if (crc.getValue() != in.readLong("crc", -1L)) {
            throw new IOException("Lightmap checksum failed");
        }
        pixels.flip();
        format = Format.RGBA16F;
        colorSpace = ColorSpace.Linear;
        mipsWereGenerated = mipMapSizes != null;
        setData(pixels);
    }
}
