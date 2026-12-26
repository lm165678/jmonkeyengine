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
import java.nio.channels.FileLock;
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
import org.lwjgl.system.Platform;
import org.lwjgl.system.SharedLibrary;

/** Process-lifetime AMD loader and matching provider. Neither handle is owned by a view. */
final class Fsr4Library {
    private static final String ROOT = "/Common/FidelityFX/FSR4/windows-x86_64/";
    private static final String LOADER = "amd_fidelityfx_loader_vk.dll";
    private static final String UPSCALER = "amd_fidelityfx_upscaler_vk.dll";
    private static final String LOADER_HASH = "38a56a01fb3565c0757d9f5c1e4e69de4b65e5f2e5769b323b200dc1f142bab9";
    private static final String UPSCALER_HASH = "4a7e895af6e0b615d40a84d59eb8c2b1054ad91cdd0c739567940270d51bdab7";
    private static SharedLibrary loader;
    private static SharedLibrary upscaler;

    private Fsr4Library() {
    }

    static synchronized SharedLibrary load() {
        if (Platform.get() != Platform.WINDOWS || Platform.getArchitecture() != Platform.Architecture.X64) {
            throw new UnsupportedOperationException("AMD Vulkan FSR4 requires Windows x86-64");
        }
        if (loader != null) {
            return loader;
        }
        try {
            // Windows can retain DLL mappings past exit hooks. Reuse one private cache per binary pair.
            Path home = Path.of(System.getProperty("user.home"));
            if (!home.isAbsolute() || home.toString().startsWith("\\\\")) {
                throw new IOException("A local user profile is required");
            }
            Path directory = home.toRealPath().resolve(".jme3/natives/fsr4")
                    .resolve(LOADER_HASH.substring(0, 16) + "-" + UPSCALER_HASH.substring(0, 16));
            if (!Files.createDirectories(directory).toRealPath().equals(directory)) {
                throw new IOException("Redirected AMD cache directory");
            }
            Path provider = unpack(directory, UPSCALER, UPSCALER_HASH);
            Path entry = unpack(directory, LOADER, LOADER_HASH);
            try (FileChannel first = FileChannel.open(provider, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
                    FileChannel second = FileChannel.open(entry, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
                    FileLock providerLock = first.lock(0, Long.MAX_VALUE, true);
                    FileLock loaderLock = second.lock(0, Long.MAX_VALUE, true)) {
                verify(Channels.newInputStream(first), OutputStream.nullOutputStream(), UPSCALER_HASH);
                verify(Channels.newInputStream(second), OutputStream.nullOutputStream(), LOADER_HASH);
                // Use absolute paths for both DLLs, including the provider discovered by the loader.
                if (upscaler == null) {
                    upscaler = Library.loadNative(Fsr4Library.class, "jme3-frame-gen", provider.toString());
                }
                loader = Library.loadNative(Fsr4Library.class, "jme3-frame-gen", entry.toString());
                return loader;
            }
        } catch (IOException | RuntimeException | LinkageError problem) {
            throw new UnsupportedOperationException("Cannot load bundled AMD Vulkan FSR4 libraries", problem);
        }
    }

    private static Path unpack(Path directory, String name, String hash) throws IOException {
        URL resource = Fsr4Library.class.getResource(ROOT + name);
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
                    // Another process published its complete copy. Both DLLs are verified again under lock.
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
                throw new IOException("AMD Vulkan DLL checksum mismatch");
            }
        } catch (NoSuchAlgorithmException failure) {
            throw new IOException(failure);
        }
    }
}
