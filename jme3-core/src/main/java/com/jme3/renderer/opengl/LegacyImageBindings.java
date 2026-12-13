/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 *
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

import com.jme3.renderer.rgi.RGIResource;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.TextureImage;
import com.jme3.texture.image.ColorSpace;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/**
 * Immutable metadata for one legacy shader-image binding, not a sampled-texture
 * snapshot. Capture performs no native work, copies no pixels and retains no
 * producer Texture, Image or TextureImage. Publish the result safely before
 * resolving it on the device thread.
 *
 * <p>The storage resolver must return the same canonical allocation used by
 * framebuffer and sampled-texture bindings. Its allocated mip count describes
 * actual storage, not requested filtering or generated-mipmap intent. The
 * caller owns reservation rollback and CPU/GPU retention of {@link #storage()}.
 * Execution wrappers borrow that allocation and must not delete it. Device
 * limits and format capabilities must be published before capture; this helper
 * validates image-unit bounds and a conservative set of directly mapped formats,
 * but does not allocate storage or query device capabilities.</p>
 *
 * <p>Read/write permissions are binding permissions. They do not prove that a
 * dispatch initializes every pixel, validate shader coordinates, or insert
 * memory barriers. Native uniform reflection can validate shape and numeric
 * family; it cannot reveal all image access or layout-format qualifiers.
 * Explicit access requirements may be checked separately. Unsupported formats
 * and invalid views are rejected, with no silent format conversion.</p>
 *
 * <pre>{@code
 * // 第一步：生产线程取得已发布的设备 image-unit 上限和存储描述。
 * // storageTable.capture 必须与 sampler/FBO 共用同一存储身份，不复制过期 CPU 像素。
 * LegacyImageBindings<Storage> view = LegacyImageBindings.capture(
 *         unit, textureImage, storageTable::capture,
 *         Storage::allocatedMipLevels, maximumImageUnits);
 * // 第二步：命令持有 view.storage()；同时冻结 Texture 的采样包装参数。
 * // 安全发布以后，修改源 TextureImage 不影响 view。
 * // 第三步：设备线程验证链接后反射类型，解析自有 Texture 包装器。
 * view.validateNativeType(activeImageUniformType);
 * view.validateShaderAccess(false, true); // 此例中的 compute 只写图像
 * TextureImage execution = view.createExecutionTextureImage(storageTable::resolveTexture);
 * driver.RGISetTextureImage(view.unit(), execution);
 * // 第四步：按命令顺序 dispatch 和 barrier，后续 sampler 使用相同存储。
 * // 调度器只标记实际可证明的写入范围；GPU 完成后再释放存储引用。
 * }</pre>
 *
 * @param <T> canonical retained storage identity
 */
final class LegacyImageBindings<T extends RGIResource> implements RGIResource {
    // Core GL image-uniform enums. These describe linked types, not native handles.
    private static final int IMAGE_2D = 0x904D;
    private static final int IMAGE_3D = 0x904E;
    private static final int IMAGE_CUBE = 0x9050;
    private static final int IMAGE_2D_ARRAY = 0x9053;
    private static final int IMAGE_2D_MS = 0x9055;
    private static final int IMAGE_2D_MS_ARRAY = 0x9056;
    private static final int SIGNED_OFFSET = 0xB;
    private static final int UNSIGNED_OFFSET = 0x16;

    private final int unit;
    private final T storage;
    private final Texture.Type type;
    private final Image.Format format;
    private final TextureImage.Access access;
    private final int layer;
    private final int mip;
    private final int width;
    private final int height;
    private final int depth;
    private final int samples;
    private final int arrayLayers;
    private final int numericOffset;

