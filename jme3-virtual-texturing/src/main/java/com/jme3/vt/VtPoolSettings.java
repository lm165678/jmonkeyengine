/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.vt;

import com.jme3.texture.Image;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

/**
 * Immutable physical atlas configuration shared by games and editor previews.
 * The default is 32 by 32 pages per pool, 256 MiB of atlas payload and
 * 8 uploads per viewport per frame. Growth is off by default, with a maximum
 * edge of 64 pages when enabled. Different color spaces and page sizes use
 * separate atlases even when the format is identical.
 * <p>
 * Growth can accommodate pinned roots during discovery. During streaming,
 * a full pool must see repeated misses on three distinct frames, with at most
 * eight frames between them. Each step targets 50% more pages per side,
 * waits 30 frames before retrying and preserves existing page addresses.
 * Device, page-table and byte limits can reduce or prevent a step. There is
 * no automatic shrink. Closing the session releases the allocations.
 * While a pool can grow, it keeps its image data current for migration.
 * Runtime-generated tiles in that pool use asynchronous readback instead of
 * direct GPU copies. Reallocating an atlas can cause a frame-time spike.
 * <p>
 * Read and save project settings on a worker thread. Recreate the preview or
 * restart the game to use the new pool configuration. Existing sessions keep
 * their original settings.
 * <pre>{@code
 * // 第一步：关闭预览，在工作线程读取项目原有设置。
 * Properties values = ProjectPagePacks.settings(assets);
 * VtPoolSettings previous = VtPoolSettings.from(values);
 * // 第二步：默认每边 16 页，BC7 每边 32 页，允许在预算内扩至每边 48 页。
 * VtPoolSettings pools = new VtPoolSettings(16, 256, 8, true, 48,
 *         Map.of(Image.Format.BC7_UNORM, 32));
 * int pageSize = ProjectPagePacks.pageSize(values);
 * float bias = ProjectPagePacks.lodBias(values);
 * ProjectPagePacks.apply(assets, true, pageSize, bias, pools);
 * // 第三步：需要恢复原池配置时写回之前的值，再重新打开预览或启动游戏。
 * ProjectPagePacks.apply(assets, true, pageSize, bias, previous);
 * }</pre>
 */
public final class VtPoolSettings {
    private static final String SIDE = "poolSide";
    private static final String BUDGET = "budgetMiB";
    private static final String UPLOADS = "uploadsPerFrame";
    private static final String GROW = "autoGrow";
    private static final String MAX_SIDE = "maxPoolSide";
    private static final List<Image.Format> FORMATS = List.of(
            Image.Format.DXT1, Image.Format.DXT1A, Image.Format.DXT3, Image.Format.DXT5,
            Image.Format.RGTC1, Image.Format.RGTC2, Image.Format.SIGNED_RGTC1, Image.Format.SIGNED_RGTC2,
            Image.Format.BC6H_SF16, Image.Format.BC6H_UF16, Image.Format.BC7_UNORM, Image.Format.BC7_UNORM_SRGB,
            Image.Format.RGBA8, Image.Format.RGBA16F, Image.Format.RGBA32F);

    /** Default initial edge length in pages. */
    public final int poolSide;
    /** Maximum atlas payload in MiB, excluding staging buffers, page tables and driver overhead. */
    public final int budgetMiB;
    /** Maximum page uploads per viewport per frame. */
    public final int uploadsPerFrame;
    /** Whether pools may expand beyond their initial size within the budget. */
    public final boolean autoGrow;
    /** Maximum edge length in pages when growth is enabled. */
    public final int maxPoolSide;
    /** Immutable initial edge lengths for formats that override the default. */
    public final Map<Image.Format, Integer> overrides;

    /**
     * @param poolSide default edge in pages, 2 to 64
     * @param budgetMiB positive atlas budget in MiB
     * @param uploadsPerFrame upload limit per viewport, 1 to 128
     * @param autoGrow allow growth subject to the page and memory limits
     * @param maxPoolSide growth limit, 2 to 64, at least every starting edge if enabled
     * @param overrides initial edge lengths in pages by format, 2 to 64
     */
    public VtPoolSettings(int poolSide, int budgetMiB, int uploadsPerFrame, boolean autoGrow,
            int maxPoolSide, Map<Image.Format, Integer> overrides) {
        checkSide(maxPoolSide, 64, MAX_SIDE);
        int limit = autoGrow ? maxPoolSide : 64;
        checkSide(poolSide, limit, SIDE);
        if (budgetMiB <= 0) {
            throw new IllegalArgumentException("VT budgetMiB must be positive");
        }
        if (uploadsPerFrame < 1 || uploadsPerFrame > 128) {
            throw new IllegalArgumentException("Expected 1 to 128 VT uploads per frame");
        }
        this.overrides = Map.copyOf(overrides);
        this.overrides.forEach((format, side) -> {
            if (!FORMATS.contains(format)) {
                throw new IllegalArgumentException("Unsupported VT pool format " + format);
            }
            checkSide(side, limit, SIDE + "." + format.name());
        });
        this.poolSide = poolSide;
        this.budgetMiB = budgetMiB;
        this.uploadsPerFrame = uploadsPerFrame;
        this.autoGrow = autoGrow;
        this.maxPoolSide = maxPoolSide;
    }

