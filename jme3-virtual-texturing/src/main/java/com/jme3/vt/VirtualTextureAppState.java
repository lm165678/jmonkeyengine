package com.jme3.vt;

import com.jme3.app.Application;
import com.jme3.app.state.AbstractAppState;
import com.jme3.app.state.AppStateManager;
import com.jme3.asset.AssetKey;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.post.WorldSettings;
import com.jme3.profile.AppProfiler;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.SceneChangeListener;
import com.jme3.scene.Spatial;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Coordinates virtual textures for loaded J3O scenes. The optional module
 * reads VT/project.properties on the project class path before simpleInitApp.
 * With enabled=true, it installs one state unless the application supplied
 * its own. Defaults are enabled=false, poolSide=32, uploadsPerFrame=8,
 * compute=true, sparseHits=false, pageSize=128, lodBias=0, budgetMiB=256,
 * autoGrow=false and maxPoolSide=64. Format overrides use poolSide.&lt;format&gt;.
 * The pack header determines each disk page layout. Project pageSize also
 * determines runtime terrain page dimensions. Change it with ProjectPagePacks.
 * Set overrides before discovery or while disabled on the render thread. The budget counts physical atlas payload
 * across views. Each view shares its pools across its attached models.
 * <p>
 * A world can override the project via WorldSettings.GAME_VIRTUAL_TEXTURES.
 * Scene-only activation happens after deserialization, so its first load
 * uses ordinary images. An explicit disable takes priority across changes.
 * Use the ordinary asset manager. Standard model loads can start with just
 * a coarse preview. Embedded images, missing packs and unsupported slots
 * use ordinary images. Only attach, disable, detach or change views on the
 * render thread between frames, after finishing any background model loads.
 * Disabling restores full images synchronously and releases the sessions.
 * It can perform IO, so disable during loading or before saving a scene.
 * Re-enable to discover attached models again. Fully loaded scenes keep
 * drawing their ordinary materials during background pack discovery.
 * Coarse J3O placeholders need a binding check before their first draw,
 * so those scenes finish discovery during loading. To avoid a full
 * restore on a short pause, see VirtualTextures.park and resume.
 * <pre>{@code
 * // 第一步：在项目资源目录的 VT/project.properties 写入 enabled=true。
 * // 也可以省略配置，在 simpleInitApp 中加载模型前显式创建。
 * VirtualTextureAppState vt = stateManager.getState(VirtualTextureAppState.class);
 * if (vt == null) {
 *     vt = new VirtualTextureAppState(Path.of("assets"));
 *     vt.setPoolSide(16).setUploadsPerFrame(12).setBudgetMiB(128);
 *     vt.setComputeFeedback(true).setSparseHits(true).setLodBias(-0.5f);
 *     stateManager.attach(vt);
 * }
 * // 第二步：正常加载并挂入场景，主视口自动管理流送。
 * Spatial scene = assetManager.loadModel("Scenes/World.j3o");
 * rootNode.attachChild(scene);
 * // 第三步：切换场景时移除旧节点。需要恢复普通贴图时在帧间关闭。
 * vt.setEnabled(false);
 * vt.setEnabled(true);
 * scene.removeFromParent();
 * }</pre>
 */
public final class VirtualTextureAppState extends AbstractAppState {
    private static final Logger LOG = Logger.getLogger(VirtualTextureAppState.class.getName());
    private final Path directory;
    private VtPoolSettings pools;
    private boolean compute;
    private boolean sparseHits;
    private boolean sceneOnly;
    private boolean readSceneSettings;

    private int pageSize = PageLayout.TILE;
    private Float overrideBias;
    private float projectBias;
    private AtlasBudget memory;
    private final VirtualTextureProject project = new VirtualTextureProject();
    private final Map<ViewPort, View> views = new LinkedHashMap<>();
    private boolean pageOverlayEnabled;
    private Application application;
    private TextureCatalog catalog;
    private ProjectModelPolicy policy;

