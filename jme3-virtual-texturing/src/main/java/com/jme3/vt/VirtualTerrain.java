/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.vt;

import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.texture.image.ColorSpace;

/**
 * J3O settings for one square XZ terrain centered at the origin. Use a
 * single non-repeating, normalized color slot (+U along X, +V along -Z).
 * The optional RVT source must be a separate, uniquely named subtree of
 * the same scene. Set its cull hint to Always to hide it from the main view.
 * AVT can prioritize either its runtime pages or a square disk pack.
 * Save between frames on the scene thread. Reload the model or toggle the
 * VT state/preview after changing settings. No metadata means ordinary SVT.
 * <pre>{@code
 * // 第一步：为地形选择接收颜色的槽位，指定独立的俯视投影源节点。
 * VirtualTerrain.set(terrain, "Tex1", "Roads", 4096f, 256f, 16384, 61);
 * // 第二步：保存 J3O，启用项目 VT 后照常加载。设空源名称只使用磁盘页。
 * VirtualTerrain.set(terrain, "Tex1", "", 4096f, 256f, 16384, 61);
 * // 第三步：优先页数设为零可关闭自适应。两者同时关闭可移除配置。
 * VirtualTerrain.clear(terrain);
 * }</pre>
 */
public final class VirtualTerrain {
    private static final String SLOT = "vt.slot";
    private static final String SOURCE = "vt.source";
    private static final String EXTENT = "vt.extent";
    private static final String ALTITUDE = "vt.altitude";
    private static final String RESOLUTION = "vt.resolution";
    private static final String PRIORITY = "vt.priority";

    private VirtualTerrain() {
    }

    /** Assign terrain metadata. Zero priority disables adaptive allocation. */
    public static void set(Spatial terrain, String slot, String source, float extent, float altitude,
            int resolution, int priority) {
        if (slot == null || slot.isBlank() || source == null || !Float.isFinite(extent) || extent <= 0f
                || !Float.isFinite(altitude) || altitude <= 0f || Integer.bitCount(resolution) != 1
                || resolution < 256 || resolution > 262144 || priority < 0 || priority > 2048) {
            throw new IllegalArgumentException("Invalid virtual terrain settings");
        }
        if (priority == 0 && source.isBlank()) {
            clear(terrain);
            return;
        }
        terrain.setUserData(SLOT, slot.strip());
        terrain.setUserData(SOURCE, source.strip());
        terrain.setUserData(EXTENT, extent);
        terrain.setUserData(ALTITUDE, altitude);
        terrain.setUserData(RESOLUTION, resolution);
        terrain.setUserData(PRIORITY, priority);
    }

    /** Remove RVT and AVT settings without changing ordinary materials. */
    public static void clear(Spatial terrain) {
        for (String key : new String[]{SLOT, SOURCE, EXTENT, ALTITUDE, RESOLUTION, PRIORITY}) {
            terrain.setUserData(key, null);
        }
    }

    public static String slot(Spatial terrain) {
        return terrain.getUserData(SLOT);
    }

    public static String source(Spatial terrain) {
        return terrain.getUserData(SOURCE);
    }

    public static float extent(Spatial terrain) {
        Float size = terrain.getUserData(EXTENT);
        return size == null ? 1024f : size;
    }

    public static float altitude(Spatial terrain) {
        Float height = terrain.getUserData(ALTITUDE);
        return height == null ? 256f : height;
    }

    public static int resolution(Spatial terrain) {
        Integer size = terrain.getUserData(RESOLUTION);
        return size == null ? 16384 : size;
    }

    public static int priority(Spatial terrain) {
        Integer pages = terrain.getUserData(PRIORITY);
        return pages == null ? 0 : pages;
    }

    static void bind(VirtualTextures vt, Spatial scene, Spatial terrain, int pageSize, int poolSide) {
        String slot = slot(terrain);
        String name = source(terrain);
        float extent = extent(terrain);
        int resolution = resolution(terrain);
        PageSource pages;
        if (name != null && !name.isBlank()) {
            Spatial source = scene instanceof Node ? ((Node) scene).getChild(name) : null;
            if (source == null || source == terrain || terrain instanceof Node && source.hasAncestor((Node) terrain)
                    || source instanceof Node && terrain.hasAncestor((Node) source)) {
                throw new IllegalArgumentException("Expected an independent RVT source " + name);
            }
            pages = RuntimePages.terrain(resolution, source, extent, altitude(terrain), pageSize);
            vt.bindTerrain(terrain, slot, pages, ColorSpace.Linear);
        } else {
            pages = vt.terrainSource(terrain, slot);
        }
        if (priority(terrain) > 0) {
            vt.trackAdaptive(pages, extent, Math.min(priority(terrain), poolSide * poolSide / 2), resolution);
        }
    }
}
