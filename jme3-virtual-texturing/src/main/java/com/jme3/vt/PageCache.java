package com.jme3.vt;

import com.jme3.asset.AssetManager;
import com.jme3.profile.AppProfiler;
import com.jme3.renderer.BufferReadback;
import com.jme3.renderer.Caps;
import com.jme3.renderer.Limits;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Render-thread ownership of all residency state. Workers own only their scratch page. */
final class PageCache {
    private static final Logger LOG = Logger.getLogger(PageCache.class.getName());

    static final class Pool {
        private static final int PROTECTED_FRAMES = 8;
        final AtlasTexture texture;
        final ColorSpace space;
        private final ArrayDeque<Slot> empty = new ArrayDeque<>();
        private Slot oldest;
        private Slot newest;
        final PageLayout layout;
        int side;
        final int maxSide;
        long lastPressure = -1;
        long retryFrame;
        int pressure;
        int roots;
        int locked;
        int outstanding;
        private long admissionFrame = -1;
        private int admissionLimit;

        // A single reclaimable slot must not authorize a full queue of reads.
        // Count only the bounded prefix we could fill. Publication still
        // checks the actual slot because another frame may have touched it.
        boolean canSchedule(long frame, int capacity) {
            if (admissionFrame != frame) {
                admissionFrame = frame;
                admissionLimit = empty.size();
                for (Slot slot = oldest; slot != null && admissionLimit < capacity
                        && slot.used < frame - PROTECTED_FRAMES; slot = slot.next) {
                    admissionLimit++;
                }
            }
            return outstanding < admissionLimit;
        }

        Pool(PageLayout layout, ColorSpace space, int side, int maxSide) {
            this.side = side;
            this.maxSide = maxSide;
            this.layout = layout;
            this.space = space;
            addSlots(0, side);
            int size = side * layout.stride;
            texture = new AtlasTexture(new Image(layout.format, size, size,
                    BufferUtils.createByteBuffer(Math.multiplyExact(layout.bytes, side * side)), space));
            texture.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
            texture.setMagFilter(Texture.MagFilter.Bilinear);
        }

        private void addSlots(int previous, int next) {
            for (int y = 0; y < next; y++) {
                for (int x = y < previous ? previous : 0; x < next; x++) {
                    empty.addLast(new Slot(this, x, y));
                }
            }
            admissionFrame = -1;
        }

        // Count distinct pressure frames, not the number of pixels in a single
        // feedback packet. A gap longer than one protection window resets it.
        void miss(long frame) {
            if (frame < retryFrame || frame == lastPressure || !empty.isEmpty()) {
                return;
            }
            pressure = frame - lastPressure > PROTECTED_FRAMES ? 1 : pressure + 1;
            lastPressure = frame;
        }

        // Keep the existing image's staging storage current only while growth is
        // possible. Compressed atlases are addressed in rows of blocks.
        void remember(ByteBuffer tile, Slot slot) {
            int rows = layout.stride / layout.block;
            int bytes = layout.bytes / rows;
            copyRows(tile, texture.getImage().getData(0), (slot.y * rows * side + slot.x) * bytes,
                    rows, bytes, side * bytes);
        }

        private static void copyRows(ByteBuffer source, ByteBuffer target, int offset,
                int rows, int width, int pitch) {
            ByteBuffer src = source.duplicate().clear();
            ByteBuffer dst = target.duplicate().clear();
            for (int y = 0; y < rows; y++) {
                src.limit((y + 1) * width);
                dst.position(offset + y * pitch);
                dst.put(src);
            }
        }

        void grow(Renderer renderer, int next) {
            int rows = layout.stride / layout.block;
            int bytes = layout.bytes / rows;
            int size = next * layout.stride;
            ByteBuffer data = BufferUtils.createByteBuffer(layout.bytes * next * next);
            copyRows(texture.getImage().getData(0), data, 0, side * rows, side * bytes, next * bytes);
            texture.replaceStorage(renderer, new Image(layout.format, size, size, data, space));
            // Preserve all mapped X/Y pairs, including pinned roots and locks.
            addSlots(side, next);
            side = next;
        }

