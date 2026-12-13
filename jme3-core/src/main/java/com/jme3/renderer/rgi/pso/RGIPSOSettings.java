/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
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
package com.jme3.renderer.rgi.pso;

import com.jme3.system.AppSettings;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Properties;
import java.util.StringJoiner;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Immutable PSO policy for one device. Resolve at startup on a thread with
 * access to the project's resource loader. Keep the loader available until
 * device teardown. Changes take effect on the next device creation.
 *
 * <p>Each explicit application setting overrides its corresponding
 * {@code jme.rgi.pso.*} system property. The property suffixes are
 * {@code collect}, {@code load}, {@code preload}, {@code dir}, {@code cache},
 * {@code idleEntries} and {@code diagnostics}. All features default to off.
 * An invalid or blank explicit storage directory disables PSO management.
 * A blank cache directory selects an in-memory driver cache.</p>
 *
 * <p>The UTF-8 classpath resource {@code PSO/project.properties} can supply
 * {@code load=true} and an optional {@code preload=Global,Scenes/Atrium}.
 * Project lists are loaded automatically only when loading is enabled and
 * collection is inactive. An explicit list selection works independently.
 * Blank selections clear inherited values. For unpacked assets only,
 * {@code .jme-pso.dev.properties} beside the asset root can select a single
 * {@code collect=Scenes/Atrium}. Packaged properties cannot select output
 * paths or start collection. Invalid list ids are ignored.</p>
 *
 * <pre>{@code
 * // 第一步：在创建设备前指定项目清单。未指定目录时，优先使用项目资源。
 * AppSettings settings = new AppSettings(true);
 * settings.setPsoLoadEnabled(true);
 * settings.setPsoPreload("Global,Scenes/Atrium");
 * settings.setPsoIdleEntries(8);
 * settings.setPsoDiagnostics(true);
 * RGIPSOSettings startup = settings.getPsoSettings();
 * // 第二步：开发采集使用独立启动配置，空缓存目录表示只在内存中缓存。
 * AppSettings capture = new AppSettings(true);
 * capture.setPsoDirectory("build/PSO");
 * capture.setPsoCacheDirectory("");
 * capture.setPsoCollection("Scenes/Atrium");
 * capture.setPsoPreload("");
 * // 第三步：下次启动可显式关闭所有入口。移除这些设置则恢复继承。
 * settings.setPsoCollection("");
 * settings.setPsoPreload("");
 * settings.setPsoLoadEnabled(false);
 * settings.setPsoDiagnostics(false);
 * }</pre>
 */
public final class RGIPSOSettings {
    private static final Logger LOG = Logger.getLogger(RGIPSOSettings.class.getName());
    private static final String PREFIX = "jme.rgi.pso.";
    private static final String MARKER = "PSO/project.properties";
    private static final int MAX_PROPERTIES_BYTES = 64 * 1024;

    /** Development list id, empty when collection is disabled. */
    public final String collect;
    /** Startup list ids separated by commas, empty for no automatic preparation. */
    public final String preload;
    /** Enable loading lists on demand, even without startup lists. */
    public final boolean load;
    /** Filesystem store, defaulting to the unpacked project's PSO folder or relative PSO. */
    public final Path directory;
    /** Driver cache folder, normally ~/.jme3/vulkan-pso. Null selects memory only. */
    public final Path cacheDirectory;
    /** Maximum unused preloaded entries to retain. Zero releases immediately. */
    public final int idleEntries;
    /** Whether to report backend cache statistics. */
    public final boolean diagnostics;
    /** Borrowed class loader for PSO resources, null for filesystem access. */
    public final ClassLoader resources;

    /**
     * Resolve a snapshot without modifying settings, creating files or setting
     * system properties. This may read project metadata and belongs outside
     * recording and draw submission.
     *
     * @param settings application overrides, or null to inherit all settings
     * @return a device-independent configuration
     */
    public static RGIPSOSettings resolve(AppSettings settings) {
        ClassLoader context;
        try {
            context = Thread.currentThread().getContextClassLoader();
        } catch (SecurityException denied) {
            context = null;
        }
        return new RGIPSOSettings(settings, context, RGIPSOSettings::systemProperty);
    }

