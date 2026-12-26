/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import org.lwjgl.system.Library;
import org.lwjgl.system.SharedLibrary;

/** Only load the pinned local binary under an open, verified shared lock. */
final class FidelityFxLibrary implements AutoCloseable {
    private final Path path;
    private final FileChannel file;

    private FidelityFxLibrary(Path path, FileChannel file) {
        this.path = path;
        this.file = file;
    }

    static Path cache(String folder, String version) throws IOException {
        Path home = Path.of(System.getProperty("user.home"));
        if (!home.isAbsolute() || home.toString().startsWith("\\\\")) {
            throw new IOException("A local user profile is required");
        }
        Path directory = home.toRealPath().resolve(".jme3/natives").resolve(folder).resolve(version);
        if (!Files.createDirectories(directory).toRealPath().equals(directory)) {
            throw new IOException("Redirected AMD cache directory");
        }
        return directory;
    }

    static FidelityFxLibrary open(Path directory, String root, String name, String hash) throws IOException {
        Path path = unpack(directory, root, name, hash);
        FileChannel file = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
        try {
            // Closing the channel releases this lock, even when verification or loading fails.
            file.lock(0, Long.MAX_VALUE, true);
            verify(Channels.newInputStream(file), OutputStream.nullOutputStream(), hash);
            return new FidelityFxLibrary(path, file);
        } catch (IOException | RuntimeException | Error failure) {
            file.close();
            throw failure;
        }
    }

    SharedLibrary load() {
        return Library.loadNative(FidelityFxLibrary.class, "jme3-frame-gen", path.toString());
    }

    @Override
    public void close() throws IOException {
        file.close();
    }

    private static Path unpack(Path directory, String root, String name, String hash) throws IOException {
        URL resource = FidelityFxLibrary.class.getResource(root + name);
        if (resource == null) {
            throw new IOException("Missing bundled " + name);
        }
        URL location = resource.getProtocol().equals("jar")
                ? ((JarURLConnection) resource.openConnection()).getJarFileURL() : resource;
        if (!location.getProtocol().equals("file") || !location.getHost().isEmpty()) {
            throw new IOException("Expected local bundled " + name);
        }
        Path target = directory.resolve(name);
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            Path pending = Files.createTempFile(directory, name, ".part");
            try {
                try (InputStream input = resource.openStream();
                        OutputStream output = Files.newOutputStream(pending, LinkOption.NOFOLLOW_LINKS)) {
                    verify(input, output, hash);
                }
                try {
                    Files.move(pending, target);
                } catch (FileAlreadyExistsException concurrentInstall) {
                    // Another process published its complete copy. Verify the file again under lock.
                }
            } finally {
                Files.deleteIfExists(pending);
            }
        }
        return target;
    }

    private static void verify(InputStream input, OutputStream output, String expected) throws IOException {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            new DigestInputStream(input, hash).transferTo(output);
            if (!expected.equals(String.format(Locale.ROOT, "%064x", new BigInteger(1, hash.digest())))) {
                throw new IOException("FidelityFX Vulkan library checksum mismatch");
            }
        } catch (NoSuchAlgorithmException failure) {
            throw new IOException(failure);
        }
    }
}
