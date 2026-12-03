package com.jme3.scene.world;

import com.jme3.app.Application;
import com.jme3.app.state.BaseAppState;
import com.jme3.scene.Node;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Bounded asynchronous world content loading. Uses no TerrainGrid and scans no live scene tree.
 * Configuration, queries and activation belong to the application's update thread.
 * Workers deserialize and prepare detached payloads; custom readers/services must obey that contract.
 * The default runtime child inherits WorldNode lighting and is filtered from entry
 * clone/export. An explicit external host is also supported. Configured services gate
 * entry into the live scene, including ordinary logical updates. The empty default
 * does not register physics. Existing lighting/rendering remains scene-owned.
 * CPU-ready does not imply textures are GPU-resident: GPU preparation is a separate stage.
 * <pre>{@code
 * // 第一步：普通加载世界入口，内容引用不会自动解析。
 * WorldNode world = (WorldNode) assetManager.loadModel("Worlds/Test/World.j3o");
 * rootNode.attachChild(world);
 * // 第二步：创建流送器；默认活动 3x3、预读 5x5、保留 7x7。
 * WorldStreamingState streaming = new WorldStreamingState(world);
 * streaming.setActivationBudget(2, 2_000_000); // 对象数量与纳秒软预算，单对象不可抢占。
 * stateManager.attach(streaming);
 * // 第三步：世界编辑器手动选择区域，运行时可以恢复跟随相机。
 * streaming.selectCell(4, -2);
 * streaming.followCamera();
 * // 第四步：离开世界时 detach，取消请求、移除内容、关闭线程池。
 * stateManager.detach(streaming);
 * }</pre>
 */
public final class WorldStreamingState extends BaseAppState {
    private static final Map<WorldNode, String> SERVICE_IDS = new WeakHashMap<>();
    private static final Logger LOG = Logger.getLogger(WorldStreamingState.class.getName());
    private final WorldNode world;
    private final Node host;
    private final Node runtime = new WorldRuntimeNode();
    private final Node staging = new Node("World service preparation");
    private final Map<String, Slot> slots = new LinkedHashMap<>();
    private final Set<Slot> loading = new LinkedHashSet<>();
    private final Set<Slot> activating = new LinkedHashSet<>();
    private final ArrayDeque<Slot> activations = new ArrayDeque<>();
    private final ArrayDeque<WorldObject> requests = new ArrayDeque<>();
    private final Set<String> queued = new HashSet<>();
    private final Set<String> failed = new HashSet<>();
    private final Set<String> pinned = new HashSet<>();
    private final Set<String> budgetLimited = new HashSet<>();
    private final Map<String, EditorReference> editorReferences = new HashMap<>();
    private boolean preserveEditorReferences;
    private WorldSpatialIndex index;
    private Set<WorldObject> active = Collections.emptySet();
    private ThreadPoolExecutor workers;
    private long revision = Long.MIN_VALUE;
    private long centerX = Long.MIN_VALUE;
    private long centerZ = Long.MIN_VALUE;
    private boolean manual;
    private boolean emptySelection;
    private final Set<WorldCell> manualCells = new LinkedHashSet<>();
    private long manualX;
    private long manualZ;
    private long manualMaxX;
    private long manualMaxZ;
    private boolean dirty = true;
    private int radius = 1;
    private int maxInFlight = 8;
    private int activationCount = 2;
    private long activationNanos = 2_000_000;
    private long completedLoads;
    private long membershipRevision;
    private int residentLimit = 256;
    private long residentBudget = 512L * 1024 * 1024;
    private long unknownReservation = 16L * 1024 * 1024;
    private long reservedBytes;
    private WorldContentLifecycle lifecycle = WorldContentLifecycle.NONE;
    private int readyCount;

    /** Creates runtime content directly beneath the world, retaining its normal lighting scope. */
    public WorldStreamingState(WorldNode world) {
        this(world, world);
    }

