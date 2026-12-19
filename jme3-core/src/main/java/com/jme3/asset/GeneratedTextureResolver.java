package com.jme3.asset;

import com.jme3.texture.Texture;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Reads SDK texture variants through their owning locator without writing assets. */
final class GeneratedTextureResolver {
    private static final String MANIFEST = ".jme-textures.properties";
    private static final String COMPRESSONATOR = "compressonator-4.6.0:BC3:mips-full:cpu:v1";
    private static final String SQUISH = "jsquish:BC3:mips-full:cpu:v1";
    private static final Logger LOGGER = Logger.getLogger(GeneratedTextureResolver.class.getName());
    private final AssetManager manager;
    private final ImplHandler handler;
    private final Map<ImplHandler.ImplThreadLocal<AssetLocator>, Catalog> catalogs = new ConcurrentHashMap<>();

    GeneratedTextureResolver(AssetManager manager, ImplHandler handler) {
        this.manager = manager;
        this.handler = handler;
    }

    void clear() {
        catalogs.clear();
    }

    static boolean supports(AssetKey<?> key) {
        if (key.getClass() != TextureKey.class
                || ((TextureKey) key).getTextureTypeHint() != Texture.Type.TwoDimensional) {
            return false;
        }
        String extension = key.getExtension();
        return "png".equals(extension) || "jpg".equals(extension) || "jpeg".equals(extension);
    }

    Selection resolve(TextureKey logical, boolean generatedEnabled) {
        for (ImplHandler.ImplThreadLocal<AssetLocator> root : handler.getLocators()) {
            AssetLocator locator = root.get();
            AssetInfo original = locator.locate(manager, logical);
            if (!generatedEnabled && original != null) {
                return new Selection(original, null, null);
            }
            Catalog catalog = catalogs.computeIfAbsent(root, ignored -> readCatalog(locator));
            if (original != null && !catalog.owns(original)) {
                return new Selection(original, null, null);
            }
            Entry entry = catalog.find(logical.getName(), original != null);
            if (entry != null) {
                AssetInfo source = entry.source.equals(logical.getName()) ? original
                        : locator.locate(manager, textureKey(logical, entry.source));
                if (source != null) {
                    if (!catalog.owns(source)) {
                        discard(source);
                        continue;
                    }
                    AssetInfo output = generatedEnabled
                            ? locator.locate(manager, textureKey(logical, entry.output)) : null;
                    if (output != null && !catalog.owns(output)) {
                        discard(output);
                        output = null;
                    }
                    if (generatedEnabled && entry.valid(source, output)) {
                        discard(source);
                        return new Selection(source, output, entry);
                    }
                    discard(output);
                    return new Selection(source, null, null);
                }
            }
            if (original != null) {
                // A lower-priority root must never replace this root's asset.
                return new Selection(original, null, null);
            }
        }
        return null;
    }

    private Catalog readCatalog(AssetLocator locator) {
        AssetInfo info = locator.locate(manager, new AssetKey<>(MANIFEST));
        if (info == null) {
            return new Catalog(new ArrayList<>(), null);
        }
        Properties properties = new Properties();
        try (InputStream input = info.openStream()) {
            properties.load(input);
            List<Entry> entries = new ArrayList<>();
            if (!"1".equals(properties.getProperty("version"))) {
                return new Catalog(entries, origin(info));
            }
            List<String> ids = new ArrayList<>();
            for (String property : properties.stringPropertyNames()) {
                if (property.endsWith(".source")) {
                    ids.add(property.substring(0, property.length() - ".source".length()));
                }
            }
            ids.sort(Comparator.naturalOrder());
            for (String id : ids) {
                String source = path(properties.getProperty(id + ".source"));
                String output = path(properties.getProperty(id + ".output"));
                String profile = properties.getProperty(id + ".profile");
                if (source == null || output == null || !output.endsWith(".dds")) {
                    continue;
                }
                List<String> aliases = new ArrayList<>();
                String key = path(properties.getProperty(id + ".key"));
                if (key != null) {
                    aliases.add(key);
                }
                for (String alias : properties.getProperty(id + ".aliases", "").split("\\n")) {
                    String checked = path(alias);
                    if (checked != null) {
                        aliases.add(checked);
                    }
                }
                entries.add(new Entry(source, output, aliases,
                        properties.getProperty(id + ".sourceHash"),
                        properties.getProperty(id + ".outputHash"),
                        COMPRESSONATOR.equals(profile) || SQUISH.equals(profile)
                                || "jsquish:BC3:jnv1:v1".equals(profile)));
            }
            return new Catalog(entries, origin(info));
        } catch (IOException | RuntimeException exception) {
            LOGGER.log(Level.FINE, "Unable to read generated texture registry; using source textures", exception);
            return new Catalog(new ArrayList<>(), null);
        }
    }

