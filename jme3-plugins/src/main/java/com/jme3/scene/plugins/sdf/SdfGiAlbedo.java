package com.jme3.scene.plugins.sdf;

import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector4f;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.mesh.IndexBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.VirtualTextureAtlas;
import com.jme3.texture.image.ColorSpace;
import com.jme3.texture.image.ImageRaster;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

/** Low-frequency UV0 reflectance and emission for the existing one-color-per-triangle payload. */
final class SdfGiAlbedo {
    private final FloatBuffer uv;
    private final int stride;
    private final Texture.WrapMode wrapS;
    private final Texture.WrapMode wrapT;
    private final float[] colors;
    private final int width;
    private final int height;
    private int virtualOffset = -1;

    static Texture texture(Material material) {
        if (material == null) {
            return null;
        }
        Texture map = material.getParamValue("BaseColorMap");
        if (map != null) {
            return resolve(material, map, "VtBaseColorMap");
        }
        map = material.getParamValue("DiffuseMap");
        return map == null ? resolve(material, material.getParamValue("ColorMap"), "VtColorMap")
                : resolve(material, map, "VtDiffuseMap");
    }

    static Texture emission(Material material) {
        if (material == null) {
            return null;
        }
        Texture map = material.getParamValue("EmissiveMap");
        return map == null ? resolve(material, material.getParamValue("GlowMap"), "VtGlowMap")
                : resolve(material, map, "VtEmissiveMap");
    }

    private static Texture resolve(Material material, Texture map, String name) {
        if (!(map instanceof VirtualTextureAtlas)) {
            return map;
        }
        Vector4f descriptor = material.getParamValue(name);
        return descriptor == null ? null : ((VirtualTextureAtlas) map).coarseColor(descriptor);
    }

    static SdfGiAlbedo create(Texture texture, VertexBuffer coordinates) {
        return create(texture, coordinates, 0f);
    }

    static SdfGiAlbedo create(Texture texture, VertexBuffer coordinates, float alphaPower) {
        if (texture == null || texture.getType() != Texture.Type.TwoDimensional
                || coordinates == null || coordinates.getNumComponents() < 2
                || !(coordinates.getData() instanceof FloatBuffer)) {
            return null;
        }
        Image image = texture.getImage();
        if (image == null || image.getData(0) == null || image.getWidth() < 1 || image.getHeight() < 1) {
            return null;
        }
        try {
            return new SdfGiAlbedo(texture, coordinates, alphaPower);
        } catch (UnsupportedOperationException | IllegalArgumentException unsupported) {
            // GPU-only or unsupported formats keep the material multiplier.
            return null;
        }
    }

