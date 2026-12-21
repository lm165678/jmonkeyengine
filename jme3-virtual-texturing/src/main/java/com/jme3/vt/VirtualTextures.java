package com.jme3.vt;

import com.jme3.asset.AssetManager;
import com.jme3.asset.TextureKey;
import com.jme3.material.MatParam;
import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.math.Vector4f;
import com.jme3.post.SceneProcessor;
import com.jme3.profile.AppProfiler;
import com.jme3.profile.SpStep;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.DepthPrePassMode;
import com.jme3.renderer.framegraph.FrameGraph;
import com.jme3.renderer.gpuscene.GpuScenePipeline;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.scene.instancing.InstancedGeometry;
import com.jme3.scene.instancing.InstancedNode;
import com.jme3.shader.VarType;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureArray;
import com.jme3.texture.image.ColorSpace;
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
 * InstancedNode sources switch together without rebuilding the generated
 * geometry. Discover the entire node. A partial batch or incompatible
 * per-source lightmap variants keep the ordinary material.
 * <pre>{@code
 * // 第一步：在场景线程用共享材质完成实例分组。
 * plants.instance();
 * // 第二步：按整个节点发现页包，挂到绘制该节点的视口。
 * vt.discover(plants, new TextureCatalog(assetRoot));
 * vt.attach(viewPort);
 * // 第三步：编辑或保存前调用 vt.park()，恢复预览用 vt.resume()。
 * // 场景结构改变时关闭旧会话，再为新结构重新发现页包。
 * }</pre>
 * Feedback rotates over screen pixels (four phases on misses, eight on
 * hits). Filtering is full resolution. Prefetch before bounded captures
 * where small features must be available on the first frame.
 * Transparent and Translucent buckets use forward feedback. For supported
 * color maps, alpha remains tied to the ordinary texture. Translucent draws
 * after the feedback snapshot can report on the next capture.
 * <pre>{@code
 * // 第一步：加载场景，按材质中原来的资源键查找 DDS 页包。
 * VirtualTextures vt = new VirtualTextures(assetManager, 16, 8, true);
 * vt.discover(scene, new TextureCatalog(assets));
 * // 第二步：在帧边界开启，每种格式与色彩空间共享 16x16 个物理页，每帧最多上传 8 页。
 * viewPort.addProcessor(vt);
 * // 第三步：在后续帧边界关闭，恢复原来的材质、纹理和绑定方式。
 * viewPort.removeProcessor(vt);
 * }</pre>
 * RayFlux automatically uses the streamed color mip for supported page packs
 * on the render thread. There is no extra scene capture or full texture upload.
 * The VT_ENABLED voxel variant resolves shared coarse RGB values when present.
 * Missing CPU colors use the material multiplier. Parking or removing VT
 * restores ordinary texture sampling on the next mesh snapshot.
 * For render-thread timings in a SimpleApplication, attach the detailed
 * profiler once. Expand PreFrame / VirtualTextures for page streaming and
 * VT / Compact or Readback for feedback. Discovery steps appear under
 * VirtualTextureAppState while a scene is changing. Background disk reads
 * and decoder thread time are not included. GPU times require timer queries.
 * The VT group above the timing tree shows viewport atlas occupancy, allocated
 * payload, per-pool occupancy for multiple formats, cumulative evictions and
 * half-second samples of misses per cache request and page payload in MiB/s.
 * Requests include prefetch. Uploads include GPU page copies but exclude the
 * page table and atlas migration. Disabled profilers take no timing samples.
 * <pre>{@code
 * // 第一步：在 simpleInitApp 中挂载一次详细分析器，VT 仍按原方式启用。
 * stateManager.attach(new com.jme3.app.DetailedProfilerState());
 * // 第二步：在面板的 PreFrame 下展开 VirtualTextures，观察移动时的上传和页表更新。
 * // 第三步：按 F6 关闭或恢复计时，页面流送继续运行。
 * }</pre>
 */
