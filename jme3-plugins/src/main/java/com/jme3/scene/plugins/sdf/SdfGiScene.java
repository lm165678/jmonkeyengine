package com.jme3.scene.plugins.sdf;

import com.jme3.bounding.BoundingBox;
import com.jme3.bounding.BoundingVolume;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.Renderer;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Render-thread scene inputs for the SDFGI compute material. Owns three rolling
 * distance fields, an eight-slot local refinement pool, a bounded
 * geometry lookup table and a shared attribute atlas. The nearest eight
 * distinct fields use up to 64 samples per local axis. Large inputs are
 * decimated and can miss thin features. Up to 1024 geometry records are
 * distributed across camera-relative bricks with three levels of adaptive
 * subdivision, a shared limit of 1280 splits and eight candidates per ordinary
 * leaf. A further 64 KiB holds up to 682 dense leaves of 24 candidates each.
 * Overlapping geometry beyond those limits can still lose coverage. The public
 * update methods compose all fields on the CPU. The probe processor chooses a
 * finer base cell for independent GPU voxelization. Each level doubles the span.
 * The GPU can use 1 to 8 levels of 128 cells per axis. The CPU far field and CPU
 * fallback retain 64 cells across the corresponding span. A scroll updates
 * newly exposed slabs. Independent grids also try to keep compact scenes
 * in the coarse grid as the camera backs away. A complete mesh snapshot
 * lets shadow and sky rays stop at the scene boundary. The step budget
 * still applies, including for shared grids and streamed proxies. Thin
 * or distant obstructions can be missed and long paths can lose light.
 * Large teleports, bulk dirtiness and devices lacking volume uploads can transfer whole levels.
 *
 * <p>The public CPU trace path requires rigid, validated SdfVolume and
 * SurfaceBakeData roots. Unbaked models can contribute to the GPU near
 * field through {@link SDFGIAppState}. Geometry hits with missing or incompatible cards retain their
 * distance but provide no reflected radiance. Six-view capture cannot resolve
 * all concavities or alpha holes. The approximate tracer does not replace mesh
 * intersection. Coordinates must remain within scene float precision.</p>
 *
 * <p>The original trace layout uses up to nine samplers, with one additional
 * volume per GPU level beyond the first two. Keep the four base volume names
 * (SdfField0..2, SdfLocal), five 2D names (SdfTable, SdfDiffuse, SdfNormal,
 * SdfEmission, SdfDepth), three grid vectors and SdfTableOffset in
 * {@code Common/MatDefs/SdfGi/Update.j3md} synchronized with
 * {@code Common/ShaderLib/SdfGiTrace.glsllib}. SdfGiTable publishes the
 * current instance transforms and resident card rectangles. A negative first
 * bucket entry points to child buckets or a bounded dense leaf. Positive entries pack a record and
 * an optional face mask. A single fully contained static asset can retain
 * its table origin across short scrolls. SdfTableOffset translates the outer
 * grid's coordinates to that origin. Newly resident faces extend the table.
 * Never reuse a previous table after an atlas eviction.
 * Local refinement admits up to two volumes per update. The attribute atlas
 * admits at most four cards and 2 MiB of new card texels including gutters.
 * Oversized cards stay unavailable. Initial allocation, metadata, volume
 * updates and recovery are separate costs.</p>
 *
 * <pre>{@code
 * // 第一步：通常由 SDFGIAppState 管理。自定义计算路径只在渲染线程创建一次。
 * SdfGiScene scene = new SdfGiScene(0.5f, 1024);
 * // 第二步：每帧场景变换更新完成后，在第一次消费前发布附近的距离场和卡片。
 * scene.update(rootNode, cam.getLocation(), renderer);
 * // 第三步：按 Update.j3md 的声明绑定九张纹理和三级位置/间距参数。
 * Material compute = new Material(assetManager, "Common/MatDefs/SdfGi/Update.j3md");
 * scene.bind(compute);
 * // Update.comp 从探针发射单位方向射线，SdfGiTrace 先查询环形全局场，
 * // 在近表面用局部距离场和当前驻留的卡片深度复核。越界或步数耗尽不能当作天空。
 * // 这里只绑定追踪输入；实际调度还需由 SdfGiProcessor 绑定任务、光源和探针输出。
 * // 在当前视口的计算阶段调度材质。统计的是提交量，不是 GPU 计时。
 * long bytes = scene.getUploadedBytes();
 * // 第四步：移除计算消费者后在同一线程释放；切换设备或配置需重新创建。
 * scene.close();
 * }</pre>
 */
