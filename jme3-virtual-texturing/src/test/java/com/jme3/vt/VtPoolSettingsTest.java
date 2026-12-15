/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.vt;

import com.jme3.texture.Image;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class VtPoolSettingsTest {
    @Test
    void defaultsAndLegacyKeys() {
        Properties values = new Properties();
        VtPoolSettings defaults = VtPoolSettings.from(values);
        assertEquals(new VtPoolSettings(32, 256, 8, false, 64, Map.of()), defaults);
        values.setProperty("poolSide", " 24 ");
        values.setProperty("uploadsPerFrame", "16");
        values.setProperty("budgetMiB", "512");
        VtPoolSettings legacy = VtPoolSettings.from(values);
        assertEquals(new VtPoolSettings(24, 512, 16, false, 64, Map.of()), legacy);
        assertEquals(24, legacy.sideFor(Image.Format.BC7_UNORM));
    }

    @Test
    void overridesAreImmutableAndAffectValueEquality() {
        Map<Image.Format, Integer> overrides = new EnumMap<>(Image.Format.class);
        overrides.put(Image.Format.RGBA8, 4);
        VtPoolSettings pools = new VtPoolSettings(16, 256, 8, true, 32, overrides);
        overrides.put(Image.Format.RGBA8, 8);
        assertEquals(4, pools.sideFor(Image.Format.RGBA8));
        assertEquals(16, pools.sideFor(Image.Format.RGBA16F));
        assertNotEquals(pools, new VtPoolSettings(16, 256, 8, true, 32, overrides));
        assertThrows(UnsupportedOperationException.class, pools.overrides::clear);
        assertThrows(UnsupportedOperationException.class, VtPoolSettings.formats()::clear);
    }

    @Test
    void estimatesMatchEverySupportedPageLayout() {
        for (Image.Format format : Image.Format.values()) {
            if (!VtPoolSettings.formats().contains(format)) {
                assertThrows(IllegalArgumentException.class, () -> new PageLayout(128, 128, format), format.name());
                continue;
            }
            for (int pageSize : new int[]{64, 128, 256}) {
                PageLayout layout = new PageLayout(256, 256, format, 0, pageSize);
                assertEquals((long) layout.bytes * 64 * 64, VtPoolSettings.estimateBytes(format, pageSize, 64));
            }
        }
        assertEquals(136L * 136 * 32 * 32 / 2, VtPoolSettings.estimateBytes(Image.Format.DXT1, 128, 32));
        assertEquals(264L * 264 * 16 * 64 * 64, VtPoolSettings.estimateBytes(Image.Format.RGBA32F, 256, 64));
        assertThrows(IllegalArgumentException.class, () -> VtPoolSettings.estimateBytes(Image.Format.DXT1, 96, 16));
        assertThrows(IllegalArgumentException.class, () -> VtPoolSettings.estimateBytes(Image.Format.DXT1, 128, 0));
    }

    @Test
    void validatesLimitsAndOnlyEnforcesGrowthCeilingWhenEnabled() {
        Properties values = new Properties();
        for (var invalid : Map.of("poolSide", "1", "budgetMiB", "0", "uploadsPerFrame", "129",
                "autoGrow", "maybe", "maxPoolSide", "65", "poolSide.DXT5", "abc").entrySet()) {
            values.clear();
            values.setProperty(invalid.getKey(), invalid.getValue());
            assertThrows(IllegalArgumentException.class, () -> VtPoolSettings.from(values));
        }
        assertThrows(IllegalArgumentException.class,
                () -> new VtPoolSettings(2, 1, 1, true, 64, Map.of(Image.Format.RGB8, 2)));
        assertThrows(IllegalArgumentException.class,
                () -> new VtPoolSettings(64, 1, 1, true, 32, Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new VtPoolSettings(2, 1, 1, true, 32, Map.of(Image.Format.RGBA8, 33)));
        assertDoesNotThrow(() -> new VtPoolSettings(64, 1, 128, false, 2, Map.of(Image.Format.RGBA8, 64)));
    }

    @Test
    void poolChangesPreserveOtherOptionsAndDoNotRebuildPacks(@TempDir Path root) throws IOException {
        Path marker = root.resolve(ProjectPagePacks.MARKER);
        Files.createDirectories(marker.getParent());
        Files.writeString(marker, "compute=false\nsparseHits=true\ncustom=keep\npoolSide.DXT1=12\n");
        // An orphaned pack would fail the operation if a resize was attempted.
        Path orphan = Files.writeString(root.resolve("missing.dds.vt"), "unchanged");
        VtPoolSettings pools = new VtPoolSettings(16, 384, 12, true, 48, Map.of(Image.Format.BC7_UNORM, 32));
        assertEquals(0, ProjectPagePacks.apply(root, true, 128, -.25f, pools));
        Properties saved = ProjectPagePacks.settings(root);
        VtPoolSettings restored = VtPoolSettings.from(saved);
        assertEquals(pools, restored);
        assertEquals(pools.hashCode(), restored.hashCode());
        assertEquals("32", saved.getProperty("poolSide.BC7_UNORM"));
        assertNull(saved.getProperty("poolSide.DXT1"));
        assertEquals("false", saved.getProperty("compute"));
        assertEquals("true", saved.getProperty("sparseHits"));
        assertEquals("keep", saved.getProperty("custom"));
        assertEquals(0, ProjectPagePacks.apply(root, false, 128, 0f));
        assertEquals(pools, VtPoolSettings.from(ProjectPagePacks.settings(root)));
        byte[] before = Files.readAllBytes(marker);
        VtPoolSettings defaults = VtPoolSettings.from(new Properties());
        assertThrows(IOException.class, () -> ProjectPagePacks.apply(root, true, 256, 0f, defaults));
        assertArrayEquals(before, Files.readAllBytes(marker));
        assertEquals("unchanged", Files.readString(orphan));
    }
}
