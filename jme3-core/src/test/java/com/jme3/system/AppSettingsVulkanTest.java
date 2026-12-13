/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.system;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AppSettingsVulkanTest {
    @Test
    void standardVersionsSurviveSettingsCopy() {
        for (int minor = 0; minor <= 4; minor++) {
            AppSettings settings = new AppSettings(true);
            settings.setRenderer("Vulkan-1." + minor);
            AppSettings copy = new AppSettings(false);
            copy.copyFrom(settings);
            assertTrue(copy.isVulkanRenderer());
            assertEquals((1 << 22) | (minor << 12), copy.getVulkanApiVersion());
        }
    }

    @Test
    void oldRendererAndCustomDefaultsStayUnchanged() {
        AppSettings settings = new AppSettings(true);
        String original = settings.getRenderer();
        assertFalse(settings.isVulkanRenderer());
        assertEquals(1 << 22, settings.getVulkanApiVersion());
        assertEquals(original, settings.getRenderer());
        settings.putInteger("VulkanApiVersion", (1 << 22) | (2 << 12));
        assertEquals((1 << 22) | (2 << 12), settings.getVulkanApiVersion());
    }

    @Test
    void invalidVersionIsNotSilentlyDowngraded() {
        AppSettings settings = new AppSettings(true);
        settings.setRenderer("Vulkan-1.99");
        assertThrows(IllegalArgumentException.class, settings::getVulkanApiVersion);
    }
}