    public WorldStreamingState(WorldNode world, Node host) {
        super(idFor(world));
        this.world = Objects.requireNonNull(world, "world");
        this.host = Objects.requireNonNull(host, "host");
        if (host != world && world.hasChild(host)) {
            throw new IllegalArgumentException("Use the world itself or an external runtime host");
        }
    }

    /** Application-local identity used to reuse attached and pending manual services. */
    public static synchronized String idFor(WorldNode world) {
        return SERVICE_IDS.computeIfAbsent(Objects.requireNonNull(world, "world"),
                key -> "world-streaming-" + UUID.randomUUID());
    }

    /**
     * Installs worker preparation and update-thread readiness before initialization.
     * Default NONE retains ordinary loading without guaranteeing physics/GPU residency.
     * See WorldContentLifecycle for a complete switching and cleanup example.
     * @param lifecycle non-null service factory; cannot change while initialized
     */
    public void setContentLifecycle(WorldContentLifecycle lifecycle) {
        if (isInitialized() || preserveEditorReferences) {
            throw new IllegalStateException("Configure runtime lifecycle before initialization, without editor reuse");
        }
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
    }

    public void selectCell(long x, long z) {
        selectRegion(x, z, x, z);
    }

    /** Selects an inclusive cell rectangle; only called on the update thread. */
    public void selectRegion(long x0, long z0, long x1, long z1) {
        changeRegion(x0, z0, x1, z1, true, false);
    }

    /**
     * Adds editor cells without unloading earlier selected regions. Each operation
     * is bounded to 64x64 and total selection to 4096 unique cells. Configuration and
     * snapshots belong to the scene thread; selection is not serialized.
     * <pre>{@code
     * // 第一步：编辑器先 deselectRegions，不自动读取全部世界。
     * streaming.deselectRegions();
     * // 第二步：多次框选加载，可保留相互分离的编辑区域。
     * streaming.addRegion(0, 0, 2, 2);
     * streaming.addRegion(20, 20, 21, 21);
     * // 第三步：仅卸载指定区域；跨区对象在其他区域仍需要时保持唯一实例。
     * streaming.removeRegion(0, 0, 2, 2);
     * }</pre>
     */
    public void addRegion(long x0, long z0, long x1, long z1) {
        changeRegion(x0, z0, x1, z1, false, false);
    }

    /** Removes a cell rectangle from manual demand; dirty pins are not implicitly discarded. */
    public void removeRegion(long x0, long z0, long x1, long z1) {
        changeRegion(x0, z0, x1, z1, false, true);
    }

    private void changeRegion(long x0, long z0, long x1, long z1, boolean replace, boolean remove) {
        if (x1 < x0 || z1 < z0 || (double) x1 - x0 > 63 || (double) z1 - z0 > 63
                || Math.abs((double) x0) > (1L << 49) || Math.abs((double) x1) > (1L << 49)
                || Math.abs((double) z0) > (1L << 49) || Math.abs((double) z1) > (1L << 49)) {
            throw new IllegalArgumentException("Manual selection must fit a 64x64 cell rectangle");
        }
        Set<WorldCell> changed = replace ? new LinkedHashSet<>() : new LinkedHashSet<>(manualCells);
        for (long z = z0; z <= z1; z++) {
            for (long x = x0; x <= x1; x++) {
                WorldCell cell = new WorldCell(x, z);
                if (remove) {
                    changed.remove(cell);
                } else {
                    changed.add(cell);
                }
            }
        }
        if (changed.size() > 4096) {
            throw new IllegalArgumentException("Manual selection cannot exceed 4096 cells");
        }
        manualCells.clear();
        manualCells.addAll(changed);
        manual = true;
        emptySelection = changed.isEmpty();
        manualX = Long.MAX_VALUE;
        manualZ = Long.MAX_VALUE;
        manualMaxX = Long.MIN_VALUE;
        manualMaxZ = Long.MIN_VALUE;
        for (WorldCell cell : manualCells) {
            manualX = Math.min(manualX, cell.getX());
            manualZ = Math.min(manualZ, cell.getZ());
            manualMaxX = Math.max(manualMaxX, cell.getX());
            manualMaxZ = Math.max(manualMaxZ, cell.getZ());
        }
        if (emptySelection) {
            manualX = 0;
            manualZ = 0;
            manualMaxX = 0;
            manualMaxZ = 0;
        }
        dirty = true;
    }