    /**
     * Toggle the page grid for existing and future managed views. Off by default.
     * Call between frames on the application thread. Does not enable streaming
     * or generate missing pages. The setting is local to this state.
     * <pre>{@code
     * // 第一步：取得项目自动创建的状态，或显式挂载。
     * VirtualTextureAppState vt = stateManager.getState(VirtualTextureAppState.class);
     * if (vt == null) {
     *     vt = new VirtualTextureAppState();
     *     stateManager.attach(vt);
     * }
     * // 第二步：显示已驻留虚拟页的 X,Y 坐标。
     * vt.setPageOverlayEnabled(true);
     * // 第三步：调试结束后关闭，流送保持原样。
     * vt.setPageOverlayEnabled(false);
     * }</pre>
     * @param enabled whether to blend the grid over scene color
     */
    public void setPageOverlayEnabled(boolean enabled) {
        pageOverlayEnabled = enabled;
        for (View view : views.values()) {
            if (view.session != null) {
                view.session.setPageOverlayEnabled(enabled);
            }
        }
    }

    /** @return the requested overlay state, including while loading */
    public boolean isPageOverlayEnabled() {
        return pageOverlayEnabled;
    }

    static VirtualTextureAppState forScene() {
        VirtualTextureAppState state = new VirtualTextureAppState();
        state.sceneOnly = true;
        state.readSceneSettings = true;
        return state;
    }

    /** Use the project's classpath marker or the working directory's assets folder. */
    public VirtualTextureAppState() {
        this(null);
    }

    /** Explicitly enable VT for an asset root with the default pool settings. */
    public VirtualTextureAppState(Path directory) {
        this(directory, 32, 8, true, 256);
    }

    /**
     * @param directory project asset root or null for automatic lookup
     * @param poolSide pages per side of each format/color-space pool, 2 to 64
     * @param uploadsPerFrame maximum uploads per viewport per frame, 1 to 128
     * @param compute use GPU feedback compaction when supported
     * @param budgetMiB positive shared atlas payload limit in MiB
     */
    public VirtualTextureAppState(Path directory, int poolSide, int uploadsPerFrame,
            boolean compute, int budgetMiB) {
        this(directory, new VtPoolSettings(poolSide, budgetMiB, uploadsPerFrame, false, 64, Map.of()), compute);
    }

    /** Create a state with one atlas budget shared by its viewports. See {@link #setPoolSettings}. */
    public VirtualTextureAppState(Path directory, VtPoolSettings pools, boolean compute) {
        super(VirtualTextureAppState.class.getName());
        this.directory = directory;
        this.compute = compute;
        setPoolSettings(pools);
    }

    private void checkConfiguration() {
        for (View view : views.values()) {
            if (view.session != null || view.preparing != null) {
                throw new IllegalStateException("Disable virtual textures before reconfiguration");
            }
        }
    }

    /**
     * Replace the complete pool configuration on the application thread before
     * attaching or while disabled. Project startup reads these values automatically.
     * A full pool may grow after sustained misses. At the cap it reuses cold slots.
     * <pre>{@code
     * // 第一步：在应用线程获取自动挂接的状态并保存当前设置。
     * var vt = stateManager.getState(VirtualTextureAppState.class);
     * var saved = vt.getPoolSettings();
     * // 第二步：暂停流送，在 256 MiB 内允许每个池从 16 页边长扩到 48。
     * vt.setEnabled(false);
     * vt.setPoolSettings(new VtPoolSettings(16, 256, 8, true, 48, Map.of()));
     * vt.setEnabled(true);
     * // 第三步：需要恢复时再次暂停，写回原设置。
     * vt.setEnabled(false);
     * vt.setPoolSettings(saved);
     * vt.setEnabled(true);
     * }</pre>
     */
    public VirtualTextureAppState setPoolSettings(VtPoolSettings settings) {
        checkConfiguration();
        pools = java.util.Objects.requireNonNull(settings);
        memory = new AtlasBudget((long) pools.budgetMiB << 20);
        return this;
    }

    /** @return immutable configured limits, independent of live occupancy */
    public VtPoolSettings getPoolSettings() {
        return pools;
    }

    /** Set the default physical pool edge in pages, keeping format overrides. */
    public VirtualTextureAppState setPoolSide(int pages) {
        return setPoolSettings(new VtPoolSettings(pages, pools.budgetMiB, pools.uploadsPerFrame,
                pools.autoGrow, pools.maxPoolSide, pools.overrides));
    }

    /** Set the per-viewport upload cap, from 1 to 128. */
    public VirtualTextureAppState setUploadsPerFrame(int limit) {
        return setPoolSettings(new VtPoolSettings(pools.poolSide, pools.budgetMiB, limit,
                pools.autoGrow, pools.maxPoolSide, pools.overrides));
    }