        // Only evictable pages are linked. A saturated pool must not scan
        // every physical slot for every visible miss.
        Slot victim(long frame, boolean priority) {
            if (!empty.isEmpty()) {
                return empty.peekFirst();
            }
            // Protect two miss cycles. Longer retention can starve newly visible
            // regions during a rapid turn, even with sparse hit reporting.
            return oldest != null && (priority || oldest.used < frame - PROTECTED_FRAMES) ? oldest : null;
        }

        void unlink(Slot slot) {
            if (slot.prev != null) {
                slot.prev.next = slot.next;
            } else if (oldest == slot) {
                oldest = slot.next;
            }
            if (slot.next != null) {
                slot.next.prev = slot.prev;
            } else if (newest == slot) {
                newest = slot.prev;
            }
            slot.prev = null;
            slot.next = null;
        }

        void touch(Slot slot, long frame) {
            slot.used = frame;
            if (newest == slot) {
                return;
            }
            unlink(slot);
            slot.prev = newest;
            if (newest == null) {
                oldest = slot;
            } else {
                newest.next = slot;
            }
            newest = slot;
        }
    }

    private static final class Slot {
        final Pool pool;
        final int x;
        final int y;
        Slot prev;
        Slot next;
        int page = -1;
        long used;
        boolean pinned;

        Slot(Pool pool, int x, int y) {
            this.pool = pool;
            this.x = x;
            this.y = y;
        }
    }

    static final class Asset {
        final PageSource source;
        final PageLayout layout;
        final Pool pool;
        final int base;
        final int root;
        TerrainFocus terrain;

        Asset(PageSource source, Pool pool, int base) {
            this.source = source;
            this.layout = source.layout();
            this.pool = pool;
            this.base = base;
            this.root = source instanceof PagePack && ((PagePack) source).storedLevels < layout.levels
                    ? -1 : base + layout.count - 1;
        }
    }

    private static final class Job {
        final Asset asset;
        final int id;
        final ByteBuffer buffer;
        ByteBuffer smallColor;
        Exception error;
        boolean cancelled;
        BufferReadback transfer;

        Job(Asset asset, int id, ByteBuffer buffer) {
            this.asset = asset;
            this.id = id;
            this.buffer = buffer;
        }
    }

    private final VtPoolSettings settings;
    private int slots;
    private int slotLimit = Integer.MAX_VALUE;
    int growths;
    private long sampleTime = Long.MIN_VALUE;
    private long sampleBytes;
    private long sampleRequests;
    private long sampleMisses;
    private double missRate;
    private double uploadRate;
    private final int budget;
    private final Map<String, Pool> pools = new HashMap<>();
    private final List<AtlasBudget.Reservation> reservations = new java.util.ArrayList<>();
    AtlasBudget sharedBudget;
    private final TreeMap<Integer, Asset> assets = new TreeMap<>();
    private final Map<List<Asset>, Integer> stackOffsets = new HashMap<>();
    private final TreeMap<Integer, Asset[]> stacks = new TreeMap<>();
    private int firstStack = Integer.MAX_VALUE;
    private final Map<Integer, Slot> resident = new HashMap<>();
    // A hit is valid only while the physical slot still names this virtual
    // page. Collisions fall through to the authoritative residency map.
    private final Slot[] recent = new Slot[4096];
    private final FeedbackDecoder.Request feedbackRequest = this::collectPage;
    private final Asset[] candidates = new Asset[Feedback.MAX_REQUESTS];
    private final int[] candidateIds = new int[Feedback.MAX_REQUESTS];
    private int candidateCount;
    // Small address spaces have an exact directory. Cap it independently of
    // virtual resolution so large terrains still scale with pool capacity.
    private Slot[] directory;
    private long evictions;
    private long deferredAdmissions;
    private long noUploadSlot;

