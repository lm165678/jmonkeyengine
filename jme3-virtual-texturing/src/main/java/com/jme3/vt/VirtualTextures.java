package com.jme3.vt;

import com.jme3.asset.AssetManager;
import com.jme3.asset.TextureKey;
import com.jme3.material.MatParam;
import com.jme3.material.Material;
import com.jme3.math.Vector4f;
import com.jme3.post.SceneProcessor;
import com.jme3.profile.AppProfiler;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.framegraph.FrameGraph;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Opt-in, single-viewport VT session. Use a detached scene for catalog discovery
 * or run it at load time. Attach and remove on the render thread between frames.
 * Missing packs, unsupported materials and insufficient capabilities retain their
 * ordinary textures. Park before saving or baking the original scene. Close to
 * release the pools. The constructor performs no global registration.
 * Feedback rotates over screen pixels (four phases on misses, eight on
 * hits). Filtering is full resolution. Prefetch before bounded captures
 * where small features must be available on the first frame.
 * <pre>{@code
 * // 第一步：加载场景，按材质中原来的资源键查找 DDS 页包。
 * VirtualTextures vt = new VirtualTextures(assetManager, 16, 8, true);
 * vt.discover(scene, new TextureCatalog(assets));
 * // 第二步：在帧边界开启，每种格式与色彩空间共享 16x16 个物理页，每帧最多上传 8 页。
 * viewPort.addProcessor(vt);
 * // 第三步：在后续帧边界关闭，恢复原来的材质、纹理和绑定方式。
 * viewPort.removeProcessor(vt);
 * }</pre>
 */
public final class VirtualTextures implements SceneProcessor, AutoCloseable {
    private static final Logger LOG = Logger.getLogger(VirtualTextures.class.getName());
    private static final List<String> DEFINITIONS = Arrays.asList("Common/MatDefs/Light/PBRLighting.j3md",
            "Common/MatDefs/Light/Lighting.j3md", "Common/MatDefs/Misc/Unshaded.j3md",
            "Common/MatDefs/Terrain/Terrain.j3md");
    private static final List<String> SLOTS = Arrays.asList("ColorMap", "BaseColorMap", "DiffuseMap",
            "NormalMap", "MetallicRoughnessMap", "RoughnessMap", "MetallicMap", "LightMap",
            "GiStaticLightmap", "EmissiveMap", "Tex1", "Tex2", "Tex3", "Alpha");
    private final AssetManager assets;
    private final PageCache cache;
    private final boolean compute;
    private final Map<String, PageCache.Asset> packs = new HashMap<>();
    private final Map<Material, Material> variants = new IdentityHashMap<>();
    private final Map<Geometry, Material> lightmaps = new IdentityHashMap<>();
    private final Map<Geometry, Material> originals = new IdentityHashMap<>();
    private RenderManager manager;
    private Feedback feedback;
    private boolean active;
    private boolean closed;
    private ViewPort owner;
    private boolean parked;
    private boolean capturing;
    private int fallbackFrames;

    public VirtualTextures(AssetManager assets, int poolSide, int uploadsPerFrame, boolean compute) {
        this.assets = assets;
        this.cache = new PageCache(poolSide, uploadsPerFrame);
        this.compute = compute;
    }

    /**
     * Give the viewport ordinary frames before the first material switch. This
     * warms visible fallback pipelines for later parking. Defaults to zero so
     * callers that avoid drawing full textures do not pay for this warmup.
     * Coarse pages stream concurrently. Call before attaching this session.
     * <pre>{@code
     * // 第一步：加载期间先绘制普通材质，预热可见物体的回退管线。
     * vt.warmFallback(8);
     * // 第二步：挂到正式视口，等待 vt.isActive() 后再开放切换。
     * viewPort.addProcessor(vt);
     * }</pre>
     */
    public void warmFallback(int frames) {
        checkMutable();
        if (frames < 0) {
            throw new IllegalArgumentException("Expected a non-negative warmup frame count");
        }
        fallbackFrames = frames;
    }