    /** Set a positive shared atlas payload cap before creating sessions. */
    public VirtualTextureAppState setBudgetMiB(int limit) {
        return setPoolSettings(new VtPoolSettings(pools.poolSide, limit, pools.uploadsPerFrame,
                pools.autoGrow, pools.maxPoolSide, pools.overrides));
    }

    /** Request GPU feedback compaction where supported. */
    public VirtualTextureAppState setComputeFeedback(boolean enabled) {
        checkConfiguration();
        compute = enabled;
        return this;
    }

    /** Reduce feedback density for resident hits only. */
    public VirtualTextureAppState setSparseHits(boolean enabled) {
        checkConfiguration();
        sparseHits = enabled;
        return this;
    }

    /** Override the project MIP bias in [-8, 8] for subsequent sessions. */
    public VirtualTextureAppState setLodBias(float bias) {
        checkConfiguration();
        overrideBias = VirtualTextures.checkLodBias(bias);
        return this;
    }

    /** Return the effective bias, including any explicit override. */
    public float getLodBias() {
        return overrideBias == null ? projectBias : overrideBias;
    }

    /** Return the configured page interior after attachment, excluding gutters. */
    public int getPageSize() {
        return pageSize;
    }

    @Override
    public void stateAttached(AppStateManager manager) {
        // AppState.initialize runs after simpleInitApp. Install the loader
        // now if the device exists, or at project startup for initial states.
        prepare(manager.getApplication());
    }

    @Override
    public void initialize(AppStateManager manager, Application app) {
        super.initialize(manager, app);
        prepare(app);
    }

    void prepare(Application app) {
        application = app;
        if (!isEnabled() || catalog != null || app.getRenderer() == null || app.getViewPort() == null
                || app.getAssetManager() == null) {
            return;
        }
        Set<Caps> caps = Set.copyOf(app.getRenderer().getCaps());
        if (!caps.contains(Caps.GLSL430) || !caps.contains(Caps.ShaderStorageBufferObject)) {
            return;
        }
        try {
            Path assets = VirtualTextureProject.assets(directory, project);
            var settings = ProjectPagePacks.settings(assets);
            if (readSceneSettings) {
                setPoolSettings(VtPoolSettings.from(settings));
                compute = Boolean.parseBoolean(settings.getProperty("compute", "true").strip());
                sparseHits = Boolean.parseBoolean(settings.getProperty("sparseHits", "false").strip());
                readSceneSettings = false;
            }
            pageSize = ProjectPagePacks.pageSize(settings);
            projectBias = ProjectPagePacks.lodBias(settings);
            catalog = new TextureCatalog(assets);
        } catch (IOException | RuntimeException error) {
            project.release();
            LOG.log(Level.WARNING, "Cannot open VT project, retaining ordinary textures", error);
            return;
        }
        if (!sceneOnly && app.getAssetManager() instanceof DesktopAssetManager) {
            DesktopAssetManager assets = (DesktopAssetManager) app.getAssetManager();
            ProjectModelPolicy candidate = new ProjectModelPolicy(assets, catalog, caps);
            if (assets.replaceModelLoadPolicy(null, candidate)) {
                policy = candidate;
            }
        }
        addViewPort(app.getViewPort());
    }

    /** Register a view with its own scene roots. The main view is registered automatically. */
    public void addViewPort(ViewPort view) {
        views.computeIfAbsent(java.util.Objects.requireNonNull(view), View::new);
    }

    /** Stop managing this viewport and release its processor, pools and listeners. */
    public void removeViewPort(ViewPort view) {
        View removed = views.remove(view);
        if (removed != null) {
            removed.close();
        }
    }

    /** Get the live session or null while preparing or if there are no eligible inputs. */
    public VirtualTextures getSession(ViewPort view) {
        View entry = views.get(view);
        return entry == null ? null : entry.session;
    }

    @Override
    public void render(RenderManager manager) {
        if (catalog != null) {
            AppProfiler profiler = manager.getProfiler();
            for (View view : views.values()) {
                view.refresh(profiler);
            }
        }
    }

    @Override
    public void setEnabled(boolean enabled) {
        if (isEnabled() == enabled) {
            return;
        }
        super.setEnabled(enabled);
        if (!enabled) {
            release();
        } else if (application != null) {
            prepare(application);
        }
    }

    @Override
    public void stateDetached(AppStateManager manager) {
        // A state detached before the first update never receives cleanup().
        release();
        views.clear();
        application = null;
    }

    @Override
    public void cleanup() {
        release();
        views.clear();
        application = null;
        super.cleanup();
    }