    private final Map<Integer, Job> pending = new HashMap<>();
    private final Map<Integer, Integer> locked = new HashMap<>();
    private final Set<Integer> failed = new HashSet<>();
    private final ArrayDeque<ByteBuffer> scratch = new ArrayDeque<>();
    private final ConcurrentLinkedQueue<Job> ready = new ConcurrentLinkedQueue<>();
    private final ExecutorService io = Executors.newFixedThreadPool(2, task -> {
        Thread thread = new Thread(task, "VT page reader");
        thread.setDaemon(true);
        return thread;
    });
    private int largest;
    private long frame;
    private int roots;
    private final ArrayDeque<Job> draws = new ArrayDeque<>();
    private final ArrayDeque<Job> encoding = new ArrayDeque<>();
    int pages;
    long uploaded;
    long transferred;
    long gpuCopies;
    long snapshots;
    long misses;
    long requests;
    long allocated;
    PageTable table;

    PageCache(int side, int budget) {
        this(new VtPoolSettings(side, 256, budget, false, 64, Map.of()));
    }

    PageCache(VtPoolSettings settings) {
        this.settings = settings;
        this.budget = settings.uploadsPerFrame;
    }

    Asset register(PageSource source, ColorSpace space) {
        if (!stacks.isEmpty()) {
            throw new IllegalStateException("Cannot register a VT asset after creating stacks");
        }
        PageLayout layout = source.layout();
        String key = layout.format + "/" + space + "/" + layout.pageSize;
        int side = settings.sideFor(layout.format);
        long size = (long) layout.bytes * side * side;
        if (pages + layout.count > (1 << 24) || !pools.containsKey(key)
                && (size > Integer.MAX_VALUE || allocated + size > ((long) settings.budgetMiB << 20))) {
            throw new IllegalStateException("Exceeded VT page or memory budget");
        }
        Pool pool = pools.computeIfAbsent(key, k -> {
            AtlasBudget.Reservation reservation = sharedBudget == null ? null : sharedBudget.reserve(size);
            Pool result;
            try {
                result = new Pool(layout, space, side, settings.autoGrow ? settings.maxPoolSide : side);
            } catch (RuntimeException | Error failure) {
                if (reservation != null) {
                    reservation.close();
                }
                throw failure;
            }
            if (reservation != null) {
                reservations.add(reservation);
            }
            allocated += size;
            slots += side * side;
            return result;
        });
        Asset asset = new Asset(source, pool, pages);
        if (asset.root >= 0 && pool.roots >= pool.side * pool.side - 1
                && !grow(pool, null, pool.side + 1)) {
            throw new IllegalStateException("VT pool too small for pinned pages");
        }
        if (asset.root < 0) {
            roots++;
        } else {
            pool.roots++;
        }
        assets.put(pages, asset);
        pages += layout.count;
        largest = Math.max(layout.bytes, largest);
        return asset;
    }

    // Reserve feedback addresses, not extra pool slots. Identical sets of
    // layers reuse both page assets and feedback IDs across material instances.
    int stack(List<Asset> layers) {
        Integer existing = stackOffsets.get(layers);
        if (existing != null) {
            return existing;
        }
        int count = layers.get(0).layout.count;
        if (pages + count > (1 << 24)) {
            return -1;
        }
        int base = pages;
        firstStack = Math.min(firstStack, base);
        stackOffsets.put(List.copyOf(layers), base);
        stacks.put(base, layers.toArray(new Asset[0]));
        pages += count;
        return base;
    }

    void declare(com.jme3.renderer.framegraph.FrameGraph graph,
            com.jme3.renderer.framegraph.FrameGraph.PassBuilder preFrame) {
        if (pages == 0) {
            return;
        }
        int index = 0;
        for (Pool pool : pools.values()) {
            graph.sceneTexture(preFrame, "VT/Pool" + index++, pool.texture);
        }
        graph.sceneTexture(preFrame, "VT/Table", table.texture);
    }

    FeedbackDecoder decoder() {
        return new FeedbackDecoder(pages, assets, stacks);
    }

    void start() {
        int count = Math.min(firstStack, pages);
        if (count <= 65536) {
            directory = new Slot[count];
        }
        for (int i = 0; i < budget * 3; i++) {
            scratch.add(BufferUtils.createByteBuffer(largest + 4));
        }
    }

