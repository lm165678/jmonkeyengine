/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.vt;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Project-wide VT conversion settings. Run on a worker, with no external
 * writers. Each file is replaced atomically. Conversion errors leave existing
 * packs untouched. A publication failure rolls back the replacements.
 * <pre>{@code
 * // 第一步：修改项目参数，重建已有页包。关闭预览，等待工作线程完成。
 * ProjectPagePacks.apply(root, true, 64, -0.5f);
 * // 第二步：新建单张页包也使用项目尺寸，原始 DDS 仍保留。
 * ProjectPagePacks.build(root, root.resolve("Textures/road.dds"));
 * // 第三步：重新启动游戏。仅调整偏移、关闭 VT 都不必重新切页。
 * ProjectPagePacks.apply(root, false, 64, 0f);
 * }</pre>
 */
public final class ProjectPagePacks {
    public static final String MARKER = "VT/project.properties";
    public static final String ENABLED = "enabled";
    public static final String PAGE_SIZE = "pageSize";
    public static final String LOD_BIAS = "lodBias";
    private static final Logger LOG = Logger.getLogger(ProjectPagePacks.class.getName());

    private ProjectPagePacks() {
    }

    /** Read launch defaults for a game or an editor preview. */
    public static Properties settings(Path root) throws IOException {
        Path file = root.resolve(MARKER);
        Properties values = new Properties();
        if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 65536
                    || !file.toRealPath().startsWith(root.toRealPath())) {
                throw new IOException("Invalid VT configuration " + file);
            }
            try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                values.load(reader);
            }
        }
        return values;
    }

    /** Default page interior is 128 pixels. */
    public static int pageSize(Properties values) {
        return PageLayout.checkSize(Integer.parseInt(values.getProperty(PAGE_SIZE, "128").strip()));
    }

    /** Default MIP bias is zero for full-resolution derivatives. */
    public static float lodBias(Properties values) {
        return VirtualTextures.checkLodBias(Float.parseFloat(values.getProperty(LOD_BIAS, "0")));
    }

    /** Build a new pack or validate an existing one against the current project layout. */
    public static synchronized boolean build(Path root, Path source) throws IOException {
        return PagePack.build(source, pageSize(settings(root)));
    }

    /** Update conversion settings while keeping the project's current physical pool configuration. */
    public static synchronized int apply(Path assets, boolean enabled, int pageSize, float bias) throws IOException {
        return apply(assets, enabled, pageSize, bias, null);
    }

    /**
     * Publish the settings after all staged pages are ready. Changes to pool
     * limits alone leave the page packs untouched. See {@link VtPoolSettings}
     * for a worker-thread example and how to restore previous settings.
     *
     * @param assets project asset root
     * @param enabled whether to enable VT on game startup
     * @param pageSize interior tile size in pixels, 64, 128 or 256
     * @param bias level-of-detail bias, -8 to 8
     * @param pools replacement pool settings, or null to keep all existing pool keys
     * @return the number of regenerated DDS and lightmap packs
     * @throws IOException if the configuration or a pack could not be read or published
     */
    public static synchronized int apply(Path assets, boolean enabled, int pageSize, float bias, VtPoolSettings pools)
            throws IOException {
        PageLayout.checkSize(pageSize);
        VirtualTextures.checkLodBias(bias);
        Path root = assets.toRealPath();
        Properties values = settings(root);
        boolean resize = pageSize != pageSize(values);
        values.setProperty(ENABLED, Boolean.toString(enabled));
        values.setProperty(PAGE_SIZE, Integer.toString(pageSize));
        values.setProperty(LOD_BIAS, Float.toString(bias));
        if (pools != null) {
            pools.writeTo(values);
        }
        Path marker = root.resolve(MARKER);
        Files.createDirectories(marker.getParent());
        if (!marker.getParent().toRealPath().equals(marker.getParent())) {
            throw new IOException("Invalid VT directory " + marker);
        }
        List<Replacement> packs = new ArrayList<>();
        Path config = temporary(marker);
        try {
            try (var writer = Files.newBufferedWriter(config, StandardCharsets.UTF_8)) {
                values.store(writer, null);
            }
            if (Files.size(config) > 65536) {
                throw new IOException("VT configuration exceeds 64 KiB");
            }
            if (resize) {
                try (var files = Files.walk(root)) {
                    var iterator = files.iterator();
                    while (iterator.hasNext()) {
                        Path file = iterator.next();
                        String name = file.getFileName().toString();
                        String lower = name.toLowerCase(Locale.ROOT);
                        if (!lower.endsWith(".dds.vt") && !lower.endsWith(".j3o.vt")) {
                            continue;
                        }
                        Path source = file.resolveSibling(name.substring(0, name.length() - 3));
                        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                                || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                                || !file.toRealPath().startsWith(root) || !source.toRealPath().startsWith(root)) {
                            throw new IOException("Missing or invalid VT source " + source);
                        }
                        Replacement replacement = new Replacement(file);
                        packs.add(replacement);
                        PagePack.convert(source, replacement.staged, pageSize);
                    }
                }
            }
            for (Replacement pack : packs) {
                pack.publish();
            }
            replace(config, marker);
            return packs.size();
        } catch (IOException | RuntimeException error) {
            for (Replacement pack : packs) {
                pack.rollback(error);
            }
            throw error;
        } finally {
            clean(config);
            for (Replacement pack : packs) {
                clean(pack.staged);
                clean(pack.backup);
            }
        }
    }

    private static Path temporary(Path target) throws IOException {
        return Files.createTempFile(target.getParent(), ".jme-vt-", ".tmp");
    }

    private static void replace(Path from, Path to) throws IOException {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void clean(Path file) {
        if (file != null) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException error) {
                LOG.log(Level.WARNING, "Cannot remove temporary VT file " + file, error);
            }
        }
    }

    private static final class Replacement {
        final Path target;
        final Path staged;
        Path backup;
        boolean published;

        Replacement(Path target) throws IOException {
            this.target = target;
            staged = temporary(target);
        }

        void publish() throws IOException {
            backup = temporary(target);
            Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
            replace(staged, target);
            published = true;
        }

        void rollback(Throwable failure) {
            if (published) {
                try {
                    replace(backup, target);
                } catch (IOException error) {
                    failure.addSuppressed(error);
                    LOG.log(Level.SEVERE, "Recover " + target + " from " + backup, error);
                    backup = null;
                }
            }
        }
    }
}