    private LegacyImageBindings(int unit, TextureImage source,
            BiFunction<Image, Texture.Type, T> storageResolver,
            ToIntFunction<T> allocatedMipLevels, int maximumImageUnits) {
        if (maximumImageUnits <= 0 || unit < 0 || unit >= maximumImageUnits) {
            throw new IllegalArgumentException("Image unit exceeds the published device limit");
        }
        this.unit = unit;
        Texture texture = Objects.requireNonNull(source.getTexture(), "texture");
        Image image = Objects.requireNonNull(texture.getImage(), "image");
        type = Objects.requireNonNull(texture.getType(), "texture type");
        format = Objects.requireNonNull(image.getFormat(), "image format");
        access = Objects.requireNonNull(source.getAccess(), "image access");
        layer = source.getLayer();
        mip = source.getLevel();
        width = image.getWidth();
        height = image.getHeight();
        depth = image.getDepth();
        samples = image.getMultiSamples();
        arrayLayers = type == Texture.Type.TwoDimensionalArray
                ? Objects.requireNonNull(image.getData(), "array layer directory").size() : 0;
        numericOffset = numericOffset(format);
        if (image.getColorSpace() != ColorSpace.Linear) {
            throw new IllegalArgumentException("Recorded image bindings require linear storage");
        }
        validateShape();
        storage = Objects.requireNonNull(storageResolver.apply(image, type), "storage");
        int allocated = allocatedMipLevels.applyAsInt(storage);
        int largest = Math.max(width, height);
        if (type == Texture.Type.ThreeDimensional) {
            largest = Math.max(largest, depth);
        }
        int possible = samples > 1 ? 1 : Integer.SIZE - Integer.numberOfLeadingZeros(largest);
        if (allocated <= 0 || allocated > possible || mip < 0 || mip >= allocated) {
            throw new IllegalArgumentException("Image mip is outside the actual allocated storage");
        }
        if (layer >= layerCount()) {
            throw new IllegalArgumentException("Image layer is outside the selected mip");
        }
        validateFootprint();
    }

    /**
     * Captures metadata on the producer without accessing its native image ID.
     * Resolver callbacks must not mutate the source during capture.
     */
    static <T extends RGIResource> LegacyImageBindings<T> capture(int unit,
            TextureImage source, BiFunction<Image, Texture.Type, T> storageResolver,
            ToIntFunction<T> allocatedMipLevels, int maximumImageUnits) {
        return new LegacyImageBindings<>(unit, Objects.requireNonNull(source, "source"),
                Objects.requireNonNull(storageResolver, "storageResolver"),
                Objects.requireNonNull(allocatedMipLevels, "allocatedMipLevels"), maximumImageUnits);
    }

    int unit() {
        return unit;
    }

    T storage() {
        return storage;
    }

    Texture.Type type() {
        return type;
    }

    Image.Format format() {
        return format;
    }

    TextureImage.Access access() {
        return access;
    }

    boolean reads() {
        return access.isRead();
    }

    boolean writes() {
        return access.isWrite();
    }

    /** Preserves TextureImage's negative-layer flag even for nonlayered 2D storage. */
    boolean layered() {
        return layer < 0;
    }

    int layer() {
        return layer;
    }

    int mip() {
        return mip;
    }

    int mipWidth() {
        return Math.max(1, width >> mip);
    }

    int mipHeight() {
        return Math.max(1, height >> mip);
    }

    /** Depth of the storage mip, even when this view selects one 3D slice. */
    int mipDepth() {
        return type == Texture.Type.ThreeDimensional ? Math.max(1, depth >> mip) : 1;
    }

    /** Number of available layers at this mip, not the number selected by this view. */
    int layerCount() {
        switch (type) {
            case ThreeDimensional:
                return mipDepth();
            case TwoDimensionalArray:
                return arrayLayers;
            case CubeMap:
                return 6;
            default:
                return 1;
        }
    }

    /**
     * Creates a fresh, dirty binding wrapper on the device thread. The resolver
     * supplies its owned Texture wrapper for the canonical allocation; this
     * method neither uploads pixels nor changes sampling state or native IDs.
     * The owner must preserve that allocation's generation and allocated levels.
     */
    TextureImage createExecutionTextureImage(Function<T, Texture> deviceTextures) {
        Texture texture = Objects.requireNonNull(
                Objects.requireNonNull(deviceTextures, "deviceTextures").apply(storage),
                "execution texture");
        Image image = Objects.requireNonNull(texture.getImage(), "execution image");
        if (texture.getType() != type || image.getFormat() != format
                || image.getColorSpace() != ColorSpace.Linear
                || image.getWidth() != width || image.getHeight() != height
                || image.getDepth() != depth || image.getMultiSamples() != samples
                || type == Texture.Type.TwoDimensionalArray
                && (image.getData() == null || image.getData().size() != arrayLayers)) {
            throw new IllegalArgumentException("Execution texture differs from captured image storage");
        }
        return new TextureImage(texture, mip, layer, access);
    }

