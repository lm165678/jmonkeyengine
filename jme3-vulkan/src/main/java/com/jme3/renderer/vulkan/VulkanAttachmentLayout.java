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
package com.jme3.renderer.vulkan;

import com.jme3.texture.Image;
import java.util.Arrays;
import static org.lwjgl.vulkan.VK10.*;

/** Render-pass compatibility key; dimensions and load/store actions are dynamic. */
final class VulkanAttachmentLayout {
    final Image.Format[] colors;
    final Image.Format depth;
    final int samples;
    final boolean srgbWrite;

    VulkanAttachmentLayout(Image.Format[] colors, Image.Format depth) {
        this(colors, depth, 1);
    }

    VulkanAttachmentLayout(Image.Format[] colors, Image.Format depth, int samples) {
        this(colors, depth, samples, false);
    }

    VulkanAttachmentLayout(Image.Format[] colors, Image.Format depth, int samples, boolean srgbWrite) {
        if (samples < 1 || samples > 64 || Integer.bitCount(samples) != 1) {
            throw new IllegalArgumentException("Sample count must be a power of two from 1 to 64");
        }
        if (srgbWrite && (colors.length != 1 || colors[0] != Image.Format.RGBA8 && colors[0] != Image.Format.RGB8)) {
            throw new IllegalArgumentException("sRGB writes require a single RGB8 or RGBA8 color attachment");
        }
        this.colors = colors.clone();
        this.depth = depth;
        this.samples = samples;
        this.srgbWrite = srgbWrite;
        for (Image.Format color : this.colors) {
            colorFormat(color);
        }
        if (depth != null && depth != Image.Format.Depth && depth != Image.Format.Depth16 && depth != Image.Format.Depth24
                && depth != Image.Format.Depth32F && depth != Image.Format.Depth24Stencil8) {
            throw new UnsupportedOperationException("Unsupported depth format " + depth);
        }
        if (colors.length == 0 && depth == null) {
            throw new IllegalArgumentException("At least one framebuffer attachment is required");
        }
    }

    int attachmentFormat(int slot) {
        return srgbWrite ? VK_FORMAT_R8G8B8A8_SRGB : colorFormat(colors[slot]);
    }

    static int colorFormat(Image.Format format) {
        if (format == null) {
            throw new IllegalArgumentException("A color format is required");
        }
        switch (format) {
            case RGB8:
                // Three-byte color attachments are not portable Vulkan targets.
                // Sample through an opaque-alpha view of four-byte storage.
                return VK_FORMAT_R8G8B8A8_UNORM;
            case Luminance8:
                return VK_FORMAT_R8_UNORM;
            case RGBA8:
                return VK_FORMAT_R8G8B8A8_UNORM;
            case R16F:
                return VK_FORMAT_R16_SFLOAT;
            case RG16F:
                return VK_FORMAT_R16G16_SFLOAT;
            case RGBA16F:
                return VK_FORMAT_R16G16B16A16_SFLOAT;
            case R32F:
                return VK_FORMAT_R32_SFLOAT;
            case R32UI:
                return VK_FORMAT_R32_UINT;
            case RG32F:
                return VK_FORMAT_R32G32_SFLOAT;
            case RGBA32F:
                return VK_FORMAT_R32G32B32A32_SFLOAT;
            case RGB111110F:
                return VK_FORMAT_B10G11R11_UFLOAT_PACK32;
            default:
                throw new UnsupportedOperationException("Unsupported color attachment format " + format);
        }
    }

    @Override
    public int hashCode() {
        int hash = 31 * (31 * Arrays.hashCode(colors) + (depth == null ? 0 : depth.hashCode())) + samples;
        return srgbWrite ? ~hash : hash;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof VulkanAttachmentLayout)) {
            return false;
        }
        VulkanAttachmentLayout layout = (VulkanAttachmentLayout) other;
        return depth == layout.depth && samples == layout.samples && srgbWrite == layout.srgbWrite
                && Arrays.equals(colors, layout.colors);
    }
}