    void prepareTable() {
        if (pages > 0) {
            int maxRows = 16384 - ((pages + 65535) >> 16);
            if (pages > 262144 && ((pages + 255) >> 8) > maxRows) {
                slotLimit = maxRows;
                if (slots > slotLimit) {
                    throw new IllegalArgumentException("VT table exceeds capacity");
                }
            }
            int capacity = settings.autoGrow ? Math.min(slotLimit,
                    settings.maxPoolSide * settings.maxPoolSide * pools.size()) : slots;
            table = new PageTable(pages, capacity);
        }
    }

    void makeResident(Renderer renderer) {
        if (renderer.getCaps().contains(Caps.BindlessTextures)
                && !renderer.getCaps().contains(Caps.BindlessTextureIndices)) {
            table.texture.makeResident(renderer);
            for (Pool pool : pools.values()) {
                pool.texture.makeResident(renderer);
            }
        }
    }

    boolean ready() {
        return roots == assets.size();
    }

    Asset at(int base) {
        // A terrain descriptor may start at the first page of a coarser mip.
        return assets.floorEntry(base).getValue();
    }

    int capacity() {
        return slots;
    }

    // Reserve just the delta. The old GPU store is retired before the new one
    // is submitted. Other viewports may be preparing pools on worker threads.
    private boolean grow(Pool pool, Renderer renderer, int target) {
        if (pool.side >= pool.maxSide) {
            return false;
        }
        int textureLimit = renderer == null ? 16384 : renderer.getLimits().getOrDefault(Limits.TextureSize, 16384);
        int next = Math.min(Math.min(target, pool.maxSide), textureLimit / pool.layout.stride);
        long available = ((long) settings.budgetMiB << 20) - allocated;
        if (sharedBudget != null) {
            available = Math.min(available, sharedBudget.remaining());
        }
        int previous = pool.side * pool.side;
        while (next > pool.side) {
            int extra = next * next - previous;
            long delta = (long) extra * pool.layout.bytes;
            if (extra > slotLimit - slots || delta > available
                    || (long) next * next * pool.layout.bytes > Integer.MAX_VALUE) {
                next--;
                continue;
            }
            AtlasBudget.Reservation reservation = null;
            if (sharedBudget != null) {
                try {
                    reservation = sharedBudget.reserve(delta);
                } catch (IllegalStateException exhausted) {
                    return false;
                }
            }
            try {
                pool.grow(renderer, next);
            } catch (RuntimeException | Error failure) {
                if (reservation != null) {
                    reservation.close();
                }
                throw failure;
            }
            if (reservation != null) {
                reservations.add(reservation);
            }
            allocated += delta;
            slots += extra;
            growths++;
            return true;
        }
        return false;
    }

    private void growUnderPressure(Renderer renderer, AppProfiler profiler) {
        for (Pool pool : pools.values()) {
            if (pool.pressure < 3 || !pool.empty.isEmpty() || frame - pool.lastPressure > Pool.PROTECTED_FRAMES) {
                continue;
            }
            pool.pressure = 0;
            pool.retryFrame = frame + 30;
            VirtualTextures.preFrameStep(profiler, "GrowPool");
            if (grow(pool, renderer, pool.side + Math.max(1, pool.side / 2))) {
                break;
            }
        }
    }

    void pin(Set<Integer> pages) {
        Map<Pool, Integer> required = new HashMap<>();
        for (int id : pages) {
            Asset asset = assets.floorEntry(id).getValue();
            if (id != asset.root && !locked.containsKey(id)) {
                int count = required.merge(asset.pool, 1, Integer::sum);
                if (asset.pool.roots + asset.pool.locked + count > asset.pool.side * asset.pool.side) {
                    throw new VirtualTextures.CapacityExceeded();
                }
            }
        }
        for (int id : pages) {
            Asset asset = assets.floorEntry(id).getValue();
            if (id != asset.root && locked.merge(id, 1, Integer::sum) == 1) {
                asset.pool.locked++;
                Slot slot = resident.get(id);
                if (slot != null) {
                    slot.pool.unlink(slot);
                }
            }
        }
    }

