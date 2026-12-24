package com.jme3.scene.plugins.sdf;

import com.jme3.math.Matrix4f;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture3D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.BitSet;
import com.jme3.renderer.Renderer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Camera-centered, power-of-two clipmaps composed from baked model distance fields.
 * This baseline uses synchronous CPU composition and renderer-managed R32F uploads;
 * it is not a GPU compositor or a certified DDGI intersection implementation.
 * Static frames do not resample/upload. Scrolling reuses overlapping grid samples;
 * moved/removed instances invalidate both old and new narrow-band bounds.
 * Static union samples are cached separately. An instance observed changing is
 * promoted to the dynamic union for its tracked lifetime. Promotion/removal repairs
 * the old static region; scrolling preserves both caches. This adds two CPU float
 * grids per level (no additional GPU texture) and avoids resampling static assets
 * every time a nearby dynamic object moves.
 * Renderer-aware updates upload changed bricks. The public layout uses full
 * uploads when scrolling. SDFGI internally uses a toroidal texture layout to
 * update only newly exposed slabs during normal camera motion.
 *
 * <p>Each level stores a truncated union estimate in world units. Source interpolation
 * uncertainty is not subtracted from stored samples: a marching safety margin must
 * never change the represented surface. Unsigned sources remain unsigned, not a
 * closed solid. Nonuniform/mirrored TRS scales use the smallest absolute scale
 * as a distance scale, not an exact Euclidean distance. Global interpolation
 * adds further uncertainty. Consumers must refine hits against object data; zero is
 * not proof of a triangle intersection. No material or surface pixels are uploaded.</p>
 *
 * <pre>{@code
 * // 第一步：创建固定预算的三级缓存；64 是每轴格点数，0.25 是最近级格距（世界单位）。
 * GlobalDistanceField global = new GlobalDistanceField(64, 3, 0.25f);
 * // 第二步：正常加载/克隆带 SdfVolume userdata 的模型，设置各自平移、旋转、缩放。
 * // 不需要手动注册；没有 SDF 的节点跳过。带 SDF 的根覆盖其子树，避免重复加入。
 * // 自动空间索引仅查询覆盖 clipmap 的实例，体素按 8x8x8 分块筛选模型；仍是 CPU 合并。
 * rootNode.updateGeometricState();
 * // 第三步：每帧在场景变换更新之后、绘制之前调用；同一场景/渲染线程，不支持并发。
 * global.update(rootNode, cam.getLocation());
 * // 第四步：将各级纹理、min、cellSize 交给材质，选择包含查询点的最精细级。
 * Texture3D nearField = global.getTexture(0);
 * Vector3f min = global.getMin(0);
 * float cellSize = global.getCellSize(0);
 * // 格点 i 的纹理坐标是 (i+0.5)/resolution，不是 i/(resolution-1)。
 * // 第五步：删除/移动模型或替换 userdata 后再 update，旧区域会重算，不会留下残影。
 * // 模型内部几何改变必须先重烘焙；本类不逐帧计算几何哈希。CullHint 不控制是否入场。
 * // 第六步：移除所有纹理消费者，再在渲染线程 global.close()；资产内 SDF 仍保留。
 * }</pre>
 *
 * <p>Memory is bounded by resolution/cascade count, not world size. Instances are
 * indexed from scene notifications; changed voxels use 8-cubed spatial bins. Large production
 * scenes still need sparse GPU composition and budgeted streaming.
 * Coordinates must remain in a float-precision-safe range (use origin rebasing).
 * Distances are clamped at six cells per level; space outside the last level is unknown.</p>
 */
public final class GlobalDistanceField implements AutoCloseable {
    private SurfaceSceneIndex sceneIndex;
    private Spatial indexedRoot;
    private final int resolution;
    private final Level[] levels;
    private Map<Spatial, Instance> instances = new IdentityHashMap<>();
    private long instanceRevision;
    private ExecutorService farWorker;
    private CompletableFuture<FarSlab> pending;
    private long farNanos;
    private boolean replaced;
    private int updatedVoxelCount;
    private long uploadedBytes;
    private long indexNanos;
    private long compositionNanos;
    private long uploadNanos;
    private final ByteBuffer uploadBlock;
    private boolean closed;

    /**
     * Creates CPU/GPU staging storage. GPU allocation occurs on first texture use.
     * @param resolution grid points per axis, 8..128
     * @param cascades number of levels, 1..6; each doubles cell size
     * @param finestCellSize finite positive world-space spacing
     */
    public GlobalDistanceField(int resolution, int cascades, float finestCellSize) {
        this(resolution, cascades, finestCellSize, false);
    }