    // Keep resolution independent of process-wide state for isolated project tests.
    RGIPSOSettings(AppSettings settings, ClassLoader context, Function<String, String> system) {
        URL marker = marker(context);
        if (marker == null && context != RGIPSOSettings.class.getClassLoader()) {
            context = RGIPSOSettings.class.getClassLoader();
            marker = marker(context);
        }
        Properties project = read(marker);
        Path local = localDirectory(marker);
        String root = option(settings, "PsoDirectory", String.class, system, "dir");
        String capture = option(settings, "PsoCollect", String.class, system, "collect");
        String loading = option(settings, "PsoLoad", Boolean.class, system, "load");
        String lists = option(settings, "PsoPreload", String.class, system, "preload");
        String cache = option(settings, "PsoCacheDirectory", String.class, system, "cache");
        String idle = option(settings, "PsoIdleEntries", Integer.class, system, "idleEntries");

        Path store = root == null ? local : path(root);
        boolean invalidRoot = root != null && store == null;
        directory = store == null ? Path.of("PSO") : store;
        if (capture == null && local != null) {
            capture = developmentList(local);
        }
        collect = invalidRoot ? "" : validList(capture);
        load = !invalidRoot && enabled(loading == null ? project.getProperty("load") : loading);
        if (lists == null && load && collect.isEmpty()) {
            lists = project.getProperty("preload");
        }
        preload = invalidRoot ? "" : validLists(lists);
        resources = marker != null && root == null && collect.isEmpty() ? context : null;
        if (cache == null) {
            Path home = path(system.apply("user.home"));
            cacheDirectory = home == null ? null : home.resolve(".jme3").resolve("vulkan-pso");
        } else {
            cacheDirectory = path(cache);
        }
        idleEntries = idleLimit(idle);
        diagnostics = enabled(option(settings, "PsoDiagnostics", Boolean.class, system, "diagnostics"));
    }

    /** @return whether this device needs PSO management */
    public boolean enabled() {
        return load || !collect.isBlank() || !preload.isBlank();
    }

    private static String option(AppSettings settings, String key, Class<?> type,
            Function<String, String> system, String suffix) {
        Object value = settings == null ? null : settings.get(key);
        return type.isInstance(value) ? value.toString() : system.apply(PREFIX + suffix);
    }

    private static String systemProperty(String key) {
        try {
            return System.getProperty(key);
        } catch (SecurityException denied) {
            return null;
        }
    }

    private static boolean enabled(String value) {
        return value != null && Boolean.parseBoolean(value.strip());
    }

    private static int idleLimit(String value) {
        try {
            return value == null ? 0 : Math.max(0, Integer.decode(value.strip()));
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    private static Path path(String value) {
        try {
            return value == null || value.isBlank() ? null : Path.of(value);
        } catch (InvalidPathException invalid) {
            return null;
        }
    }

    private String validList(String id) {
        if (id == null || id.isBlank()) {
            return "";
        }
        try {
            String trimmed = id.strip();
            new RGIPSODatabase(directory).list(trimmed);
            return trimmed;
        } catch (IllegalArgumentException | SecurityException invalid) {
            return "";
        }
    }

    private String validLists(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        StringJoiner lists = new StringJoiner(",");
        for (String id : value.split(",")) {
            String valid = validList(id);
            if (!valid.isEmpty()) {
                lists.add(valid);
            }
        }
        return lists.toString();
    }

    private static URL marker(ClassLoader loader) {
        try {
            return loader == null ? null : loader.getResource(MARKER);
        } catch (RuntimeException unavailable) {
            LOG.log(Level.FINE, "Cannot locate project PSO settings", unavailable);
            return null;
        }
    }

    private static Path localDirectory(URL marker) {
        if (marker == null || !"file".equals(marker.getProtocol())) {
            return null;
        }
        try {
            return Path.of(marker.toURI()).getParent();
        } catch (URISyntaxException | RuntimeException invalid) {
            return null;
        }
    }

    private static String developmentList(Path directory) {
        Path assets = directory.getParent();
        if (assets == null || assets.getParent() == null) {
            return null;
        }
        Path file = assets.getParent().resolve(".jme-pso.dev.properties");
        try {
            if (Files.isRegularFile(file)) {
                return read(file.toUri().toURL()).getProperty("collect");
            }
        } catch (IOException | SecurityException unavailable) {
            LOG.log(Level.FINE, "Cannot access development PSO settings", unavailable);
        }
        return null;
    }

    private static Properties read(URL url) {
        if (url != null) {
            try {
                URLConnection connection = url.openConnection();
                connection.setUseCaches(false);
                try (InputStream in = connection.getInputStream()) {
                    byte[] bytes = in.readNBytes(MAX_PROPERTIES_BYTES + 1);
                    if (bytes.length <= MAX_PROPERTIES_BYTES) {
                        Properties properties = new Properties();
                        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                        properties.load(new StringReader(text));
                        return properties;
                    }
                }
            } catch (IOException | RuntimeException unavailable) {
                LOG.log(Level.FINE, "Skipping unreadable PSO settings", unavailable);
            }
        }
        return new Properties();
    }
}
