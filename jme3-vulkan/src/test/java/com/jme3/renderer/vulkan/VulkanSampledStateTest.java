/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanSampledStateTest {
    @Test
    void liveImageContentsCanChangeWithoutHidingSamplerChanges() {
        Texture2D texture = new Texture2D(4, 4, Image.Format.RGBA8);
        texture.setMagFilter(Texture.MagFilter.Bilinear);
        try (VulkanSampledState saved = new VulkanSampledState(texture, false)) {
            texture.getImage().setUpdateNeeded();
            assertTrue(saved.matches());
            texture.setMagFilter(Texture.MagFilter.Nearest);
            assertFalse(saved.matches());
        }
        try (VulkanSampledState refreshed = new VulkanSampledState(texture, false)) {
            assertTrue(refreshed.matches());
            texture.setShadowCompareMode(Texture.ShadowCompareMode.LessOrEqual);
            assertFalse(refreshed.matches());
        }
        try (VulkanSampledState refreshed = new VulkanSampledState(texture, false)) {
            texture.setImage(new Texture2D(4, 4, Image.Format.RGBA8).getImage());
            assertFalse(refreshed.matches());
        }
    }

    @Test
    void twoDimensionalSamplerAndImageMutationsInvalidate() {
        Texture2D texture = new Texture2D(4, 4, Image.Format.RGBA8);
        try (VulkanSampledState saved = new VulkanSampledState(texture)) {
            assertTrue(saved.matches());
            texture.setWrap(Texture.WrapAxis.S, Texture.WrapMode.Repeat);
            assertFalse(saved.matches());
        }
        try (VulkanSampledState saved = new VulkanSampledState(texture)) {
            assertTrue(saved.matches());
            texture.getImage().setUpdateNeeded();
            assertFalse(saved.matches());
        }
        try (VulkanSampledState saved = new VulkanSampledState(texture)) {
            texture.setImage(new Texture2D(4, 4, Image.Format.RGBA8).getImage());
            assertFalse(saved.matches());
        }
    }
}