    // Keep ordinary consumers on a linear layout. Only SdfGiTrace addresses
    // world sample coordinates modulo the power-of-two resolution.
    GlobalDistanceField(int resolution, int cascades, float finestCellSize, boolean circular) {
        if (resolution < 8 || resolution > 128 || cascades < 1 || cascades > 6
                || circular && Integer.bitCount(resolution) != 1
                || !Float.isFinite(finestCellSize) || finestCellSize <= 0
                || !Float.isFinite(finestCellSize * (1 << cascades) * resolution)) {
            throw new IllegalArgumentException("Invalid clipmap dimensions/cell size");
        }
        this.resolution = resolution;
        int samples = circular ? resolution * resolution * 8 : 8 * 8 * 8;
        uploadBlock = BufferUtils.createByteBuffer(samples * Float.BYTES);
        levels = new Level[cascades];
        for (int i = 0; i < cascades; i++) {
            levels[i] = new Level(finestCellSize * (1 << i), resolution, circular);
        }
    }

    /**
     * Discovers baked roots, snapshots world transforms and updates dirty grid regions.
     * Call after root.updateGeometricState(), before rendering. No baking is triggered.
     * A baked ancestor is authoritative; descendants are not registered a second time.
     * @param root scene subtree to scan, including objects hidden by preview CullHint
     * @param camera world-space clipmap center
     */
    public void update(Spatial root, Vector3f camera) {
        update(root, camera, null);
    }

    /**
     * Updates dirty samples and uploads only changed 8-cubed bricks when the
     * camera grid is stationary. Initial allocation, scrolling, context restoration
     * and unsupported backends use full uploads. The two-argument overload retains
     * deferred full uploads for compatibility. Call on the render thread after
     * geometric state updates, before any consumer draws.
     * <pre>{@code
     * // 第一步：创建缓存一次，加载带 SDF 的模型；无需手动注册动态物体。
     * GlobalDistanceField field = new GlobalDistanceField(64, 3, 0.5f);
     * // 第二步：每帧修改少量实例，然后先更新世界变换。
     * movingModel.move(0.01f, 0, 0);
     * rootNode.updateGeometricState();
     * // 模型首次移动自动转入动态集合；删除/替换也会修复静态缓存，无需声明静态标志。
     * // 每级额外两个 CPU float 网格用于静态结果和滚动暂存；GPU 显存预算不变。
     * // 第三步：传入 renderer 启用局部上传；旧 update(root, camera) 保持兼容。
     * field.update(rootNode, cam.getLocation(), renderer);
     * // 第四步：统计本次上传字节。静态帧为零；首次分配和相机格点移动可为整级。
     * long bytes = field.getUploadedBytes();
     * double indexMs = field.getIndexNanos() / 1e6;
     * double composeMs = field.getCompositionNanos() / 1e6;
     * double submitMs = field.getUploadNanos() / 1e6; // CPU 提交时间，不是 GPU 执行时间。
     * // 第五步：卸载前移除材质中的纹理引用，再在渲染线程 field.close()。
     * }</pre>
     * @param root scene subtree
     * @param camera world-space camera position
     * @param renderer renderer for immediate region uploads, or null for deferred uploads
     */
    public void update(Spatial root, Vector3f camera, Renderer renderer) {
        update(root, camera, renderer, null);
    }

    void update(Spatial root, Vector3f camera, Renderer renderer, Node proxyRoot) {
        compose(camera, renderer, index(root, camera, proxyRoot), 0, false);
    }

    List<Instance> index(Spatial root, Vector3f camera, Node proxyRoot) {
        return index(root, camera, proxyRoot, levels.length);
    }

    List<Instance> index(Spatial root, Vector3f camera, Node proxyRoot, int activeLevels) {
        return index(root, camera, proxyRoot, activeLevels, false);
    }

    List<Instance> index(Spatial root, Vector3f camera, Node proxyRoot, int activeLevels, boolean rayFlux) {
        checkOpen();
        if (!Vector3f.isValidVector(camera)) {
            throw new IllegalArgumentException("Invalid camera position");
        }
        long indexStart = System.nanoTime();
        Map<Spatial, Instance> next = new IdentityHashMap<>();
        List<Instance> dirty = new ArrayList<>();
        if (sceneIndex == null || indexedRoot != root) {
            if (sceneIndex != null) {
                sceneIndex.close();
            }
            sceneIndex = new SurfaceSceneIndex(root, levels[levels.length - 1].cell * resolution / 4,
                    SdfVolume.USER_DATA_KEY);
            indexedRoot = root;
        } else {
            sceneIndex.synchronize();
        }
        // GPU rings can extend beyond the three CPU volumes. Only the
        // spatial query needs their reach, not CPU storage for those rings.
        float radius = (float) Math.sqrt(3) * (resolution / 2f + 8) * Math.scalb(levels[0].cell, activeLevels - 1);
        for (Spatial candidate : sceneIndex.query(camera, radius)) {
            if (!rayFlux || candidate.getRayFluxMode() != com.jme3.scene.RayFluxMode.Disabled) {
                discover(candidate, next, dirty);
            }
        }
        if (proxyRoot != null && proxyRoot.getQuantity() != 0) {
            // Legacy embedded bakes win over matching index placements. Do not
            // attach a proxy under the renderable root or mutate source assets.
            Map<String, Set<Transform>> seen = new HashMap<>();
            for (Instance instance : next.values()) {
                seen.computeIfAbsent(instance.volume.getSourceGeometryHash(), key -> new HashSet<>())
                        .add(instance.transform);
            }
            for (Spatial proxy : proxyRoot.getChildren()) {
                if (rayFlux && proxy.getRayFluxMode() == com.jme3.scene.RayFluxMode.Disabled) {
                    continue;
                }
                SdfVolume volume = proxy.getUserData(SdfVolume.USER_DATA_KEY);
                if (volume != null && SurfaceSceneIndex.distance(proxy, camera) <= radius
                        && seen.computeIfAbsent(volume.getSourceGeometryHash(), key -> new HashSet<>())
                                .add(proxy.getWorldTransform())) {
                    discover(proxy, next, dirty);
                }
            }
        }
        replaced = !instances.isEmpty() && !next.isEmpty();
        for (Map.Entry<Spatial, Instance> entry : instances.entrySet()) {
            Instance current = next.get(entry.getKey());
            if (current == null) {
                dirty.add(entry.getValue());
            } else if (current.volume == entry.getValue().volume) {
                replaced = false;
            }
        }
        instances = next;
        if (!dirty.isEmpty()) {
            instanceRevision++;
        }
        updatedVoxelCount = 0;
        uploadedBytes = 0;
        uploadNanos = 0;
        indexNanos = System.nanoTime() - indexStart;
        return dirty;
    }