    boolean loaded(Set<Integer> pages) {
        for (int id : pages) {
            if (failed.contains(id)) {
                throw new IllegalStateException("Could not load pinned VT page " + id);
            }
            if (!resident.containsKey(id)) {
                return false;
            }
        }
        return true;
    }

    void unpin(Set<Integer> pages) {
        for (int id : pages) {
            Integer count = locked.get(id);
            if (count == null) {
                continue;
            }
            if (count > 1) {
                locked.put(id, count - 1);
            } else {
                locked.remove(id);
                assets.floorEntry(id).getValue().pool.locked--;
                Slot slot = resident.get(id);
                if (slot != null) {
                    slot.pool.touch(slot, frame);
                }
            }
        }
    }

    void request(int id) {
        if (id < 0 || id >= pages) {
            return;
        }
        if (id >= firstStack) {
            Map.Entry<Integer, Asset[]> stack = stacks.floorEntry(id);
            int local = id - stack.getKey();
            for (Asset layer : stack.getValue()) {
                collectPage(layer.base + local, null, true);
            }
        } else {
            collectPage(id, null, true);
        }
    }

    private Slot lookup(int id) {
        if (directory != null) {
            return directory[id];
        }
        int index = id & (recent.length - 1);
        Slot slot = recent[index];
        if (slot == null || slot.page != id) {
            slot = resident.get(id);
            recent[index] = slot;
        }
        return slot;
    }

    private void collectPage(int id, Asset owner, boolean repeated) {
        requests++;
        Slot slot = lookup(id);
        if (slot != null) {
            if (!slot.pinned && slot.used != frame && (locked.isEmpty() || !locked.containsKey(id))) {
                slot.pool.touch(slot, frame);
            }
            return;
        }
        misses++;
        if (owner == null) {
            schedule(id, assets.floorEntry(id).getValue(), true);
        } else {
            // Complete the visible set's LRU touches before picking victims.
            candidates[candidateCount] = owner;
            candidateIds[candidateCount++] = repeated ? ~id : id;
        }
    }

    private void schedule(int id, Asset asset, boolean repeated) {
        if (scratch.isEmpty()) {
            return;
        }
        boolean priority = id == asset.root || (!locked.isEmpty() && locked.containsKey(id));
        if (asset.pool.side < asset.pool.maxSide && repeated && !priority
                && !pending.containsKey(id) && !failed.contains(id)) {
            asset.pool.miss(frame);
        }
        Slot victim = asset.pool.victim(frame, priority);
        if (victim == null || (!priority && !asset.pool.canSchedule(frame, budget * 3))) {
            return;
        }
        // Do not let a one-frame glimpse replace a recently visible page.
        // Cold slots, pinned requests and a repeated miss bypass this filter.
        if (!priority && !repeated && victim.page >= 0 && frame - victim.used <= 32) {
            deferredAdmissions++;
            return;
        }
        if (pending.containsKey(id) || (!failed.isEmpty() && failed.contains(id))) {
            return;
        }
        ByteBuffer data = scratch.remove();
        data.clear();
        data.limit(asset.layout.bytes);
        Job job = new Job(asset, id, data);
        pending.put(id, job);
        asset.pool.outstanding++;
        if (asset.source instanceof RuntimePages
                && ((RuntimePages) asset.source).dynamic(id - asset.base)) {
            draws.add(job);
            return;
        }
        boolean smallColor = id == asset.root && asset.layout.tailMips > 0
                && Math.max(asset.layout.width, asset.layout.height) <= 32 && asset.pool.texture.needsColor(asset.base);
        io.execute(() -> {
            try {
                if (asset.source instanceof PagePack) {
                    data.limit(asset.layout.bytes + 4);
                    ((PagePack) asset.source).read(id - asset.base, data, true);
                    data.limit(asset.layout.bytes);
                    // Small BC textures have their GI mip on the first regular
                    // page, not in the pinned sub-tile tail. Read only VT data.
                    if (smallColor) {
                        ByteBuffer first = ByteBuffer.allocate(asset.layout.bytes);
                        try {
                            asset.source.read(0, first);
                            job.smallColor = first;
                        } catch (IOException unavailable) {
                            LOG.log(Level.FINE, "Using VT tail for coarse color", unavailable);
                        }
                    }
                } else {
                    asset.source.read(id - asset.base, data);
                }
                if (data.hasRemaining()) {
                    throw new IOException("Incomplete VT tile");
                }
                data.flip();
            } catch (IOException | RuntimeException e) {
                job.error = e;
            }
            ready.add(job);
        });
    }

