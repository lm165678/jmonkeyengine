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
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Immutable legacy sampling state referencing a separately owned storage version.
 * Capture runs on the producer; resolution runs on the device thread. Neither
 * phase retains a source Texture or Image. The resolver must retain its version
 * across queued commands and return the same execution Image for all uses of
 * that version, including framebuffer attachments. Pixel uploads, GPU writes,
 * completion and native lifetime belong to that storage owner, not this wrapper.
 *
 * <p>This preserves the legacy Texture state, including mip filters, comparison,
 * anisotropy and per-axis wrapping. It does not create independent GL samplers or
 * change the legacy behavior of multiple wrappers sharing one native image.</p>
 *
 * <pre>{@code
 * // 第一步：生产线程先将图像解析成受预算和生命周期管理的不可变版本。
 * LegacyTextureSnapshot<Version> frozen = LegacyTextureSnapshot.capture(texture, versions::capture);
 * // 第二步：安全发布 frozen；源纹理采样参数随后改变不会改变本次命令。
 * // 第三步：设备线程解析相同存储，创建自有采样包装器，不再访问源对象。
 * Texture execution = frozen.createExecutionTexture(versions::resolveImage);
 * driver.RGISetTexture(unit, execution);
 * // 第四步：存储所有者在 CPU/GPU 引用全部结束后回收 Image；包装器不删除它。
 * }</pre>
 */
final class LegacyTextureSnapshot<V> implements com.jme3.renderer.rgi.RGIResource {
    final V version;
    final Texture.Type type;
    private final Texture.MinFilter min;
    private final Texture.MagFilter mag;
    private final Texture.ShadowCompareMode compare;
    private final Texture.WrapMode wrapS;
    private final Texture.WrapMode wrapT;
    private final Texture.WrapMode wrapR;
    private final int anisotropy;
    private final String name;
    private final Image.Format format;
    private final ColorSpace colorSpace;
    private final int width;
    private final int height;
    private final int depth;
    private final int samples;
    private final int layers;

    private LegacyTextureSnapshot(Texture source, BiFunction<Image, Texture.Type, V> versions) {
        Image image = Objects.requireNonNull(source.getImage(), "texture image");
        type = Objects.requireNonNull(source.getType(), "texture type");
        min = source.getMinFilter();
        mag = source.getMagFilter();
        compare = source.getShadowCompareMode();
        wrapS = source.getWrap(Texture.WrapAxis.S);
        wrapT = source.getWrap(Texture.WrapAxis.T);
        wrapR = type == Texture.Type.ThreeDimensional || type == Texture.Type.CubeMap
                ? source.getWrap(Texture.WrapAxis.R) : null;
        anisotropy = source.getAnisotropicFilter();
        name = source.getName();
        format = image.getFormat();
        colorSpace = image.getColorSpace();
        width = image.getWidth();
        height = image.getHeight();
        depth = image.getDepth();
        samples = image.getMultiSamples();
        layers = type == Texture.Type.TwoDimensionalArray ? image.getData().size() : 0;
        version = Objects.requireNonNull(versions.apply(image, type), "storage version");
    }

    static <V> LegacyTextureSnapshot<V> capture(Texture source,
            BiFunction<Image, Texture.Type, V> versions) {
        return new LegacyTextureSnapshot<>(Objects.requireNonNull(source, "source"),
                Objects.requireNonNull(versions, "versions"));
    }

    boolean usesMipmaps() {
        return min.usesMipMapLevels();
    }

    Texture.ShadowCompareMode shadowCompareMode() {
        return compare;
    }

    /** Producer-only wrapper cache check after resolving the current storage version. */
    boolean matches(Texture source, V storageVersion) {
        return source != null && version == storageVersion && type == source.getType()
                && min == source.getMinFilter() && mag == source.getMagFilter()
                && compare == source.getShadowCompareMode() && anisotropy == source.getAnisotropicFilter()
                && wrapS == source.getWrap(Texture.WrapAxis.S) && wrapT == source.getWrap(Texture.WrapAxis.T)
                && (wrapR == null || wrapR == source.getWrap(Texture.WrapAxis.R))
                && Objects.equals(name, source.getName());
    }

    Texture createExecutionTexture(Function<V, Image> images) {
        Image image = Objects.requireNonNull(images.apply(version), "execution image");
        if (image.getFormat() != format || image.getColorSpace() != colorSpace
                || image.getWidth() != width || image.getHeight() != height
                || image.getDepth() != depth || image.getMultiSamples() != samples
                || type == Texture.Type.TwoDimensionalArray && image.getData().size() != layers) {
            throw new IllegalArgumentException("Execution image does not match captured texture storage");
        }
        return createTexture(image);
    }

    /** Rebinds current producer slots after a shared image upload, preserving sampling state. */
    LegacyTextureSnapshot<V> withStorage(V replacement, Image image) {
        return capture(createTexture(image), (source, textureType) -> replacement);
    }

    private Texture createTexture(Image image) {
        Texture texture;
        switch (type) {
            case TwoDimensional:
                texture = new Texture2D();
                break;
            case ThreeDimensional:
                texture = new Texture3D();
                break;
            case CubeMap:
                texture = new TextureCubeMap();
                break;
            case TwoDimensionalArray:
                texture = new TextureArray();
                break;
            default:
                throw new IllegalArgumentException("Unsupported recorded texture type: " + type);
        }
        texture.setMinFilter(min);
        texture.setMagFilter(mag);
        texture.setShadowCompareMode(compare);
        texture.setAnisotropicFilter(anisotropy);
        texture.setWrap(Texture.WrapAxis.S, wrapS);
        texture.setWrap(Texture.WrapAxis.T, wrapT);
        if (wrapR != null) {
            texture.setWrap(Texture.WrapAxis.R, wrapR);
        }
        texture.setName(name);
        texture.setImage(image);
        return texture;
    }
}