    void compose(Vector3f camera, Renderer renderer, List<Instance> dirty, int gpuLevels, boolean asyncFar) {
        compose(camera, renderer, dirty, gpuLevels, asyncFar, levels.length);
    }

    void compose(Vector3f camera, Renderer renderer, List<Instance> dirty, int gpuLevels,
            boolean asyncFar, int activeLevels) {
        long compositionStart = System.nanoTime();
        // Edits while only meshes are visible are not accumulated for a dormant far grid.
        if (activeLevels < levels.length) {
            levels[levels.length - 1].initialized = false;
            if (pending != null) {
                pending.cancel(false);
                pending = null;
            }
        }
        for (int i = 0; i < activeLevels; i++) {
            Level level = levels[i];
            if (i < gpuLevels) {
                level.initialized = false;
                continue;
            }
            if (!asyncFar || i != levels.length - 1 || !level.circular
                    || !updateFar(level, camera, dirty, renderer)) {
                updateLevel(level, camera, dirty, renderer);
            }
            if (renderer != null && !level.submitted(renderer)) {
                long uploadStart = System.nanoTime();
                try {
                    renderer.setTexture(0, level.texture);
                    level.lastRenderer = renderer;
                    level.submittedRevision = level.texture.getImage().getContentRevision();
                } catch (com.jme3.renderer.TextureUnitException exception) {
                    throw new com.jme3.renderer.RendererException(exception);
                }
                uploadNanos += System.nanoTime() - uploadStart;
                uploadedBytes += (long) level.values.length * 4;
            }
        }
        compositionNanos = System.nanoTime() - compositionStart - uploadNanos;
    }

    boolean farPending() {
        return pending != null;
    }

    long farNanos() {
        return farNanos;
    }

    // The worker never accesses the live scene, textures, or render-thread
    // union. Bake arrays are immutable. Instance transforms are snapshots.
    private boolean updateFar(Level level, Vector3f eye, List<Instance> dirty, Renderer renderer) {
        int x = (int) Math.floor(eye.x / level.cell) - resolution / 2;
        int y = (int) Math.floor(eye.y / level.cell) - resolution / 2;
        int z = (int) Math.floor(eye.z / level.cell) - resolution / 2;
        boolean jump = Math.abs((long) x - level.originX) > 4 || Math.abs((long) y - level.originY) > 4
                || Math.abs((long) z - level.originZ) > 4;
        if (!level.initialized || !dirty.isEmpty() || jump) {
            // Never publish work across a teleport, replacement or rigid edit.
            if (pending != null) {
                pending.cancel(false);
                pending = null;
            }
            return false;
        }
        if (pending != null && pending.isDone()) {
            FarSlab slab = pending.join();
            pending = null;
            if (slab.revision == instanceRevision && slab.fromX == level.originX
                    && slab.fromY == level.originY && slab.fromZ == level.originZ) {
                slab.publish(level, renderer);
                farNanos = slab.elapsed;
            }
        }
        if (pending == null && (x != level.originX || y != level.originY || z != level.originZ)) {
            if (farWorker == null) {
                farWorker = Executors.newSingleThreadExecutor(task -> {
                    Thread thread = new Thread(task, "SDFGI far field");
                    thread.setDaemon(true);
                    return thread;
                });
            }
            FarSlab slab = new FarSlab(level, x, y, z);
            pending = CompletableFuture.supplyAsync(slab::build, farWorker);
        }
        return true;
    }