    /** Resolve enabled DDS packs once, sharing physical allocations across materials. */
    public void discover(Spatial scene, TextureCatalog catalog) {
        checkMutable();
        scene.depthFirstTraversal(spatial -> {
            if (!(spatial instanceof Geometry)) {
                return;
            }
            Geometry geometry = (Geometry) spatial;
            Material original = geometry.getMaterial();
            if (original == null || !DEFINITIONS.contains(original.getMaterialDef().getAssetName())) {
                return;
            }
            bindLightmap(geometry, catalog.lightmap(geometry));
            if (variants.containsKey(original)) {
                originals.put(geometry, original);
                return;
            }
            for (String slot : SLOTS) {
                if (slot.equals("NormalMap") && Boolean.TRUE.equals(original.getParamValue("PackedNormalParallax"))) {
                    continue;
                }
                MatParam parameter = original.getParam(slot);
                if (parameter == null || !(parameter.getValue() instanceof Texture2D)) {
                    continue;
                }
                Texture texture = (Texture) parameter.getValue();
                if (!(texture.getKey() instanceof TextureKey)) {
                    continue;
                }
                TextureKey key = (TextureKey) texture.getKey();
                Path path = catalog.resolve(key.getName(), true);
                if (path == null) {
                    continue;
                }
                ColorSpace space = texture.getImage().getColorSpace();
                String id = path + "/" + space;
                try {
                    PageCache.Asset asset = open(path, space, id);
                    bind(geometry, slot, asset, key.isFlipY());
                } catch (IOException | IllegalStateException e) {
                    LOG.log(Level.WARNING, "Keeping ordinary texture " + path, e);
                }
            }
        });
        for (Map.Entry<Geometry, Material> entry : lightmaps.entrySet()) {
            Material common = variants.get(originals.get(entry.getKey()));
            if (common != null) {
                for (String slot : SLOTS) {
                    if (common.getParam("Vt" + slot) != null && !slot.equals("GiStaticLightmap")) {
                        entry.getValue().setTexture(slot, common.getTextureParam(slot).getTextureValue());
                        entry.getValue().setVector4("Vt" + slot, common.getParamValue("Vt" + slot));
                    }
                }
                if (common.getParam("VtMaskedPages") != null) {
                    entry.getValue().setTexture("VtMaskedPages", common.getTextureParam("VtMaskedPages").getTextureValue());
                }
            }
        }
    }

    private PageCache.Asset open(Path path, ColorSpace space, String id) throws IOException {
        PageCache.Asset asset = packs.get(id);
        if (asset == null) {
            PagePack pack = PagePack.open(path);
            try {
                asset = cache.register(pack, space);
                packs.put(id, asset);
            } catch (RuntimeException e) {
                pack.close();
                throw e;
            }
        }
        return asset;
    }

    private void bindLightmap(Geometry geometry, Path path) {
        Material original = geometry.getMaterial();
        if (path == null || !Files.isRegularFile(PagePack.path(path))
                || original.getMaterialDef().getMaterialParam("GiStaticLightmap") == null) {
            return;
        }
        try {
            PageCache.Asset asset = open(path, ColorSpace.Linear, path + "/Linear");
            Material variant = variant(original);
            // Preserve the control's residency/mobility gate and original atlas inset.
            int levels = ((PagePack) asset.source).storedLevels;
            variant.setTexture("VtIndirectPages", asset.pool.texture);
            variant.setVector4("VtGiStaticLightmap", new Vector4f(asset.layout.width,
                    asset.layout.height, asset.base, 5 | (levels << 5)));
            lightmaps.put(geometry, variant);
            originals.put(geometry, original);
        } catch (IOException | IllegalStateException e) {
            LOG.log(Level.WARNING, "Keeping ordinary probe lightmap " + path, e);
        }
    }

    /**
     * Supply custom tiles for an existing material slot. Ownership transfers
     * on success. Use a shared material for geometries sharing the same mapping.
     * <pre>{@code
     * // 第一步：显式绑定页面来源，保持普通纹理可恢复。
     * vt.bind(ground, "ColorMap", source, ColorSpace.Linear);
     * // 第二步：在渲染线程的下一帧前添加处理器。
     * viewPort.addProcessor(vt);
     * }</pre>
     */
    public void bind(Geometry geometry, String slot, PageSource source, ColorSpace space) {
        checkMutable();
        Material original = geometry.getMaterial();
        if (!SLOTS.contains(slot) || !DEFINITIONS.contains(original.getMaterialDef().getAssetName())
                || original.getMaterialDef().getMaterialParam(slot) == null) {
            throw new IllegalArgumentException("Unsupported VT material slot " + slot);
        }
        bind(geometry, slot, cache.register(source, space), false);
    }

    private void checkMutable() {
        if (manager != null || owner != null || closed) {
            throw new IllegalStateException("Configure a new VT session before attaching it");
        }
    }