    private static void checkSide(int side, int limit, String key) {
        if (side < 2 || side > limit) {
            throw new IllegalArgumentException("Expected " + key + " between 2 and " + limit + " pages");
        }
    }

    /**
     * Read poolSide, budgetMiB, uploadsPerFrame, autoGrow, maxPoolSide and
     * poolSide.&lt;Image.Format name&gt; from a project's VT properties.
     * Missing keys inherit the defaults. No files or GPU resources are opened.
     *
     * @param values properties returned by {@link ProjectPagePacks#settings}
     * @return a validated snapshot
     * @throws IllegalArgumentException if a supported setting is invalid
     */
    public static VtPoolSettings from(Properties values) {
        Map<Image.Format, Integer> overrides = new EnumMap<>(Image.Format.class);
        for (Image.Format format : FORMATS) {
            String key = SIDE + "." + format.name();
            if (values.getProperty(key) != null) {
                overrides.put(format, integer(values, key, 0));
            }
        }
        String grow = values.getProperty(GROW, "false").strip();
        if (!"true".equalsIgnoreCase(grow) && !"false".equalsIgnoreCase(grow)) {
            throw new IllegalArgumentException("Expected true or false for VT autoGrow");
        }
        return new VtPoolSettings(integer(values, SIDE, 32), integer(values, BUDGET, 256),
                integer(values, UPLOADS, 8), Boolean.parseBoolean(grow), integer(values, MAX_SIDE, 64), overrides);
    }

    private static int integer(Properties values, String name, int fallback) {
        String value = values.getProperty(name);
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.strip());
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("Expected an integer for VT " + name, error);
        }
    }

    void writeTo(Properties values) {
        values.setProperty(SIDE, Integer.toString(poolSide));
        values.setProperty(BUDGET, Integer.toString(budgetMiB));
        values.setProperty(UPLOADS, Integer.toString(uploadsPerFrame));
        values.setProperty(GROW, Boolean.toString(autoGrow));
        values.setProperty(MAX_SIDE, Integer.toString(maxPoolSide));
        for (Image.Format format : FORMATS) {
            String key = SIDE + "." + format.name();
            Integer side = overrides.get(format);
            if (side == null) {
                values.remove(key);
            } else {
                values.setProperty(key, side.toString());
            }
        }
    }

    /** @return the immutable list of formats accepted by {@link PageLayout} */
    public static List<Image.Format> formats() {
        return FORMATS;
    }

    /** @return the format's initial pool edge in pages, falling back to {@link #poolSide} */
    public int sideFor(Image.Format format) {
        return overrides.getOrDefault(format, poolSide);
    }

    /**
     * Estimate one physical atlas, including the gutters and block compression.
     * Count each distinct format, color space and page size separately.
     *
     * @param format a VT page format
     * @param pageSize page interior in pixels, 64, 128 or 256
     * @param side pool edge in pages, 2 to 64
     * @return texture payload in bytes
     */
    public static long estimateBytes(Image.Format format, int pageSize, int side) {
        checkSide(side, 64, SIDE);
        PageLayout layout = new PageLayout(pageSize, pageSize, format, 0, pageSize);
        return (long) layout.bytes * side * side;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof VtPoolSettings)) {
            return false;
        }
        VtPoolSettings that = (VtPoolSettings) other;
        return poolSide == that.poolSide && budgetMiB == that.budgetMiB && uploadsPerFrame == that.uploadsPerFrame
                && autoGrow == that.autoGrow && maxPoolSide == that.maxPoolSide && overrides.equals(that.overrides);
    }

    @Override
    public int hashCode() {
        return Objects.hash(poolSide, budgetMiB, uploadsPerFrame, autoGrow, maxPoolSide, overrides);
    }
}
