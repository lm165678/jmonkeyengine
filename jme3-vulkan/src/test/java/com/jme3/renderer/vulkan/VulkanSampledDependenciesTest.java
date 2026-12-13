/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanSampledDependenciesTest {
    @Test
    void deduplicatesSharedTexturesAndUnsubscribesOnRetirement() {
        int[] changes = {0};
        Texture2D texture = new Texture2D(4, 4, Image.Format.RGBA8);
        VulkanSampledDependencies saved = new VulkanSampledDependencies(() -> changes[0]++);
        assertTrue(saved.add(texture));
        assertTrue(saved.add(texture));
        assertTrue(saved.add(null));
        texture.setWrap(Texture.WrapMode.Repeat);
        assertEquals(1, changes[0]);
        texture.getImage().setUpdateNeeded();
        assertEquals(2, changes[0]);
        texture.setImage(new Texture2D(4, 4, Image.Format.RGBA8).getImage());
        assertEquals(3, changes[0]);
        saved.close();
        texture.setWrap(Texture.WrapMode.Clamp);
        assertEquals(3, changes[0]);
        saved.close();
    }

    @Test
    void observesSharedImagesOnceAndDoesNotAcceptUntrackedSubclass() {
        int[] changes = {0};
        Texture2D a = new Texture2D(4, 4, Image.Format.RGBA8);
        Texture2D b = new Texture2D(a.getImage());
        try (VulkanSampledDependencies saved = new VulkanSampledDependencies(() -> changes[0]++)) {
            assertTrue(saved.add(a));
            assertTrue(saved.add(b));
            assertFalse(saved.add(new Texture2D() { }));
            a.getImage().setUpdateNeeded();
            assertEquals(1, changes[0]);
        }
        a.getImage().setUpdateNeeded();
        assertEquals(1, changes[0]);
    }
}