public final class SdfGiScene implements AutoCloseable {
    private final GlobalDistanceField fields;
    private final SurfaceAttributeAtlas cards;
    private final SdfGiLocalPool local;
    private final SdfGiTable table;
    private final List<Spatial> nearby = new ArrayList<>();
    private final Vector3f anchor = new Vector3f();
    private final Vector3f tableMin = new Vector3f();
    final Vector3f probeCenter = new Vector3f();
    private final Vector3f traceCenter = new Vector3f();
    private final BoundingBox meshBounds = new BoundingBox();
    private final Vector4f[] grids = {new Vector4f(), new Vector4f(), new Vector4f()};
    private Renderer owner;
    final Texture[] active = new Texture[3];
    private boolean nearOnly;
    private boolean meshSurface;
    private boolean mixed;
    private boolean sourceChanged;
    private SurfaceSceneIndex meshIndex;
    private List<Spatial> meshes;
    private final Vector3f meshCenter = new Vector3f(Float.NaN, 0, 0);
    private float meshRadius;
    private boolean catalog;
    private boolean catalogRejected;
    private long meshCardRevision = -1;
    private boolean boundedShadows;
    private boolean newSurfaceData;
    private SdfGiVoxels gpu;
    private long instanceRevision = -1;
    private long cardRevision = -1;
    private long bytes;
    private boolean closed;

    /**
     * @param cellSize world units between samples of the finest field
     * @param atlasSize card atlas edge, a power of two from 32 to 2048
     */
    public SdfGiScene(float cellSize, int atlasSize) {
        fields = new GlobalDistanceField(64, 3, cellSize, true);
        cards = new SurfaceAttributeAtlas(atlasSize, cellSize * 224f, 4, true);
        cards.setUploadByteBudget(2L * 1024 * 1024);
        cards.setRetentionMargin(8 * cellSize);
        local = new SdfGiLocalPool();
        table = new SdfGiTable();
    }

    /**
     * Synchronize indexed scene changes and publish one clipmap snapshot.
     * @param root active scene subtree after geometric update
     * @param camera world position of the tracking camera
     * @param renderer renderer that owns these resources
     */
    public void update(Spatial root, Vector3f camera, Renderer renderer) {
        update(root, camera, renderer, null);
    }

    /**
     * Include the detached placements of an optional {@link SdfGiStream}.
     * Matching source geometry hash and world transform identify the same
     * placement. Embedded data wins, including for a matching SDF-only root.
     * Export separate static render assets without embedded bakes to reclaim
     * CPU memory. Do not index moving or destructible objects as static proxies.
     * <pre>{@code
     * // 第一步：在场景变换更新完成后推进独立的 SDFGI 数据流。
     * stream.update(cam.getLocation());
     * // 第二步：同帧合并代理与已有嵌入缓存，切回三参数版本即可移除代理。
     * scene.update(rootNode, cam.getLocation(), renderer, stream.getRoot());
     * }</pre>
     * @param root active scene subtree after geometric update
     * @param camera world position of the tracking camera
     * @param renderer renderer that owns these resources
     * @param proxyRoot detached stream root after update, or null
     */
    public void update(Spatial root, Vector3f camera, Renderer renderer, Node proxyRoot) {
        var dirty = index(root, camera, renderer, proxyRoot, null);
        updateIndexed(camera, renderer, proxyRoot, null, null, dirty);
    }

    List<GlobalDistanceField.Instance> index(Spatial root, Vector3f camera, Renderer renderer,
            Node proxyRoot, SDFGISettings options) {
        if (closed || owner != null && owner != renderer) {
            throw new IllegalStateException("Recreate the SDFGI scene for a new renderer");
        }
        owner = Objects.requireNonNull(renderer, "renderer");
        boolean previousNearOnly = nearOnly;
        boolean previousMixed = mixed;
        int gpuLevels = options != null && options.isGpuDistanceField()
                ? options.getEffectiveGpuDistanceFieldCascades() : 0;
        nearOnly = options != null && (!options.isFarField() || gpuLevels >= 3);
        int levels = nearOnly ? 2 : 3;
        boolean meshOnly = options != null && options.isGpuDistanceField() && nearOnly && !options.isSurfaceCards();
        List<GlobalDistanceField.Instance> dirty = meshOnly ? java.util.Collections.emptyList()
                : fields.index(root, camera, proxyRoot, Math.max(levels, gpuLevels), true);
        if (!meshOnly) {
            cards.updateTrace(root, camera, renderer, fields.candidates());
        }
        if (options != null && options.isGpuDistanceField()) {
            // Use source membership, not resident page count. Card uploads and
            // eviction must not change the geometry layout on every frame.
            if (proxyRoot == null && !cards.hasSources()) {
                nearOnly = true;
            }
            selectMeshes(root, camera, options, proxyRoot != null);
        }
        sourceChanged = previousNearOnly != nearOnly || previousMixed != mixed;
        return dirty;
    }

