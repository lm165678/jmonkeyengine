package com.jme3.scene.plugins.sdf;

import com.jme3.app.Application;
import com.jme3.app.state.BaseAppState;
import com.jme3.material.Material;
import com.jme3.renderer.Caps;
import com.jme3.renderer.Limits;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Spatial;
import java.util.Objects;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Camera-centered software-traced dynamic diffuse lighting. The default
 * mode uses the first hit only. Increase
 * {@link SDFGISettings#setBounceCount(int)} to add diffuse continuations.
 * By default {@link SDFGISettings#setCachedBounces(boolean)} replaces the
 * continuation with order-limited irradiance from completed probe batches.
 * Put jme3-plugins and its service provider on the runtime classpath. Set
 * {@code sdfgi.enabled=true} in Render/project.properties to attach this state
 * before simpleInitApp. Scene-specific properties saved with
 * {@link com.jme3.post.WorldSettings#setSdfGiOverrides(Properties)} take
 * precedence while that world is active. When a scene alone opts in, the
 * automatic state initializes on the update after selection and detaches
 * on unload. Manually disabling this temporary state keeps it accessible
 * until the scene opts out or is unloaded. A later scene can opt in again.
 * Without either opt-in the original rendering path is retained.
 * Explicitly constructed states do not follow the application's world.
 *
 * <p>Use a desktop compute-capable viewport, rigid models carrying matching
 * {@link SdfVolume} and {@link SurfaceBakeData} for optional cards, and
 * PBRLighting, Lighting or built-in terrain receivers. Both Forward and
 * deferred views share the same probe grid.
 * Forward draws, including alpha-blended surfaces, evaluate GI at full
 * resolution. GPU near fields trace resident opaque rigid meshes. Enabling
 * near cards prefers compatible baked cards, with mesh material for unbaked
 * local objects. Streaming worlds with near cards retain their proxy index.
 * CPU far composition is opt-in. A scene without card sources skips it.
 * A rejected GPU near snapshot disables the GI receiver until a valid
 * snapshot is available. It never starts CPU near composition automatically.
 * By default, all GPU near hits use mesh material.
 * This stores one UV0 sample per triangle, tinted by the material's diffuse
 * and emissive factors, with geometric normals. Terrain layers are not
 * composited by this CPU sampling path. With
 * {@link SDFGISettings#setShaderVoxelization(boolean)} the GPU assembles
 * triangle pages. Material draws refine colors in the default three-axis
 * mode. {@link SDFGISettings#setTriangleColor(boolean)} selects a single
 * centroid color. Both GPU modes evaluate the terrain layer blend.
 * TerrainQuad strips use a shared grid
 * of up to 16 by 16 cells per patch, independent of render LOD and stitching.
 * Position edits invalidate the mesh snapshot. Ordinary strips use their
 * base topology without degenerate connectors. CPU-readable BC1/2/3 and
 * ImageRaster formats are sampled at snapshot time. Missing UVs or unsupported
 * textures retain constant factors. Large triangles can lose detail. CPU
 * levels always require bakes. The near budget policy selects or rejects
 * meshes before upload.
 * Lightmaps and existing dynamic baked probe bindings take precedence.
 * Up to eight punctual or directional lights and the first enabled diffuse
 * sky illuminate hits. Distant sky reflections use the probe hemisphere
 * visibility with a smooth fade at small openings. This estimate does not
 * trace the mirror direction. Turning off bounce occlusion leaves sky
 * masking active. Visibility, contact bias and six-card coverage are
 * approximate. Each probe cascade needs
 * another 3.44 MiB of update history. The receiver reads the prefiltered
 * irradiance atlas. See jme3test.sdf.TestSdfGi.
 *
 * <pre>{@code
 * // 第一步：在 simpleInitApp 中获取自动挂载的状态，或手动绑定本视口。
 * SDFGIAppState gi = stateManager.getState(SDFGIAppState.class);
 * if (gi == null) {
 *     SDFGISettings options = new SDFGISettings();
 *     options.setEnabled(true);
 *     gi = new SDFGIAppState(rootNode, viewPort, options);
 *     stateManager.attach(gi);
 * }
 * // 第二步：载入已烘焙距离与表面属性的场景。相机周围的网格自动滚动。
 * rootNode.attachChild(assetManager.loadModel("Scenes/Baked.j3o"));
 * gi.setMaxProbesPerFrame(256);
 * gi.setRaysPerProbe(64);
 * // 可选：分别开启体素可见性、GPU 距离场、异步远场和方向光 SDF 阴影。
 * // 同时开启时近两级由 GPU 生成，最远级用 CPU。默认仅关闭方向光距离场阴影。
 * SDFGISettings live = gi.getEffectiveSettings();
 * live.setVoxelOcclusion(true);
 * // 在渲染线程切换近景为 GPU 距离场，保留六向卡片和 CPU 远景。
 * live.setGpuDistanceField(true);
 * // 独立网格的格长逐级翻倍。用模式 4 检查远处覆盖，越界射线保持未知。
 * live.setSharedVoxelization(false);
 * // 每次更新仍发射 64 条射线。相邻两次更新交错采样，融合后过滤漫反射。
 * live.setHysteresis(0.9f); // 设为 0 停止交错和历史融合
 * live.setSurfaceCards(true); // false 时 GPU 近景改用网格颜色和自发光
 * live.setFarField(true); // false 时跳过第三级 CPU 合并和远景卡片
 * live.setAsyncFarField(true);
 * live.setSdfShadows(true);
 * gi.setSettings(live);
 * // 可选：用异步 GPU 计时微调更新量，0 恢复固定预算。
 * gi.setGpuTargetMs(0.7f);
 * // 第三步：调试间接光并冻结更新，正常游戏恢复为模式 0 和 false。
 * gi.setDebugMode(1);
 * gi.setFrozen(true);
 * gi.setFrozen(false);
 * gi.setDebugMode(0);
 * // 第四步：恢复初始设置，或关闭并立即撤下渲染资源。
 * gi.clearOverrides();
 * gi.setEnabled(false);
 * }</pre>
 * All mutations belong on the application thread between frames. Use
 * Application.enqueue from other threads. Each viewport has one owner.
 * Disable or detach before destroying its renderer. Re-enabling starts cold.
 */
public final class SDFGIAppState extends BaseAppState {
    private final Spatial root;
    private final ViewPort view;
    private final SDFGISettings defaults;
    private SDFGISettings sceneDefaults;
    private boolean manuallyDisabled;
    private SDFGISettings settings;
    private SdfGiProcessor processor;
    private String inactive = "Disabled";
    private int debugMode;
    private Material distanceDebugMaterial;
    private boolean frozen;

    public SDFGIAppState(Spatial root, ViewPort view, SDFGISettings settings) {
        this.root = Objects.requireNonNull(root);
        this.view = Objects.requireNonNull(view);
        this.defaults = new SDFGISettings(settings);
        this.settings = new SDFGISettings(settings);
        setEnabled(settings.isEnabled());
    }

    /** Hardware gate for probe updates and the Forward and deferred receivers. */
    public static boolean isSupported(Renderer renderer) {
        var caps = renderer.getCaps();
        return (caps.contains(Caps.ComputeShader) || caps.contains(Caps.OpenGL43))
                && caps.contains(Caps.ShaderStorageBufferObject)
                && caps.contains(Caps.HalfFloatColorBufferRGBA)
                && renderer.getLimits().getOrDefault(Limits.FragmentTextureUnits, 0) >= 16;
    }

    @Override
    protected void initialize(Application app) {
        // Allocation waits for a supported active viewport.
    }

    @Override
    protected void onEnable() {
        if (!isSupported(getApplication().getRenderer())) {
            inactive = "Requires desktop compute, SSBO, RGBA16F and 16 texture units";
            return;
        }
        for (var existing : view.getProcessors()) {
            if (existing instanceof SdfGiProcessor) {
                inactive = "Another SDFGI state owns this viewport";
                return;
            }
        }
        processor = new SdfGiProcessor(this, root, view, getApplication().getAssetManager());
        view.addProcessor(processor);
    }

    @Override
    protected void onDisable() {
        if (processor != null) {
            view.removeProcessor(processor);
            processor = null;
        }
        inactive = "Disabled";
    }

    @Override
    protected void cleanup(Application app) {
        // onDisable removes the processor and releases all borrowed bindings.
    }

    /**
     * Installs a copy between frames on the application thread. Layout and
     * streaming source changes rebuild the field. A material sampling change
     * alone refreshes the mesh voxels while keeping the probe atlas visible.
     */
    public void setSettings(SDFGISettings value) {
        boolean changeCache = value.cachedOrders() != settings.cachedOrders();
        boolean changeSampling = value.isGpuDistanceField()
                && (value.isShaderVoxelization() != settings.isShaderVoxelization()
                || value.isIncrementalTransforms() != settings.isIncrementalTransforms()
                || (value.isShaderVoxelization() && value.isTriangleColor() != settings.isTriangleColor()));
        boolean resize = value.getBaseProbeSpacing() != settings.getBaseProbeSpacing()
                || value.effectiveMinCellSize() != settings.effectiveMinCellSize()
                || value.effectiveGpuGridSize() != settings.effectiveGpuGridSize()
                || value.getEffectiveGpuDistanceFieldCascades() != settings.getEffectiveGpuDistanceFieldCascades()
                || value.getVisibilityGridSize() != settings.getVisibilityGridSize()
                || value.isHalfVisibility() != settings.isHalfVisibility()
                || value.getPropagationCells() != settings.getPropagationCells()
                || value.isUseOcclusion() != settings.isUseOcclusion()
                || value.getYScale() != settings.getYScale()
                || value.getUpdateFrames() != settings.getUpdateFrames()
                || value.useHalfJumpFlood() != settings.useHalfJumpFlood()
                || value.isGpuDistanceField() != settings.isGpuDistanceField()
                || value.isSurfaceCards() != settings.isSurfaceCards()
                || value.getNearBudgetPolicy() != settings.getNearBudgetPolicy()
                || value.getVoxelLodBias() != settings.getVoxelLodBias()
                || value.useSharedVoxelization() != settings.useSharedVoxelization()
                || value.isFarField() != settings.isFarField()
                || value.isAsyncFarField() != settings.isAsyncFarField()
                || value.getProbeCascades() != settings.getProbeCascades()
                || !value.getWorldIndex().equals(settings.getWorldIndex())
                || value.getStreamMiB() != settings.getStreamMiB();
        settings = new SDFGISettings(value);
        if (isInitialized() && processor != null) {
            if (resize) {
                processor.release();
            } else {
                if (changeSampling) {
                    processor.changeVoxelSampling();
                }
                if (changeCache) {
                    processor.changeBounceCache(settings.cachedOrders());
                }
            }
        }
        setEnabled(settings.isEnabled());
    }

    /** Returns an independent copy including the current manual enable flag. */
    public SDFGISettings getEffectiveSettings() {
        SDFGISettings copy = new SDFGISettings(settings);
        copy.setEnabled(isEnabled());
        return copy;
    }

    SDFGISettings settings() {
        return settings;
    }

    /** Restores the active scene's settings or the constructor snapshot for manual states. */
    public void clearOverrides() {
        manuallyDisabled = false;
        setSettings(sceneDefaults == null ? defaults : sceneDefaults);
    }

    // Keep an explicitly paused state reachable for as long as it is requested.
    boolean needsAutomaticState() {
        return defaults.isEnabled() || (sceneDefaults != null && sceneDefaults.isEnabled());
    }

    void applySceneOverrides(Properties overrides) {
        boolean inherit = overrides == null || overrides.isEmpty();
        if (inherit && sceneDefaults == null) {
            return;
        }
        // A game may have disabled the state while an enabled world was active.
        // Retain that choice even across worlds that also request the off state.
        if (isEnabled() || (sceneDefaults == null ? defaults : sceneDefaults).isEnabled()) {
            manuallyDisabled = !isEnabled();
        }
        sceneDefaults = null;
        if (!inherit) {
            try {
                sceneDefaults = defaults.withOverrides(overrides);
            } catch (IllegalArgumentException ex) {
                Logger.getLogger(SDFGIAppState.class.getName()).log(Level.WARNING,
                        "Invalid scene SDFGI overrides. Restoring project settings.", ex);
            }
        }
        SDFGISettings next = sceneDefaults == null ? defaults : sceneDefaults;
        if (!needsAutomaticState()) {
            // End the scene-only lifetime before the provider detaches this state.
            manuallyDisabled = false;
        } else if (manuallyDisabled) {
            next = new SDFGISettings(next);
            next.setEnabled(false);
        }
        setSettings(next);
    }

    /** Changes the per-frame workgroup budget without reallocating history. */
    public void setMaxProbesPerFrame(int probes) {
        settings.setMaxProbesPerFrame(probes);
    }

    /** See {@link SDFGISettings#setGpuTargetMs(float)}. */
    public void setGpuTargetMs(float milliseconds) {
        settings.setGpuTargetMs(milliseconds);
    }

    /** Last submitted ray budget, zero if no update has been submitted. */
    public int getLastProbeCount() {
        return processor == null ? 0 : processor.lastCount();
    }

    /** Latest asynchronous field update sample in ms, or -1 without feedback. */
    public float getLastUpdateMs() {
        return processor == null ? -1f : processor.lastUpdateMs();
    }

    /** Changes the samples per workgroup. Each updated slot starts a new pair. */
    public void setRaysPerProbe(int rays) {
        settings.setRaysPerProbe(rays);
    }

    /**
     * Changes the gain for bounced light and visible diffuse sky inside the
     * field on the application thread. Positive gain preserves sky occlusion
     * and specular gain. Zero releases the field at the next view update.
     * @param intensity gain in [0, 16], default 1
     */
    public void setIntensity(float intensity) {
        settings.setIntensity(intensity);
    }

    /**
     * Enable runtime voxel visibility for rigid meshes of resident SDF roots.
     * Enabled by default. Changed blocks (4 or 8 cells per axis, depending
     * on the configured visibility resolution) propagate visibility from
     * their corners through air. Solid cells receive from their facing side
     * only. The receiver still reads two filtered visibility texels per
     * cascade. Missing mesh data or a triangle budget overflow retains the
     * moment receiver. Both paths use a same-side diffuse estimate when
     * visibility is unreliable. Check thin walls at the chosen spacing.
     * Switch on the render thread. Freeze holds the probe grid and lighting.
     * When returning to moments without a layout change, the last voxel
     * receiver remains active until the normal update budget has covered
     * the live probes. Debug mode 7 shows the partial moment data directly.
     * <pre>{@code
     * // 第一步：在已开启 SDFGI 的应用中取状态，开启运行时体素遮挡。
     * SDFGIAppState gi = stateManager.getState(SDFGIAppState.class);
     * gi.setFrozen(false);
     * gi.setVoxelOcclusion(true);
     * // 第二步：用模式 8 查看格子，后续帧改为 3 比较可见性。
     * gi.setDebugMode(8);
     * // 第三步：恢复正常画面和原有距离矩遮挡。
     * gi.setDebugMode(0);
     * gi.setVoxelOcclusion(false);
     * }</pre>
     */
    public void setVoxelOcclusion(boolean enabled) {
        if (settings.isVoxelOcclusion() != enabled) {
            SDFGISettings next = getEffectiveSettings();
            next.setVoxelOcclusion(enabled);
            setSettings(next);
        }
    }

    /**
     * Shares near-field triangle processing between distance and visibility
     * generation with either near surface source. Off by default. With GPU
     * distances or voxel occlusion disabled, non-unit Y scale or 128-cubed
     * visibility, the request is retained without
     * changing the active path.
     * Switching the active layout rebuilds the field on the next view update.
     * Call between frames on the application thread.
     * <pre>{@code
     * // 第一步：在已挂载 SDFGI 的应用中保存当前配置。
     * SDFGIAppState gi = stateManager.getState(SDFGIAppState.class);
     * SDFGISettings saved = gi.getEffectiveSettings();
     * // 第二步：开启近景 GPU 距离场、体素遮挡和共享体素化，沿用当前卡片开关。
     * SDFGISettings trial = new SDFGISettings(saved);
     * trial.setGpuDistanceField(true);
     * trial.setVoxelOcclusion(true);
     * trial.setVisibilityGridSize(64);
     * trial.setSharedVoxelization(true);
     * gi.setSettings(trial);
     * // 第三步：待探针收敛后单独关闭共享做对照，比较结束后再恢复原配置。
     * gi.setSharedVoxelization(false);
     * gi.setSettings(saved);
     * }</pre>
     *
     * @param enabled true to request sharing, false for separate passes
     */
    public void setSharedVoxelization(boolean enabled) {
        if (settings.isSharedVoxelization() != enabled) {
            SDFGISettings next = getEffectiveSettings();
            next.setSharedVoxelization(enabled);
            setSettings(next);
        }
    }

    /**
     * Select a diagnostic between frames on the application thread.
     * Modes 0 through 7 show normal lighting (default), indirect, cascades,
     * visibility, coverage, relocation, irradiance and moments. Mode 8 shows
     * occupancy for visibility, even when using distance moments.
     * Mode 9 shows the two GPU distance grids (cyan then amber), whitening
     * samples as their distance increases up to half a cell diagonal.
     * Modes 10 through 12 show the mesh albedo, encoded world normal and
     * compressed emission in the same surface band. Magenta marks unresolved
     * owners. Unavailable GPU diagnostics leave lighting visible and report
     * the required settings in the status.
     * <pre>{@code
     * // 第一步：记录当前配置，选择近景 GPU 距离场和网格表面数据。
     * SDFGIAppState gi = stateManager.getState(SDFGIAppState.class);
     * SDFGISettings saved = gi.getEffectiveSettings();
     * SDFGISettings live = new SDFGISettings(saved);
     * live.setGpuDistanceField(true);
     * live.setSurfaceCards(false);
     * gi.setSettings(live);
     * // 第二步：查看距离场，后续帧分别用 10、11、12 检查颜色、法线和自发光。
     * gi.setDebugMode(9);
     * // 第三步：检查结束后在应用线程恢复正常画面和原配置。
     * gi.setDebugMode(0);
     * gi.setSettings(saved);
     * }</pre>
     *
     * @param mode diagnostic index from 0 to 12
     */
    public void setDebugMode(int mode) {
        if (mode < 0 || mode > 12) {
            throw new IllegalArgumentException("Invalid SDFGI debug mode");
        }
        debugMode = mode;
    }

    public int getDebugMode() {
        return debugMode;
    }

    /**
     * Override the mode 9 fullscreen material for a viewer. The scene binds
     * its current trace resources plus Inverse (rotation and projection only)
     * and Eye (world position). Only used while GPU distance mode is active.
     * Set on the render thread before a frame. Pass null to release the viewer
     * material and restore the built-in cells. Do not share across viewports.
     * <pre>{@code
     * // 第一步：在 SDK 预览中加载调试材质，使用已有的 GPU 近场。
     * Material preview = new Material(assetManager,
     *         "com/jme3/gde/core/scene/processors/sdf/NearSurface.j3md");
     * gi.setDistanceDebugMaterial(preview);
     * gi.setDebugMode(9);
     * // 第二步：退出预览时解除引用，恢复正常渲染。
     * gi.setDistanceDebugMaterial(null);
     * gi.setDebugMode(0);
     * }</pre>
     * @param material viewer-owned material, or null for the default
     */
    public void setDistanceDebugMaterial(Material material) {
        distanceDebugMaterial = material;
    }

    Material distanceDebugMaterial() {
        return distanceDebugMaterial;
    }

    /** Pauses updates, retaining the current grid and its original world position. */
    public void setFrozen(boolean frozen) {
        this.frozen = frozen;
    }

    public boolean isFrozen() {
        return frozen;
    }

    /** Invalidates all history on the next unfrozen update. */
    public void resetHistory() {
        if (processor != null) {
            processor.resetHistory();
        }
    }

    /** Current render-thread diagnostics. Does not read back the GPU. */
    public String getStatus() {
        return processor == null ? inactive : processor.status();
    }
}