public final class VirtualTextures implements SceneProcessor, FrameGraph.SceneInputs,
        DepthPrePassMode.Provider, AutoCloseable {
    /**
     * Recommends full masked depth only while the material replacements are live.
     * See {@link ViewPort#setDepthPrePassMode} for overrides and restoration.
     */
    @Override
    public DepthPrePassMode preferredDepthPrePass() {
        return active && !parked && !capturing && !closed ? DepthPrePassMode.OpaqueAndMasked : null;
    }

    private static final Logger LOG = Logger.getLogger(VirtualTextures.class.getName());
    private static final List<String> SLOTS = Arrays.asList("ColorMap", "BaseColorMap", "DiffuseMap",
            "NormalMap", "MetallicRoughnessMap", "RoughnessMap", "MetallicMap", "LightMap",
            "GiStaticLightmap", "EmissiveMap", "Tex1", "Tex2", "Tex3", "Alpha");
    private final Map<String, String> descriptors = new java.util.LinkedHashMap<>();
    private final Set<MaterialDef> indexedDefinitions = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<String, String> separateAtlases = new HashMap<>();
    private final AssetManager assets;
    private final PageCache cache;
    private final boolean compute;
    private final Map<String, PageCache.Asset> packs = new HashMap<>();
    private final Map<Material, Material> variants = new IdentityHashMap<>();
    private final Map<Geometry, Material> lightmaps = new IdentityHashMap<>();
    private final Map<Geometry, Material> originals = new IdentityHashMap<>();
    private RenderManager manager;
    private AppProfiler profiler;
    private Feedback feedback;
    private boolean active;
    private boolean closed;
    private ViewPort owner;
    private boolean parked;
    private boolean capturing;
    private boolean pageOverlayEnabled;
    private PageOverlay overlay;
    private int fallbackFrames;
    private boolean planned;
    private boolean bindless;
    private final VtPoolSettings poolSettings;
    private String metricGroup;
    private final Map<PageSource, Integer> adaptiveLimits = new IdentityHashMap<>();
    private boolean sparseHits;
    private float lodBias;
    private PageDiscovery discovery;
    private List<Spatial> discoveryRoots;

    /**
     * Set before attachment. Positive values request coarser levels, negative
     * values finer ones. Full-resolution derivatives need no compensation.
     * <pre>{@code
     * // 第一步：在挂接前设置偏移，默认 0。
     * vt.setLodBias(-0.5f);
     * // 第二步：完成绑定后挂接，采样和反馈共用同一偏移。
     * vt.attach(viewPort);
     * }</pre>
     */
    public void setLodBias(float bias) {
        checkMutable();
        lodBias = checkLodBias(bias);
    }

    static float checkLodBias(float bias) {
        if (!Float.isFinite(bias) || Math.abs(bias) > 8f) {
            throw new IllegalArgumentException("VT lodBias must be between -8 and 8");
        }
        return bias;
    }

    /**
     * Before attaching, opt into one resident-page report per 32 pixel phases
     * instead of eight. Misses still report every four phases and shading stays
     * full resolution. Thin silhouettes may be evicted sooner under pressure.
     * Recreate the session with the default false to restore denser reporting.
     * <pre>{@code
     * // 第一步：加载时选择稀疏命中反馈，适用于反馈写入较贵的场景。
     * var vt = new VirtualTextures(assetManager, 32, 16, true);
     * vt.useSparseHits(true);
     * vt.discover(scene, catalog);
     * // 第二步：渲染线程挂接，观察转向时的缺页次数和帧时间。
     * vt.attach(viewPort);
     * // 第三步：退出时关闭，恢复普通材质。
     * vt.close();
     * }</pre>
     */
    public void useSparseHits(boolean enabled) {
        checkMutable();
        sparseHits = enabled;
    }

    /**
     * Opt into resident samplers or Vulkan descriptor indexing before discovery.
     * The default is conventional binding. Unsupported devices retain texture
     * units. GPU Scene must also request bindless on its own proxies.
     * <pre>{@code
     * // 第一步：在发现纹理前设置当前会话的绑定策略。
     * vt.useBindless(true);
     * vt.discover(root, catalog);
     * // 第二步：在渲染线程挂接并使用，不改变其他视口的偏好。
     * vt.attach(viewPort);
     * // 第三步：退出后会撤销驻留并释放物理页池。
     * vt.close();
     * }</pre>
     */
    public void useBindless(boolean enabled) {
        checkMutable();
        if (!originals.isEmpty()) {
            throw new IllegalStateException("Select VT binding before discovery");
        }
        bindless = enabled;
    }

    public VirtualTextures(AssetManager assets, int poolSide, int uploadsPerFrame, boolean compute) {
        this(assets, new VtPoolSettings(poolSide, 256, uploadsPerFrame, false, 64, Map.of()), compute);
    }

    /**
     * Create an independent session using a snapshot of the physical pool limits.
     * Configure on the construction thread, then attach and close on the render thread.
     * See {@link #forProject} for the project-based workflow.
     */
    public VirtualTextures(AssetManager assets, VtPoolSettings pools, boolean compute) {
        this.assets = assets;
        this.poolSettings = java.util.Objects.requireNonNull(pools);
        this.cache = new PageCache(pools);
        this.compute = compute;
        for (String slot : SLOTS) {
            descriptors.put(slot, "Vt" + slot);
        }
    }

    /**
     * Create a session with the same settings as the project loader. Explicit
     * previews choose their own activation policy, independent of the enabled flag.
     * Missing values use {@link VtPoolSettings} defaults, compute on, sparse hits off
     * and zero bias. Close and recreate after changes.
     * <pre>{@code
     * // 第一步：在工作线程读取项目的 VT 设置。
     * var settings = ProjectPagePacks.settings(assetRoot);
     * // 第二步：创建独立预览，绑定资源，在渲染线程挂接视口。
     * VirtualTextures preview = VirtualTextures.forProject(assetManager, settings);
     * preview.discover(root, catalog);
     * preview.attach(viewPort);
     * // 第三步：在渲染线程关闭预览，恢复原材质。
     * preview.close();
     * }</pre>
     */
    public static VirtualTextures forProject(AssetManager assets, java.util.Properties settings) {
        float bias = ProjectPagePacks.lodBias(settings);
        VirtualTextures session = new VirtualTextures(assets, VtPoolSettings.from(settings),
                Boolean.parseBoolean(settings.getProperty("compute", "true").strip()));
        session.useSparseHits(Boolean.parseBoolean(settings.getProperty("sparseHits", "false").strip()));
        session.setLodBias(bias);
        return session;
    }

    /**
     * Registers an independent color or data sampler before discovery on the
     * session construction thread. The defaults are the standard material slots.
     * With no matching Texture2D and Vector4 declarations the ordinary sampler
     * is retained. The shader must implement the sampling branch explicitly.
     * Use a separate atlas when another pass needs the original texture.
     * <pre>{@code
     * // 第一步：加载声明了 SurfaceTex、PageInfo 和 VT 公共参数的材质。
     * Material material = new Material(assetManager, "MatDefs/VirtualTexture/Custom.j3md");
     * material.setTexture("SurfaceTex", assetManager.loadTexture("road.dds"));
     * geometry.setMaterial(material);
     * // 第二步：创建会话并声明纹理与页描述参数的映射。
     * VirtualTextures vt = new VirtualTextures(assetManager, 16, 8, true);
     * vt.registerSlot("SurfaceTex", "PageInfo");
     * vt.discover(geometry, new TextureCatalog(assetsDirectory));
     * // 第三步：在渲染线程的帧边界启用，退出时还原普通材质。
     * vt.attach(viewPort);
     * // ... render frames ...
     * vt.close();
     * }</pre>
     */
    public void registerSlot(String slot, String descriptor) {
        registerSlot(slot, descriptor, null);
    }

    /**
     * As above, optionally binding the atlas to a separate Texture2D so
     * coverage, depth and shadow shaders can keep the original sampler.
     * <pre>{@code
     * // 第一步：在自定义材质中声明 LeafTex、PageInfo 和 LeafPages。
     * vt.registerSlot("LeafTex", "PageInfo", "LeafPages");
     * // 第二步：颜色着色器从 LeafPages 采样，裁剪继续读取 LeafTex。
     * vt.discover(scene, catalog);
     * // 第三步：在渲染线程启用，之后可用 park 恢复原材质。
     * vt.attach(viewPort);
     * }</pre>
     */
    public void registerSlot(String slot, String descriptor, String atlas) {
        checkMutable();
        if (cache.pages != 0 || planned) {
            throw new IllegalStateException("Register VT slots before binding pages");
        }
        checkName(slot);
        checkName(descriptor);
        if (atlas != null) {
            checkName(atlas);
        }
        if (slot.equals(descriptor) || slot.equals(atlas) || descriptor.equals(atlas)) {
            throw new IllegalArgumentException("Expected distinct VT parameter names");
        }
        descriptors.put(slot, descriptor);
        if (atlas != null) {
            separateAtlases.put(slot, atlas);
        }
    }

    private void checkName(String name) {
        if (name == null || !name.matches("[A-Za-z_][A-Za-z_0-9]*")
                || descriptors.containsKey(name) || descriptors.containsValue(name)
                || separateAtlases.containsValue(name) || VtParams.reserved(name)) {
            throw new IllegalArgumentException("Invalid or conflicting VT parameter: " + name);
        }
    }

    /** Share an optional physical pool limit before discovery. See {@link AtlasBudget}. */
    public void shareBudget(AtlasBudget memory) {
        checkMutable();
        if (cache.pages != 0) {
            throw new IllegalStateException("Set budget before binding pages");
        }
        cache.sharedBudget = java.util.Objects.requireNonNull(memory);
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

    // A material can opt in additional slots by declaring a matching Vector4.
    private void indexSlots(MaterialDef definition) {
        if (!indexedDefinitions.add(definition)) {
            return;
        }
        for (MatParam param : definition.getMaterialParams()) {
            if (param.getVarType() == VarType.Texture2D) {
                String descriptor = "Vt" + param.getName();
                if (declares(definition, descriptor, VarType.Vector4) && !VtParams.reserved(descriptor)
                        && !descriptors.containsValue(descriptor)) {
                    descriptors.putIfAbsent(param.getName(), descriptor);
                }
            }
        }
    }

    private void discoverLayers(Geometry geometry, PageDiscovery batch, MatParam param) {
        TextureArray.Sources sources = (TextureArray.Sources) param.getValue();
        String prefix = sources.layerPrefix(param.getName());
        String atlas = "Vt" + param.getName();
        Material original = geometry.getMaterial();
        if (prefix == null || !declares(original.getMaterialDef(), atlas, VarType.Texture2D)) {
            return;
        }
        Texture array = (Texture) param.getValue();
        List<Texture> layers = sources.getLayers();
        for (MatParam layer : original.getParams()) {
            String name = layer.getName();
            if (!name.startsWith(prefix) || !(layer.getValue() instanceof Integer)
                    || !declares(original.getMaterialDef(), "Vt" + name, VarType.Vector4)) {
                continue;
            }
            int index = (Integer) layer.getValue();
            if (index < 0 || index >= layers.size() || !(layers.get(index).getKey() instanceof TextureKey)) {
                continue;
            }
            TextureKey key = (TextureKey) layers.get(index).getKey();
            ColorSpace space = array.getImage().getColorSpace();
            PageDiscovery.Entry entry = batch.lookup(key.getName(), space, false);
            if (entry == null) {
                continue;
            }
            try {
                PageCache.Asset asset = open(entry);
                Material variant = variants.computeIfAbsent(original, this::variant);
                // One atlas per array. Incompatible or unpacked slices stay resident.
                if (variant.getParam(atlas) != null && variant.getParamValue(atlas) != asset.pool.texture) {
                    continue;
                }
                variant.setTexture(atlas, asset.pool.texture);
                variant.setVector4("Vt" + name, descriptor(asset, array, key.isFlipY()));
                originals.put(geometry, original);
            } catch (IllegalStateException error) {
                LOG.log(Level.WARNING, "Keeping ordinary array layer " + entry.path, error);
            }
        }
    }

    private boolean supports(Material material, String slot) {
        if (material == null || !descriptors.containsKey(slot)) {
            return false;
        }
        MaterialDef definition = material.getMaterialDef();
        if ("GiStaticLightmap".equals(slot) && !declares(definition, VtParams.INDIRECT_PAGES, VarType.Texture2D)) {
            return false;
        }
        if (("BaseColorMap".equals(slot) || "DiffuseMap".equals(slot) || "ColorMap".equals(slot))
                && !declares(definition, VtParams.MASKED_PAGES, VarType.Texture2D)) {
            return false;
        }
        return declares(definition, slot, VarType.Texture2D)
                && declares(definition, descriptors.get(slot), VarType.Vector4)
                && (!separateAtlases.containsKey(slot) || declares(definition, separateAtlases.get(slot), VarType.Texture2D))
                && declares(definition, VtParams.TABLE, VarType.Texture2D)
                && declares(definition, VtParams.FEEDBACK, VarType.ShaderStorageBufferObject)
                && declares(definition, VtParams.STACK, VarType.Vector4)
                && declares(definition, VtParams.SPARSE_HITS, VarType.Boolean)
                && declares(definition, VtParams.DIRECT, VarType.Boolean);
    }

    private static boolean declares(MaterialDef definition, String name, VarType type) {
        MatParam parameter = definition.getMaterialParam(name);
        return parameter != null && parameter.getVarType() == type;
    }

    /**
     * Resolve enabled DDS packs in parallel and wait for the results, sharing
     * physical allocations across materials. Use {@link #beginDiscovery}
     * to avoid blocking a live viewport while reading files.
     * Each supported slot declares a matching Vt descriptor in the original J3MD.
     * Its fragment shader selects virtual sampling only while the session is active.
     * See Common/MatDefs/Light/PBRLighting.j3md and Common/ShaderLib/VirtualTexture.glsllib.
     * The original material is restored by park or close on the render thread.
     */
    public void discover(Spatial scene, TextureCatalog catalog) {
        startDiscovery(List.of(scene), catalog, false);
        finishDiscovery(true);
    }

    /**
     * Snapshot keys between frames and open verified packs in the background.
     * Keep drawing the ordinary scene until {@link #finishDiscovery()} succeeds.
     * Use a new session, keep the same asset root and scene until completion,
     * and close the session to abandon pending work. Missing or newly added
     * inputs stay ordinary. Use synchronous discover for an offline loader.
     * <pre>{@code
     * // 第一步：在渲染线程发起准备，保留普通材质继续绘制。
     * boolean pending = true;
     * vt.beginDiscovery(scene, catalog);
     * // 第二步：在后续 simpleUpdate 中轮询，完成后只挂载一次。
     * if (pending && vt.finishDiscovery()) {
     *     pending = false;
     *     vt.attach(viewPort);
     * }
     * // 第三步：切换场景或取消时，在帧间释放会话。
     * vt.close();
     * }</pre>
     */
    public void beginDiscovery(Spatial scene, TextureCatalog catalog) {
        startDiscovery(List.of(scene), catalog, true);
    }

    void startDiscovery(List<Spatial> scenes, TextureCatalog catalog, boolean background) {
        checkMutable();
        PageDiscovery batch = new PageDiscovery(catalog);
        try {
            discoveryRoots = List.copyOf(scenes);
            for (Spatial scene : discoveryRoots) {
                scan(scene, batch);
            }
            batch.start(background);
            discovery = batch;
        } catch (RuntimeException | Error failure) {
            batch.close();
            discoveryRoots = null;
            throw failure;
        }
    }

    /**
     * Poll on the owning thread before attachment. Returns false without
     * waiting while pack IO is outstanding. See {@link #beginDiscovery}.
     */
    public boolean finishDiscovery() {
        return finishDiscovery(false);
    }

    boolean finishDiscovery(boolean wait) {
        PageDiscovery batch = discovery;
        if (batch == null) {
            throw new IllegalStateException("Start discovery before polling");
        }
        if (!wait && !batch.isDone()) {
            return false;
        }
        try (batch) {
            batch.await();
            for (Spatial scene : discoveryRoots) {
                scan(scene, batch);
            }
            for (Map.Entry<Geometry, Material> entry : lightmaps.entrySet()) {
                Material common = variants.get(originals.get(entry.getKey()));
                if (common != null) {
                    copySurfaceBindings(common, entry.getValue());
                }
            }
            return true;
        } finally {
            discovery = null;
            discoveryRoots = null;
        }
    }

    private void scan(Spatial scene, PageDiscovery batch) {
        Set<Material> visited = batch.collecting()
                ? java.util.Collections.newSetFromMap(new IdentityHashMap<>()) : null;
        scene.depthFirstTraversal(spatial -> {
            if (!(spatial instanceof Geometry)) {
                return;
            }
            Geometry geometry = (Geometry) spatial;
            Material original = geometry.getMaterial();
            if (original == null || original.getMaterialDef().getMaterialParam(VtParams.TABLE) == null) {
                return;
            }
            indexSlots(original.getMaterialDef());
            bindLightmap(geometry, batch);
            if (visited != null && !visited.add(original)) {
                return;
            }
            if (variants.containsKey(original)) {
                if (!batch.collecting()) {
                    preserveSharedAlpha(geometry, variants.get(original));
                    originals.put(geometry, original);
                }
                return;
            }
            for (MatParam param : original.getParams()) {
                if (param.getValue() instanceof TextureArray.Sources) {
                    discoverLayers(geometry, batch, param);
                }
            }
            for (String slot : descriptors.keySet()) {
                if (slot.equals("NormalMap") && Boolean.TRUE.equals(original.getParamValue("PackedNormalParallax"))) {
                    continue;
                }
                MatParam parameter = original.getParam(slot);
                if (parameter == null || !(parameter.getValue() instanceof Texture2D) || !supports(original, slot)) {
                    continue;
                }
                Texture texture = (Texture) parameter.getValue();
                if (!(texture.getKey() instanceof TextureKey) || texture.getImage() == null) {
                    continue;
                }
                TextureKey key = (TextureKey) texture.getKey();
                PageDiscovery.Entry entry = batch.lookup(key.getName(), texture.getImage().getColorSpace(), false);
                if (entry == null) {
                    continue;
                }
                try {
                    PageCache.Asset asset = open(entry);
                    bind(geometry, slot, asset, key.isFlipY());
                } catch (IllegalStateException e) {
                    LOG.log(Level.WARNING, "Keeping ordinary texture " + entry.path, e);
                }
            }
        });
    }

    // Include per-slice descriptors and separate array atlases, which do not
    // have a one-to-one relationship with ordinary Texture2D parameters.
    private void copySurfaceBindings(Material common, Material receiver) {
        for (MatParam param : common.getParams()) {
            String name = param.getName();
            if (!name.equals(VtParams.INDIRECT_PAGES) && !name.equals(descriptors.get("GiStaticLightmap"))
                    && !name.equals("GiStaticLightmap") && receiver.getParamValue(name) != param.getValue()) {
                receiver.setParam(name, param.getVarType(), param.getValue());
            }
        }
    }

    /**
     * Apply J3O terrain metadata after discovery, before attaching the session.
     * Bad or missing sources keep their existing material bindings.
     * <pre>{@code
     * // 第一步：在渲染线程绑定场景的静态页和地形配置。
     * vt.discover(root, catalog);
     * vt.configureTerrain(root, 128);
     * // 第二步：挂接视口，相机驱动自适应调度。
     * vt.attach(viewPort);
     * }</pre>
     */
    public void configureTerrain(Spatial root, int pageSize) {
        checkMutable();
        PageLayout.checkSize(pageSize);
        root.depthFirstTraversal(terrain -> {
            if (VirtualTerrain.slot(terrain) != null) {
                try {
                    VirtualTerrain.bind(this, root, terrain, pageSize);
                } catch (IllegalArgumentException | IllegalStateException failure) {
                    LOG.log(Level.WARNING, "Cannot configure virtual terrain " + terrain.getName(), failure);
                }
            }
        });
    }

    PageSource terrainSource(Spatial target, String slot) {
        String descriptor = descriptors.get(slot);
        if (descriptor != null) {
            for (Map.Entry<Geometry, Material> entry : originals.entrySet()) {
                Geometry geometry = entry.getKey();
                if (geometry == target || target instanceof com.jme3.scene.Node
                        && geometry.hasAncestor((com.jme3.scene.Node) target)) {
                    Material variant = variants.get(entry.getValue());
                    Vector4f info = variant == null ? null : variant.getParamValue(descriptor);
                    if (info != null) {
                        return cache.at((int) info.z).source;
                    }
                }
            }
        }
        throw new IllegalArgumentException("Expected a streamed terrain texture in " + slot);
    }

    void trackAdaptive(PageSource source, float extent, int priority, int maximum) {
        if (!adaptiveLimits.containsKey(source)) {
            int side = poolSettings.sideFor(source.layout().format);
            trackTerrain(source, extent, Math.min(priority, side * side / 2));
            adaptiveLimits.put(source, Math.min(source.layout().width, maximum));
        }
    }

    private void updateAdaptive() {
        for (Map.Entry<PageSource, Integer> entry : adaptiveLimits.entrySet()) {
            PageSource source = entry.getKey();
            TerrainFocus focus = cache.terrainAsset(source).terrain;
            int resolution = focus.resolutionFor(owner.getCamera().getLocation(), entry.getValue());
            if ((source.layout().width >> focus.finest()) != resolution) {
                setTerrainResolution(source, resolution);
            }
        }
    }

    private PageCache.Asset open(PageDiscovery.Entry entry) {
        String id = entry.path + "/" + entry.space;
        PageCache.Asset asset = packs.get(id);
        if (asset == null) {
            asset = cache.register(entry.pack, entry.space);
            entry.pack = null;
            packs.put(id, asset);
        }
        return asset;
    }

    private void bindLightmap(Geometry geometry, PageDiscovery batch) {
        Material original = geometry.getMaterial();
        String key = TextureCatalog.lightmapKey(geometry);
        if (key == null || !supports(original, "GiStaticLightmap")) {
            return;
        }
        PageDiscovery.Entry entry = batch.lookup(key, ColorSpace.Linear, true);
        if (entry == null) {
            return;
        }
        try {
            PageCache.Asset asset = open(entry);
            Material variant = variant(original);
            // Preserve the control's residency/mobility gate and original atlas inset.
            int levels = ((PagePack) asset.source).storedLevels;
            variant.setTexture(VtParams.INDIRECT_PAGES, asset.pool.texture);
            variant.setVector4("VtGiStaticLightmap", new Vector4f(asset.layout.width,
                    asset.layout.height, asset.base, 5 | (levels << 5) | (asset.layout.pageShift << 14)));
            lightmaps.put(geometry, variant);
            originals.put(geometry, original);
        } catch (IllegalStateException e) {
            LOG.log(Level.WARNING, "Keeping ordinary probe lightmap " + entry.path, e);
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
        if (original != null) {
            indexSlots(original.getMaterialDef());
        }
        if (!supports(original, slot)) {
            throw new IllegalArgumentException("Unsupported VT material slot " + slot);
        }
        bind(geometry, slot, cache.register(source, space), false);
    }

    private void checkMutable() {
        if (discovery != null) {
            throw new IllegalStateException("Finish VT discovery before changing or attaching the session");
        }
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
                if (original != null) {
                    indexSlots(original.getMaterialDef());
                }
                if (original != null && supports(original, slot)) {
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
            Material receiver = lightmaps.get(patch);
            if (receiver != null) {
                copySurfaceBindings(variants.get(patch.getMaterial()), receiver);
            }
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

    /**
     * Limit the effective resolution of tracked Terrain.j3md layers without
     * reallocating the table or invalidating resident ancestors. The original
     * layout sets the maximum and is the default. Older feedback IDs stay valid.
     * Change at a render-thread frame boundary, outside any capture batch.
     * <pre>{@code
     * // 第一步：按最高精度注册地址，物理池大小独立设置。
     * vt.bindTerrain(terrain, "Tex1", pages, ColorSpace.Linear);
     * vt.trackTerrain(pages, 128f, 61);
     * // 第二步：远景限制到 16K，在靠近时恢复最高分辨率。
     * vt.setTerrainResolution(pages, 16384);
     * vt.attach(viewPort);
     * // 第三步：在后续帧的 simpleUpdate 中按需恢复。
     * vt.setTerrainResolution(pages, pages.layout().width);
     * }</pre>
     */
    public void setTerrainResolution(PageSource source, int resolution) {
        if (closed || capturing) {
            throw new IllegalStateException("Cannot resize closed or capturing terrain");
        }
        PageCache.Asset asset = cache.terrainAsset(source);
        int previous = asset.terrain.finest();
        if ((asset.layout.width >> previous) == resolution) {
            return;
        }
        asset.terrain.setResolution(resolution);
        int base = asset.base + asset.layout.index(asset.terrain.finest(), 0, 0);
        boolean found = false;
        for (Material variant : materials()) {
            for (String name : descriptors.values()) {
                Vector4f desc = variant.getParamValue(name);
                if (desc != null && cache.at((int) desc.z) == asset) {
                    variant.setVector4(name, new Vector4f(resolution, resolution, base, desc.w));
                    found = true;
                }
            }
        }
        if (!found) {
            asset.terrain.setResolution(asset.layout.width >> previous);
            throw new IllegalArgumentException("Expected a tracked terrain layer");
        }
    }

    private static boolean needsAlpha(Geometry geometry) {
        Material original = geometry.getMaterial();
        for (com.jme3.material.MatParamOverride param : geometry.getWorldMatParamOverrides()) {
            if (param.isEnabled() && param.getValue() != null && "AlphaDiscardThreshold".equals(param.getName())) {
                return true;
            }
        }
        return original.isAlphaDiscard() || original.getParam("AlphaDiscardThreshold") != null || original.isTransparent()
                || geometry.getQueueBucket() == RenderQueue.Bucket.Transparent
                || geometry.getQueueBucket() == RenderQueue.Bucket.Translucent;
    }

    // The same material can be discovered on an opaque geometry first.
    private void preserveSharedAlpha(Geometry geometry, Material variant) {
        if (variant.getParam(VtParams.MASKED_PAGES) != null || !needsAlpha(geometry)) {
            return;
        }
        for (String slot : List.of("ColorMap", "BaseColorMap", "DiffuseMap")) {
            if (variant.getParam(descriptors.get(slot)) != null && geometry.getMaterial().getParam(slot) != null) {
                variant.setTexture(VtParams.MASKED_PAGES, variant.getTextureParam(slot).getTextureValue());
                variant.setTexture(slot, geometry.getMaterial().getTextureParam(slot).getTextureValue());
                break;
            }
        }
    }

    private void bind(Geometry geometry, String slot, PageCache.Asset asset, boolean flip) {
        Material original = geometry.getMaterial();
        Material variant = variants.computeIfAbsent(original, this::variant);
        MatParam parameter = original.getParam(slot);
        Texture texture = parameter == null ? null : (Texture) parameter.getValue();
        boolean color = slot.equals("ColorMap") || slot.equals("BaseColorMap") || slot.equals("DiffuseMap");
        boolean mask = color && parameter != null && (needsAlpha(geometry) || variant.getParam(VtParams.MASKED_PAGES) != null);
        String target = mask ? VtParams.MASKED_PAGES : slot.equals("GiStaticLightmap") ? VtParams.INDIRECT_PAGES : slot;
        // A shared atlas may contain both ordinary and JNV1 normals.
        if (slot.equals("NormalMap") && original.getMaterialDef().getMaterialParam("NormalVariance") != null) {
            variant.setBoolean("NormalVariance", texture != null && texture.getImage().hasNormalVariance());
        }
        variant.setTexture(separateAtlases.getOrDefault(slot, target), asset.pool.texture);
        Vector4f descriptor = descriptor(asset, texture, flip);
        variant.setVector4(descriptors.get(slot), descriptor);
        if ((color || slot.equals("EmissiveMap") || slot.equals("GlowMap")) && target.equals(slot)
                && !separateAtlases.containsKey(slot) && asset.source instanceof PagePack) {
            asset.pool.texture.requestColor(descriptor);
        }
        originals.put(geometry, original);
    }

    private static Vector4f descriptor(PageCache.Asset asset, Texture texture, boolean flip) {
        int flags = (flip ? 16 : 0) | (asset.layout.tailMips << 10) | (asset.layout.pageShift << 14);
        if (texture != null) {
            flags |= wrap(texture.getWrap(Texture.WrapAxis.S)) | wrap(texture.getWrap(Texture.WrapAxis.T)) << 2;
            if (texture.getMinFilter() == Texture.MinFilter.Trilinear) {
                flags |= 512;
            }
        }
        return new Vector4f(asset.layout.width, asset.layout.height, asset.base, flags);
    }

    private static int wrap(Texture.WrapMode mode) {
        if (mode == Texture.WrapMode.Repeat) {
            return 0;
        }
        return mode == Texture.WrapMode.MirroredRepeat ? 2 : 1;
    }

    private Material variant(Material original) {
        MaterialDef definition = original.getMaterialDef();
        Material result = bindless ? new Material(definition) : new BoundMaterial(definition);
        result.setBindlessTextures(bindless);
        for (MatParam p : original.getParams()) {
            result.setParam(p.getName(), p.getVarType(), p.getValue());
        }
        result.setName(original.getName());
        result.setTransparent(original.isTransparent());
        result.setOpaqueMasked(original.getOpaqueMaskedOverride());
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
        BoundMaterial(MaterialDef definition) {
            super(definition);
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
                || !fitsDevice(rm.getRenderer())
                || !rm.getRenderer().getCaps().contains(Caps.ShaderStorageBufferObject)
                || !rm.getRenderer().getCaps().contains(Caps.GLSL430)
                || cache.needsCompute() && !rm.getRenderer().getCaps().contains(Caps.ComputeShader)) {
            return;
        }
        plan();
        cache.start();
        if (bindless) {
            cache.makeResident(rm.getRenderer());
        }
        feedback = new Feedback(rm.getRenderer(), assets, cache.pages, compute, cache.decoder(), lodBias);
        for (Material variant : materials()) {
            variant.setTexture(VtParams.TABLE, cache.table.texture);
            variant.setBoolean(VtParams.DIRECT, cache.table.direct);
            variant.setBoolean(VtParams.SPARSE_HITS, sparseHits);
            variant.setShaderStorageBufferObject(VtParams.FEEDBACK, feedback.flags);
        }
    }

    private List<Material> materials() {
        List<Material> materials = new ArrayList<>(variants.values());
        materials.addAll(lightmaps.values());
        return materials;
    }

    private void plan() {
        if (!planned) {
            for (Material variant : materials()) {
                groupLayers(variant);
            }
            cache.prepareTable();
            planned = true;
        }
    }

    @Override
    public void declareSceneInputs(FrameGraph graph, FrameGraph.PassBuilder preFrame) {
        if (!closed && !parked) {
            plan();
            cache.declare(graph, preFrame);
            if (pageOverlayEnabled && !capturing) {
                graph.deferSceneOverlay(this::appendOverlay);
            }
        }
    }

    /**
     * Request the debug overlay for the next frame. The first resident VT
     * lookup per fragment supplies virtual X,Y at its resolved mip. Materials
     * without the debug binding and ordinary textures keep their normal shading.
     * Off by default. Change it on the render thread between frames. This
     * visualizes texture lookups, including lookups before a late alpha discard.
     * Transparent layers are not individually selectable.
     * <pre>{@code
     * // 第一步：给已挂载的 VT 会话开启页网格。
     * vt.setPageOverlayEnabled(true);
     * // 第二步：检查坐标后关闭，下帧释放调试缓冲，不清空物理页池。
     * vt.setPageOverlayEnabled(false);
     * }</pre>
     * @param enabled whether to draw the page grid
     */
    public void setPageOverlayEnabled(boolean enabled) {
        pageOverlayEnabled = enabled;
    }

    /** @return whether the overlay was requested, even while pages are loading */
    public boolean isPageOverlayEnabled() {
        return pageOverlayEnabled;
    }

    private void appendOverlay(FrameGraph graph) {
        if (active && !capturing && overlay != null) {
            overlay.append(graph, manager, owner);
        }
    }

    private void updateOverlay(boolean enabled) {
        int width = owner.getRenderTargetWidth();
        int height = owner.getRenderTargetHeight();
        enabled &= width > 0 && height > 0;
        if (overlay != null && (!enabled || !overlay.matches(width, height))) {
            for (Material variant : materials()) {
                if (variant.getParam(VtParams.PAGE_DEBUG) != null) {
                    variant.clearParam(VtParams.PAGE_DEBUG);
                }
            }
            overlay.close();
            overlay = null;
        }
        if (enabled && overlay == null) {
            overlay = new PageOverlay(assets, manager.getRenderer(), width, height);
            for (Material variant : materials()) {
                if (declares(variant.getMaterialDef(), VtParams.PAGE_DEBUG, VarType.ShaderStorageBufferObject)) {
                    variant.setShaderStorageBufferObject(VtParams.PAGE_DEBUG, overlay.pixels);
                }
            }
        }
    }

    // The primary UV group shares one address calculation and one request.
    // UV2, independently scaled terrain layers and baked atlases stay separate.
    private void groupLayers(Material variant) {
        List<PageCache.Asset> layers = new ArrayList<>(3);
        Vector4f first = null;
        for (String name : List.of("BaseColorMap", "DiffuseMap", "NormalMap",
                "MetallicRoughnessMap", "RoughnessMap", "MetallicMap")) {
            Vector4f descriptor = variant.getParamValue(descriptors.get(name));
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
                variant.setVector4(VtParams.STACK, new Vector4f(base, layers.get(0).base,
                        layers.get(1).base, layers.size() == 3 ? layers.get(2).base : -1));
            }
        }
    }

    // Use the processor path already opened by RenderManager or ForwardPipeline.
    static void preFrameStep(AppProfiler profiler, String stage) {
        if (profiler == null) {
            return;
        }
        profiler.spStep(SpStep.ProcPreFrame, "VirtualTextures", stage);
    }

    @Override
    public void preFrame(float tpf) {
        if (feedback == null || parked || capturing) {
            return;
        }
        if (!adaptiveLimits.isEmpty()) {
            preFrameStep(profiler, "AdaptiveTerrain");
            updateAdaptive();
        }
        cache.update(manager, assets, feedback, owner.getCamera().getLocation(), profiler);
        if (fallbackFrames > 0) {
            fallbackFrames--;
        } else if (active != cache.ready()) {
            preFrameStep(profiler, "SwitchMaterials");
            switchMaterials(cache.ready());
        }
        // Close the last segment even when ordinary materials are still in use.
        if (profiler != null) {
            profiler.spStep(SpStep.ProcPreFrame, "VirtualTextures");
            if (profiler.acceptsMetrics()) {
                if (metricGroup == null) {
                    metricGroup = "VT/" + owner.getName();
                }
                cache.reportMetrics(profiler, metricGroup, System.nanoTime());
            }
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
            feedback.capture(manager, profiler);
        }
    }

    private Material replacement(Geometry geometry) {
        return lightmaps.getOrDefault(geometry, variants.get(originals.get(geometry)));
    }

    /**
     * Checks for usable bindings after discovery and terrain configuration.
     * Does not load pages or consult the GPU. Use on the session owner thread.
     * <pre>{@code
     * // 第一步：在挂载前发现页包，并按需配置运行时地形。
     * vt.discover(scene, catalog);
     * // 第二步：没有可用页时保留普通材质，不添加处理器。
     * if (vt.hasBindings()) {
     *     vt.attach(viewPort);
     * } else {
     *     vt.close();
     * }
     * }</pre>
     * @return true if any geometry has at least one virtual texture
     */
    public boolean hasBindings() {
        return !originals.isEmpty();
    }

    boolean fitsDevice(com.jme3.renderer.Renderer renderer) {
        return cache.fitsDevice(renderer);
    }

    // Cache only for one dependency scan. A batch can change between scans
    // (e.g. LOD regrouping), but checking every member per slot is quadratic.
    java.util.function.BiPredicate<Geometry, String> replacementCheck() {
        Map<InstancedGeometry, Boolean> compatible = new IdentityHashMap<>();
        return (geometry, slot) -> replaces(geometry, slot, compatible);
    }

    boolean replaces(Geometry geometry, String slot) {
        return replaces(geometry, slot, new IdentityHashMap<>());
    }

    // Masked or unsupported inputs still require the complete resident image.
    private boolean replaces(Geometry geometry, String slot, Map<InstancedGeometry, Boolean> compatible) {
        Material material = replacement(geometry);
        if (material == null || !descriptors.containsKey(slot) || material.getParam(descriptors.get(slot)) == null
                || material.getParamValue(slot) == geometry.getMaterial().getParamValue(slot)) {
            return false;
        }
        InstancedGeometry batch = instanceBatch(geometry);
        return batch == null || compatible.computeIfAbsent(batch,
                group -> sharedBinding(group, originals.get(geometry), material));
    }

    private static InstancedGeometry instanceBatch(Geometry geometry) {
        if (geometry instanceof InstancedGeometry && geometry.getParent() instanceof InstancedNode) {
            return (InstancedGeometry) geometry;
        }
        if (geometry.isGrouped()) {
            for (Spatial parent = geometry.getParent(); parent != null; parent = parent.getParent()) {
                if (parent instanceof InstancedNode) {
                    InstancedGeometry batch = ((InstancedNode) parent).getInstanceBatch(geometry);
                    if (batch != null) {
                        return batch;
                    }
                }
            }
        }
        return null;
    }

    private boolean sharedBinding(InstancedGeometry batch, Material original, Material variant) {
        for (Geometry source : batch.getGeometries()) {
            if (source != null && (originals.get(source) != original || replacement(source) != variant)) {
                return false;
            }
        }
        return true;
    }

    private void switchMaterials(boolean enabled) {
        if (active == enabled) {
            return;
        }
        var pipeline = manager == null ? null : manager.getPipeline(owner);
        if (pipeline instanceof GpuScenePipeline) {
            Map<Geometry, Material> changes = new IdentityHashMap<>();
            collectChanges(enabled, changes::put);
            ((GpuScenePipeline) pipeline).replaceMaterials(changes);
        } else {
            applyMaterials(enabled);
        }
        active = enabled;
    }

    private void applyMaterials(boolean enabled) {
        collectChanges(enabled, Geometry::setMaterial);
    }

    private void collectChanges(boolean enabled, java.util.function.BiConsumer<Geometry, Material> change) {
        Set<InstancedGeometry> switched = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (Map.Entry<Geometry, Material> entry : originals.entrySet()) {
            Geometry geometry = entry.getKey();
            // Packets are transient. A LOD change can replace them between
            // discovery and activation. Resolve ownership from live sources.
            if (geometry instanceof InstancedGeometry) {
                continue;
            }
            Material original = entry.getValue();
            Material variant = replacement(geometry);
            if (variant == null || geometry.getMaterial() != (enabled ? original : variant)) {
                continue;
            }
            Material target = enabled ? variant : original;
            InstancedGeometry batch = instanceBatch(geometry);
            if (batch == null) {
                change.accept(geometry, target);
            } else if (switched.add(batch) && sharedBinding(batch, original, variant)) {
                ((InstancedNode) batch.getParent()).replaceInstanceMaterial(batch, target);
            }
        }
    }

    /**
     * Retarget a detached discovery snapshot to its live owners before attachment.
     * The caller must validate identity and parameter revisions on the render thread.
     * Use only with {@link #renderPreview} for ephemeral editor previews.
     * <pre>{@code
     * // 第一步：在渲染线程建立轻量副本，记录副本到原物体的映射。
     * Geometry proxy = new Geometry();
     * proxy.setMaterial(geometry.getMaterial().clone());
     * // 第二步：后台只访问副本和页包，完成后在渲染线程核对材质版本。
     * vt.discover(proxy, catalog);
     * vt.adoptPreview(Map.of(proxy, geometry));
     * vt.attach(viewPort);
     * // 第三步：逐帧临时应用，预览结束时释放。
     * vt.renderPreview(() -> renderManager.render(tpf, true));
     * vt.close();
     * }</pre>
     */
    public void adoptPreview(Map<Geometry, Geometry> owners) {
        checkMutable();
        Map<Material, Material> live = new IdentityHashMap<>();
        Map<Geometry, Material> indirect = new IdentityHashMap<>();
        Map<Geometry, Material> bindings = new IdentityHashMap<>();
        for (Map.Entry<Geometry, Material> entry : originals.entrySet()) {
            Geometry proxy = entry.getKey();
            Geometry owner = java.util.Objects.requireNonNull(owners.get(proxy));
            Material original = java.util.Objects.requireNonNull(owner.getMaterial());
            bindings.put(owner, original);
            Material variant = variants.get(entry.getValue());
            if (variant != null) {
                live.put(original, variant);
            }
            if (lightmaps.containsKey(proxy)) {
                indirect.put(owner, lightmaps.get(proxy));
            }
        }
        originals.clear();
        originals.putAll(bindings);
        variants.clear();
        variants.putAll(live);
        lightmaps.clear();
        lightmaps.putAll(indirect);
    }

    /** Scope bindings to one render call, including failure paths. See {@link #adoptPreview}. */
    public void renderPreview(Runnable draw) {
        try {
            if (active) {
                applyMaterials(true);
            }
            draw.run();
        } finally {
            applyMaterials(false);
        }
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
        profiler = null;
        if (overlay != null) {
            updateOverlay(false);
        }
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
        for (String slot : descriptors.keySet()) {
            Vector4f desc = variant.getParamValue(descriptors.get(slot));
            if (desc == null) {
                continue;
            }
            PageCache.Asset asset = cache.at((int) desc.z);
            PageLayout layout = asset.layout;
            int levels = asset.source instanceof PagePack ? ((PagePack) asset.source).storedLevels : layout.levels;
            boolean flip = ((int) desc.w & 16) != 0;
            int first = layout.level((int) desc.z - asset.base);
            for (int level = levels - 1; level >= first + Math.min(mip, levels - 1 - first); level--) {
                int nx = layout.columns(level);
                int ny = layout.rows(level);
                int x1 = (int) Math.ceil(u1 * nx);
                int y1 = (int) Math.ceil((flip ? 1f - v0 : v1) * ny);
                for (int y = (int) ((flip ? 1f - v1 : v0) * ny); y < y1; y++) {
                    for (int x = (int) (u0 * nx); x < x1; x++) {
                        pages.add(asset.base + layout.index(level, x, y));
                        if (pages.size() > cache.capacity()) {
                            throw new CapacityExceeded();
                        }
                    }
                }
            }
        }
        cache.pin(pages);
        return new Region(pages);
    }

    static final class CapacityExceeded extends IllegalStateException {
        CapacityExceeded() {
            super("Pinned region exceeds physical capacity. Reduce coverage or request coarser mips.");
        }
    }

    /** A capture job for one normalized subregion, including all its synchronous faces. */
    @FunctionalInterface
    public interface RegionCapture {
        void capture(float u0, float v0, float u1, float v1);
    }

    /**
     * Partition a material's UV domain along the longest side until each region
     * fits all its pools. Advance once per render frame, outside drawing.
     * A single tick captures at most one region. Close to cancel. A region
     * that cannot fit even at the smallest tile scale fails explicitly.
     * <pre>{@code
     * // 第一步：在激活后创建批次，回调按区域选择烘焙点并完成每个点的全部六面。
     * var batch = vt.bakeRegions(terrain, 0, (u0,v0,u1,v1) -> bakeSector(u0,v0,u1,v1));
     * // 第二步：每帧只推进一次，等待时继续渲染，禁止阻塞轮询。
     * if (batch.advance()) {
     *     batch.close();
     * }
     * // 第三步：中途取消也要调用 batch.close()，随后才可关闭会话。
     * }</pre>
     */
    public BakeBatch bakeRegions(Geometry geometry, int mip, RegionCapture capture) {
        if (!isActive() || replacement(geometry) == null || mip < 0) {
            throw new IllegalArgumentException("Expected an active material and nonnegative mip");
        }
        return new BakeBatch(geometry, mip, java.util.Objects.requireNonNull(capture));
    }

    /** Render-thread job. See {@link #bakeRegions}. */
    public final class BakeBatch implements AutoCloseable {
        private final Geometry geometry;
        private final int mip;
        private final RegionCapture capture;
        private final java.util.ArrayDeque<Vector4f> todo = new java.util.ArrayDeque<>();
        private Region region;

        private BakeBatch(Geometry geometry, int mip, RegionCapture capture) {
            this.geometry = geometry;
            this.mip = mip;
            this.capture = capture;
            todo.push(new Vector4f(0, 0, 1, 1));
        }

        public boolean advance() {
            if (todo.isEmpty()) {
                return true;
            }
            if (closed || parked || capturing) {
                throw new IllegalStateException("Inactive VT capture batch");
            }
            Vector4f area = todo.peek();
            try {
                if (region == null) {
                    try {
                        region = prefetch(geometry, mip, area.x, area.y, area.z, area.w);
                    } catch (CapacityExceeded failure) {
                        float w = area.z - area.x;
                        float h = area.w - area.y;
                        if (Math.max(w, h) <= 1f / 2048) {
                            throw failure;
                        }
                        Vector4f second = area.clone();
                        if (w >= h) {
                            area.z = area.x + w * .5f;
                            second.x = area.z;
                        } else {
                            area.w = area.y + h * .5f;
                            second.y = area.w;
                        }
                        todo.push(second);
                        return false;
                    }
                }
                if (region.isReady()) {
                    region.capture(() -> capture.capture(area.x, area.y, area.z, area.w));
                    region.close();
                    region = null;
                    todo.pop();
                }
                return todo.isEmpty();
            } catch (RuntimeException | Error error) {
                close();
                throw error;
            }
        }

        @Override
        public void close() {
            if (region != null) {
                region.close();
                region = null;
            }
            todo.clear();
        }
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

    /** Successful atlas resizes since session creation. See {@link #failedPages()}. */
    public int poolGrowthCount() {
        return cache.growths;
    }

    /**
     * Number of pages rejected by the source or checksum. Query on the
     * render thread after streaming. Rebuild stale source files and rediscover
     * them in a new session before retrying.
     * <pre>{@code
     * // 第一步：在渲染线程检查读盘错误和已注册的烘焙接收者。
     * int failed = vt.failedPages();
     * int receivers = vt.streamedLightmaps();
     * int resizes = vt.poolGrowthCount();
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

    /**
     * Render-thread snapshot of cumulative streaming counters. An eviction
     * replaces an occupied slot. Deferred admissions wait for repeated demand
     * under pressure. NoUploadSlot counts completed reads without a usable
     * destination, excluding explicitly invalidated jobs. Capacity is the
     * current total slot count, growths counts successful atlas resizes and
     * poolBytes is allocated atlas payload. Compare counters as
     * deltas over equal camera paths, not as per-frame rates.
     */
    public String statistics() {
        return "active=" + active + " adaptive=" + adaptiveLimits.size() + " materials=" + variants.size() + " lightmaps=" + lightmaps.size()
                + " " + cache.stats() + (feedback == null ? "" : feedback.statistics());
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
        // All preFrame callbacks have finished, including the FPP target resize.
        if (overlay != null || pageOverlayEnabled) {
            updateOverlay(active && pageOverlayEnabled && !capturing && !parked);
        }
    }

    @Override
    public void setProfiler(AppProfiler profiler) {
        if (this.profiler != profiler) {
            cache.resetMetrics();
        }
        this.profiler = profiler;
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
        if (discovery != null) {
            discovery.close();
            discovery = null;
            discoveryRoots = null;
        }
        switchMaterials(false);
        if (overlay != null) {
            updateOverlay(false);
        }
        if (feedback != null) {
            feedback.close();
        }
        cache.close(manager == null ? null : manager.getRenderer());
        variants.clear();
        lightmaps.clear();
        originals.clear();
        indexedDefinitions.clear();
        packs.clear();
        adaptiveLimits.clear();
        active = false;
        feedback = null;
        profiler = null;
        manager = null;
        owner = null;
    }
}