    private void selectMeshes(Spatial root, Vector3f eye, SDFGISettings options, boolean streaming) {
        // A meshless proxy must retain the conservative baked path.
        if (streaming && options.isSurfaceCards()) {
            meshes = null;
            return;
        }
        float cell = Math.max(options.getBaseProbeSpacing(), Math.scalb(fields.getCellSize(1),
                Math.max(0, options.getEffectiveGpuDistanceFieldCascades() - 2)));
        boolean inside = catalog || meshCenter.distanceSquared(eye) < 64 * cell * cell;
        boolean fixedWindow = options.isIncrementalTransforms() && options.isShaderVoxelization()
                && nearOnly && options.isTriangleColor() && Vector3f.isValidVector(meshCenter) && inside;
        boolean sameSelection = false;
        if (meshIndex == null) {
            meshIndex = new SurfaceSceneIndex(root, 16 * cell, null);
        } else {
            sameSelection = fixedWindow && meshes != null && !mixed && (catalog || meshRadius == 72 * cell)
                    && meshIndex.retainsMeshSelection(meshCenter, meshRadius);
            meshIndex.synchronize(fixedWindow && meshes instanceof SdfGiSelection && !sameSelection);
        }
        if ((meshIndex.getVisitedNodeCount() == 0 || sameSelection) && meshCardRevision == cards.instanceRevision()
                && inside) {
            return;
        }
        if (fixedWindow && meshes instanceof SdfGiSelection && !meshIndex.meshChanges().isEmpty()
                && meshCardRevision == cards.instanceRevision() && (catalog || meshRadius == 72 * cell)
                && ((SdfGiSelection) meshes).update(meshIndex, meshCenter, meshRadius)) {
            return;
        }
        // Changed membership alone must not move the query boundary.
        if (!fixedWindow) {
            meshCenter.set(eye);
        }
        meshCardRevision = cards.instanceRevision();
        // A fixed-LOD, unstreamed forest can keep its mesh descriptors across
        // scrolls. Budgeted LOD and streamed scenes still select around the eye.
        catalog = false;
        List<Spatial> selected = null;
        if (!streaming && !catalogRejected && !options.isSurfaceCards() && !options.useSharedVoxelization()
                && options.isIncrementalTransforms() && options.isShaderVoxelization() && options.isTriangleColor()
                && !options.isAutomaticVoxelLod() && options.getEffectiveGpuDistanceFieldCascades() > 4
                && meshIndex.getInstanceCount() <= 65536 && SdfGiShaderVoxels.supported(owner)) {
            meshRadius = Float.MAX_VALUE;
            selected = meshIndex.query(meshCenter, meshRadius);
            catalog = SdfGiVoxels.canCacheMeshes(selected, eye, options.getVoxelLodBias());
            catalogRejected = !catalog;
        }
        if (!catalog) {
            if (inside && meshCenter.distanceSquared(eye) >= 64 * cell * cell) {
                meshCenter.set(eye);
            }
            meshRadius = 72 * cell;
            selected = meshIndex.query(meshCenter, meshRadius);
        }
        mixed = options.isSurfaceCards() && cards.hasSources();
        if (mixed && selected.stream().allMatch(cards::covers)) {
            // Preserve the compact distance-only field for fully baked scenes.
            meshes = null;
            mixed = false;
        } else {
            boolean incremental = options.isIncrementalTransforms() && options.isShaderVoxelization()
                    && options.isTriangleColor() && !options.useSharedVoxelization() && !streaming
                    && nearOnly && !options.isSurfaceCards() && SdfGiShaderVoxels.supported(owner);
            meshes = incremental ? new SdfGiSelection(selected, catalog, eye, options.getVoxelLodBias()) : selected;
        }
    }

