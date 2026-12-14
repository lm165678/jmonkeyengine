package com.jme3.vt;

import com.jme3.app.Application;
import com.jme3.app.state.ProjectAppStateProvider;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Service entry for the optional desktop VT module. See
 * {@link VirtualTextureAppState} for setup, project keys and lifecycle.
 */
public final class VirtualTextureProject implements ProjectAppStateProvider {
    static final String MARKER = ProjectPagePacks.MARKER;
    private static final Logger LOG = Logger.getLogger(VirtualTextureProject.class.getName());

    @Override
    public void configure(Application app) {
        VirtualTextureAppState explicit = app.getStateManager().getState(VirtualTextureAppState.class);
        if (explicit != null) {
            explicit.prepare(app);
            return;
        }
        URL marker = marker();
        if (marker == null) {
            return;
        }
        try {
            URLConnection connection = marker.openConnection();
            connection.setUseCaches(false);
            Properties settings = new Properties();
            try (var reader = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
                settings.load(reader);
            }
            if (Boolean.parseBoolean(settings.getProperty(ProjectPagePacks.ENABLED, "false").trim())) {
                int side = Integer.parseInt(settings.getProperty("poolSide", "32").trim());
                int uploads = Integer.parseInt(settings.getProperty("uploadsPerFrame", "8").trim());
                int memory = Integer.parseInt(settings.getProperty("budgetMiB", "256").trim());
                boolean compute = Boolean.parseBoolean(settings.getProperty("compute", "true").trim());
                VirtualTextureAppState state = new VirtualTextureAppState(null, side, uploads, compute, memory);
                state.setSparseHits(Boolean.parseBoolean(settings.getProperty("sparseHits", "false").strip()));
                app.getStateManager().attach(state);
            }
        } catch (IOException | IllegalArgumentException error) {
            LOG.log(Level.WARNING, "Cannot read " + MARKER + ", retaining ordinary textures", error);
        }
    }

    @Override
    public void worldChanged(Application app, com.jme3.post.WorldSettings world) {
        if (world.getEditorOptions().getOrDefault(com.jme3.post.WorldSettings.GAME_VIRTUAL_TEXTURES, 0d) == 1d
                && app.getStateManager().getState(VirtualTextureAppState.class) == null) {
            app.getStateManager().attach(VirtualTextureAppState.forScene());
        }
    }

    private static URL marker() {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = VirtualTextureProject.class.getClassLoader();
        }
        return loader.getResource(MARKER);
    }

    // One mount per owner. Do not close a class loader's shared JAR.
    static Path assets(Path directory, VirtualTextureProject owner) throws IOException {
        if (directory != null) {
            return directory;
        }
        URL marker = marker();
        if (marker == null) {
            return Path.of("assets");
        }
        try {
            if ("file".equals(marker.getProtocol())) {
                return Path.of(marker.toURI()).getParent().getParent();
            }
            if ("jar".equals(marker.getProtocol())) {
                JarURLConnection jar = (JarURLConnection) marker.openConnection();
                jar.setUseCaches(false);
                Path file = Path.of(jar.getJarFileURL().toURI());
                owner.archive = FileSystems.newFileSystem(file, (ClassLoader) null);
                return owner.archive.getPath("/" + jar.getEntryName()).getParent().getParent();
            }
        } catch (URISyntaxException | IllegalArgumentException error) {
            throw new IOException("Invalid VT asset directory", error);
        }
        throw new IOException("Expected a file or JAR resource for " + MARKER);
    }

    private FileSystem archive;

    void release() {
        if (archive != null) {
            try {
                archive.close();
            } catch (IOException error) {
                LOG.log(Level.WARNING, "Cannot close VT archive", error);
            }
            archive = null;
        }
    }
}
