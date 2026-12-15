package com.jme3.scene.plugins.sdf;

import com.jme3.asset.AssetManager;
import com.jme3.math.Vector3f;
import com.jme3.scene.Node;
import com.jme3.scene.plugins.sdf.SdfGiWorld.Payload;
import com.jme3.scene.plugins.sdf.SdfGiWorld.Placement;
import com.jme3.scene.world.WorldCell;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Independent CPU residency for SDFGI. A detached, non-drawing node contains
 * only rigid placements. The stream never changes WorldStreamingState, gates
 * scene activation or loads renderable geometry. Two workers read and verify
 * shared payloads. At most four loads are outstanding and at most eight
 * placements are attached per update. A 25% prefetch band follows the camera.
 * The nearest 1024 placements compete for a byte budget charged per unique
 * content hash. It covers estimated retained bake data, including reservations,
 * not temporary importer memory, scene data, GPU atlases or the small index.
 *
 * <pre>{@code
 * // 第一步：在场景线程一次性读取索引，设置世界半径和 CPU 预算。
 * SdfGiWorld index = SdfGiWorld.load(assetManager, "GI/City-v1.j3o");
 * SdfGiStream stream = new SdfGiStream(assetManager, index, 112f, 256L * 1024 * 1024);
 * SdfGiScene scene = new SdfGiScene(.5f, 1024);
 * // 第二步：每帧变换更新后推进流送，不阻塞渲染线程等待 IO。
 * stream.update(cam.getLocation());
 * scene.update(rootNode, cam.getLocation(), renderer, stream.getRoot());
 * // 第三步：绑定计算材质。缺页先跳过，损坏文件修复后允许重试。
 * scene.bind(compute);
 * if (filesRestored && stream.getFailedCount() > 0) {
 *     stream.retryFailed();
 * }
 * // 第四步：卸载前移除消费者，然后在同一线程关闭。
 * scene.close();
 * stream.close();
 * }</pre>
 *
 * All public operations belong to the owning scene thread. Keep the stream root
 * detached. Do not retain proxies after update. Interrupted I/O may finish late.
 * Its result is discarded and its reservation held until the worker returns
 * while this stream is open. An unavailable chunk contributes no occlusion
 * or reflected light. This can temporarily expose the sky during a teleport.
 */