    boolean needsMeshAttributes() {
        return meshes != null;
    }

    void updateIndexed(Vector3f camera, Renderer renderer, Node proxyRoot, SdfGiVoxels voxels,
            SDFGISettings options, List<GlobalDistanceField.Instance> dirty) {
        int levels = nearOnly ? 2 : 3;
        SdfGiVoxels previousGpu = gpu;
        boolean ready = voxels != null && voxels.prepare(fields, camera, meshes, mixed ? cards : null, catalog);
        gpu = ready && options.isGpuDistanceField() ? voxels : null;
        meshSurface = gpu != null && needsMeshAttributes();
        if (options != null && options.isGpuDistanceField() && !ready) {
            // A missing GPU snapshot is not permission to upload CPU distance fields.
            bytes = 0;
            return;
        }
        probeCenter.set(camera);
        boolean fit = gpu != null && !options.useSharedVoxelization() && proxyRoot == null
                && Vector3f.isValidVector(gpu.boundsMin()) && Vector3f.isValidVector(gpu.boundsMax());
        if (fit) {
            fitProbeCenter(probeCenter, gpu.boundsMin(), gpu.boundsMax(),
                    options.getBaseProbeSpacing(), fields.getCellSize(0));
        }
        int firstCpu = gpu == null ? 0 : 2;
        fields.compose(probeCenter, renderer, dirty, firstCpu, options != null && options.isAsyncFarField(), levels);
        if (gpu != null) {
            gpu.updateDistances(fields.getCellSize(0) * (64f / options.effectiveGpuGridSize()),
                    probeCenter, active, grids);
        }
        for (int level = firstCpu; level < levels; level++) {
            Vector3f min = fields.getMin(level);
            grids[level].set(min.x, min.y, min.z, fields.getCellSize(level));
            active[level] = fields.getTexture(level);
        }
        if (nearOnly && gpu == null) {
            active[2] = active[1];
            grids[2].set(grids[1]);
        }
        bytes = fields.getUploadedBytes() + (voxels == null ? 0 : voxels.uploaded);
        newSurfaceData = previousGpu != gpu || (gpu != null && gpu.hasNewSurfaceData());
        if (!fit || newSurfaceData || fields.instanceRevision() != instanceRevision) {
            boundedShadows = fit && (nearOnly || enclosesFarGeometry());
        }
        if (meshSurface && nearOnly && !mixed) {
            instanceRevision = fields.instanceRevision();
            return;
        }
        bytes += cards.getLastTransferBytes();
        Vector3f outer = tableMin.set(grids[2].x, grids[2].y, grids[2].z);
        boolean fine = gpu != null && !options.useSharedVoxelization();
        boolean changed = sourceChanged || fields.instanceRevision() != instanceRevision || !anchor.equals(outer)
                || table.usesFineGrid() != fine;
        if (!changed && cards.instanceRevision() == cardRevision && cards.getUploadedCardCount() == 0
                && cards.getEvictedCardCount() == 0 && !local.pending) {
            return;
        }
        if (changed) {
            nearby.clear();
            fields.candidates().forEach(nearby::add);
            nearby.sort(Comparator.comparingDouble(model -> model.getWorldBound() == null
                    ? model.getWorldTranslation().distance(camera) : model.getWorldBound().distanceToEdge(camera)));
        }
        long localBytes = local.update(renderer, nearby);
        newSurfaceData |= localBytes != 0 || cards.getUploadedCardCount() != 0 || cards.getEvictedCardCount() != 0;
        bytes += localBytes;
        // The card table always uses 64 buckets across the outer field,
        // including a 128-cell middle field when the CPU far level is off.
        float tablePitch = nearOnly && gpu != null
                ? grids[2].w * (options.effectiveGpuGridSize() / 64f) : fields.getCellSize(levels - 1);
        bytes += table.rebuild(nearby, cards, local, outer, tablePitch, fine);
        instanceRevision = fields.instanceRevision();
        cardRevision = cards.instanceRevision();
        anchor.set(outer);
    }