    private SdfGiAlbedo(Texture texture, VertexBuffer coordinates, float alphaPower) {
        uv = (FloatBuffer) coordinates.getData();
        stride = coordinates.getNumComponents();
        wrapS = texture.getWrap(Texture.WrapAxis.S);
        wrapT = texture.getWrap(Texture.WrapAxis.T);
        Image image = texture.getImage();
        int w = image.getWidth();
        int h = image.getHeight();
        int[] sizes = image.getMipMapSizes();
        int mip = 0;
        int offset = 0;
        while (Math.max(w, h) > 32 && sizes != null && mip + 1 < sizes.length) {
            offset += sizes[mip++];
            w = Math.max(1, w / 2);
            h = Math.max(1, h / 2);
        }
        width = Math.min(w, 32);
        height = Math.min(h, 32);
        colors = new float[width * height * 3];
        boolean bc = image.getFormat().isCompressed();
        ImageRaster raster = bc ? null : ImageRaster.create(image, 0, mip, true);
        ByteBuffer data = image.getData(0).duplicate().order(ByteOrder.LITTLE_ENDIAN);
        ColorRGBA sample = new ColorRGBA();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int u = (2 * x + 1) * w / (2 * width);
                int v = (2 * y + 1) * h / (2 * height);
                if (bc) {
                    readBc(image, data, offset, w, u, v, sample);
                } else {
                    raster.getPixel(u, v, sample);
                }
                int i = 3 * (x + width * y);
                float strength = alphaPower == 0f ? 1f : (float) Math.pow(sample.a, alphaPower);
                colors[i] = sample.r * strength;
                colors[i + 1] = sample.g * strength;
                colors[i + 2] = sample.b * strength;
            }
        }
    }

    // BC2 and BC3 use the four-colour BC1 block after eight alpha bytes.
    private static void readBc(Image image, ByteBuffer bytes, int offset, int width,
            int x, int y, ColorRGBA sample) {
        int size;
        switch (image.getFormat()) {
            case DXT1:
            case DXT1A:
                size = 8;
                break;
            case DXT3:
            case DXT5:
                size = 16;
                break;
            default:
                throw new UnsupportedOperationException();
        }
        int block = offset + size * ((x >> 2) + (y >> 2) * ((width + 3) >> 2)) + size - 8;
        int a = bytes.getShort(block) & 65535;
        int b = bytes.getShort(block + 2) & 65535;
        int code = (bytes.get(block + 4 + (y & 3)) >> (2 * (x & 3))) & 3;
        boolean three = size == 8 && a <= b;
        float t = code < 2 ? code : three ? 0.5f : (code - 1) / 3f;
        float scale = three && code == 3 ? 0f : 1f;
        float r = ((a >> 11) * (1f - t) + (b >> 11) * t) * scale / 31f;
        float g = (((a >> 5) & 63) * (1f - t) + ((b >> 5) & 63) * t) * scale / 63f;
        float blue = ((a & 31) * (1f - t) + (b & 31) * t) * scale / 31f;
        if (image.getColorSpace() == ColorSpace.sRGB) {
            sample.setAsSrgb(r, g, blue, 1f);
        } else {
            sample.set(r, g, blue, 1f);
        }
        int texel = (x & 3) + 4 * (y & 3);
        if (image.getFormat() == Image.Format.DXT3) {
            sample.a = ((bytes.get(block - 8 + texel / 2) >> (4 * (texel & 1))) & 15) / 15f;
        } else if (image.getFormat() == Image.Format.DXT5) {
            int lo = bytes.get(block - 8) & 255;
            int hi = bytes.get(block - 7) & 255;
            int id = (int) (bytes.getLong(block - 8) >>> (16 + 3 * texel)) & 7;
            if (id < 2) {
                sample.a = (id == 0 ? lo : hi) / 255f;
            } else if (lo <= hi && id >= 6) {
                sample.a = id - 6;
            } else {
                float fraction = (id - 1f) / (lo > hi ? 7f : 5f);
                sample.a = (lo + (hi - lo) * fraction) / 255f;
            }
        } else if (image.getFormat() == Image.Format.DXT1A) {
            sample.a = scale;
        }
    }

    private static int pixel(float value, int size, Texture.WrapMode mode) {
        if (mode == Texture.WrapMode.Repeat || mode == Texture.WrapMode.MirroredRepeat) {
            int tile = (int) Math.floor(value);
            value -= tile;
            if (mode == Texture.WrapMode.MirroredRepeat && (tile & 1) != 0) {
                value = 1f - value;
            }
        }
        return Math.max(0, Math.min(size - 1, (int) (value * size)));
    }

    int words() {
        return 4 + colors.length;
    }

    // Upload the small linear source mip once per texture, never a CPU
    // lookup or a pre-tinted RGB value per triangle or per instance.
    void writeMip(ByteBuffer data) {
        data.putInt(width).putInt(height).putInt(wrap(wrapS)).putInt(wrap(wrapT));
        data.asFloatBuffer().put(colors);
        data.position(data.position() + colors.length * Float.BYTES);
    }

    private static int wrap(Texture.WrapMode mode) {
        if (mode == Texture.WrapMode.Repeat) {
            return 1;
        }
        return mode == Texture.WrapMode.MirroredRepeat ? 2 : 0;
    }

    int triangle(IndexBuffer indices, int index, int tint) {
        int a = indices.get(index) * stride;
        int b = indices.get(index + 1) * stride;
        int c = indices.get(index + 2) * stride;
        if (Math.max(a, Math.max(b, c)) + 1 >= uv.limit()) {
            return tint;
        }
        float u = (uv.get(a) + uv.get(b) + uv.get(c)) / 3f;
        float v = (uv.get(a + 1) + uv.get(b + 1) + uv.get(c + 1)) / 3f;
        int indexInMip = pixel(u, width, wrapS) + width * pixel(v, height, wrapT);
        if (virtualOffset >= 0) {
            // Above the signed RGB24 range. Float spacing here is four, so
            // the existing -1-value Phong tag preserves the exact index.
            return 33554432 + 4 * (virtualOffset + indexInMip);
        }
        return packed(indexInMip, tint);
    }

    private int packed(int texel, int tint) {
        int i = 3 * texel;
        int r = Math.min(255, Math.round(colors[i] * (tint & 255)));
        int g = Math.min(255, Math.round(colors[i + 1] * ((tint >> 8) & 255)));
        int blue = Math.min(255, Math.round(colors[i + 2] * ((tint >> 16) & 255)));
        return r | (g << 8) | (blue << 16);
    }

    // One snapshot-local lookup per distinct VT view and tint. Beyond the
    // budget, inline the same RGB on the CPU just like an ordinary texture.
    static final class VirtualColors {
        private final Map<Texture, Map<Integer, Integer>> offsets = new IdentityHashMap<>();
        private int[] values = new int[1024];
        private int size;

        void register(Texture view, int tint, SdfGiAlbedo mip) {
            Map<Integer, Integer> tints = offsets.computeIfAbsent(view, key -> new HashMap<>());
            Integer existing = tints.get(tint);
            if (existing != null) {
                mip.virtualOffset = existing;
                return;
            }
            int length = mip.width * mip.height;
            if (size + length > 1024 * 1024) {
                return;
            }
            if (size + length > values.length) {
                values = Arrays.copyOf(values, values.length * 2);
            }
            mip.virtualOffset = size;
            tints.put(tint, size);
            for (int i = 0; i < length; i++) {
                values[size++] = mip.packed(i, tint);
            }
        }

        int bytes() {
            return size * Integer.BYTES;
        }

        void write(ByteBuffer destination) {
            destination.asIntBuffer().put(values, 0, size);
        }
    }
}
