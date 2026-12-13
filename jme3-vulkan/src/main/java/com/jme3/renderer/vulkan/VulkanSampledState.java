/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.rgi.RGIResourceDependencies;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;

/** Captured sampler inputs, including non-material environment/probe bindings. */
final class VulkanSampledState implements AutoCloseable {
    final Texture texture;
    final Image image;
    private final Texture.MinFilter min;
    private final Texture.MagFilter mag;
    private final Texture.WrapMode s;
    private final Texture.WrapMode t;
    private final Texture.WrapMode r;
    private final Texture.ShadowCompareMode compare;
    private final int anisotropy;
    private final RGIResourceDependencies resources = new RGIResourceDependencies();
    private final long version;
    private final boolean tracked;

    static boolean tracked(Texture texture) {
        return texture == null || texture.getClass() == com.jme3.texture.Texture2D.class
                || texture.getClass() == com.jme3.texture.Texture3D.class
                || texture.getClass() == com.jme3.texture.TextureArray.class
                || texture.getClass() == com.jme3.texture.TextureCubeMap.class;
    }

    VulkanSampledState(Texture texture) {
        this(texture, true);
    }

    VulkanSampledState(Texture texture, boolean watchContents) {
        this.texture = texture;
        image = texture == null ? null : texture.getImage();
        min = texture == null ? null : texture.getMinFilter();
        mag = texture == null ? null : texture.getMagFilter();
        s = texture == null ? null : texture.getWrap(Texture.WrapAxis.S);
        t = texture == null ? null : texture.getWrap(Texture.WrapAxis.T);
        r = texture != null && (texture.getType() == Texture.Type.ThreeDimensional
                || texture.getType() == Texture.Type.CubeMap) ? texture.getWrap(Texture.WrapAxis.R) : null;
        compare = texture == null ? null : texture.getShadowCompareMode();
        anisotropy = texture == null ? 0 : texture.getAnisotropicFilter();
        tracked = tracked(texture);
        if (texture != null && tracked) {
            resources.addInput(texture.getChangeTracker());
        }
        if (image != null && watchContents) {
            resources.add(image);
        }
        version = resources.version();
    }

    boolean matches() {
        return resources.isCurrent(version) && (tracked || (texture.getImage() == image
                && texture.getMinFilter() == min && texture.getMagFilter() == mag
                && texture.getWrap(Texture.WrapAxis.S) == s && texture.getWrap(Texture.WrapAxis.T) == t
                && (r == null || texture.getWrap(Texture.WrapAxis.R) == r) && texture.getShadowCompareMode() == compare
                && texture.getAnisotropicFilter() == anisotropy));
    }

    @Override
    public void close() {
        resources.close();
    }
}