    /**
     * Share a single region directory across all matching terrain patches.
     * Use normalized terrain UVs and a unit texture scale for top-down pages.
     * <pre>{@code
     * // 第一步：用独立的地表场景绘制动态页，地形材质选 Terrain.j3md。
     * RuntimePages pages = RuntimePages.terrain(16384, surface, 4096f, 256f);
     * // 第二步：所有分块共用一份虚拟地址空间，随视口处理器一并释放。
     * vt.bindTerrain(terrain, "Tex1", pages, ColorSpace.Linear);
     * viewPort.addProcessor(vt);
     * }</pre>
     */
    public void bindTerrain(Spatial terrain, String slot, PageSource source, ColorSpace space) {
        checkMutable();
        List<Geometry> patches = new ArrayList<>();
        terrain.depthFirstTraversal(spatial -> {
            if (spatial instanceof Geometry) {
                Geometry patch = (Geometry) spatial;
                Material original = patch.getMaterial();
                if (original != null && DEFINITIONS.contains(original.getMaterialDef().getAssetName())
                        && SLOTS.contains(slot) && original.getMaterialDef().getMaterialParam(slot) != null) {
                    patches.add(patch);
                }
            }
        });
        if (patches.isEmpty()) {
            throw new IllegalArgumentException("No compatible terrain patches");
        }
        PageCache.Asset asset = cache.register(source, space);
        for (Geometry patch : patches) {
            bind(patch, slot, asset, false);
        }
    }

    /**
     * Optional camera-driven quadtree for an origin-centered, square XZ
     * terrain with +V along -Z. Set before attaching. The world extent
     * is the full side length. The budget includes ancestors and is at most
     * half a pool. Camera motion can refine and coarsen the working set
     * without renumbering virtual pages. Visible feedback remains active.
     * <pre>{@code
     * // 第一步：绑定具有完整 mip 链的正方形地表。
     * vt.bindTerrain(terrain, "Tex1", pages, ColorSpace.Linear);
     * // 第二步：以相机为中心，给 128 世界单位宽的地表分配至多 61 个优先页。
     * vt.trackTerrain(pages, 128f, 61);
     * vt.attach(viewPort);
     * // 第三步：退出视口时释放页表和跟踪状态。
     * vt.close();
     * }</pre>
     */
    public void trackTerrain(PageSource source, float extent, int pageBudget) {
        checkMutable();
        cache.trackTerrain(source, extent, pageBudget);
    }

    private void bind(Geometry geometry, String slot, PageCache.Asset asset, boolean flip) {
        Material original = geometry.getMaterial();
        Material variant = variants.computeIfAbsent(original, this::variant);
        int flags = (flip ? 16 : 0) | (asset.layout.tailMips << 10);
        MatParam parameter = original.getParam(slot);
        if (parameter != null) {
            Texture texture = (Texture) parameter.getValue();
            flags |= wrap(texture.getWrap(Texture.WrapAxis.S)) | wrap(texture.getWrap(Texture.WrapAxis.T)) << 2;
            if (texture.getMinFilter() == Texture.MinFilter.Trilinear) {
                flags |= 512;
            }
        }
        boolean color = slot.equals("ColorMap") || slot.equals("BaseColorMap") || slot.equals("DiffuseMap");
        boolean mask = color && parameter != null && (original.getParam("AlphaDiscardThreshold") != null
                || original.isTransparent() || geometry.getQueueBucket() == RenderQueue.Bucket.Transparent);
        String target = mask ? "VtMaskedPages" : slot.equals("GiStaticLightmap") ? "VtIndirectPages" : slot;
        variant.setTexture(target, asset.pool.texture);
        variant.setVector4("Vt" + slot, new Vector4f(asset.layout.width, asset.layout.height, asset.base, flags));
        originals.put(geometry, original);
    }

    private static int wrap(Texture.WrapMode mode) {
        if (mode == Texture.WrapMode.Repeat) {
            return 0;
        }
        return mode == Texture.WrapMode.MirroredRepeat ? 2 : 1;
    }

    private Material variant(Material original) {
        Material result = new BoundMaterial(assets, "VirtualTexture/" + original.getMaterialDef().getAssetName());
        for (MatParam p : original.getParams()) {
            result.setParam(p.getName(), p.getVarType(), p.getValue());
        }
        result.setName(original.getName());
        result.setTransparent(original.isTransparent());
        result.setReceivesShadows(original.isReceivesShadows());
        result.getAdditionalRenderState().set(original.getAdditionalRenderState());
        return result;
    }