    // A CPU far hit must never be projected back onto the near meshes.
    // Check on snapshot changes only. Baked volume bounds include padding.
    private boolean enclosesFarGeometry() {
        Vector3f low = gpu.boundsMin();
        Vector3f high = gpu.boundsMax();
        for (Spatial candidate : fields.candidates()) {
            if (!(candidate.getWorldBound() instanceof BoundingBox)) {
                return false;
            }
            BoundingBox box = (BoundingBox) candidate.getWorldBound();
            Vector3f center = box.getCenter();
            if (center.x - box.getXExtent() < low.x || center.x + box.getXExtent() > high.x
                    || center.y - box.getYExtent() < low.y || center.y + box.getYExtent() > high.y
                    || center.z - box.getZExtent() < low.z || center.z + box.getZExtent() > high.z) {
                return false;
            }
        }
        return true;
    }

    // The sky can give the scene an effectively infinite bound. Prioritize
    // receivers near opaque meshes, without excluding the normal background sweep.
    BoundingVolume relightBounds(Spatial root) {
        if (meshSurface && Vector3f.isValidVector(gpu.boundsMin()) && Vector3f.isValidVector(gpu.boundsMax())) {
            meshBounds.setMinMax(gpu.boundsMin(), gpu.boundsMax());
            return meshBounds;
        }
        return root.getWorldBound();
    }

    // SdfGiVoxels.aligned moves by eight cells. Allow four cells of snap
    // and one endpoint, so a scroll cannot expose a full-weight receiver.
    float traceRadius(SDFGISettings options) {
        if (!options.isSmoothDistanceTransition() || !options.isOpenBoundary()
                || !nearOnly || gpu == null || options.useSharedVoxelization()) {
            return 0f;
        }
        return (options.effectiveGpuGridSize() / 2 - 5) * grids[2].w;
    }

    void bindTraceCenter(Material compute) {
        traceCenter.set(probeCenter).subtractLocal(grids[2].x, grids[2].y, grids[2].z);
        compute.setVector3("TraceCenter", traceCenter);
    }

    // Choose the pitch before indexing meshes so frozen snapshots, rolling
    // GPU fields and the CPU far field agree on the coverage of each level.
    static float sceneCellSize(float spacing, boolean independent) {
        if (!independent) {
            return spacing * 0.5f;
        }
        return Math.max(spacing * 0.125f, Math.min(0.25f, spacing * 0.25f));
    }

    static float cpuCellSize(SDFGISettings options) {
        float pitch = options.effectiveMinCellSize();
        if (pitch == 0f) {
            boolean independent = options.isGpuDistanceField() && !options.useSharedVoxelization();
            pitch = sceneCellSize(options.getBaseProbeSpacing(), independent);
        }
        return pitch * (options.effectiveGpuGridSize() / 64f);
    }

    // Keep an enclosed room inside the same fine probes while backing out.
    // A 16-point grid has a fully weighted interior from eye-6 to eye+4.
    // Reserve half a step for bias and fade out the fit as the scene grows.
    // Limit the shift to one fine field so distant scenes still scroll.
    static void fitProbeCenter(Vector3f eye, Vector3f low, Vector3f high, float spacing, float cpuCell) {
        float extent = Math.max(high.x - low.x, Math.max(high.y - low.y, high.z - low.z));
        if (!(extent >= 0f && extent < 9f * spacing)) {
            return;
        }
        float weight = Math.min(1f, 9f - extent / spacing);
        float reach = Math.min(16f * spacing, 64f * cpuCell);
        for (int axis = 0; axis < 3; axis++) {
            float position = eye.get(axis);
            float nearest = Math.max(high.get(axis) - 3.5f * spacing,
                    Math.min(position, low.get(axis) + 5.5f * spacing));
            float shift = Math.max(-reach, Math.min(reach, nearest - position));
            eye.set(axis, position + shift * weight);
        }
    }

