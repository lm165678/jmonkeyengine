/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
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

import com.jme3.texture.FrameBuffer;
import com.jme3.texture.FrameBuffer.FrameBufferTarget;
import com.jme3.texture.FrameBuffer.FrameBufferTextureTarget;
import com.jme3.texture.FrameBuffer.RenderBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Immutable attachment layout. Texture attachments reference storage versions,
 * not the mutable Texture/Image wrappers read during capture. The version
 * resolver must return stable, retained identities shared with sampled/image
 * bindings; this class neither uploads pixels nor creates a private texture copy.
 * Thus render-to-texture and later sampling can refer to the same GPU storage.
 *
 * <p>Capture requires exclusive producer access to the framebuffer and its
 * wrappers. Reconstruction belongs to the device thread and creates new native
 * ownership containers; source framebuffer/renderbuffer IDs are never copied.
 * Reconstruct once per layout version, not once per draw. Native allocation,
 * attachment validation, deletion and GPU retirement remain device operations.
 * A capture callback that acquires leases must roll them back if capture fails.</p>
 *
 * <pre>{@code
 * // 第一步：准备线程捕获附件布局，将 Image 解析为已持有的稳定存储版本。
 * LegacyFrameBufferSnapshot<StorageVersion> layout = LegacyFrameBufferSnapshot.capture(
 *         source, (image, type) -> versions.captureStorage(image, type));
 * // 第二步：安全发布；此后源 Texture.setImage() 不会改变已捕获的附件。
 * // 第三步：设备线程解析同一个存储版本，供附件和之后的纹理采样共同使用。
 * FrameBuffer execution = layout.createExecutionFrameBuffer(versions::executionTexture);
 * device.RGISetFrameBuffer(execution);
 * // 第四步：布局/纹理版本保留到最后 GPU 使用完成，再由设备线程释放。
 * // 平台默认 framebuffer 的 null 单独记录，不传入 capture。
 * }</pre>
 *
 * @param <V> immutable storage-version identity, never an asset wrapper
 */
final class LegacyFrameBufferSnapshot<V> {
    private final int width;
    private final int height;
    private final int samples;
    private final int targetIndex;
    private final boolean srgb;
    private final Boolean generateMipmaps;
    private final String name;
    private final List<Attachment<V>> colors;
    private final Attachment<V> depth;

    private LegacyFrameBufferSnapshot(FrameBuffer source,
            BiFunction<Image, Texture.Type, V> versions) {
        width = source.getWidth();
        height = source.getHeight();
        samples = source.getSamples();
        targetIndex = source.getTargetIndex();
        srgb = source.isSrgb();
        generateMipmaps = source.getMipMapsGenerationHint();
        name = source.getName();
        List<Attachment<V>> attachments = new ArrayList<>(source.getNumColorTargets());
        for (int i = 0; i < source.getNumColorTargets(); i++) {
            attachments.add(new Attachment<>(source.getColorTarget(i), versions));
        }
        colors = java.util.Collections.unmodifiableList(attachments);
        depth = source.getDepthTarget() == null ? null
                : new Attachment<>(source.getDepthTarget(), versions);
    }

    static <V> LegacyFrameBufferSnapshot<V> capture(FrameBuffer source,
            BiFunction<Image, Texture.Type, V> versions) {
        return new LegacyFrameBufferSnapshot<>(Objects.requireNonNull(source, "source"),
                Objects.requireNonNull(versions, "versions"));
    }

    FrameBuffer createExecutionFrameBuffer(Function<V, Texture> textures) {
        Objects.requireNonNull(textures, "textures");
        FrameBuffer result = new FrameBuffer(width, height, samples);
        for (Attachment<V> attachment : colors) {
            if (attachment.version == null) {
                result.addColorTarget(FrameBufferTarget.newTarget(attachment.format));
            } else {
                result.addColorTarget(attachment.textureTarget(textures));
            }
        }
        if (depth != null) {
            if (depth.version == null) {
                result.setDepthTarget(FrameBufferTarget.newTarget(depth.format));
            } else {
                result.setDepthTarget(depth.textureTarget(textures));
            }
        }
        if (targetIndex == -1) {
            result.setMultiTarget(true);
        } else {
            result.setTargetIndex(targetIndex);
        }
        result.setSrgb(srgb);
        result.setMipMapsGenerationHint(generateMipmaps);
        result.setName(name);
        return result;
    }

    int width() {

        return width;

    }
    int height() {
        return height;
    }
    int samples() {
        return samples;
    }
    int targetIndex() {
        return targetIndex;
    }
    Boolean mipmapHint() {
        return generateMipmaps;
    }
    List<Attachment<V>> colors() {
        return colors;
    }
    Attachment<V> depth() {
        return depth;
    }