    /**
     * Attach at a frame boundary. Only VT materials and their GPU Scene
     * proxies use conventional samplers. Ordinary materials keep the manager's
     * binding policy throughout. Calling close before the first frame is safe.
     * <pre>{@code
     * // 第一步：普通材质可选 Bindless，VT 只管理自己的纹理绑定。
     * renderManager.setGpuSceneBindlessEnabled(true);
     * // 第二步：完成 discover 后挂载，等待初始化。
     * vt.attach(viewPort);
     * // 第三步：在后续帧边界暂停、恢复，退出场景前彻底关闭。
     * vt.park();
     * vt.resume();
     * vt.close();
     * }</pre>
     */
    public void attach(ViewPort viewport) {
        checkMutable();
        owner = java.util.Objects.requireNonNull(viewport);
        owner.addProcessor(this);
    }

    // GPU Scene clones the source material before applying its binding
    // policy. Keep mutable page atlases out of bindless texture snapshots
    // without replacing the viewport's pipelines or touching other draws.
    private static final class BoundMaterial extends Material {
        BoundMaterial(AssetManager assets, String definition) {
            super(assets, definition);
        }

        @Override
        public void setBindlessTextures(boolean enabled) {
            super.setBindlessTextures(false);
        }
    }

    @Override
    public void initialize(RenderManager rm, ViewPort viewport) {
        if (closed || manager != null || (owner != null && owner != viewport)) {
            throw new IllegalStateException("Expected a new session on its own viewport");
        }
        manager = rm;
        owner = viewport;
        if (cache.pages == 0 || !cache.supported(rm.getRenderer().getCaps())
                || !rm.getRenderer().getCaps().contains(Caps.ShaderStorageBufferObject)
                || !rm.getRenderer().getCaps().contains(Caps.GLSL430)
                || cache.needsCompute() && !rm.getRenderer().getCaps().contains(Caps.ComputeShader)) {
            return;
        }
        List<Material> materials = new ArrayList<>(variants.values());
        materials.addAll(lightmaps.values());
        for (Material variant : materials) {
            groupLayers(variant);
        }
        cache.start();
        feedback = new Feedback(rm.getRenderer(), assets, cache.pages, compute);
        for (Material variant : materials) {
            variant.setTexture("VtTable", cache.table.texture);
            variant.setShaderStorageBufferObject("VtFeedback", feedback.flags);
        }
    }

    // The primary UV group shares one address calculation and one request.
    // UV2, independently scaled terrain layers and baked atlases stay separate.
    private void groupLayers(Material variant) {
        List<PageCache.Asset> layers = new ArrayList<>(3);
        Vector4f first = null;
        for (String name : List.of("BaseColorMap", "DiffuseMap", "NormalMap",
                "MetallicRoughnessMap", "RoughnessMap", "MetallicMap")) {
            Vector4f descriptor = variant.getParamValue("Vt" + name);
            if (descriptor == null) {
                continue;
            }
            if (first == null) {
                first = descriptor;
            }
            if (descriptor.x == first.x && descriptor.y == first.y && descriptor.w == first.w) {
                PageCache.Asset layer = cache.at((int) descriptor.z);
                if (!layers.contains(layer)) {
                    layers.add(layer);
                    if (layers.size() == 3) {
                        break;
                    }
                }
            }
        }
        if (layers.size() >= 2) {
            int base = cache.stack(layers);
            if (base >= 0) {
                variant.setVector4("VtStack", new Vector4f(base, layers.get(0).base,
                        layers.get(1).base, layers.size() == 3 ? layers.get(2).base : -1));
            }
        }
    }

    @Override
    public void preFrame(float tpf) {
        if (feedback == null || parked || capturing) {
            return;
        }
        cache.update(manager, assets, feedback, owner.getCamera().getLocation());
        if (fallbackFrames > 0) {
            fallbackFrames--;
            return;
        }
        if (active != cache.ready()) {
            switchMaterials(cache.ready());
        }
    }

    @Override
    public void appendPostFramePasses(FrameGraph graph, ViewPort viewport) {
        if (active && !capturing) {
            feedback.append(graph, manager);
        }
    }

    @Override
    public void postFrame(FrameBuffer output) {
        if (active && !capturing) {
            feedback.capture(manager);
        }
    }

    private Material replacement(Geometry geometry) {
        return lightmaps.getOrDefault(geometry, variants.get(originals.get(geometry)));
    }

