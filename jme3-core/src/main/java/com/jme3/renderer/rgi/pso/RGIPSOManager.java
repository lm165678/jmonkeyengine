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

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Device-local list manager. Case-sensitive file ids are relative to the configured directory,
 * with an optional .psolist suffix. Lists share content-addressed descriptions.
 * Operate on the owning render thread between passes. No per-frame polling is
 * required. Missing or incompatible entries fall back to normal creation.
 * <pre>{@code
 * // 第一步：启动前设置 settings.setPsoLoadEnabled(true)，或在项目中勾选加载。
 * // 在设备线程从应用的 RGI Renderer 取得管理器。
 * RGIPSOManager manager = ((RGIRenderer) renderer).getRGI().RGIGetPSOManager();
 * if (manager != null) {
 *     // 第二步：加载界面一次性预热，或者分批预热另一个清单。
 *     manager.preloadPSOList("Global");
 *     manager.queuePSOList("Scenes/Atrium");
 *     manager.preparePending(8);
 *     // 第三步：场景不再需要时释放引用。共享管线由设备继续管理。
 *     manager.releasePSOList("Scenes/Atrium");
 * }
 * // 第四步：移除应用和项目中的 PSO 配置并重启即可恢复默认状态。设备退出会关闭管理器。
 * }</pre>
 * For development capture use {@code settings.setPsoCollection("Scenes/Atrium")}.
 * Select capture before creating a device. Capture one list at a time.
 * Publish at an explicit finish or on normal device close. The device owns this
 * manager. Applications release lists, leaving the manager open for later loads.
 * Use trusted application content only. Loading can compile shaders.
 */
