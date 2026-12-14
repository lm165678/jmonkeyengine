/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.vt;

import com.jme3.texture.image.ColorSpace;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * One discovery batch. Workers see asset keys only. Keep the original scene
 * traversal order for pool allocation and page IDs, regardless of IO order.
 */
final class PageDiscovery implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(PageDiscovery.class.getName());
    private static final int MAX_READERS = 4;
    private final TextureCatalog catalog;
    private final Map<String, Entry> textures = new HashMap<>();
    private final Map<String, Entry> lightmaps = new HashMap<>();
    private final List<Entry> jobs = new ArrayList<>();
    private CompletableFuture<Void> complete;
    private volatile boolean closed;

    PageDiscovery(TextureCatalog catalog) {
        this.catalog = catalog;
    }

    static final class Entry {
        final String key;
        final ColorSpace space;
        final boolean lightmap;
        Path path;
        PagePack pack;

        Entry(String key, ColorSpace space, boolean lightmap) {
            this.key = key;
            this.space = space;
            this.lightmap = lightmap;
        }
    }

    boolean collecting() {
        return complete == null;
    }

    // The second traversal only sees the completed snapshot. New inputs
    // retain their ordinary bindings instead of opening a file mid-frame.
    Entry lookup(String name, ColorSpace space, boolean lightmap) {
        if (name == null) {
            return null;
        }
        Map<String, Entry> requests = lightmap ? lightmaps : textures;
        String id = space + "/" + name;
        if (collecting()) {
            requests.computeIfAbsent(id, ignored -> {
                Entry entry = new Entry(name, space, lightmap);
                jobs.add(entry);
                return entry;
            });
            return null;
        }
        Entry entry = requests.get(id);
        return entry == null || entry.path == null ? null : entry;
    }

    void start(boolean background) {
        int readers = Math.min(MAX_READERS, jobs.size());
        if (readers == 0 || !background && readers == 1) {
            jobs.forEach(this::read);
            complete = CompletableFuture.completedFuture(null);
            return;
        }
        AtomicInteger next = new AtomicInteger();
        ExecutorService workers = Executors.newFixedThreadPool(readers, task -> {
            Thread thread = new Thread(task, "VT pack discovery");
            thread.setDaemon(true);
            return thread;
        });
        try {
            CompletableFuture<?>[] tasks = new CompletableFuture<?>[readers];
            for (int i = 0; i < readers; i++) {
                tasks[i] = CompletableFuture.runAsync(() -> {
                    int index;
                    while (!closed && (index = next.getAndIncrement()) < jobs.size()) {
                        read(jobs.get(index));
                    }
                }, workers);
            }
            complete = CompletableFuture.allOf(tasks);
        } finally {
            workers.shutdown();
        }
    }

    private void read(Entry entry) {
        Path path = entry.lightmap ? catalog.lightmap(entry.key) : catalog.resolve(entry.key, true);
        if (path == null || entry.lightmap && !Files.isRegularFile(PagePack.path(path))) {
            return;
        }
        try {
            PagePack pack = PagePack.open(path);
            synchronized (this) {
                if (!closed) {
                    entry.path = path;
                    entry.pack = pack;
                    return;
                }
            }
            pack.close();
        } catch (IOException failure) {
            LOG.log(Level.WARNING, "Keeping ordinary texture " + path, failure);
        }
    }

    boolean isDone() {
        return complete.isDone();
    }

    void await() {
        complete.join();
    }

    @Override
    public synchronized void close() {
        closed = true;
        for (Entry entry : jobs) {
            if (entry.pack != null) {
                try {
                    entry.pack.close();
                } catch (IOException failure) {
                    LOG.log(Level.WARNING, "Cannot close VT pack " + entry.path, failure);
                }
                entry.pack = null;
            }
        }
    }
}