    private final class FarSlab {
        final long revision = instanceRevision;
        final Instance[] snapshot = instances.values().toArray(new Instance[0]);
        final int fromX, fromY, fromZ;
        final int x, y, z;
        final float cell;
        final BitSet exposed = new BitSet();
        float[] distances;
        long elapsed;

        FarSlab(Level level, int x, int y, int z) {
            fromX = level.originX;
            fromY = level.originY;
            fromZ = level.originZ;
            this.x = x;
            this.y = y;
            this.z = z;
            cell = level.cell;
        }

        FarSlab build() {
            long start = System.nanoTime();
            expose(exposed, x - fromX, y - fromY, z - fromZ);
            distances = new float[exposed.cardinality() * 2];
            Vector3f point = new Vector3f();
            Vector3f local = new Vector3f();
            int cursor = 0;
            float band = cell * 6f;
            for (int i = exposed.nextSetBit(0); i >= 0; i = exposed.nextSetBit(i + 1)) {
                point.set((x + i % resolution) * cell, (y + i / resolution % resolution) * cell,
                        (z + i / (resolution * resolution)) * cell);
                float fixed = band;
                float combined = band;
                for (Instance instance : snapshot) {
                    if (instance.contains(point, band)) {
                        float value = instance.sample(point, local);
                        combined = Math.min(combined, value);
                        if (!instance.dynamic) {
                            fixed = Math.min(fixed, value);
                        }
                    }
                }
                distances[cursor++] = Math.max(-band, combined);
                distances[cursor++] = Math.max(-band, fixed);
            }
            elapsed = System.nanoTime() - start;
            return this;
        }

        void publish(Level level, Renderer renderer) {
            level.originX = x;
            level.originY = y;
            level.originZ = z;
            level.min.set(x * cell, y * cell, z * cell);
            int cursor = 0;
            for (int i = exposed.nextSetBit(0); i >= 0; i = exposed.nextSetBit(i + 1)) {
                int slot = level.physical(i % resolution, i / resolution % resolution,
                        i / (resolution * resolution), resolution);
                level.values[slot] = distances[cursor++];
                level.staticValues[slot] = distances[cursor++];
                level.bytes.putFloat(slot * 4, level.values[slot]);
            }
            updatedVoxelCount += exposed.cardinality();
            if (renderer == null || !level.submitted(renderer)) {
                level.texture.getImage().setUpdateNeeded();
                return;
            }
            try {
                uploadSlab(renderer, level, 0, x, x - fromX);
                uploadSlab(renderer, level, 1, y, y - fromY);
                uploadSlab(renderer, level, 2, z, z - fromZ);
            } catch (UnsupportedOperationException unsupported) {
                level.texture.getImage().setUpdateNeeded();
            } catch (RuntimeException failure) {
                level.texture.getImage().setUpdateNeeded();
                throw failure;
            }
        }
    }

    // Borrowed on the scene thread until the next update. Keep the coarse union
    // and hit-refinement candidates on the same spatial-index snapshot.
    Iterable<Spatial> candidates() {
        return instances.keySet();
    }

    // Identity changes only on a new bake or transform, even if far chunks
    // have entered or left the global candidate set this frame.
    Instance snapshotOf(Spatial spatial) {
        return instances.get(spatial);
    }

    long instanceRevision() {
        return instanceRevision;
    }

    boolean wasReplaced() {
        return replaced;
    }

    private void discover(Spatial spatial, Map<Spatial, Instance> next, List<Instance> dirty) {
        SdfVolume volume = spatial.getUserData(SdfVolume.USER_DATA_KEY);
        if (volume != null) {
            Instance old = instances.get(spatial);
            if (old != null && old.volume == volume && old.transform.equals(spatial.getWorldTransform())) {
                next.put(spatial, old);
            } else {
                Instance replacement = new Instance(volume, spatial.getWorldTransform());
                // Once observed changing, keep this tracked instance in the dynamic union.
                replacement.dynamic = old != null;
                next.put(spatial, replacement);
                dirty.add(replacement);
                if (old != null) {
                    dirty.add(old);
                }
            }
            return;
        }
        if (spatial instanceof Node) {
            for (Spatial child : ((Node) spatial).getChildren()) {
                discover(child, next, dirty);
            }
        }
    }