    FrameBuffer createExecutionFrameBuffer(java.util.function.BiFunction<V, LegacyTextureSnapshot<V>, Texture> textures) {
        FrameBuffer result = new FrameBuffer(width, height, samples);
        for (Attachment<V> attachment : colors) {
            if (attachment.version == null) {
                result.addColorTarget(FrameBufferTarget.newTarget(attachment.format));
            } else {
                result.addColorTarget(attachment.textureTarget(version -> textures.apply(version, attachment.sampling)));
            }
        }
        if (depth != null) {
            if (depth.version == null) {
                result.setDepthTarget(FrameBufferTarget.newTarget(depth.format));
            } else {
                result.setDepthTarget(depth.textureTarget(version -> textures.apply(version, depth.sampling)));
            }
        }
        if (targetIndex == -1) {
            result.setMultiTarget(true);
        } else {
            result.setTargetIndex(targetIndex);
        }
        result.setSrgb(srgb);
        result.setMipMapsGenerationHint(generateMipmaps);
        result.setName(name);
        return result;
    }

    boolean matches(FrameBuffer source, BiFunction<Image, Texture.Type, V> versions) {
        if (width != source.getWidth() || height != source.getHeight() || samples != source.getSamples()
                || targetIndex != source.getTargetIndex() || srgb != source.isSrgb()
                || !Objects.equals(generateMipmaps, source.getMipMapsGenerationHint())
                || colors.size() != source.getNumColorTargets() || (depth == null) != (source.getDepthTarget() == null)) {
            return false;
        }
        for (int i = 0; i < colors.size(); i++) {
            if (!colors.get(i).matches(source.getColorTarget(i), versions)) {
                return false;
            }
        }
        return depth == null || depth.matches(source.getDepthTarget(), versions);
    }

    static final class Attachment<V> {
        final Image.Format format;
        final Texture.Type type;
        final int level;
        final int face;
        final int layer;
        final int imageWidth;
        final int imageHeight;
        final int imageDepth;
        final int imageSamples;
        final int imageLayers;
        final V version;
        final LegacyTextureSnapshot<V> sampling;

        Attachment(RenderBuffer source, BiFunction<Image, Texture.Type, V> versions) {
            format = Objects.requireNonNull(source.getFormat(), "attachment format");
            level = source.getLevel();
            face = source.getFace();
            layer = source.getLayer();
            Texture texture = source.getTexture();
            if (texture == null) {
                type = null;
                version = null;
                sampling = null;
                imageWidth = 0;
                imageHeight = 0;
                imageDepth = 0;
                imageSamples = 0;
                imageLayers = 0;
            } else {
                Image image = Objects.requireNonNull(texture.getImage(), "attachment image");
                type = texture.getType();
                imageWidth = image.getWidth();
                imageHeight = image.getHeight();
                imageDepth = image.getDepth();
                imageSamples = image.getMultiSamples();
                imageLayers = layerCount(image, type);
                if (image.getFormat() != format) {
                    throw new IllegalArgumentException("Attachment format differs from its image version");
                }
                version = Objects.requireNonNull(versions.apply(image, type), "storage version");
                sampling = LegacyTextureSnapshot.capture(texture, (ignored, shape) -> version);
            }
        }

        boolean matches(RenderBuffer target, BiFunction<Image, Texture.Type, V> versions) {
            if (format != target.getFormat() || level != target.getLevel() || face != target.getFace() || layer != target.getLayer()) {
                return false;
            }
            Texture texture = target.getTexture();
            return version == null ? texture == null : texture != null
                    && versions.apply(texture.getImage(), texture.getType()) == version && sampling.matches(texture, version);
        }

        FrameBufferTextureTarget textureTarget(Function<V, Texture> textures) {
            Texture texture = Objects.requireNonNull(textures.apply(version), "execution texture");
            Image image = texture.getImage();
            if (texture.getType() != type || image == null || image.getFormat() != format
                    || image.getWidth() != imageWidth || image.getHeight() != imageHeight
                    || image.getDepth() != imageDepth || image.getMultiSamples() != imageSamples
                    || layerCount(image, type) != imageLayers) {
                throw new IllegalArgumentException("Resolved texture does not match the captured storage version");
            }
            return FrameBufferTarget.newTarget(texture).level(level).face(face).layer(layer);
        }

        private static int layerCount(Image image, Texture.Type type) {
            // TextureUtil uses the data directory, not Image.depth, for array storage.
            if (type == Texture.Type.TwoDimensionalArray && image.getData() != null
                    && !image.getData().isEmpty()) {
                return image.getData().size();
            }
            return 1;
        }
    }
}