    private void release() {
        for (View view : views.values()) {
            view.close();
        }
        if (policy != null) {
            policy.close();
            policy = null;
        }
        catalog = null;
        project.release();
    }

    private final class View {
        private final ViewPort view;
        private final List<Spatial> roots = new ArrayList<>();
        private Set<Spatial> models = Collections.emptySet();
        private VirtualTextures session;
        private VirtualTextures preparing;
        private boolean dirty = true;
        private final SceneChangeListener listener = (spatial, change) -> {
            if (change == SceneChangeListener.Change.ATTACHED || change == SceneChangeListener.Change.DETACHING) {
                dirty = true;
            }
        };

        View(ViewPort view) {
            this.view = view;
        }

        void refresh(AppProfiler profiler) {
            if (!roots.equals(view.getScenes())) {
                for (Spatial root : roots) {
                    root.removeSceneChangeListener(listener);
                }
                roots.clear();
                roots.addAll(view.getScenes());
                for (Spatial root : roots) {
                    root.addSceneChangeListener(listener);
                }
                dirty = true;
            }
            if (!dirty && preparing == null) {
                return;
            }
            if (dirty) {
                if (profiler != null) {
                    profiler.appSubStep("VirtualTextureAppState", "DiscoverModels");
                }
                updateModels(profiler);
            }
            if (preparing != null) {
                finishPreparation(false, profiler);
            }
            if (profiler != null) {
                profiler.appSubStep("VirtualTextureAppState");
            }
        }

        private void updateModels(AppProfiler profiler) {
            dirty = false;
            Set<Spatial> next = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Spatial root : roots) {
                root.depthFirstTraversal(spatial -> {
                    AssetKey<?> key = spatial.getKey();
                    if (key != null && "j3o".equalsIgnoreCase(key.getExtension())) {
                        WorldSettings world = spatial.getControl(WorldSettings.class);
                        double mode = world == null ? 0d : world.getEditorOptions()
                                .getOrDefault(WorldSettings.GAME_VIRTUAL_TEXTURES, 0d);
                        if (mode == 1d || mode != 2d && !sceneOnly) {
                            next.add(spatial);
                        } else if (policy != null) {
                            policy.restoreModel(spatial);
                        }
                    }
                });
            }
            if (models.equals(next)) {
                return;
            }
            releaseSessions();
            models = next;
            if (models.isEmpty()) {
                return;
            }
            boolean immediate = policy != null && models.stream().anyMatch(policy::hasPreview);
            preparing = new VirtualTextures(application.getAssetManager(), pools, compute);
            try {
                preparing.shareBudget(memory);
                preparing.useSparseHits(sparseHits);
                preparing.setLodBias(getLodBias());
                preparing.startDiscovery(List.copyOf(models), catalog, !immediate);
            } catch (RuntimeException | Error failure) {
                releaseSessions();
                throw failure;
            }
            if (immediate) {
                finishPreparation(true, profiler);
            }
        }

        private void finishPreparation(boolean wait, AppProfiler profiler) {
            if (profiler != null) {
                profiler.appSubStep("VirtualTextureAppState", "FinishDiscovery");
            }
            VirtualTextures candidate = preparing;
            try {
                if (!candidate.finishDiscovery(wait)) {
                    return;
                }
                for (Spatial model : models) {
                    candidate.configureTerrain(model, pageSize);
                }
                if (!candidate.fitsDevice(application.getRenderer())) {
                    if (policy != null) {
                        models.forEach(policy::restoreModel);
                    }
                    releaseSessions();
                    return;
                }
                if (policy != null) {
                    for (Spatial model : models) {
                        policy.checkBindings(model, candidate);
                    }
                }
                if (candidate.hasBindings()) {
                    candidate.setPageOverlayEnabled(pageOverlayEnabled);
                    candidate.attach(view);
                    session = candidate;
                } else {
                    candidate.close();
                }
                preparing = null;
            } catch (RuntimeException | Error failure) {
                releaseSessions();
                throw failure;
            }
        }

        private void releaseSessions() {
            if (preparing != null) {
                preparing.close();
                preparing = null;
            }
            if (session != null) {
                session.close();
                session = null;
            }
        }

        void close() {
            releaseSessions();
            for (Spatial root : roots) {
                root.removeSceneChangeListener(listener);
            }
            roots.clear();
            models = Collections.emptySet();
            dirty = true;
        }
    }
}