    private static String origin(AssetInfo info) {
        if (info.getSourceUrl() == null) {
            return null;
        }
        String resource = URLDecoder.decode(info.getSourceUrl().toExternalForm().replace("+", "%2B"),
                StandardCharsets.UTF_8);
        String name = info.getKey().getName();
        return resource.endsWith(name) ? resource.substring(0, resource.length() - name.length()) : resource;
    }

    private static void discard(AssetInfo info) {
        if (info != null) {
            // URL locators may already hold an initial connection after locate().
            try (InputStream unused = info.openStream()) {
                // Release resources that will not be handed to a loader.
            } catch (IOException | RuntimeException exception) {
                LOGGER.log(Level.FINE, "Unable to close unused asset connection", exception);
            }
        }
    }

    private static TextureKey textureKey(TextureKey logical, String name) {
        TextureKey physical = new TextureKey(name, logical.isFlipY());
        physical.setGenerateMips(logical.isGenerateMips());
        physical.setAnisotropy(logical.getAnisotropy());
        physical.setTextureTypeHint(logical.getTextureTypeHint());
        return physical;
    }

    private static String path(String value) {
        if (value == null || value.isEmpty() || value.startsWith("/")
                || value.indexOf('\\') >= 0 || value.indexOf(':') >= 0 || value.indexOf('\0') >= 0) {
            return null;
        }
        for (String segment : value.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                return null;
            }
        }
        return value;
    }

    private static String hash(AssetInfo info) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
        try (InputStream input = info.openStream()) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
            }
        }
        StringBuilder result = new StringBuilder(64);
        for (byte value : digest.digest()) {
            result.append(Character.forDigit((value >>> 4) & 15, 16));
            result.append(Character.forDigit(value & 15, 16));
        }
        return result.toString();
    }

    static final class Selection {
        final AssetInfo source;
        final AssetInfo generated;
        private final Entry entry;

        Selection(AssetInfo source, AssetInfo generated, Entry entry) {
            this.source = source;
            this.generated = generated;
            this.entry = entry;
        }

        void rejectGenerated() {
            if (entry != null) {
                entry.reject();
            }
        }
    }

    private static final class Catalog {
        private final List<Entry> entries;
        private final String origin;

        Catalog(List<Entry> entries, String origin) {
            this.entries = entries;
            this.origin = origin;
        }

        boolean owns(AssetInfo info) {
            String resourceOrigin = GeneratedTextureResolver.origin(info);
            return origin == null || resourceOrigin == null || origin.equals(resourceOrigin);
        }

        Entry find(String name, boolean originalExists) {
            for (Entry entry : entries) {
                if (entry.source.equals(name)) {
                    return entry;
                }
            }
            if (!originalExists) {
                for (Entry entry : entries) {
                    if (entry.aliases.contains(name)) {
                        return entry;
                    }
                }
            }
            return null;
        }
    }

    private static final class Entry {
        private final String source;
        private final String output;
        private final List<String> aliases;
        private final String sourceHash;
        private final String outputHash;
        private final boolean supportedProfile;
        private Boolean valid;

        Entry(String source, String output, List<String> aliases, String sourceHash,
                String outputHash, boolean supportedProfile) {
            this.source = source;
            this.output = output;
            this.aliases = aliases;
            this.sourceHash = sourceHash;
            this.outputHash = outputHash;
            this.supportedProfile = supportedProfile;
        }

        synchronized boolean valid(AssetInfo sourceInfo, AssetInfo outputInfo) {
            if (valid == null) {
                valid = false;
                if (supportedProfile && outputInfo != null && sourceHash != null && outputHash != null) {
                    try {
                        valid = sourceHash.equals(hash(sourceInfo)) && outputHash.equals(hash(outputInfo));
                    } catch (IOException | RuntimeException exception) {
                        LOGGER.log(Level.FINE, "Unable to validate generated texture; using source", exception);
                    }
                }
            }
            return valid;
        }

        synchronized void reject() {
            valid = false;
        }
    }
}