public final class SdfGiStream implements AutoCloseable {
    private static final int CAPACITY = 1024;
    private static final int IN_FLIGHT = 4;
    private static final int ACTIVATIONS = 8;
    private final Map<WorldCell, List<Placement>> cells = new HashMap<>();
    private final List<Placement> oversized = new ArrayList<>();
    private final Map<Placement, Node> active = new IdentityHashMap<>();
    private final Map<String, Ticket> cache = new HashMap<>();
    private final Map<String, Placement> demand = new LinkedHashMap<>();
    private final Map<String, String> failed = new HashMap<>();
    private final List<Placement> visible = new ArrayList<>();
    private final Node root = new Node("SDFGI streaming proxies");
    private final ThreadPoolExecutor io = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(IN_FLIGHT), task -> {
                Thread thread = new Thread(task, "SDFGI chunk reader");
                thread.setDaemon(true);
                return thread;
            });
    private final Reader reader;
    private final Vector3f lastCamera = new Vector3f();
    private final float radius;
    private final long budget;
    private long reserved;
    private int limited;
    private boolean closed;
    private boolean reselect = true;
    private boolean settled;

    interface Reader {
        Payload read(Placement entry) throws IOException;
    }

    /**
     * @param assets locators must support concurrent reads of detached J3O data
     * @param index immutable snapshot of the exported placements
     * @param radius activation radius in world units
     * @param byteBudget positive estimate of allowed resident payload bytes
     */
    public SdfGiStream(AssetManager assets, SdfGiWorld index, float radius, long byteBudget) {
        this(index, radius, byteBudget, entry -> SdfGiWorld.loadChunk(assets, entry));
        Objects.requireNonNull(assets, "assets");
    }

    SdfGiStream(SdfGiWorld index, float radius, long byteBudget, Reader reader) {
        if (!Float.isFinite(radius * 1.25f) || radius <= 0 || byteBudget <= 0) {
            throw new IllegalArgumentException("Invalid SDFGI streaming radius or byte budget");
        }
        this.reader = reader;
        this.radius = radius;
        budget = byteBudget;
        root.setCullHint(Node.CullHint.Always);
        for (Placement entry : index.entries()) {
            Vector3f min = entry.bounds.getMin(null);
            Vector3f max = entry.bounds.getMax(null);
            long x0 = cell(min.x);
            long z0 = cell(min.z);
            long x1 = cell(max.x);
            long z1 = cell(max.z);
            if ((x1 - x0 + 1d) * (z1 - z0 + 1d) > 64) {
                oversized.add(entry);
                continue;
            }
            for (long z = z0; z <= z1; z++) {
                for (long x = x0; x <= x1; x++) {
                    cells.computeIfAbsent(new WorldCell(x, z), unused -> new ArrayList<>()).add(entry);
                }
            }
        }
    }

    private long cell(float value) {
        double index = Math.floor(value / (double) radius);
        if (!Double.isFinite(index) || Math.abs(index) > 1L << 50) {
            throw new IllegalArgumentException("SDFGI world position outside supported range");
        }
        return (long) index;
    }

    private static String id(Placement entry) {
        return entry.key.substring(entry.key.lastIndexOf('/') + 1);
    }

    private void select(Vector3f camera) {
        Set<Placement> candidates = new LinkedHashSet<>(oversized);
        long centerX = cell(camera.x);
        long centerZ = cell(camera.z);
        for (long z = centerZ - 2; z <= centerZ + 2; z++) {
            for (long x = centerX - 2; x <= centerX + 2; x++) {
                List<Placement> bucket = cells.get(new WorldCell(x, z));
                if (bucket != null) {
                    candidates.addAll(bucket);
                }
            }
        }
        List<Placement> ordered = new ArrayList<>();
        for (Placement entry : candidates) {
            if (entry.bounds.distanceToEdge(camera) <= radius * 1.25f) {
                ordered.add(entry);
            }
        }
        ordered.sort(Comparator.comparingDouble(e -> e.bounds.distanceToEdge(camera)));
        visible.clear();
        demand.clear();
        Set<String> selected = new HashSet<>();
        long available = budget;
        limited = 0;
        for (Placement entry : ordered) {
            String id = id(entry);
            selected.add(id);
            if (failed.containsKey(id)) {
                continue;
            }
            if (visible.size() >= CAPACITY || demand.size() >= CAPACITY) {
                limited++;
                continue;
            }
            if (!demand.containsKey(id)) {
                if (entry.bytes > available) {
                    limited++;
                    continue;
                }
                available -= entry.bytes;
                demand.put(id, entry);
            }
            if (entry.bounds.distanceToEdge(camera) <= radius) {
                visible.add(entry);
            }
        }
        failed.keySet().retainAll(selected);
        Set<Placement> keep = new HashSet<>(visible);
        active.entrySet().removeIf(pair -> {
            if (keep.contains(pair.getKey())) {
                return false;
            }
            pair.getValue().removeFromParent();
            return true;
        });
        lastCamera.set(camera);
        reselect = false;
    }

    /**
     * Cancel obsolete requests, retire old placements and activate ready data.
     * @param camera current world-space camera position
     */
    public void update(Vector3f camera) {
        if (closed) {
            throw new IllegalStateException("Closed SDFGI stream");
        }
        if (reselect || !lastCamera.equals(camera)) {
            select(camera);
        } else if (settled) {
            return;
        }
        int pending = 0;
        for (Iterator<Map.Entry<String, Ticket>> it = cache.entrySet().iterator(); it.hasNext();) {
            Map.Entry<String, Ticket> pair = it.next();
            Ticket ticket = pair.getValue();
            if (!demand.containsKey(pair.getKey())) {
                ticket.cancel();
            }
            if (!ticket.finished) {
                pending++;
                continue;
            }
            if (ticket.cancelled || ticket.payload == null) {
                if (!ticket.cancelled) {
                    failed.put(pair.getKey(), ticket.error);
                    reselect = true;
                }
                reserved -= ticket.entry.bytes;
                it.remove();
            }
        }
        for (Map.Entry<String, Placement> pair : demand.entrySet()) {
            if (pending >= IN_FLIGHT) {
                break;
            }
            Placement entry = pair.getValue();
            if (cache.containsKey(pair.getKey()) || failed.containsKey(pair.getKey())
                    || entry.bytes > budget - reserved) {
                continue;
            }
            Ticket ticket = new Ticket(entry);
            cache.put(pair.getKey(), ticket);
            reserved += entry.bytes;
            io.execute(ticket);
            pending++;
        }
        int activated = 0;
        for (Placement entry : visible) {
            Ticket ticket = cache.get(id(entry));
            if (ticket != null && ticket.finished && !ticket.cancelled && ticket.payload != null
                    && !active.containsKey(entry)) {
                Node proxy = new ProxyNode(entry, ticket.payload);
                root.attachChild(proxy);
                active.put(entry, proxy);
                if (++activated >= ACTIVATIONS) {
                    break;
                }
            }
        }
        root.updateGeometricState();
        settled = !reselect && pending == 0 && cache.size() == demand.size() && active.size() == visible.size();
    }

    private final class Ticket implements Runnable {
        final Placement entry;
        volatile boolean finished;
        boolean cancelled;
        Thread running;
        Payload payload;
        String error;

        Ticket(Placement entry) {
            this.entry = entry;
        }

        synchronized void cancel() {
            if (cancelled) {
                return;
            }
            cancelled = true;
            if (running != null) {
                running.interrupt();
            } else if (io.remove(this)) {
                finished = true;
            }
        }

        @Override
        public void run() {
            synchronized (this) {
                if (cancelled) {
                    finished = true;
                    return;
                }
                running = Thread.currentThread();
            }
            try {
                payload = reader.read(entry);
            } catch (IOException | RuntimeException failure) {
                error = entry.key + " " + failure.getMessage();
            } finally {
                synchronized (this) {
                    running = null;
                    if (cancelled) {
                        payload = null;
                    }
                    finished = true;
                }
            }
        }
    }

    private static final class ProxyNode extends Node {
        private final Placement entry;

        ProxyNode(Placement entry, Payload data) {
            this.entry = entry;
            setLocalTransform(entry.transform.clone());
            data.volume.attachTo(this);
            data.surfaces.attachTo(this);
        }

        @Override
        protected void updateWorldBound() {
            super.updateWorldBound();
            worldBound = entry.bounds.clone();
        }
    }

    /** @return borrowed detached node for SdfGiScene, never attach or serialize it */
    public Node getRoot() {
        return root;
    }

    /** @return live placements, including instances sharing one bake */
    public int getActiveCount() {
        return active.size();
    }

    /** @return requested unique bakes still awaiting I/O or a reservation */
    public int getPendingCount() {
        int count = 0;
        for (String id : demand.keySet()) {
            Ticket ticket = cache.get(id);
            if (!failed.containsKey(id) && (ticket == null || !ticket.finished || ticket.cancelled)) {
                count++;
            }
        }
        return count;
    }

    /** @return failures in current demand, retried on re-entry or explicit retry */
    public int getFailedCount() {
        return failed.size();
    }

    /** @return one failed asset and reason, or null */
    public String getFailure() {
        return failed.isEmpty() ? null : failed.values().iterator().next();
    }

    /** @return estimated bytes retained or reserved for in-flight loads */
    public long getReservedBytes() {
        return reserved;
    }

    /** @return skipped placements in the most recent selection */
    public int getBudgetLimitedCount() {
        return limited;
    }

    /** Retry previously failed nearby chunks on the next update. */
    public void retryFailed() {
        failed.clear();
        reselect = true;
    }

    /** Detach all proxies and cancel reads. No worker join on the render thread. */
    @Override
    public void close() {
        if (!closed) {
            closed = true;
            root.detachAllChildren();
            active.clear();
            cache.values().forEach(Ticket::cancel);
            cache.clear();
            io.shutdownNow();
            cells.clear();
            oversized.clear();
            demand.clear();
            visible.clear();
            failed.clear();
            reserved = 0;
        }
    }
}