    void invalidate(Asset asset, int local) {
        asset.layout.level(local);
        int page = asset.base + local;
        failed.remove(page);
        Job job = pending.get(page);
        if (job != null) {
            job.cancelled = true;
        }
        Slot slot = resident.remove(page);
        if (slot != null) {
            if (directory != null) {
                directory[page] = null;
            }
            table.remove(page);
            asset.pool.unlink(slot);
            asset.pool.empty.addLast(slot);
            slot.page = -1;
            if (slot.pinned) {
                roots--;
            }
        }
    }

    boolean needsCompute() {
        return assets.values().stream().anyMatch(asset -> asset.source instanceof RuntimePages);
    }

    boolean supported(Set<Caps> caps) {
        return assets.values().stream().allMatch(asset -> asset.layout.supported(caps));
    }

    boolean fitsDevice(Renderer renderer) {
        int limit = renderer.getLimits().getOrDefault(Limits.TextureSize, 16384);
        for (Pool pool : pools.values()) {
            if (pool.texture.getImage().getWidth() > limit) {
                LOG.warning("VT pool exceeds device texture size " + limit + ". Reduce poolSide or pageSize.");
                return false;
            }
        }
        return true;
    }

    void trackTerrain(PageSource source, float extent, int budget) {
        for (Asset asset : assets.values()) {
            if (asset.source == source) {
                if (asset.root < 0 || budget > asset.pool.side * asset.pool.side / 2) {
                    throw new IllegalArgumentException("Expected full mip coverage and at most half the physical pool");
                }
                asset.terrain = new TerrainFocus(asset.layout, extent, budget);
                terrain.add(asset);
                return;
            }
        }
        throw new IllegalArgumentException("Bind the terrain source before enabling adaptive residency");
    }

    private final Set<Asset> terrain = new HashSet<>();

    Asset terrainAsset(PageSource source) {
        for (Asset asset : terrain) {
            if (asset.source == source) {
                return asset;
            }
        }
        throw new IllegalArgumentException("Track this terrain before changing its resolution");
    }

    void clearFinePages() {
        Set<Integer> ids = new HashSet<>(resident.keySet());
        ids.addAll(pending.keySet());
        for (int id : ids) {
            Asset asset = assets.floorEntry(id).getValue();
            if (id != asset.root && !locked.containsKey(id)) {
                invalidate(asset, id - asset.base);
            }
        }
    }

    void invalidate(RuntimePages source, float u0, float v0, float u1, float v1) {
        for (Asset asset : assets.values()) {
            if (asset.source != source) {
                continue;
            }
            source.markEdits(u0, v0, u1, v1);
            Set<Integer> ids = new HashSet<>(resident.keySet());
            ids.addAll(pending.keySet());
            ids.addAll(failed);
            PageLayout layout = asset.layout;
            for (int id : ids) {
                int local = id - asset.base;
                if (local < 0 || local >= layout.count || !source.dynamic(local)) {
                    continue;
                }
                int level = layout.level(local);
                int w = Math.max(1, layout.width >> level);
                int h = Math.max(1, layout.height >> level);
                int x = layout.x(local) * layout.pageSize - PageLayout.BORDER;
                int y = layout.y(local) * layout.pageSize - PageLayout.BORDER;
                if (x < u1 * w && y < v1 * h && x + layout.stride > u0 * w && y + layout.stride > v0 * h) {
                    invalidate(asset, local);
                }
            }
        }
    }