    private void updateLevel(Level level, Vector3f camera, List<Instance> dirty, Renderer renderer) {
        Vector3f min = new Vector3f();
        for (int axis = 0; axis < 3; axis++) {
            min.set(axis, ((float) Math.floor(camera.get(axis) / level.cell) - resolution / 2) * level.cell);
        }
        boolean moved = !min.equals(level.min);
        if (level.initialized && !moved && dirty.isEmpty()) {
            return;
        }
        int ox = Math.round((min.x - level.min.x) / level.cell);
        int oy = Math.round((min.y - level.min.y) / level.cell);
        int oz = Math.round((min.z - level.min.z) / level.cell);
        float band = level.cell * 6;
        List<Instance> candidates = new ArrayList<>();
        Vector3f max = min.add(new Vector3f(1, 1, 1).multLocal((resolution - 1) * level.cell));
        List<Instance> localDirty = new ArrayList<>();
        for (Instance instance : dirty) {
            if (instance.overlaps(min, max, band)) {
                localDirty.add(instance);
            }
        }
        if (level.initialized && !moved && localDirty.isEmpty()) {
            return;
        }
        for (Instance instance : instances.values()) {
            if (instance.overlaps(min, max, band)) {
                candidates.add(instance);
            }
        }
        int tiles = (resolution + 7) / 8;
        @SuppressWarnings("unchecked")
        List<Instance>[] bins = (List<Instance>[]) new List<?>[tiles * tiles * tiles];
        for (Instance instance : candidates) {
            int x0 = Math.max(0, (int) Math.floor((instance.worldMin.x - band - min.x) / (level.cell * 8)));
            int y0 = Math.max(0, (int) Math.floor((instance.worldMin.y - band - min.y) / (level.cell * 8)));
            int z0 = Math.max(0, (int) Math.floor((instance.worldMin.z - band - min.z) / (level.cell * 8)));
            int x1 = Math.min(tiles - 1, (int) Math.floor((instance.worldMax.x + band - min.x) / (level.cell * 8)));
            int y1 = Math.min(tiles - 1, (int) Math.floor((instance.worldMax.y + band - min.y) / (level.cell * 8)));
            int z1 = Math.min(tiles - 1, (int) Math.floor((instance.worldMax.z + band - min.z) / (level.cell * 8)));
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    for (int x = x0; x <= x1; x++) {
                        int bucket = x + tiles * (y + tiles * z);
                        if (bins[bucket] == null) {
                            bins[bucket] = new ArrayList<>();
                        }
                        bins[bucket].add(instance);
                    }
                }
            }
        }
        if (level.circular) {
            int sx = Math.round(min.x / level.cell);
            int sy = Math.round(min.y / level.cell);
            int sz = Math.round(min.z / level.cell);
            ox = sx - level.originX;
            oy = sy - level.originY;
            oz = sz - level.originZ;
            level.originX = sx;
            level.originY = sy;
            level.originZ = sz;
            if (!level.initialized || Math.abs((long) ox) >= resolution
                    || Math.abs((long) oy) >= resolution || Math.abs((long) oz) >= resolution) {
                ox = resolution;
                oy = 0;
                oz = 0;
            }
            updateDirtyBricks(level, min, localDirty, bins, tiles, band, renderer, ox, oy, oz);
            level.min.set(min);
            level.initialized = true;
            return;
        }
        if (level.initialized && !moved) {
            updateDirtyBricks(level, min, localDirty, bins, tiles, band, renderer, 0, 0, 0);
            return;
        }
        Vector3f point = new Vector3f();
        Vector3f local = new Vector3f();
        int changed = 0;
        for (int z = 0; z < resolution; z++) {
            for (int y = 0; y < resolution; y++) {
                for (int x = 0; x < resolution; x++) {
                    point.set(min.x + x * level.cell, min.y + y * level.cell, min.z + z * level.cell);
                    int oldX = x + ox;
                    int oldY = y + oy;
                    int oldZ = z + oz;
                    boolean invalid = !level.initialized || oldX < 0 || oldY < 0 || oldZ < 0
                            || oldX >= resolution || oldY >= resolution || oldZ >= resolution;
                    if (!invalid) {
                        for (Instance instance : localDirty) {
                            if (instance.contains(point, band)) {
                                invalid = true;
                                break;
                            }
                        }
                    }
                    int index = x + resolution * (y + resolution * z);
                    if (invalid) {
                        float distance = band;
                        float staticDistance = band;
                        List<Instance> bucket = bins[x / 8 + tiles * (y / 8 + tiles * (z / 8))];
                        if (bucket != null) {
                            for (Instance instance : bucket) {
                                if (instance.contains(point, band)) {
                                    float sample = instance.sample(point, local);
                                    distance = Math.min(distance, sample);
                                    if (!instance.dynamic) {
                                        staticDistance = Math.min(staticDistance, sample);
                                    }
                                }
                            }
                        }
                        level.scratch[index] = Math.max(-band, distance);
                        level.staticScratch[index] = Math.max(-band, staticDistance);
                        changed++;
                    } else {
                        int oldIndex = oldX + resolution * (oldY + resolution * oldZ);
                        level.scratch[index] = level.values[oldIndex];
                        level.staticScratch[index] = level.staticValues[oldIndex];
                    }
                }
            }
        }
        if (changed != 0 || moved) {
            float[] swap = level.values;
            level.values = level.scratch;
            level.scratch = swap;
            swap = level.staticValues;
            level.staticValues = level.staticScratch;
            level.staticScratch = swap;
            level.bytes.asFloatBuffer().put(level.values);
            level.texture.getImage().setUpdateNeeded();
        }
        level.min.set(min);
        level.initialized = true;
        updatedVoxelCount += changed;
    }

    private void updateDirtyBricks(Level level, Vector3f min, List<Instance> dirty,
            List<Instance>[] bins, int tiles, float band, Renderer renderer, int ox, int oy, int oz) {
        // Mark exact affected rows directly. No full-grid scan, no per-voxel dirty-object loop.
        BitSet voxels = level.dirtyVoxels;
        BitSet bricks = level.dirtyBricks;
        voxels.clear();
        bricks.clear();
        BitSet staticDirty = level.staticDirty;
        staticDirty.clear();
        if (ox != 0 || oy != 0 || oz != 0) {
            expose(voxels, ox, oy, oz);
            staticDirty.or(voxels);
        }
        for (Instance instance : dirty) {
            int x0 = Math.max(0, (int) Math.ceil((instance.worldMin.x - band - min.x) / level.cell));
            int y0 = Math.max(0, (int) Math.ceil((instance.worldMin.y - band - min.y) / level.cell));
            int z0 = Math.max(0, (int) Math.ceil((instance.worldMin.z - band - min.z) / level.cell));
            int x1 = Math.min(resolution - 1, (int) Math.floor((instance.worldMax.x + band - min.x) / level.cell));
            int y1 = Math.min(resolution - 1, (int) Math.floor((instance.worldMax.y + band - min.y) / level.cell));
            int z1 = Math.min(resolution - 1, (int) Math.floor((instance.worldMax.z + band - min.z) / level.cell));
            if (x0 > x1) {
                continue;
            }
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    int row = resolution * (y + resolution * z);
                    voxels.set(row + x0, row + x1 + 1);
                    if (!instance.dynamic) {
                        staticDirty.set(row + x0, row + x1 + 1);
                    }
                }
            }
        }
        Vector3f point = new Vector3f();
        Vector3f local = new Vector3f();
        for (int index = voxels.nextSetBit(0); index >= 0; index = voxels.nextSetBit(index + 1)) {
            int x = index % resolution;
            int y = index / resolution % resolution;
            int z = index / (resolution * resolution);
            point.set(min.x + x * level.cell, min.y + y * level.cell, min.z + z * level.cell);
            int brick = x / 8 + tiles * (y / 8 + tiles * (z / 8));
            int physical = level.circular ? level.physical(x, y, z, resolution) : index;
            float staticDistance = level.staticValues[physical];
            boolean rebuildStatic = staticDirty.get(index);
            if (rebuildStatic) {
                staticDistance = band;
            }
            float dynamicDistance = band;
            List<Instance> candidates = bins[brick];
            if (candidates != null) {
                for (Instance instance : candidates) {
                    if ((instance.dynamic || rebuildStatic) && instance.contains(point, band)) {
                        float sample = instance.sample(point, local);
                        if (instance.dynamic) {
                            dynamicDistance = Math.min(dynamicDistance, sample);
                        } else {
                            staticDistance = Math.min(staticDistance, sample);
                        }
                    }
                }
            }
            level.staticValues[physical] = Math.max(-band, staticDistance);
            float distance = Math.min(staticDistance, dynamicDistance);
            level.values[physical] = Math.max(-band, distance);
            level.bytes.putFloat(physical * 4, level.values[physical]);
            if (!level.circular) {
                bricks.set(brick);
            } else if (inside(x + ox) && inside(y + oy) && inside(z + oz)) {
                // Scroll slabs already cover every changed cell outside the overlap.
                int px = physical % resolution;
                int py = physical / resolution % resolution;
                int pz = physical / (resolution * resolution);
                bricks.set(px / 8 + tiles * (py / 8 + tiles * (pz / 8)));
            }
        }
        updatedVoxelCount += voxels.cardinality();
        if (voxels.isEmpty()) {
            return;
        }
        Image image = level.texture.getImage();
        if (renderer == null || !level.submitted(renderer)
                || level.circular && (Math.abs(ox) + Math.abs(oy) + Math.abs(oz) >= resolution
                || bricks.cardinality() > 96)) {
            image.setUpdateNeeded();
            return;
        }
        try {
            uploadSlab(renderer, level, 0, level.originX, ox);
            uploadSlab(renderer, level, 1, level.originY, oy);
            uploadSlab(renderer, level, 2, level.originZ, oz);
            for (int brick = bricks.nextSetBit(0); brick >= 0; brick = bricks.nextSetBit(brick + 1)) {
                int x0 = brick % tiles * 8;
                int y0 = brick / tiles % tiles * 8;
                int z0 = brick / (tiles * tiles) * 8;
                int width = Math.min(8, resolution - x0);
                int height = Math.min(8, resolution - y0);
                int depth = Math.min(8, resolution - z0);
                uploadRegion(renderer, level, x0, y0, z0, width, height, depth);
            }
        } catch (UnsupportedOperationException unsupported) {
            image.setUpdateNeeded();
        } catch (RuntimeException failure) {
            // Keep the CPU copy so a retry cannot start from a partially updated GPU texture.
            image.setUpdateNeeded();
            throw failure;
        }
    }

    private boolean inside(int coordinate) {
        return coordinate >= 0 && coordinate < resolution;
    }

    // The logical invalidation mask stays linear. Only storage and upload
    // offsets wrap. The overlap requires no copying of either CPU union.
    private void expose(BitSet voxels, int ox, int oy, int oz) {
        int left = ox > 0 ? resolution - ox : 0;
        for (int z = 0; z < resolution; z++) {
            int plane = z * resolution * resolution;
            if (!inside(z + oz) || ox == resolution) {
                voxels.set(plane, plane + resolution * resolution);
                continue;
            }
            for (int y = 0; y < resolution; y++) {
                int row = plane + y * resolution;
                if (!inside(y + oy)) {
                    voxels.set(row, row + resolution);
                } else if (ox != 0) {
                    voxels.set(row + left, row + left + Math.abs(ox));
                }
            }
        }
    }

    private void uploadSlab(Renderer renderer, Level level, int axis, int origin, int delta) {
        int start = (origin - Math.max(delta, 0)) & (resolution - 1);
        int remaining = Math.abs(delta);
        while (remaining > 0) {
            // Split at the physical seam. Reuse an eight-slice staging buffer.
            int count = Math.min(Math.min(remaining, 8), resolution - start);
            uploadRegion(renderer, level, axis == 0 ? start : 0, axis == 1 ? start : 0, axis == 2 ? start : 0,
                    axis == 0 ? count : resolution, axis == 1 ? count : resolution, axis == 2 ? count : resolution);
            remaining -= count;
            start = (start + count) & (resolution - 1);
        }
    }

    private void uploadRegion(Renderer renderer, Level level, int x0, int y0, int z0,
            int width, int height, int depth) {
        uploadBlock.clear();
        for (int z = z0; z < z0 + depth; z++) {
            for (int y = y0; y < y0 + height; y++) {
                int row = x0 + resolution * (y + resolution * z);
                for (int x = 0; x < width; x++) {
                    uploadBlock.putFloat(level.values[row + x]);
                }
            }
        }
        uploadBlock.flip();
        long start = System.nanoTime();
        renderer.updateTexture3DRegion(level.texture, x0, y0, z0, width, height, depth, uploadBlock);
        uploadNanos += System.nanoTime() - start;
        uploadedBytes += (long) width * height * depth * 4;
    }

    /**
     * @return bytes submitted during the last renderer-aware update, including
     * full allocation/restoration; zero for deferred uploads and unchanged frames
     */
    public long getUploadedBytes() {
        return uploadedBytes;
    }

    /** @return CPU nanoseconds for scene-index synchronization and candidate snapshots in the last update */
    public long getIndexNanos() {
        return indexNanos;
    }

    /** @return CPU nanoseconds for composition/packing, excluding renderer calls, in the last update */
    public long getCompositionNanos() {
        return compositionNanos;
    }

    /** @return CPU nanoseconds inside upload calls, not asynchronous GPU execution time */
    public long getUploadNanos() {
        return uploadNanos;
    }

    /**
     * Returns baked instances selected by the spatial query around the clipmaps.
     * This includes conservative candidates, not every baked instance in the scene.
     *
     * @return nearby candidate count after the last update
     */
    public int getInstanceCount() {
        return instances.size();
    }

    /** @return resampled voxels in the last update; zero on unchanged frames */
    public int getUpdatedVoxelCount() {
        return updatedVoxelCount;
    }

    /** @return fixed axis resolution for all levels */
    public int getResolution() {
        return resolution;
    }

    /** @return number of camera-centered levels */
    public int getCascadeCount() {
        return levels.length;
    }

    /** @return R32F GPU payload bytes, excluding CPU staging and model assets */
    public long getTextureBytes() {
        return (long) levels.length * resolution * resolution * resolution * 4;
    }

    /** @return world spacing for the requested zero-based level */
    public float getCellSize(int level) {
        return levels[level].cell;
    }

    /** @return first sample's world position; call update before use */
    public Vector3f getMin(int level) {
        return levels[level].min.clone();
    }

    /** @return owned texture; valid until close and must not be disposed by the caller */
    public Texture3D getTexture(int level) {
        checkOpen();
        return levels[level].texture;
    }

    /** @return raw grid estimate for diagnostics/tests, not a refined ray hit */
    public float getDistance(int level, int x, int y, int z) {
        checkOpen();
        if (x < 0 || y < 0 || z < 0 || x >= resolution || y >= resolution || z >= resolution) {
            throw new IndexOutOfBoundsException("Clipmap coordinate out of range");
        }
        if (!levels[level].initialized) {
            throw new IllegalStateException("Call update first");
        }
        Level layer = levels[level];
        int index = layer.circular ? layer.physical(x, y, z, resolution) : x + resolution * (y + resolution * z);
        return layer.values[index];
    }

    private void checkOpen() {
        if (closed) {
            throw new IllegalStateException("Global distance field is closed");
        }
    }

    /** Release owned images on the render thread after removing all consumers. Idempotent. */
    @Override
    public void close() {
        if (!closed) {
            if (farWorker != null) {
                farWorker.shutdownNow();
                farWorker = null;
                pending = null;
            }
            for (Level level : levels) {
                level.texture.getImage().dispose();
            }
            instances.clear();
            if (sceneIndex != null) {
                sceneIndex.close();
                sceneIndex = null;
                indexedRoot = null;
            }
            closed = true;
        }
    }

    private static final class Level {
        Renderer lastRenderer;
        long submittedRevision;

        // Deferred imports can retain a negative GL id even after submission.
        // A reset or a CPU-only update increments the image revision.
        boolean submitted(Renderer renderer) {
            return renderer == lastRenderer && submittedRevision == texture.getImage().getContentRevision();
        }

        final float cell;
        final boolean circular;
        int originX;
        int originY;
        int originZ;
        final Vector3f min = new Vector3f();
        final ByteBuffer bytes;
        final Texture3D texture;
        float[] values;
        float[] scratch;
        float[] staticValues;
        float[] staticScratch;
        final BitSet staticDirty = new BitSet();
        boolean initialized;
        final BitSet dirtyVoxels = new BitSet();
        final BitSet dirtyBricks = new BitSet();

        int physical(int x, int y, int z, int resolution) {
            int mask = resolution - 1;
            return ((x + originX) & mask) + resolution * (((y + originY) & mask)
                    + resolution * ((z + originZ) & mask));
        }

        Level(float cell, int resolution, boolean circular) {
            this.cell = cell;
            this.circular = circular;
            values = new float[resolution * resolution * resolution];
            scratch = circular ? null : new float[values.length];
            staticValues = new float[values.length];
            staticScratch = circular ? null : new float[values.length];
            bytes = BufferUtils.createByteBuffer(values.length * 4);
            ArrayList<ByteBuffer> data = new ArrayList<>();
            data.add(bytes);
            texture = new Texture3D(new Image(Image.Format.R32F, resolution, resolution, resolution, data, ColorSpace.Linear));
            texture.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
            texture.setMagFilter(Texture.MagFilter.Bilinear);
            texture.setWrap(circular ? Texture.WrapMode.Repeat : Texture.WrapMode.EdgeClamp);
        }
    }

    static final class Instance {
        final SdfVolume volume;
        final Transform transform;
        final Matrix4f inverse;
        final Vector3f min;
        final Vector3f max;
        final Vector3f worldMin = new Vector3f(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
        final Vector3f worldMax = new Vector3f(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
        final float scale;
        boolean dynamic;

        Instance(SdfVolume volume, Transform transform) {
            this.volume = volume;
            this.transform = transform.clone();
            Vector3f s = transform.getScale();
            scale = Math.min(Math.abs(s.x), Math.min(Math.abs(s.y), Math.abs(s.z)));
            if (!Vector3f.isValidVector(s) || scale < 1e-8f) {
                throw new IllegalArgumentException("SDF instances require finite, nonzero scale");
            }
            Matrix4f matrix = transform.toTransformMatrix();
            inverse = matrix.invert();
            min = volume.getMin();
            max = volume.getMax();
            for (int corner = 0; corner < 8; corner++) {
                Vector3f p = matrix.mult(new Vector3f((corner & 1) == 0 ? min.x : max.x,
                        (corner & 2) == 0 ? min.y : max.y, (corner & 4) == 0 ? min.z : max.z));
                if (!Vector3f.isValidVector(p)) {
                    throw new IllegalArgumentException("Non-finite SDF instance bounds");
                }
                worldMin.minLocal(p);
                worldMax.maxLocal(p);
            }
        }

        boolean overlaps(Vector3f a, Vector3f b, float padding) {
            return worldMin.x - padding <= b.x && worldMax.x + padding >= a.x
                    && worldMin.y - padding <= b.y && worldMax.y + padding >= a.y
                    && worldMin.z - padding <= b.z && worldMax.z + padding >= a.z;
        }

        boolean contains(Vector3f p, float padding) {
            return overlaps(p, p, padding);
        }

        float sample(Vector3f world, Vector3f local) {
            inverse.mult(world, local);
            float x = Math.max(min.x, Math.min(max.x, local.x));
            float y = Math.max(min.y, Math.min(max.y, local.y));
            float z = Math.max(min.z, Math.min(max.z, local.z));
            float dx = local.x - x;
            float dy = local.y - y;
            float dz = local.z - z;
            float outside = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            local.set(x, y, z);
            float sampled = volume.sample(local);
            // Extend continuously with a positive estimate outside the source volume.
            // A distance LOWER BOUND is suitable for cautious stepping, but not for
            // surface reconstruction: it can create false near-zero sheets at bounds.
            // This extension is approximate and must not be used as a safe ray step.
            if (outside > 0) {
                sampled = Math.max(0, sampled) + outside;
            }
            return sampled * scale;
        }
    }
}
