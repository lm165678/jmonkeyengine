/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.awt;

import java.util.Locale;
import java.util.ResourceBundle;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SettingsDialogResourcesTest {
    @Test
    void backendLabelIsRgiInEnglishAndSimplifiedChinese() {
        ResourceBundle.Control control = ResourceBundle.Control.getNoFallbackControl(
                ResourceBundle.Control.FORMAT_PROPERTIES);
        for (Locale locale : new Locale[] {Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE}) {
            ResourceBundle bundle = ResourceBundle.getBundle("com.jme3.app/SettingsDialog", locale, control);
            if (locale.equals(Locale.SIMPLIFIED_CHINESE)) {
                assertEquals(locale, bundle.getLocale());
            }
            assertEquals("RGI", bundle.getString("label.renderer"));
            String hint = bundle.getString("tooltip.hdrDisplayOutput");
            assertTrue(hint.contains("Vulkan"));
            assertTrue(hint.contains("OpenGL"));
        }
    }
}