    /**
     * Bind resources for the current snapshot before recording the compute dispatch.
     * @param compute material declaring the SdfGiTrace parameters
     */
    public void bind(Material compute) {
        if (closed || instanceRevision < 0) {
            throw new IllegalStateException("Update the SDFGI scene before binding");
        }
        for (int level = 0; level < 3; level++) {
            compute.setTexture("SdfField" + level, active[level]);
            compute.setVector4("SdfGrid" + level, grids[level]);
        }
        // Only a complete GPU mesh snapshot bounds the light path. A streamed
        // proxy or a CPU-only field can have blockers outside the mesh bounds.
        if (compute.getMaterialDef().getMaterialParam("ShadowMin") != null) {
            compute.setVector3("ShadowMin", boundedShadows ? gpu.boundsMin() : Vector3f.ZERO);
            compute.setVector3("ShadowMax", boundedShadows ? gpu.boundsMax() : Vector3f.ZERO);
        }
        // The standalone trace material predates the configurable probe producer.
        if (compute.getMaterialDef().getMaterialParam("NearOnly") != null) {
            if (gpu != null && compute.getMaterialDef().getMaterialParam("GpuLevels") != null) {
                gpu.bindDistances(compute);
            }
            compute.setBoolean("NearOnly", nearOnly);
            compute.setBoolean("MeshSurface", meshSurface);
            if (compute.getMaterialDef().getMaterialParam("MixedSurface") != null) {
                compute.setBoolean("MixedSurface", mixed && meshSurface);
            }
            if (meshSurface) {
                gpu.bindSurface(compute);
                if (nearOnly && !mixed) {
                    return;
                }
            } else if (compute.getParam("SdfSurfaces") != null) {
                compute.clearParam("SdfSurfaces");
                compute.clearParam("SurfaceOrigin");
            }
        }
        compute.setTexture("SdfLocal", local.texture);
        compute.setTexture("SdfTable", table.texture);
        compute.setVector3("SdfTableOffset", table.offset);
        compute.setTexture("SdfDiffuse", cards.getTexture(SurfaceAttributeCache.Channel.DIFFUSE));
        compute.setTexture("SdfNormal", cards.getTexture(SurfaceAttributeCache.Channel.NORMAL));
        compute.setTexture("SdfEmission", cards.getTexture(SurfaceAttributeCache.Channel.EMISSION));
        compute.setTexture("SdfDepth", cards.getDepthTexture());
    }

    /** @return nearby baked roots, or resident meshes for GPU surface hits */
    public int getInstanceCount() {
        return meshSurface ? gpu.meshCount() : fields.getInstanceCount();
    }

    boolean wasReplaced() {
        return sourceChanged || fields.wasReplaced();
    }

    boolean hasNewSurfaceData() {
        return newSurfaceData;
    }

    void prepareFrozen(SdfGiVoxels voxels, Vector3f eye) {
        voxels.prepare(fields, eye, meshes, mixed ? cards : null, catalog);
    }

    boolean hasSurface() {
        return meshSurface || cards.getResidentCardCount() > 0;
    }

    boolean hasGpuDistance() {
        return gpu != null;
    }

    String sources() {
        String near = gpu == null ? "CPU/cards" : "GPU/cards";
        if (meshSurface) {
            near = mixed ? "GPU/cards + mesh" : "GPU/mesh";
        }
        return near
                + (gpu != null && gpu.sharedActive() ? " shared voxels" : "")
                + (nearOnly ? " near only" : " + CPU/cards far") + (fields.farPending() ? " (pending)" : "");
    }

    Vector4f[] grids() {
        return grids;
    }

    /** @return requested cards outside the currently resident set */
    public int getMissingCardCount() {
        return cards.getMissingCardCount();
    }

    /** @return distinct cards in the GPU atlas */
    public int getResidentCardCount() {
        return cards.getResidentCardCount();
    }

    /** @return skipped candidate references due to full bricks or records */
    public int getCandidateOverflowCount() {
        return table.overflow;
    }

    /** @return estimated bytes submitted or marked for upload by the last update */
    public long getUploadedBytes() {
        return bytes;
    }

    /** @return CPU samples composed plus GPU seed cells rasterized during the last update */
    public int getUpdatedVoxelCount() {
        return fields.getUpdatedVoxelCount() + (gpu == null ? 0 : gpu.rasterCells);
    }

    private void retire(Texture texture) {
        Image image = texture.getImage();
        // Imported Vulkan textures have no GL id for NativeObject disposal.
        if (owner != null && image.getId() < 0) {
            owner.deleteImage(image);
        }
    }

    /** Remove all consumers before closing on the render thread. Idempotent. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        nearby.clear();
        for (int level = 0; level < 3; level++) {
            retire(fields.getTexture(level));
        }
        for (SurfaceAttributeCache.Channel channel : SurfaceAttributeCache.Channel.values()) {
            retire(cards.getTexture(channel));
        }
        retire(cards.getDepthTexture());
        retire(table.texture);
        retire(local.texture);
        if (meshIndex != null) {
            meshIndex.close();
        }
        fields.close();
        cards.close();
        table.texture.getImage().dispose();
        local.texture.getImage().dispose();
        owner = null;
    }
}