    // A masked or unsupported sampler keeps the ordinary texture in its
    // original slot. Such dependencies must be fully loaded before rendering.
    boolean replaces(Geometry geometry, String slot) {
        Material material = replacement(geometry);
        return material != null && material.getParam("Vt" + slot) != null
                && material.getParamValue(slot) != geometry.getMaterial().getParamValue(slot);
    }

    private void switchMaterials(boolean enabled) {
        if (active == enabled) {
            return;
        }
        for (Map.Entry<Geometry, Material> entry : originals.entrySet()) {
            Geometry geometry = entry.getKey();
            Material original = entry.getValue();
            Material variant = replacement(geometry);
            if (geometry.getMaterial() == (enabled ? original : variant)) {
                geometry.setMaterial(enabled ? variant : original);
            }
        }
        active = enabled;
    }

    /**
     * Restore ordinary rendering for baking or a temporary switch. Call on the
     * render thread between frames, after the session has initialized. The
     * processor is detached, so no feedback, uploads or passes run while
     * parked. Existing pages, sources and GPU allocations remain owned until
     * resume or close. Finish any pending IO normally. Reload the session
     * instead of resuming after editing material parameters or replacing assets.
     * <pre>{@code
     * // 第一步：加载期间挂载 VT，让目标视口实际绘制并预热材质。
     * viewPort.addProcessor(vt);
     * // 第二步：待 vt.isActive() 且画面稳定，在后续帧恢复普通纹理。
     * vt.park();
     * // 第三步：完成保存或六面烘焙后，在同一渲染线程重新启用。
     * vt.resume();
     * // 第四步：退出场景前彻底释放，包括暂停期间保留的资源。
     * vt.close();
     * }</pre>
     */
    public void park() {
        if (manager == null || closed || parked || capturing) {
            throw new IllegalStateException("Expected a live initialized VT session outside capture");
        }
        switchMaterials(false);
        parked = true;
        owner.removeProcessor(this);
    }

    /** Reattach the same warmed session on its original viewport. */
    public void resume() {
        if (!parked || closed) {
            throw new IllegalStateException("Expected a parked VT session");
        }
        owner.addProcessor(this);
        parked = false;
        switchMaterials(fallbackFrames == 0 && feedback != null && cache.ready());
    }

    /**
     * Queue a normalized texture-space rectangle for all compatible layers of
     * one material, from the requested mip through their authored coarser levels.
     * Pinning is all-or-nothing against each pool budget. For ordinary baking
     * prefer {@link #park()}. Use this for bounded captures on very large scenes.
     * <pre>{@code
     * // 第一步：在已初始化的视口上预取本区域，各层共用归一化 UV 范围。
     * VirtualTextures.Region region = vt.prefetch(ground, 1, .2f, .2f, .3f, .3f);
     * // 第二步：后续帧轮询，禁止在渲染线程等待或循环阻塞。
     * if (region.isReady()) {
     *     try (VirtualTextures.Region lock = region) {
     *         // 第三步：锁定页表，在同一次回调内按顺序捕获六面。
     *         lock.capture(this::captureSixFaces);
     *     }
     * }
     * // 取消任务时同样调用 region.close()。
     * }</pre>
     */
    public Region prefetch(Geometry geometry, int mip, float u0, float v0, float u1, float v1) {
        if (feedback == null || closed || parked || capturing) {
            throw new IllegalStateException("Prefetch requires an initialized viewport");
        }
        if (mip < 0 || !(u0 >= 0 && v0 >= 0 && u1 <= 1 && v1 <= 1 && u0 < u1 && v0 < v1)) {
            throw new IllegalArgumentException("Invalid VT region or mip");
        }
        Material variant = replacement(geometry);
        if (variant == null) {
            throw new IllegalArgumentException("Geometry is not registered for VT");
        }
        Set<Integer> pages = new LinkedHashSet<>();
        for (String slot : SLOTS) {
            Vector4f desc = variant.getParamValue("Vt" + slot);
            if (desc == null) {
                continue;
            }
            PageCache.Asset asset = cache.at((int) desc.z);
            PageLayout layout = asset.layout;
            int levels = asset.source instanceof PagePack ? ((PagePack) asset.source).storedLevels : layout.levels;
            boolean flip = ((int) desc.w & 16) != 0;
            for (int level = levels - 1; level >= Math.min(mip, levels - 1); level--) {
                int nx = layout.columns(level);
                int ny = layout.rows(level);
                int x1 = (int) Math.ceil(u1 * nx);
                int y1 = (int) Math.ceil((flip ? 1f - v0 : v1) * ny);
                for (int y = (int) ((flip ? 1f - v1 : v0) * ny); y < y1; y++) {
                    for (int x = (int) (u0 * nx); x < x1; x++) {
                        pages.add(asset.base + layout.index(level, x, y));
                        if (pages.size() > cache.capacity()) {
                            throw new IllegalStateException("VT region exceeds physical capacity");
                        }
                    }
                }
            }
        }
        cache.pin(pages);
        return new Region(pages);
    }