    void update(RenderManager manager, AssetManager loader, Feedback feedback, com.jme3.math.Vector3f eye,
            AppProfiler profiler) {
        Renderer renderer = manager.getRenderer();
        frame++;
        if (settings.autoGrow) {
            growUnderPressure(renderer, profiler);
        }
        VirtualTextures.preFrameStep(profiler, "PageRequests");
        if (!ready()) {
            for (Asset asset : assets.values()) {
                if (asset.root >= 0) {
                    request(asset.root);
                }
            }
        }
        for (int id : locked.keySet()) {
            if (!resident.containsKey(id)) {
                request(id);
            }
        }
        for (Asset asset : terrain) {
            asset.terrain.select(eye);
            asset.terrain.request(asset.base, this::request);
        }
        VirtualTextures.preFrameStep(profiler, "CollectFeedback");
        feedback.collect(feedbackRequest);
        VirtualTextures.preFrameStep(profiler, "SchedulePages");
        for (int i = 0; i < candidateCount && !scratch.isEmpty(); i++) {
            int value = candidateIds[i];
            schedule(value < 0 ? ~value : value, candidates[i], value < 0);
        }
        candidateCount = 0;
        if (profiler != null && !encoding.isEmpty()) {
            VirtualTextures.preFrameStep(profiler, "ResolveReadbacks");
        }
        while (!encoding.isEmpty() && encoding.peek().transfer.isReady()) {
            Job job = encoding.remove();
            try (BufferReadback transfer = job.transfer) {
                transfer.read(job.buffer);
                job.buffer.position(0);
                job.buffer.limit(job.asset.layout.bytes);
                ready.add(job);
            }
        }
        int remaining = budget;
        if (profiler != null && !draws.isEmpty()) {
            VirtualTextures.preFrameStep(profiler, "RenderPages");
        }
        for (int i = 0; i < Math.min(2, budget) && !draws.isEmpty(); i++) {
            Job job = draws.remove();
            Pool pool = job.asset.pool;
            Slot slot = pool.victim(frame, job.id == job.asset.root || locked.containsKey(job.id));
            if (job.cancelled || slot == null) {
                pending.remove(job.id);
                pool.outstanding--;
                scratch.add(job.buffer);
                continue;
            }
            RuntimePages source = (RuntimePages) job.asset.source;
            // A direct GPU write would leave no copy for a future atlas resize.
            job.transfer = source.render(manager, loader, job.id - job.asset.base,
                    pool.side < pool.maxSide ? null : pool.texture,
                    slot.x * job.asset.layout.stride, slot.y * job.asset.layout.stride);
            if (job.transfer == null) {
                publish(job, slot);
                pending.remove(job.id);
                pool.outstanding--;
                scratch.add(job.buffer);
                gpuCopies++;
                remaining--;
            } else {
                encoding.add(job);
                snapshots++;
            }
        }
        VirtualTextures.preFrameStep(profiler, "UploadPages");
        for (int i = 0; i < remaining; i++) {
            Job job = ready.poll();
            if (job == null) {
                break;
            }
            pending.remove(job.id);
            job.asset.pool.outstanding--;
            if (!job.cancelled) {
                if (job.error != null) {
                    LOG.log(Level.WARNING, "Cannot read VT page " + job.id, job.error);
                    failed.add(job.id);
                } else {
                    upload(renderer, job);
                }
            }
            scratch.add(job.buffer);
        }
        VirtualTextures.preFrameStep(profiler, "PublishPageTable");
        table.publish(renderer);
    }

    private void upload(Renderer renderer, Job job) {
        Asset asset = job.asset;
        Pool pool = asset.pool;
        boolean keep = locked.containsKey(job.id);
        Slot slot = pool.victim(frame, job.id == asset.root || keep);
        if (slot == null) {
            noUploadSlot++;
            return;
        }
        int edge = asset.layout.stride;
        Image tile = new Image(asset.layout.format, edge, edge, job.buffer, pool.space);
        renderer.modifyTexture(pool.texture, tile, slot.x * edge, slot.y * edge, 0, 0, edge, edge);
        if (job.id == asset.root && asset.source instanceof PagePack) {
            pool.texture.publishColor(asset.base, (PagePack) asset.source, job.buffer, job.smallColor);
        }
        if (pool.side < pool.maxSide) {
            pool.remember(job.buffer, slot);
        }
        publish(job, slot);
    }