    /** Validates exact linked image shape and signed/unsigned/floating numeric family. */
    void validateNativeType(int nativeUniformType) {
        if (nativeUniformType != baseNativeType() + numericOffset) {
            throw new IllegalArgumentException("Linked image uniform does not match the recorded view");
        }
    }

    /**
     * Checks known shader access requirements against this binding's permissions.
     * Reflection alone does not provide these requirements; callers must not
     * manufacture them from the binding they intend to validate.
     */
    void validateShaderAccess(boolean shaderReads, boolean shaderWrites) {
        if (shaderReads && !reads() || shaderWrites && !writes()) {
            throw new IllegalArgumentException("Shader image access exceeds the recorded permissions");
        }
    }

    /** Whether this helper can represent the linked image type; not a device capability query. */
    static boolean supportedNativeType(int nativeUniformType) {
        return supportedBaseType(nativeUniformType)
                || supportedBaseType(nativeUniformType - SIGNED_OFFSET)
                || supportedBaseType(nativeUniformType - UNSIGNED_OFFSET);
    }

    private static boolean supportedBaseType(int type) {
        return type == IMAGE_2D || type == IMAGE_3D || type == IMAGE_CUBE
                || type == IMAGE_2D_ARRAY || type == IMAGE_2D_MS || type == IMAGE_2D_MS_ARRAY;
    }

    private int baseNativeType() {
        switch (type) {
            case ThreeDimensional:
                return layered() ? IMAGE_3D : IMAGE_2D;
            case CubeMap:
                return layered() ? IMAGE_CUBE : IMAGE_2D;
            case TwoDimensionalArray:
                if (samples > 1) {
                    return layered() ? IMAGE_2D_MS_ARRAY : IMAGE_2D_MS;
                }
                return layered() ? IMAGE_2D_ARRAY : IMAGE_2D;
            default:
                return samples > 1 ? IMAGE_2D_MS : IMAGE_2D;
        }
    }

    private void validateShape() {
        if (width <= 0 || height <= 0 || samples <= 0) {
            throw new IllegalArgumentException("Image storage dimensions and samples must be positive");
        }
        switch (type) {
            case ThreeDimensional:
                if (depth <= 0 || samples != 1) {
                    throw new IllegalArgumentException("3D images need positive depth and one sample");
                }
                break;
            case TwoDimensionalArray:
                if (arrayLayers <= 0 || depth < 0 || depth > 1) {
                    throw new IllegalArgumentException("Array images need a nonempty layer directory");
                }
                break;
            case CubeMap:
                if (width != height || samples != 1 || depth < 0 || depth > 1) {
                    throw new IllegalArgumentException("Cube images need square faces and one sample");
                }
                break;
            case TwoDimensional:
                if (depth < 0 || depth > 1) {
                    throw new IllegalArgumentException("2D images cannot have volume depth");
                }
                break;
            default:
                throw new IllegalArgumentException("Unsupported recorded image texture type: " + type);
        }
    }

    private void validateFootprint() {
        try {
            long texels = Math.multiplyExact((long) mipWidth(), mipHeight());
            texels = Math.multiplyExact(texels, layerCount());
            texels = Math.multiplyExact(texels, samples);
            Math.multiplyExact(texels, format.getBitsPerPixel() / 8);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Image storage footprint overflows a signed byte count", overflow);
        }
    }

    private static int numericOffset(Image.Format format) {
        switch (format) {
            case RGBA8:
            case R16F:
            case RG16F:
            case RGBA16F:
            case R32F:
            case RG32F:
            case RGBA32F:
                return 0;
            case R8I:
            case R16I:
            case R32I:
            case RG8I:
            case RG16I:
            case RG32I:
            case RGBA8I:
            case RGBA16I:
            case RGBA32I:
                return SIGNED_OFFSET;
            case R8UI:
            case R16UI:
            case R32UI:
            case RG8UI:
            case RG16UI:
            case RG32UI:
            case RGBA8UI:
            case RGBA16UI:
            case RGBA32UI:
                return UNSIGNED_OFFSET;
            default:
                throw new IllegalArgumentException("Unsupported recorded shader-image format: " + format);
        }
    }
}
