/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.rgi.pso;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Immutable content-addressed objects, followed by an atomically published list. */
final class RGIPSODatabase {
    private static final int MAGIC = 0x50534f31; // PSO1
    private static final int MAX_ENTRIES = 65536;
    private final Path root;
    private final ClassLoader resources;

    RGIPSODatabase(Path directory) {
        this(directory, null);
    }

    RGIPSODatabase(Path directory, ClassLoader resources) {
        this.resources = resources;
        root = directory.toAbsolutePath().normalize();
    }

    boolean isReadOnly() {
        return resources != null;
    }

    private InputStream open(Path path) throws IOException {
        if (resources == null) {
            return Files.newInputStream(path);
        }
        String name = "PSO/" + root.relativize(path).toString().replace('\\', '/');
        InputStream input = resources.getResourceAsStream(name);
        if (input == null) {
            throw new IOException("Missing packaged PSO entry " + name);
        }
        return input;
    }

    Path list(String id) {
        if (id == null || id.isEmpty() || id.length() > 512 || id.contains("\\") || id.contains(":")) {
            throw new IllegalArgumentException("Expected a relative PSO list id");
        }
        for (String part : id.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals("..")) {
                throw new IllegalArgumentException("Invalid PSO list id: " + id);
            }
        }
        return root.resolve(id.endsWith(".psolist") ? id : id + ".psolist");
    }

    private Path object(String key) {
        return root.resolve("objects").resolve(key + ".pso");
    }

    void write(Path list, Map<String, RGIPSODescriptor> records) throws IOException {
        if (resources != null) {
            throw new IOException("Packaged PSO lists are read-only");
        }
        if (records.size() > MAX_ENTRIES) {
            throw new IOException("PSO list too large");
        }
        Set<String> keys = new TreeSet<>(records.keySet());
        for (String key : keys) {
            Path file = object(key);
            byte[] contents = records.get(key).encode();
            if (Files.isRegularFile(file) && Files.size(file) == contents.length
                    && java.util.Arrays.equals(contents, readBytes(file))) {
                continue;
            }
            publish(file, stream -> stream.write(contents));
        }
        publish(list, stream -> {
            stream.writeInt(MAGIC);
            stream.writeInt(keys.size());
            for (String key : keys) {
                stream.writeUTF(key);
            }
        });
    }

    Set<String> read(Path list) throws IOException {
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(open(list)))) {
            if (input.readInt() != MAGIC) {
                throw new IOException("Unknown PSO list version");
            }
            int count = input.readInt();
            if (count < 0 || count > MAX_ENTRIES) {
                throw new IOException("Invalid PSO list size");
            }
            Set<String> keys = new LinkedHashSet<>();
            for (int i = 0; i < count; i++) {
                String key = input.readUTF();
                if (!key.matches("[0-9a-f]{64}") || !keys.add(key)) {
                    throw new IOException("Invalid or duplicate PSO key");
                }
            }
            if (input.read() != -1) {
                throw new IOException("Unexpected PSO list data");
            }
            return keys;
        }
    }

    private byte[] readBytes(Path file) throws IOException {
        try (InputStream input = open(file)) {
            byte[] bytes = input.readNBytes(RGIPSODescriptor.MAX_ENCODED_BYTES + 1);
            if (bytes.length > RGIPSODescriptor.MAX_ENCODED_BYTES) {
                throw new IOException("PSO description too large");
            }
            return bytes;
        }
    }

    RGIPSODescriptor load(String key) throws IOException {
        RGIPSODescriptor result = RGIPSODescriptor.decode(readBytes(object(key)));
        if (!key.equals(result.key())) {
            throw new IOException("PSO key does not match its contents");
        }
        return result;
    }

    private interface Writer {
        void write(DataOutputStream output) throws IOException;
    }

    private static void publish(Path path, Writer writer) throws IOException {
        Files.createDirectories(path.getParent());
        Path temp = Files.createTempFile(path.getParent(), ".pso-", ".tmp");
        try {
            try (DataOutputStream output = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                writer.write(output);
            }
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