    private void publish(Job job, Slot slot) {
        Asset asset = job.asset;
        Pool pool = asset.pool;
        boolean keep = locked.containsKey(job.id);
        if (slot.page >= 0) {
            pool.unlink(slot);
            evictions++;
            if (directory != null) {
                directory[slot.page] = null;
            }
            resident.remove(slot.page);
            table.remove(slot.page);
        } else {
            pool.empty.removeFirst();
        }
        slot.page = job.id;
        slot.used = frame;
        slot.pinned = job.id == asset.root;
        if (slot.pinned) {
            roots++;
        } else if (!keep) {
            pool.touch(slot, frame);
        }
        if (directory != null) {
            directory[job.id] = slot;
        }
        resident.put(job.id, slot);
        table.map(job.id, slot.x, slot.y);
        uploaded++;
        transferred += asset.layout.bytes;
    }

    int failedPages() {
        return failed.size();
    }

    void resetMetrics() {
        sampleTime = Long.MIN_VALUE;
        missRate = 0;
        uploadRate = 0;
    }

    // Missing pages can recur until publication. These are cache requests
    // (including prefetch), not an estimate of the fraction of screen pixels.
    void reportMetrics(AppProfiler profiler, String group, long now) {
        if (sampleTime == Long.MIN_VALUE || now - sampleTime >= 500_000_000L) {
            if (sampleTime != Long.MIN_VALUE) {
                long demand = requests - sampleRequests;
                missRate = demand == 0 ? 0 : 100.0 * (misses - sampleMisses) / demand;
                uploadRate = (transferred - sampleBytes) * (1.0e9 / (1 << 20)) / (now - sampleTime);
            }
            sampleTime = now;
            sampleBytes = transferred;
            sampleRequests = requests;
            sampleMisses = misses;
        }
        profiler.metric(group, "Pool occupancy", slots == 0 ? 0 : 100.0 * resident.size() / slots, "%");
        profiler.metric(group, "Pool memory", allocated / (double) (1 << 20), "MiB");
        if (pools.size() > 1) {
            for (Map.Entry<String, Pool> entry : pools.entrySet()) {
                Pool pool = entry.getValue();
                int count = pool.side * pool.side;
                profiler.metric(group, entry.getKey(), 100.0 * (count - pool.empty.size()) / count, "%");
            }
        }
        profiler.metric(group, "Miss rate", missRate, "%");
        profiler.metric(group, "Evictions", evictions, "");
        profiler.metric(group, "Page uploads", uploadRate, "MiB/s");
    }

    String stats() {
        return "assets=" + assets.size() + " stacks=" + stacks.size() + " resident=" + resident.size()
                + " capacity=" + capacity() + " growths=" + growths + " pending=" + pending.size()
                + " failed=" + failed.size()
                + " locked=" + locked.size()
                + " uploaded=" + uploaded + " bytes=" + transferred + " poolBytes=" + allocated
                + " gpuCopies=" + gpuCopies + " pageReadbacks=" + snapshots
                + " evictions=" + evictions + " deferredAdmissions=" + deferredAdmissions
                + " noUploadSlot=" + noUploadSlot
                + " misses=" + misses + " requests=" + requests;
    }

    void close(Renderer renderer) {
        io.shutdownNow();
        for (Job job : encoding) {
            job.transfer.close();
        }
        for (Asset asset : assets.values()) {
            try {
                asset.source.close();
            } catch (IOException e) {
                LOG.log(Level.WARNING, "Cannot close VT source", e);
            }
        }
        if (renderer != null && table != null) {
            table.texture.release(renderer);
            for (Pool pool : pools.values()) {
                pool.texture.release(renderer);
            }
        }
        pending.clear();
        failed.clear();
        locked.clear();
        assets.clear();
        terrain.clear();
        stacks.clear();
        stackOffsets.clear();
        resident.clear();
        directory = null;
        java.util.Arrays.fill(candidates, null);
        scratch.clear();
        encoding.clear();
        draws.clear();
        ready.clear();
        pools.clear();
        reservations.forEach(AtlasBudget.Reservation::close);
        reservations.clear();
        table = null;
    }
}
