package com.jme3.vt;

import com.jme3.material.MatParam;
import com.jme3.environment.gi.ProbeLightmapControl;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.texture.Texture;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * File-backed VT catalog. Preserve the logical texture key in the material.
 * <pre>{@code
 * // 第一步：在后台加载项目的 DDS 索引。
 * TextureCatalog catalog = new TextureCatalog(assets);
 * // 第二步：对独立加载的场景去重并增量生成页包。
 * for (Path dds : catalog.collect(scene)) {
 *     PagePack.build(dds);
 * }
 * }</pre>
 */
public final class TextureCatalog {
    private final Path root;
    private final Map<String, String> outputs = new HashMap<>();
    private final Map<String, String> aliases = new HashMap<>();
    private final Map<String, Boolean> validated = new java.util.concurrent.ConcurrentHashMap<>();
    private final Properties entries = new Properties();

    public TextureCatalog(Path root) throws IOException {
        this.root = root.toRealPath();
        Path manifest = root.resolve(".jme-textures.properties");
        if (Files.isRegularFile(manifest)) {
            try (InputStream input = Files.newInputStream(manifest)) {
                entries.load(input);
            }
            if (!"1".equals(entries.getProperty("version"))) {
                return;
            }
            for (String property : new java.util.TreeSet<>(entries.stringPropertyNames())) {
                if (property.endsWith(".output")) {
                    String prefix = property.substring(0, property.length() - 6);
                    outputs.putIfAbsent(entries.getProperty(prefix + "source"), prefix);
                    aliases.putIfAbsent(entries.getProperty(prefix + "key"), prefix);
                    for (String alias : entries.getProperty(prefix + "aliases", "").split("\n")) {
                        if (!alias.isEmpty()) {
                            aliases.putIfAbsent(alias, prefix);
                        }
                    }
                }
            }
        }
    }

    /**
     * Returns null for missing, stale or unconverted assets. Use a load-time
     * catalog per discovery batch. Validating generated files reads their
     * hashes once on the caller thread, never as part of streaming a page.
     */
    public Path resolve(String key) {
        return resolve(key, false);
    }

    Path resolve(String key, boolean requirePack) {
        if (key == null) {
            return null;
        }
        String prefix = outputs.getOrDefault(key, aliases.get(key));
        String name = prefix == null ? key : entries.getProperty(prefix + "output");
        if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(".dds")) {
            return null;
        }
        Path file = local(name);
        if (file == null || requirePack && !Files.isRegularFile(PagePack.path(file))) {
            return null;
        }
        return prefix == null || validated.computeIfAbsent(prefix, p -> valid(p, file)) ? file : null;
    }

    private boolean valid(String prefix, Path output) {
        String profile = entries.getProperty(prefix + "profile");
        if (!"compressonator-4.6.0:BC3:mips-full:cpu:v1".equals(profile)
                && !"jsquish:BC3:mips-full:cpu:v1".equals(profile)
                && !"jsquish:BC3:jnv1:v1".equals(profile)) {
            return false;
        }
        String source = prefix + "source";
        return matches(source, local(entries.getProperty(source, ""))) && matches(prefix + "output", output);
    }

    private boolean matches(String key, Path file) {
        String expected = entries.getProperty(key + "Hash", "");
        if (file == null || expected.length() != 64) {
            return false;
        }
        try (InputStream input = Files.newInputStream(file)) {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            byte[] chunk = new byte[65536];
            for (int n; (n = input.read(chunk)) != -1; ) {
                hash.update(chunk, 0, n);
            }
            byte[] digest = hash.digest();
            for (int i = 0; i < digest.length; i++) {
                if (Character.digit(expected.charAt(i * 2), 16) != ((digest[i] >> 4) & 15)
                        || Character.digit(expected.charAt(i * 2 + 1), 16) != (digest[i] & 15)) {
                    return false;
                }
            }
            return true;
        } catch (IOException e) {
            return false;
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static String lightmapKey(Geometry geometry) {
        ProbeLightmapControl control = geometry.getControl(ProbeLightmapControl.class);
        return control == null ? null : control.getAssetPath();
    }

    Path lightmap(String key) {
        return key == null ? null : local(key);
    }

    private Path local(String name) {
        Path file = root.resolve(name).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            return null;
        }
        try {
            Path real = file.toRealPath();
            return real.startsWith(root) ? real : null;
        } catch (IOException e) {
            return null;
        }
    }

    public Set<Path> collect(Spatial scene) {
        Set<Path> paths = new LinkedHashSet<>();
        scene.depthFirstTraversal(spatial -> {
            if (spatial instanceof Geometry && ((Geometry) spatial).getMaterial() != null) {
                Path lightmap = lightmap(lightmapKey((Geometry) spatial));
                if (lightmap != null) {
                    paths.add(lightmap);
                }
                for (MatParam param : ((Geometry) spatial).getMaterial().getParams()) {
                    if (param.getValue() instanceof Texture) {
                        Texture texture = (Texture) param.getValue();
                        if (texture instanceof com.jme3.texture.TextureArray.Sources) {
                            var array = (com.jme3.texture.TextureArray.Sources) texture;
                            if (array.layerPrefix(param.getName()) != null) {
                                for (Texture layer : array.getLayers()) {
                                    Path dds = layer.getKey() == null ? null : resolve(layer.getKey().getName());
                                    if (dds != null) {
                                        paths.add(dds);
                                    }
                                }
                            }
                        }
                        if (texture.getKey() != null) {
                            Path dds = resolve(texture.getKey().getName());
                            if (dds != null) {
                                paths.add(dds);
                            }
                        }
                    }
                }
            }
        });
        return paths;
    }
}