public final class RGIPSOManager implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(RGIPSOManager.class.getName());
    private final Thread owner = Thread.currentThread();
    private final RGIPSODatabase database;
    private final RGIPSOBackend backend;
    private final int idleLimit;
    // JAR entry names are case-sensitive even on Windows, where Path.equals is not.
    private final Map<String, Set<String>> lists = new HashMap<>();
    private final Map<String, Integer> references = new HashMap<>();
    private final Set<String> pending = new LinkedHashSet<>();
    private final Set<String> ready = new LinkedHashSet<>();
    private final Set<String> idle = new LinkedHashSet<>();
    private final Map<String, RGIPSODescriptor> collected = new LinkedHashMap<>();
    private Path destination;
    private boolean closed;
    private int failures;

    /**
     * @param directory trusted content directory, writable only during capture
     * @param backend adapter for this device
     * @param idleLimit maximum unused entries kept after releasing lists, zero for immediate eviction
     */
    public RGIPSOManager(Path directory, RGIPSOBackend backend, int idleLimit) {
        this(new RGIPSODatabase(directory), backend, idleLimit);
    }

    /**
     * Open the source selected by the application's settings. A packaged
     * classpath is read-only. The development output is always a directory.
     * <pre>{@code
     * // 第一步：在设备初始化时解析本应用的 PSO 配置。
     * RGIPSOSettings options = settings.getPsoSettings();
     * // 第二步：由设备后端创建管理器，关闭设备前调用 manager.close()。
     * RGIPSOManager manager = new RGIPSOManager(options, backend);
     * }</pre>
     * @param options resolved project and application settings
     * @param backend adapter for the owning device
     */
    public RGIPSOManager(RGIPSOSettings options, RGIPSOBackend backend) {
        this(new RGIPSODatabase(options.directory, options.resources), backend, options.idleEntries);
    }

    private RGIPSOManager(RGIPSODatabase database, RGIPSOBackend backend, int idleLimit) {
        if (idleLimit < 0) {
            throw new IllegalArgumentException("Negative PSO idle limit");
        }
        this.database = database;
        this.backend = Objects.requireNonNull(backend);
        this.idleLimit = idleLimit;
    }

    private void checkOwner() {
        if (closed || owner != Thread.currentThread()) {
            throw new IllegalStateException("Use the open PSO manager on its device thread");
        }
    }

    /**
     * Begin a new development capture. Finish the previous capture first.
     * <pre>{@code
     * // 第一步：在采集进程中保存上一场景的清单。
     * manager.finishCollection();
     * // 第二步：在加载下一个场景前指定清单，正常游玩后保存。
     * manager.beginCollection("Scenes/Courtyard");
     * manager.finishCollection();
     * }</pre>
     * @param fileId relative list identifier
     */
    public void beginCollection(String fileId) {
        checkOwner();
        if (destination != null) {
            throw new IllegalStateException("Finish the active PSO collection first");
        }
        if (database.isReadOnly() || !backend.supportsCollection()) {
            throw new IllegalStateException("Create the device with PSO collection enabled");
        }
        destination = database.list(fileId);
    }

    /** Record a created or reused description. Only called in capture builds or sessions.
     * @param description immutable PSO description
     */
    public void record(RGIPSODescriptor description) {
        checkOwner();
        if (destination != null) {
            collected.putIfAbsent(description.key(), description);
        }
    }

    /** @return whether the owner has already closed this manager */
    public boolean isClosed() {
        return closed;
    }

    /**
     * Abandon the current capture without replacing an existing list.
     * <pre>{@code
     * // 第一步：开发采集时，若加载失败，丢弃本轮未完成的清单。
     * manager.cancelCollection();
     * // 第二步：修复资源后再开始一次采集。
     * manager.beginCollection("Scenes/Atrium");
     * }</pre>
     */
    public void cancelCollection() {
        checkOwner();
        destination = null;
        collected.clear();
    }

    /** @return whether the device has an active development capture */
    public boolean isCollecting() {
        checkOwner();
        return destination != null;
    }

    /**
     * Publish captured objects before replacing their list. Failed writes may be retried.
     * @return number of distinct entries written
     * @throws IOException if publication fails
     */
    public int finishCollection() throws IOException {
        checkOwner();
        if (destination == null) {
            return 0;
        }
        int count = collected.size();
        database.write(destination, collected);
        destination = null;
        collected.clear();
        return count;
    }

    /**
     * Read a list without creating native objects. Repeated loads of the same id
     * are idempotent. Only distinct lists add references.
     * @param fileId relative list identifier
     * @return number of newly queued objects
     * @throws IOException if the list cannot be read
     */
    public int queuePSOList(String fileId) throws IOException {
        checkOwner();
        Path path = database.list(fileId);
        String id = path.toString();
        Set<String> keys = lists.get(id);
        if (keys == null) {
            keys = database.read(path);
            lists.put(id, keys);
            for (String key : keys) {
                references.merge(key, 1, Integer::sum);
                idle.remove(key);
            }
        }
        int before = pending.size();
        for (String key : keys) {
            if (!ready.contains(key) || !backend.isPrepared(key)) {
                ready.remove(key);
                pending.add(key);
            }
        }
        return pending.size() - before;
    }

    /**
     * Queue a list and drain all pending lists on the device thread.
     * @param fileId relative list identifier
     * @return number of successful new preparations
     * @throws IOException if the requested list could not be read
     */
    public int preloadPSOList(String fileId) throws IOException {
        queuePSOList(fileId);
        return preparePending(Integer.MAX_VALUE);
    }

    /**
     * Prepare a bounded number of pending objects. Individual errors do not
     * invalidate other entries or prevent fallback creation.
     * @param limit maximum attempts, including failed ones
     * @return number of successful preparations
     */
    public int preparePending(int limit) {
        checkOwner();
        if (limit < 0) {
            throw new IllegalArgumentException("Negative PSO budget");
        }
        int prepared = 0;
        Iterator<String> it = pending.iterator();
        while (limit-- > 0 && it.hasNext()) {
            String key = it.next();
            try {
                backend.prepare(database.load(key));
                ready.add(key);
                prepared++;
            } catch (IOException | IllegalArgumentException | UnsupportedOperationException | SecurityException e) {
                failures++;
                LOG.log(Level.WARNING, "Skipped PSO " + key, e);
            }
            // A lifecycle error (e.g. an open render pass) must leave the item queued.
            it.remove();
        }
        return prepared;
    }

    /**
     * Counts one-time transfers of preloaded pipelines, excluding driver-internal
     * cache lookups. Opt-in diagnostics do not instrument individual draws.
     * <pre>{@code
     * // 第一步：诊断进程启动前加 -Djme.rgi.pso.diagnostics=true 并启用预热。
     * // 第二步：在设备线程绘制后读取接管次数，正式测帧率时移除诊断开关。
     * long hits = manager.hitCount();
     * }</pre>
     * @return transfer count, zero if diagnostics are unavailable or disabled
     */
    public long hitCount() {
        checkOwner();
        return backend.hitCount();
    }

    /** @return remaining work for the next loading step */
    public int pendingCount() {
        checkOwner();
        return pending.size();
    }

    /** @return total skipped entries since device creation */
    public int failureCount() {
        checkOwner();
        return failures;
    }

    /**
     * Release a list. Only unreferenced preload entries may be evicted.
     * Recency is updated on list changes, never on individual draws.
     * @param fileId relative list identifier
     */
    public void releasePSOList(String fileId) {
        checkOwner();
        Set<String> keys = lists.remove(database.list(fileId).toString());
        if (keys == null) {
            return;
        }
        for (String key : keys) {
            int remaining = references.get(key) - 1;
            if (remaining > 0) {
                references.put(key, remaining);
                continue;
            }
            references.remove(key);
            pending.remove(key);
            if (ready.contains(key)) {
                idle.add(key);
            }
        }
        Iterator<String> it = idle.iterator();
        while (idle.size() > idleLimit) {
            String key = it.next();
            it.remove();
            ready.remove(key);
            backend.discard(key);
        }
    }

    /** Close on the device thread before native teardown, even when capture fails. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        checkOwner();
        try {
            finishCollection();
        } catch (IOException | SecurityException e) {
            LOG.log(Level.WARNING, "Cannot save PSO collection", e);
        } finally {
            closed = true;
            for (String key : ready) {
                try {
                    backend.discard(key);
                } catch (RuntimeException e) {
                    LOG.log(Level.WARNING, "Cannot release preloaded PSO " + key, e);
                }
            }
            ready.clear();
            pending.clear();
            lists.clear();
            references.clear();
            idle.clear();
            collected.clear();
        }
    }
}