    /** Scene-thread immutable snapshot of requested editor cells, not proof of loaded residency. */
    public Set<WorldCell> getSelectedCells() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(manualCells));
    }

    public void followCamera() {
        manual = false;
        manualCells.clear();
        emptySelection = false;
        dirty = true;
    }

    /**
     * Selects no editor regions while preserving explicit dirty pins and weak
     * undo references. Call before attaching an editor state to prevent initial
     * camera-based loads. Unlike disabling the state, this does not end the edit
     * session. selectRegion/followCamera restore ordinary demand. Scene-thread only.
     */
    public void deselectRegions() {
        manual = true;
        manualCells.clear();
        emptySelection = true;
        dirty = true;
    }

    public void setRadius(int radius) {
        if (radius < 0 || radius > 16) {
            throw new IllegalArgumentException("Active radius must be 0..16");
        }
        this.radius = radius;
        dirty = true;
    }

    public void setActivationBudget(int count, long nanos) {
        if (count < 1 || nanos < 1) {
            throw new IllegalArgumentException("Activation budgets must be positive");
        }
        activationCount = count;
        activationNanos = nanos;
    }

    /**
     * Bounds new runtime load reservations, including in-flight/prefetched data.
     * Defaults:256payloads/512MiB,16MiB for an unknown descriptor. Active demand
     * takes priority over detached prefetch. Budget-limited demand remains visible
     * through getBudgetLimitedCount and retries when the budget/selection changes.
     * Cooked estimates must cover actual content; this is not a JVM/driver memory
     * measurement. Explicit editor registerPrepared/pins can exceed the reservation
     * budget to protect already-created unsaved data; isOverBudget reports this.
     * Configure on the scene thread, preferably before attach. Unload first before
     * decreasing below existing reservations. Shared caches/upload/snapshot memory
     * require their own budgets and are not silently evicted by this service.
     * <pre>{@code
     * // 第一步：索引中的 WorldObject 写入保守的内容内存估算。
     * world.addObject(new WorldObject("house", "Objects/House.j3o", 0, 0, 30, 20, 24L * 1024 * 1024));
     * // 第二步：attach 前设置驻留与未知内容预留；默认仍是512MiB。
     * streaming.setResidencyBudget(256, 1024L * 1024 * 1024, 16L * 1024 * 1024);
     * // 第三步：界面显示被预算限制的请求，不能将其误报为加载完成。
     * int limited = streaming.getBudgetLimitedCount();
     * // 第四步：增大预算或卸载区域后会重试；detach 释放本服务的全部预留。
     * }</pre>
     * @param count maximum runtime reservations
     * @param bytes estimated residency byte budget
     * @param unknownBytes reservation per unknown-size descriptor
     */
    public void setResidencyBudget(int count, long bytes, long unknownBytes) {
        if (count < 1 || bytes < 1 || unknownBytes < 1 || count < slots.size() || bytes < reservedBytes) {
            throw new IllegalArgumentException("Positive budgets must cover existing reservations; unload before decreasing them");
        }
        residentLimit = count;
        residentBudget = bytes;
        unknownReservation = unknownBytes;
        dirty = true;
    }

    /** @return reservations for this streamer, not measured JVM/GPU process memory */
    public long getReservedBytes() {
        return reservedBytes;
    }

    public long getResidencyBudget() {
        return residentBudget;
    }

    public int getBudgetLimitedCount() {
        return budgetLimited.size();
    }

    public int getQueuedLoadCount() {
        return requests.size();
    }

    public boolean isOverBudget() {
        return slots.size() > residentLimit || reservedBytes > residentBudget;
    }

    /** Explicitly retries failed content after the source has been repaired. */
    public void retryFailed() {
        failed.clear();
        dirty = true;
    }

    public int getResidentCount() {
        return slots.size();
    }

    public int getActiveCount() {
        return readyCount;
    }

    /** @return content waiting outside the live scene for external services, update-thread only */
    public int getPendingServiceCount() {
        return activating.size();
    }

    /**
     * Tests all indexed content in an inclusive cell rectangle, without loading it.
     * A missing/pending/failed object returns false. An empty region returns true,
     * which does not imply terrain or collision exists there. Update-thread only.
     * 第一步：游戏请求目标区域；第二步：每帧调用本方法等待就绪；第三步：就绪后
     * 才允许角色传送。需要碰撞时必须先配置具体物理生命周期，默认空服务不生成碰撞。
     */
    public boolean isRegionReady(long x0, long z0, long x1, long z1) {
        if (index == null) {
            return false;
        }
        for (WorldObject object : index.rectangle(x0, z0, x1, z1)) {
            if (findActiveContent(object.getId()) == null) {
                return false;
            }
        }
        return true;
    }

    /**
     * Scene-thread structural generation of active payload membership. Consumers
     * can rebuild terrain neighbour/physics registries only after this changes,
     * without traversing a static world every frame. This is not the entry's edit revision.
     * 第一步：缓存此版本；第二步：版本变化时检查 getRuntimeRoot 的活动内容；
     * 第三步：只更新新增/移除的服务，普通帧直接复用注册表。
     * @return monotonically increasing runtime membership generation
     */
    public long getMembershipRevision() {
        return membershipRevision;
    }

    /** @return immutable world identity used by weak WorldObjectRef resolution */
    public String getWorldId() {
        return world.getWorldId();
    }

    /**
     * Borrows an active payload on the scene thread, or null. Does not load,
     * activate or retain data. See WorldObjectRef for lifecycle/usage requirements.
     * @param id stable object ID
     * @return service-ready runtime content, never pending activation or prefetch data
     */
    public WorldContent findActiveContent(String id) {
        Slot slot = slots.get(id);
        return slot != null && slot.ready && slot.content != null && slot.content.getParent() == runtime ? slot.content : null;
    }

    public long getCompletedLoads() {
        return completedLoads;
    }

    /** @return CPU load requests currently running or queued in the bounded executor */
    public int getPendingLoadCount() {
        return loading.size();
    }

    /**
     * Borrows the last completed immutable metadata index, or null before the
     * first update. Acquire on the scene thread and publish the reference to an
     * editor map if needed. It remains valid as an older snapshot after a rebuild;
     * do not treat it as live residency. See WorldSpatialIndex.countCell for usage.
     * @return last completed spatial index
     */
    public WorldSpatialIndex getSpatialIndex() {
        return index;
    }

    /**
     * Enables weak reuse of unloaded editor payloads retained by undo records.
     * Default false for game streaming. The cache itself never retains a scene
     * strongly; an undo edit can retain its target until discarded. Prepared
     * snapshots include these live references, so undoing an unloaded object can
     * still be saved. Unsaved edits must additionally use pinContent. Disable or
     * detach clears weak entries. Scene-thread only; never serialize this policy.
     * <pre>{@code
     * // 第一步：世界编辑会话开启弱引用恢复，普通游戏保持默认 false。
     * streaming.setPreserveEditorReferences(true);
     * // 第二步：撤销记录正常持有目标；卸载区域后不强制保留整片世界。
     * // 第三步：保存时使用 getPreparedContents，包含仍被撤销记录引用的内容。
     * // 第四步：结束编辑并清理撤销历史后，detach state 释放剩余索引。
     * }</pre>
     * @param enabled whether to reuse live undo-owned payloads
     */
    public void setPreserveEditorReferences(boolean enabled) {
        if (enabled && lifecycle != WorldContentLifecycle.NONE) {
            throw new IllegalStateException("Editor reuse requires the default content lifecycle");
        }
        preserveEditorReferences = enabled;
        if (!enabled) {
            editorReferences.clear();
        }
    }

    /**
     * Keeps prepared editor content resident and active across selection changes.
     * Pins are runtime-only and never serialized. Call on the scene thread before
     * editing; release after save/discard and undo-history disposal, not merely
     * when a brush stops. Disabling/detaching the state clears all pins.
     * <pre>{@code
     * // 第一步：等待目标内容加载完成，再锁定要编辑的对象。
     * streaming.pinContent(content.getObjectId());
     * // 第二步：编辑与撤销期间保留锁定，防止切换区域丢失修改。
     * // 第三步：成功保存/放弃修改且不再需要其撤销记录后释放。
     * streaming.unpinContent(content.getObjectId());
     * }</pre>
     * @param id ID of an already prepared object
     */
    public void pinContent(String id) {
        Slot slot = slots.get(id);
        if (slot == null || slot.content == null) {
            throw new IllegalArgumentException("Only prepared world content can be pinned: " + id);
        }
        pinned.add(id);
        dirty = true;
    }

    /** Releases a pin on the scene thread; the next update reapplies ordinary demand. */
    public void unpinContent(String id) {
        if (pinned.remove(id)) {
            dirty = true;
        }
    }

    /** Scene-thread snapshot including prefetch and live weak editor/undo references. */
    public List<WorldContent> getPreparedContents() {
        Map<String, WorldContent> result = new LinkedHashMap<>();
        for (EditorReference reference : editorReferences.values()) {
            WorldContent content = reference.content.get();
            if (content != null) {
                result.put(content.getObjectId(), content);
            }
        }
        for (Slot slot : slots.values()) {
            if (slot.content != null) {
                result.put(slot.content.getObjectId(), slot.content);
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(result.values()));
    }

    /** Borrows the service-ready root on the update thread; callers must not mutate its membership. */
    public Node getRuntimeRoot() {
        return runtime;
    }

    /** Adopts already prepared editor content after a successful save, without a duplicate disk load. */
    public void registerPrepared(WorldObject object, WorldContent content) {
        if (lifecycle != WorldContentLifecycle.NONE) {
            throw new IllegalStateException("Editor injection requires the default content lifecycle");
        }
        if (!world.getWorldId().equals(content.getWorldId()) || !object.getId().equals(content.getObjectId())) {
            throw new IllegalArgumentException("Prepared content belongs to a different world or object");
        }
        Slot previous = slots.get(object.getId());
        long nextReservation = reservation(object);
        long nextReservedBytes = Math.addExact(reservedBytes - (previous == null ? 0 : previous.reservation), nextReservation);
        slots.remove(object.getId());
        if (previous != null) {
            reservedBytes -= previous.reservation;
            loading.remove(previous);
            cancelLoad(previous);
            if (previous.content != null && previous.content != content) {
                deactivate(previous);
            } else if (previous.ready) {
                previous.ready = false;
                readyCount--;
            }
            releasePrepared(previous);
        }
        Slot slot = new Slot(object, nextReservation);
        slot.content = content;
        slot.prepared.set(WorldContentLifecycle.Prepared.EMPTY);
        slot.ready = content.getParent() == runtime;
        if (slot.ready) {
            readyCount++;
        }
        slots.put(object.getId(), slot);
        reservedBytes = nextReservedBytes;
        editorReferences.remove(object.getId());
        failed.remove(object.getId());
        dirty = true;
    }

    private Set<WorldObject> query(int extra) {
        if (emptySelection) {
            return Collections.emptySet();
        }
        if (!manual) {
            return index.around(centerX, centerZ, radius + extra);
        }
        double rectangleSize = ((double) manualMaxX - manualX + 1) * ((double) manualMaxZ - manualZ + 1);
        if (rectangleSize == manualCells.size() && (double) manualMaxX - manualX + 1 + extra * 2 <= 128
                && (double) manualMaxZ - manualZ + 1 + extra * 2 <= 128) {
            return index.rectangle(manualX - extra, manualZ - extra, manualMaxX + extra, manualMaxZ + extra);
        }
        Set<WorldObject> result = new LinkedHashSet<>();
        for (WorldCell cell : manualCells) {
            result.addAll(index.around(cell.getX(), cell.getZ(), extra));
        }
        return result;
    }

    public Set<String> getFailedIds() {
        return Collections.unmodifiableSet(new HashSet<>(failed));
    }

    @Override
    protected void initialize(Application app) {
        workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(8), runnable -> {
            Thread thread = new Thread(runnable, "jME-world-content");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    protected void onEnable() {
        host.attachChild(runtime);
        dirty = true;
    }

    @Override
    protected void onDisable() {
        clear();
        runtime.removeFromParent();
    }

    @Override
    protected void cleanup(Application app) {
        clear();
        runtime.removeFromParent();
        workers.shutdownNow();
    }

    private void clear() {
        for (Slot slot : slots.values()) {
            retire(slot);
        }
        workers.purge();
        slots.clear();
        reservedBytes = 0;
        readyCount = 0;
        budgetLimited.clear();
        loading.clear();
        activating.clear();
        activations.clear();
        requests.clear();
        queued.clear();
        failed.clear();
        pinned.clear();
        editorReferences.clear();
        if (runtime.getQuantity() > 0) {
            runtime.detachAllChildren();
            membershipRevision++;
        }
        staging.detachAllChildren();
        dirty = true;
    }

    @Override
    public void update(float tpf) {
        if (revision != world.getRevision()) {
            index = new WorldSpatialIndex(world);
            revision = world.getRevision();
            Set<String> ids = new HashSet<>();
            Map<String, WorldObject> descriptions = new HashMap<>();
            for (WorldObject object : world.getObjects()) {
                ids.add(object.getId());
                descriptions.put(object.getId(), object);
            }
            for (Slot slot : slots.values()) {
                WorldObject latest = descriptions.get(slot.object.getId());
                if (latest != null && latest.getAsset().equals(slot.object.getAsset())) {
                    slot.object = latest;
                }
            }
            pinned.retainAll(ids);
            editorReferences.entrySet().removeIf(entry -> !ids.contains(entry.getKey())
                    || entry.getValue().content.get() == null);
            dirty = true;
        }
        long x = manual ? manualX : index.cell(getApplication().getCamera().getLocation().x);
        long z = manual ? manualZ : index.cell(getApplication().getCamera().getLocation().z);
        if (dirty || x != centerX || z != centerZ) {
            refresh(x, z);
        }
        // Poll only the bounded in-flight set, never every resident object each frame.
        for (Iterator<Slot> iterator = loading.iterator(); iterator.hasNext();) {
            Slot slot = iterator.next();
            if (!slot.future.isDone()) {
                continue;
            }
            try {
                slot.content = slot.future.get();
                slot.future = null;
                completedLoads++;
                if (active.contains(slot.object)) {
                    enqueueActivation(slot);
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                return;
            } catch (ExecutionException | CancellationException failure) {
                iterator.remove();
                fail(slot, failure);
                continue;
            }
            iterator.remove();
        }
        int activated = 0;
        long start = System.nanoTime();
        for (Iterator<Slot> iterator = activating.iterator(); iterator.hasNext()
                && activated < activationCount && System.nanoTime() - start < activationNanos;) {
            Slot slot = iterator.next();
            try {
                if (slot.prepared.get().isReady()) {
                    iterator.remove();
                    markReady(slot);
                    activated++;
                }
            } catch (Exception failure) {
                iterator.remove();
                fail(slot, failure);
            }
        }
        while (!activations.isEmpty() && activated < activationCount && System.nanoTime() - start < activationNanos) {
            Slot slot = activations.removeFirst();
            slot.activationQueued = false;
            if (slots.get(slot.object.getId()) == slot && active.contains(slot.object)
                    && slot.content.getParent() == null) {
                try {
                    if (!staging.getLocalTransform().equals(runtime.getWorldTransform())) {
                        staging.setLocalTransform(runtime.getWorldTransform());
                    }
                    staging.attachChild(slot.content);
                    staging.updateGeometricState();
                    slot.content.updateGeometricState();
                    slot.started = true;
                    slot.prepared.get().activate(slot.content);
                    if (slot.prepared.get().isReady()) {
                        markReady(slot);
                    } else {
                        activating.add(slot);
                    }
                } catch (Exception failure) {
                    fail(slot, failure);
                }
                activated++;
            }
        }
        int prepared = 0;
        while (loading.size() < maxInFlight && !requests.isEmpty() && prepared < maxInFlight) {
            prepared++;
            WorldObject object = requests.removeFirst();
            queued.remove(object.getId());
            if (slots.containsKey(object.getId()) || failed.contains(object.getId())) {
                continue;
            }
            long bytes = reservation(object);
            if (bytes > residentBudget) {
                budgetLimited.add(object.getId());
                continue;
            }
            while (!fits(bytes) && active.contains(object) && evictPrefetch()) {
                // A resident prefetch must not starve a newly requested active object.
            }
            if (!fits(bytes)) {
                budgetLimited.add(object.getId());
                continue;
            }
            Slot slot = new Slot(object, bytes);
            EditorReference reference = editorReferences.remove(object.getId());
            WorldContent retained = reference != null && reference.asset.equals(object.getAsset())
                    ? reference.content.get() : null;
            if (retained != null) {
                slot.content = retained;
                slot.prepared.set(WorldContentLifecycle.Prepared.EMPTY);
                slots.put(object.getId(), slot);
                reservedBytes += bytes;
                if (active.contains(object)) {
                    enqueueActivation(slot);
                }
                continue;
            }
            com.jme3.asset.AssetManager assets = getApplication().getAssetManager();
            String owner = world.getWorldId();
            try {
                slot.future = workers.submit(() -> {
                    WorldContent content = WorldContent.load(assets, object.getAsset(), owner, object.getId());
                    if (slot.cancelled) {
                        throw new CancellationException("World content retired before preparation");
                    }
                    WorldContentLifecycle.Prepared preparedContent = Objects.requireNonNull(lifecycle.prepare(object, content), "preparedContent");
                    slot.prepared.set(preparedContent);
                    if (slot.cancelled) {
                        releasePrepared(slot);
                        throw new CancellationException("World content retired during preparation");
                    }
                    return content;
                });
            } catch (RejectedExecutionException busy) {
                requests.addFirst(object);
                queued.add(object.getId());
                break;
            }
            slots.put(object.getId(), slot);
            reservedBytes += bytes;
            loading.add(slot);
        }
    }

    private void refresh(long x, long z) {
        centerX = x;
        centerZ = z;
        dirty = false;
        active = new LinkedHashSet<>(query(0));
        for (String id : pinned) {
            Slot slot = slots.get(id);
            if (slot != null) {
                active.add(slot.object);
            }
        }
        Set<WorldObject> retained = query(2);
        activations.clear();
        for (Iterator<Slot> iterator = slots.values().iterator(); iterator.hasNext();) {
            Slot slot = iterator.next();
            slot.activationQueued = false;
            if (!retained.contains(slot.object) && !pinned.contains(slot.object.getId())) {
                retire(slot);
                if (slot.content != null) {
                    if (preserveEditorReferences) {
                        editorReferences.put(slot.object.getId(), new EditorReference(slot.object.getAsset(), slot.content));
                    }
                }
                loading.remove(slot);
                reservedBytes -= slot.reservation;
                iterator.remove();
            } else if (!active.contains(slot.object) && slot.content != null) {
                deactivate(slot);
            } else if (active.contains(slot.object) && slot.content != null && slot.content.getParent() == null) {
                enqueueActivation(slot);
            }
        }
        workers.purge();
        Set<String> retainedIds = new HashSet<>();
        for (WorldObject object : retained) {
            retainedIds.add(object.getId());
        }
        failed.retainAll(retainedIds);
        requests.clear();
        queued.clear();
        budgetLimited.clear();
        Set<WorldObject> requested = new LinkedHashSet<>(active);
        requested.addAll(query(1));
        for (WorldObject object : requested) {
            if (!slots.containsKey(object.getId()) && !failed.contains(object.getId()) && queued.add(object.getId())) {
                requests.addLast(object);
            }
        }
    }

    private void enqueueActivation(Slot slot) {
        if (!slot.activationQueued) {
            slot.activationQueued = true;
            activations.addLast(slot);
        }
    }

    private void markReady(Slot slot) {
        if (!slot.ready) {
            runtime.attachChild(slot.content);
            // Normal geometric traversal updates inherited lights/overrides from the scene root.
            slot.ready = true;
            readyCount++;
            membershipRevision++;
        }
    }

    private void deactivate(Slot slot) {
        activating.remove(slot);
        if (slot.started) {
            slot.started = false;
            try {
                WorldContentLifecycle.Prepared preparedContent = slot.prepared.get();
                if (preparedContent != null) {
                    preparedContent.deactivate();
                }
            } catch (RuntimeException failure) {
                LOG.log(Level.WARNING, "World service deactivation failed: " + slot.object.getId(), failure);
            }
        }
        if (slot.ready) {
            slot.ready = false;
            readyCount--;
        }
        if (slot.content != null && slot.content.getParent() == runtime) {
            slot.content.removeFromParent();
            membershipRevision++;
        } else if (slot.content != null && slot.content.getParent() == staging) {
            slot.content.removeFromParent();
        }
    }

    private void fail(Slot slot, Throwable failure) {
        retire(slot);
        loading.remove(slot);
        failed.add(slot.object.getId());
        if (slots.remove(slot.object.getId(), slot)) {
            reservedBytes -= slot.reservation;
        }
        if (!budgetLimited.isEmpty()) {
            dirty = true;
        }
        LOG.log(Level.WARNING, "World content failed: " + slot.object.getId(), failure);
    }

    private void retire(Slot slot) {
        cancelLoad(slot);
        deactivate(slot);
        releasePrepared(slot);
    }

    private void cancelLoad(Slot slot) {
        slot.cancelled = true;
        if (slot.future != null) {
            slot.future.cancel(true);
        }
    }

    private static void releasePrepared(Slot slot) {
        WorldContentLifecycle.Prepared preparedContent = slot.prepared.getAndSet(null);
        if (preparedContent != null) {
            try {
                preparedContent.close();
            } catch (RuntimeException failure) {
                LOG.log(Level.WARNING, "World service disposal failed: " + slot.object.getId(), failure);
            }
        }
    }

    private long reservation(WorldObject object) {
        return object.getEstimatedResidentBytes() == 0 ? unknownReservation : object.getEstimatedResidentBytes();
    }

    private boolean fits(long bytes) {
        return slots.size() < residentLimit && bytes <= residentBudget - reservedBytes;
    }

    private boolean evictPrefetch() {
        Iterator<Slot> iterator = slots.values().iterator();
        while (iterator.hasNext()) {
            Slot slot = iterator.next();
            if (active.contains(slot.object) || pinned.contains(slot.object.getId())) {
                continue;
            }
            retire(slot);
            loading.remove(slot);
            if (slot.content != null) {
                if (preserveEditorReferences) {
                    editorReferences.put(slot.object.getId(), new EditorReference(slot.object.getAsset(), slot.content));
                }
            }
            reservedBytes -= slot.reservation;
            iterator.remove();
            workers.purge();
            return true;
        }
        return false;
    }

    private static final class Slot {
        WorldObject object;
        Future<WorldContent> future;
        WorldContent content;
        boolean activationQueued;
        boolean started;
        boolean ready;
        volatile boolean cancelled;
        final java.util.concurrent.atomic.AtomicReference<WorldContentLifecycle.Prepared> prepared = new java.util.concurrent.atomic.AtomicReference<>();
        final long reservation;

        Slot(WorldObject object, long reservation) {
            this.object = object;
            this.reservation = reservation;
        }
    }

    private static final class EditorReference {
        final String asset;
        final java.lang.ref.WeakReference<WorldContent> content;

        EditorReference(String asset, WorldContent content) {
            this.asset = asset;
            this.content = new java.lang.ref.WeakReference<>(content);
        }
    }
}