    /** Render-thread handle for an asynchronous prefetch. Always close or cancel. */
    public final class Region implements AutoCloseable {
        private final Set<Integer> pages;
        private boolean released;

        private Region(Set<Integer> pages) {
            this.pages = pages;
        }

        public boolean isReady() {
            return !released && !closed && !parked && cache.loaded(pages) && active;
        }

        /** Prevent residency changes while a synchronous capture is using these pages. */
        public void capture(Runnable operation) {
            if (!isReady() || capturing) {
                throw new IllegalStateException("VT pages unavailable for capture");
            }
            capturing = true;
            try {
                operation.run();
            } finally {
                capturing = false;
            }
        }

        @Override
        public void close() {
            if (!released && !closed) {
                cache.unpin(pages);
            }
            released = true;
        }
    }

    /** Invalidate intersecting live tiles and gutters on the render thread. */
    public void invalidate(RuntimePages pages, float u0, float v0, float u1, float v1) {
        if (capturing) {
            throw new IllegalStateException("Finish the VT capture before invalidating pages");
        }
        if (!(u0 >= 0 && v0 >= 0 && u1 <= 1 && v1 <= 1 && u0 < u1 && v0 < v1)) {
            throw new IllegalArgumentException("Invalid VT region");
        }
        if (feedback != null) {
            cache.invalidate(pages, u0, v0, u1, v1);
        }
    }

    /**
     * Drop fine residency without reloading shaders, assets or coarse pages.
     * Call between frames on the render thread, e.g. after a loading screen.
     * This does not evict the operating system file cache.
     */
    public void clearFinePages() {
        if (capturing) {
            throw new IllegalStateException("Finish the VT capture before clearing pages");
        }
        if (feedback != null) {
            cache.clearFinePages();
        }
    }

    /** True after publication of all required coarse pages. */
    public boolean isActive() {
        return active;
    }

    /** Total physical slot writes, including replacements, for telemetry. */
    public long uploadedPages() {
        return cache.uploaded;
    }

    /**
     * Number of pages rejected by the source or checksum. Query on the
     * render thread after streaming. Rebuild stale source files and rediscover
     * them in a new session before retrying.
     * <pre>{@code
     * // 第一步：在渲染线程检查读盘错误和已注册的烘焙接收者。
     * int failed = vt.failedPages();
     * int receivers = vt.streamedLightmaps();
     * // 第二步：结合驻留数和总上传量诊断缺页。
     * System.out.println(vt.statistics());
     * }</pre>
     */
    public int failedPages() {
        return cache.failedPages();
    }

    /** Number of registered probe lightmap receivers. See {@link #failedPages()}. */
    public int streamedLightmaps() {
        return lightmaps.size();
    }

    public String statistics() {
        return "active=" + active + " materials=" + variants.size() + " lightmaps=" + lightmaps.size()
                + " " + cache.stats();
    }

    @Override
    public boolean isInitialized() {
        return manager != null;
    }

    @Override
    public void reshape(ViewPort viewport, int width, int height) {
    }

    @Override
    public void postQueue(RenderQueue queue) {
    }

    @Override
    public void setProfiler(AppProfiler profiler) {
    }

    @Override
    public void cleanup() {
        if (!parked) {
            release();
        }
    }

    @Override
    public void close() {
        if (!closed && !parked && owner != null && owner.getProcessors().contains(this)) {
            owner.removeProcessor(this);
        } else {
            release();
        }
    }

    private void release() {
        if (closed) {
            return;
        }
        closed = true;
        switchMaterials(false);
        if (feedback != null) {
            feedback.close();
        }
        cache.close(manager == null ? null : manager.getRenderer());
        variants.clear();
        lightmaps.clear();
        originals.clear();
        packs.clear();
        active = false;
        feedback = null;
        manager = null;
        owner = null;
    }
}
