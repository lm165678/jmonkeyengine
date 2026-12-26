package com.jme3.scene.plugins.sdf;

import com.jme3.asset.AssetInfo;
import com.jme3.asset.AssetKey;
import com.jme3.asset.AssetManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.renderer.ProjectRenderSettings;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Project defaults for software-traced dynamic diffuse lighting. The application
 * state takes a copy. Editing this object alone never changes a live view.
 * A missing or malformed project uses disabled defaults. See {@link SDFGIAppState}
 * for requirements and lifecycle.
 * <pre>{@code
 * // 第一步：读取项目设置，默认不开启。下方属性也可直接写入 Render/project.properties。
 * SDFGISettings settings = SDFGISettings.load(assetManager);
 * settings.setEnabled(true);
 * settings.setBaseProbeSpacing(2f);
 * // 默认近景为 GPU 生成距离，CPU 卡片和远景需要手动开启。
 * settings.setGpuDistanceField(true);
 * settings.setSurfaceCards(false); // 默认使用网格材质，设为 true 可优先使用烘焙卡片。
 * settings.setFarField(true);
 * settings.setAsyncFarField(true);
 * settings.setVoxelOcclusion(true);
 * // 默认独立距离场每格 0.5 世界单位，GPU 近景每轴 128 格。
 * settings.setSharedVoxelization(false);
 * settings.setMinCellSize(0.5f);
 * settings.setGpuGridSize(128);
 * // 默认先在 64³ 传播，再按原始 128³ 表面精化。传 false 恢复全分辨率传播。
 * settings.setHalfJumpFlood(true);
 * // 可选：独立设置遮挡，128³ 精细格保留方向，64³ 负责传播。
 * // 关闭时沿表面扩大反弹光采样，天光和镜面反射仍检查天空开口。传 true 恢复。
 * settings.setUseOcclusion(true);
 * settings.setVisibilityGridSize(128);
 * settings.setHalfVisibility(true);
 * settings.setPropagationCells(0); // 0 全网格，默认限制为 6 格
 * // 按末级宽度匹配探针间距与首级距离格长。最后单改格长可独立调整精度。
 * settings.setProbeCascades(4);
 * settings.setMaxDistance(204.8f);
 * settings.setYScale(0.75f);
 * settings.setProbeBias(0.25f);
 * settings.setNormalBias(0.2f);
 * // 关闭平行光也能单独测试天光。场景 EnvironmentLight 必须已就绪，
 * // 开启 Enabled 和 Diffuse enabled，并将强度设为正值。
 * settings.setReadSkyLight(true);
 * // 默认只计算首个命中。改为 2 后启用第二次反弹缓存。
 * settings.setBounceCount(2);
 * settings.setBounceFeedback(0.33f);
 * settings.setIntensity(0.5f); // 覆盖区内的反弹光与漫反射天光减半。设回 1 恢复默认强度。
 * settings.setUpdateFrames(16); // 0 恢复每帧探针配额
 * settings.setConvergenceFrames(30); // 0 恢复历史权重
 * // 运行时通过应用线程调用 state.setSettings(settings)，布局变化会重建。
 * // 设回 0.5 和 128 恢复默认。启用共享体素化时保留设置并使用共享布局。
 * settings.setSdfShadows(false);
 * // 第二步：保留原有渲染配置，写入 sdfgi.enabled、sdfgi.baseProbeSpacing 等键。
 * Properties project = new Properties();
 * settings.writeTo(project);
 * // 第三步：应用线程上替换配置，或通过 clearOverrides 恢复挂载时的设置。
 * SDFGIAppState state = stateManager.getState(SDFGIAppState.class);
 * if (state != null) {
 *     state.setSettings(SDFGISettings.fromProperties(project));
 * }
 * }</pre>
 */
public final class SDFGISettings {
    /** Whole-mesh admission when the near voxel input exceeds 1,048,576 triangles. */
    public enum NearBudgetPolicy {
        /** Reject an over-budget GPU snapshot without switching to CPU. */
        Reject,
        /** Simplify distant geometry first, reject if all levels still exceed the budget. */
        ReduceLod,
        /** Also omit lower-priority whole geometries if necessary. May remove occluders. */
        Prioritize
    }

    private NearBudgetPolicy nearBudgetPolicy = NearBudgetPolicy.Prioritize;
    private boolean automaticVoxelLod = true;
    private int voxelLodBias;
    private boolean enabled;
    private boolean halfResolution;
    private boolean fastReconstruction;
    private boolean voxelOcclusion = true;
    private boolean sharedVoxelization;
    private boolean shaderVoxelization;
    private boolean triangleColor;
    private boolean incrementalTransforms = true;
    private boolean gpuDistanceField = true;
    private boolean asyncFarField = true;
    private boolean farField;
    private boolean surfaceCards;
    private boolean sdfShadows;
    private float gpuTargetMs;
    private String worldIndex = "";
    private int streamMiB = 128;
    private boolean linkProbeSpacing;
    private float baseProbeSpacing = 2f;
    private float minCellSize = 0.5f;
    private int gpuGridSize = 128;
    private int gpuDistanceFieldCascades = 2;
    private boolean linkDistanceFieldCascades;
    private boolean halfJumpFlood = true;
    private int visibilityGridSize = 128;
    private boolean halfVisibility = true;
    private int propagationCells = 6;
    private boolean useOcclusion = true;
    private boolean readSkyLight = true;
    private boolean unifiedSkySH = true;
    private boolean matchSkyIntensity;
    private boolean openBoundary;
    private boolean smoothDistanceTransition;
    private boolean automaticTraceSteps;
    private boolean cachedBounces = true;
    private int bounceCount = 1;
    private float bounceFeedback = 1f;
    private float probeBias = 0f;
    private float yScale = 1f;
    private int updateFrames = 0;
    private int convergenceFrames = 0;
    private int probeCascades = 3;
    private int maxProbesPerFrame = 256;
    private int raysPerProbe = 64;
    private float intensity = 1f;
    private float hysteresis = 0.9f;
    private float normalBias = 0.2f;
    private int maxTraceSteps = 32;

    public SDFGISettings() {
    }

    public SDFGISettings(SDFGISettings source) {
        enabled = source.enabled;
        halfResolution = source.halfResolution;
        fastReconstruction = source.fastReconstruction;
        voxelOcclusion = source.voxelOcclusion;
        sharedVoxelization = source.sharedVoxelization;
        shaderVoxelization = source.shaderVoxelization;
        triangleColor = source.triangleColor;
        incrementalTransforms = source.incrementalTransforms;
        gpuDistanceField = source.gpuDistanceField;
        asyncFarField = source.asyncFarField;
        farField = source.farField;
        surfaceCards = source.surfaceCards;
        nearBudgetPolicy = source.nearBudgetPolicy;
        automaticVoxelLod = source.automaticVoxelLod;
        voxelLodBias = source.voxelLodBias;
        sdfShadows = source.sdfShadows;
        gpuTargetMs = source.gpuTargetMs;
        worldIndex = source.worldIndex;
        streamMiB = source.streamMiB;
        linkProbeSpacing = source.linkProbeSpacing;
        baseProbeSpacing = source.baseProbeSpacing;
        minCellSize = source.minCellSize;
        gpuGridSize = source.gpuGridSize;
        gpuDistanceFieldCascades = source.gpuDistanceFieldCascades;
        linkDistanceFieldCascades = source.linkDistanceFieldCascades;
        halfJumpFlood = source.halfJumpFlood;
        visibilityGridSize = source.visibilityGridSize;
        halfVisibility = source.halfVisibility;
        propagationCells = source.propagationCells;
        useOcclusion = source.useOcclusion;
        readSkyLight = source.readSkyLight;
        unifiedSkySH = source.unifiedSkySH;
        matchSkyIntensity = source.matchSkyIntensity;
        openBoundary = source.openBoundary;
        smoothDistanceTransition = source.smoothDistanceTransition;
        automaticTraceSteps = source.automaticTraceSteps;
        cachedBounces = source.cachedBounces;
        bounceCount = source.bounceCount;
        bounceFeedback = source.bounceFeedback;
        probeBias = source.probeBias;
        yScale = source.yScale;
        updateFrames = source.updateFrames;
        convergenceFrames = source.convergenceFrames;
        probeCascades = source.probeCascades;
        maxProbesPerFrame = source.maxProbesPerFrame;
        raysPerProbe = source.raysPerProbe;
        intensity = source.intensity;
        hysteresis = source.hysteresis;
        normalBias = source.normalBias;
        maxTraceSteps = source.maxTraceSteps;
    }

    /** Reads one project using its own asset locators, including packaged assets. */
    public static SDFGISettings load(AssetManager assets) {
        return load(assets, false);
    }

    /**
     * Loads a project with a host preference for an absent voxelization key.
     * A saved true or false always wins. Does not write the asset or enable
     * RayFlux. Load on the asset-loading thread before applying scene overrides.
     * <pre>{@code
     * // 第一步：编辑器读取项目，缺省时预览 GPU 材质体素化。
     * SDFGISettings preview = SDFGISettings.load(assets, true);
     * // 第二步：合并场景的显式选择，在更新线程应用。
     * gi.setSettings(preview.withOverrides(world.getSdfGiOverrides()));
     * // 第三步：恢复应用默认值，缺省时使用 CPU 采样。
     * gi.setSettings(SDFGISettings.load(assets));
     * }</pre>
     * @param assets project asset manager, or null for an empty project
     * @param shaderDefault fallback for the absent sdfgi.shaderVoxelization property
     * @return independent settings snapshot
     */
    public static SDFGISettings load(AssetManager assets, boolean shaderDefault) {
        SDFGISettings fallback = new SDFGISettings();
        fallback.setShaderVoxelization(shaderDefault);
        if (assets == null) {
            return fallback;
        }
        try {
            AssetKey<?> key = new AssetKey<>(ProjectRenderSettings.ASSET);
            AssetInfo info = assets instanceof DesktopAssetManager
                    ? ((DesktopAssetManager) assets).locateOptionalAsset(key) : assets.locateAsset(key);
            if (info != null) {
                Properties project = new Properties();
                try (var reader = new InputStreamReader(info.openStream(), StandardCharsets.UTF_8)) {
                    project.load(reader);
                }
                project.putIfAbsent("sdfgi.shaderVoxelization", Boolean.toString(shaderDefault));
                return fromProperties(project);
            }
        } catch (IOException | RuntimeException error) {
            Logger.getLogger(SDFGISettings.class.getName()).log(Level.WARNING,
                    "Unable to load SDFGI settings. Leaving SDFGI disabled.", error);
        }
        return fallback;
    }

    /**
     * Resolves the explicit keys in a scene against this project snapshot.
     * Other entries retain their current values. The same validation rules
     * apply as when reading the project. Neither input is modified.
     * SimpleApplication performs this merge automatically for the active world.
     * For a manually managed viewport, apply a new snapshot on the application
     * thread when the world or its override version changes.
     * <pre>{@code
     * // 第一步：单独保存项目默认值，多个场景之间不要累积覆盖。
     * SDFGISettings project = SDFGISettings.load(assetManager);
     * // 第二步：独立预览使用当前场景参数，缺项继承项目。
     * WorldSettings world = scene.getControl(WorldSettings.class);
     * preview.setSettings(project.withOverrides(world == null ? null : world.getSdfGiOverrides()));
     * // 第三步：卸载场景后恢复项目设置。
     * preview.setSettings(project);
     * }</pre>
     *
     * @param overrides scene properties, null or empty to inherit all values
     * @return a validated, independent copy
     * @throws IllegalArgumentException if a known setting is invalid
     * @see com.jme3.post.WorldSettings#setSdfGiOverrides(Properties)
     */
    public SDFGISettings withOverrides(Properties overrides) {
        if (overrides == null || overrides.isEmpty()) {
            return new SDFGISettings(this);
        }
        Properties merged = new Properties();
        writeTo(merged);
        merged.putAll(overrides);
        return fromProperties(merged);
    }

    /** Parses a complete snapshot. Invalid values throw before applying any changes. */
    public static SDFGISettings fromProperties(Properties project) {
        SDFGISettings settings = new SDFGISettings();
        String flag = project.getProperty("sdfgi.enabled", "false").trim();
        if (!"true".equalsIgnoreCase(flag) && !"false".equalsIgnoreCase(flag)) {
            throw new IllegalArgumentException("Invalid sdfgi.enabled");
        }
        settings.setEnabled(Boolean.parseBoolean(flag));
        String half = project.getProperty("sdfgi.halfResolution", "false").trim();
        if (!"true".equalsIgnoreCase(half) && !"false".equalsIgnoreCase(half)) {
            throw new IllegalArgumentException("Invalid sdfgi.halfResolution");
        }
        settings.setHalfResolution(Boolean.parseBoolean(half));
        settings.setFastReconstruction(readSwitch(project, "sdfgi.fastReconstruction"));
        settings.setVoxelOcclusion(readSwitch(project, "sdfgi.voxelOcclusion", settings.voxelOcclusion));
        settings.setSharedVoxelization(readSwitch(project, "sdfgi.sharedVoxelization"));
        settings.setShaderVoxelization(readSwitch(project, "sdfgi.shaderVoxelization"));
        settings.setTriangleColor(readSwitch(project, "sdfgi.triangleColor"));
        settings.setIncrementalTransforms(readSwitch(project, "sdfgi.incrementalTransforms", true));
        settings.setLinkProbeSpacing(readSwitch(project, "sdfgi.linkProbeSpacing"));
        settings.setFarField(readSwitch(project, "sdfgi.farField", false));
        settings.setSurfaceCards(readSwitch(project, "sdfgi.surfaceCards", settings.isSurfaceCards()));
        settings.setNearBudgetPolicy(NearBudgetPolicy.valueOf(project.getProperty(
                "sdfgi.nearBudgetPolicy", NearBudgetPolicy.Prioritize.name()).trim()));
        settings.setAutomaticVoxelLod(Boolean.parseBoolean(project.getProperty("sdfgi.automaticVoxelLod", "true").trim()));
        settings.setVoxelLodBias(Integer.parseInt(project.getProperty("sdfgi.voxelLodBias", "0").trim()));
        settings.setGpuDistanceField(readSwitch(project, "sdfgi.gpuDistanceField", settings.gpuDistanceField));
        settings.setAsyncFarField(readSwitch(project, "sdfgi.asyncFarField", settings.asyncFarField));
        settings.setSdfShadows(readSwitch(project, "sdfgi.sdfShadows"));
        settings.setGpuTargetMs(Float.parseFloat(project.getProperty("sdfgi.gpuTargetMs", "0").trim()));
        settings.setWorldIndex(project.getProperty("sdfgi.worldIndex", ""));
        settings.setStreamMiB(Integer.parseInt(project.getProperty("sdfgi.streamMiB", "128").trim()));
        settings.setBaseProbeSpacing(Float.parseFloat(project.getProperty(
                "sdfgi.baseProbeSpacing", String.valueOf(settings.baseProbeSpacing)).trim()));
        settings.setMinCellSize(Float.parseFloat(project.getProperty(
                "sdfgi.minCellSize", String.valueOf(settings.minCellSize)).trim()));
        settings.setGpuDistanceFieldCascades(Integer.parseInt(project.getProperty(
                "sdfgi.gpuDistanceFieldCascades", "2").trim()));
        settings.setLinkDistanceFieldCascades(readSwitch(project, "sdfgi.linkDistanceFieldCascades"));
        settings.setGpuGridSize(Integer.parseInt(project.getProperty(
                "sdfgi.gpuGridSize", String.valueOf(settings.gpuGridSize)).trim()));
        settings.setHalfJumpFlood(readSwitch(project, "sdfgi.halfJumpFlood", settings.halfJumpFlood));
        settings.setVisibilityGridSize(Integer.parseInt(project.getProperty(
                "sdfgi.visibilityGridSize", String.valueOf(settings.visibilityGridSize)).trim()));
        settings.setHalfVisibility(readSwitch(project, "sdfgi.halfVisibility", settings.halfVisibility));
        settings.setPropagationCells(Integer.parseInt(project.getProperty(
                "sdfgi.propagationCells", String.valueOf(settings.propagationCells)).trim()));
        settings.setUseOcclusion(readSwitch(project, "sdfgi.useOcclusion", true));
        settings.setReadSkyLight(readSwitch(project, "sdfgi.readSkyLight", true));
        // Existing project snapshots always wrote sdfgi.enabled, even before the sky switch existed.
        // Respect their separate sky until the user opts in. New configurations start unified.
        settings.setUnifiedSkySH(readSwitch(project, "sdfgi.unifiedSkySH", project.getProperty("sdfgi.enabled") == null));
        settings.setMatchSkyIntensity(readSwitch(project, "sdfgi.matchSkyIntensity", false));
        settings.setOpenBoundary(readSwitch(project, "sdfgi.openBoundary", false));
        settings.setSmoothDistanceTransition(readSwitch(project, "sdfgi.smoothDistanceTransition", false));
        settings.setAutomaticTraceSteps(readSwitch(project, "sdfgi.automaticTraceSteps", false));
        settings.setCachedBounces(readSwitch(project, "sdfgi.cachedBounces", settings.cachedBounces));
        settings.setBounceCount(Integer.parseInt(project.getProperty(
                "sdfgi.bounceCount", String.valueOf(settings.bounceCount)).trim()));
        settings.setBounceFeedback(Float.parseFloat(project.getProperty(
                "sdfgi.bounceFeedback", String.valueOf(settings.bounceFeedback)).trim()));
        settings.setProbeBias(Float.parseFloat(project.getProperty(
                "sdfgi.probeBias", String.valueOf(settings.probeBias)).trim()));
        settings.setYScale(Float.parseFloat(project.getProperty(
                "sdfgi.yScale", String.valueOf(settings.yScale)).trim()));
        settings.setUpdateFrames(Integer.parseInt(project.getProperty(
                "sdfgi.updateFrames", String.valueOf(settings.updateFrames)).trim()));
        settings.setConvergenceFrames(Integer.parseInt(project.getProperty(
                "sdfgi.convergenceFrames", String.valueOf(settings.convergenceFrames)).trim()));
        settings.setProbeCascades(Integer.parseInt(project.getProperty(
                "sdfgi.probeCascades", String.valueOf(settings.probeCascades)).trim()));
        settings.setMaxProbesPerFrame(Integer.parseInt(project.getProperty(
                "sdfgi.maxProbesPerFrame", String.valueOf(settings.maxProbesPerFrame)).trim()));
        settings.setRaysPerProbe(Integer.parseInt(project.getProperty(
                "sdfgi.raysPerProbe", String.valueOf(settings.raysPerProbe)).trim()));
        settings.setIntensity(Float.parseFloat(project.getProperty(
                "sdfgi.intensity", String.valueOf(settings.intensity)).trim()));
        settings.setHysteresis(Float.parseFloat(project.getProperty(
                "sdfgi.hysteresis", String.valueOf(settings.hysteresis)).trim()));
        settings.setNormalBias(Float.parseFloat(project.getProperty(
                "sdfgi.normalBias", String.valueOf(settings.normalBias)).trim()));
        settings.setMaxTraceSteps(Integer.parseInt(project.getProperty(
                "sdfgi.maxTraceSteps", String.valueOf(settings.maxTraceSteps)).trim()));
        return settings;
    }

    private static boolean readSwitch(Properties project, String key) {
        return readSwitch(project, key, false);
    }

    private static boolean readSwitch(Properties project, String key, boolean fallback) {
        String value = project.getProperty(key, Boolean.toString(fallback)).trim();
        if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value)) {
            throw new IllegalArgumentException("Invalid " + key);
        }
        return Boolean.parseBoolean(value);
    }

    /** Changes only the SDFGI keys, preserving unrelated project settings. */
    public void writeTo(Properties project) {
        project.setProperty("sdfgi.enabled", String.valueOf(enabled));
        project.setProperty("sdfgi.halfResolution", String.valueOf(halfResolution));
        project.setProperty("sdfgi.fastReconstruction", String.valueOf(fastReconstruction));
        project.setProperty("sdfgi.voxelOcclusion", String.valueOf(voxelOcclusion));
        project.setProperty("sdfgi.sharedVoxelization", String.valueOf(sharedVoxelization));
        project.setProperty("sdfgi.shaderVoxelization", String.valueOf(shaderVoxelization));
        project.setProperty("sdfgi.triangleColor", String.valueOf(triangleColor));
        project.setProperty("sdfgi.incrementalTransforms", String.valueOf(incrementalTransforms));
        project.setProperty("sdfgi.farField", String.valueOf(farField));
        project.setProperty("sdfgi.surfaceCards", String.valueOf(surfaceCards));
        project.setProperty("sdfgi.nearBudgetPolicy", nearBudgetPolicy.name());
        project.setProperty("sdfgi.automaticVoxelLod", Boolean.toString(automaticVoxelLod));
        project.setProperty("sdfgi.voxelLodBias", Integer.toString(voxelLodBias));
        project.setProperty("sdfgi.gpuDistanceField", String.valueOf(gpuDistanceField));
        project.setProperty("sdfgi.asyncFarField", String.valueOf(asyncFarField));
        project.setProperty("sdfgi.sdfShadows", String.valueOf(sdfShadows));
        project.setProperty("sdfgi.gpuTargetMs", String.valueOf(gpuTargetMs));
        project.setProperty("sdfgi.worldIndex", worldIndex);
        project.setProperty("sdfgi.streamMiB", String.valueOf(streamMiB));
        project.setProperty("sdfgi.linkProbeSpacing", String.valueOf(linkProbeSpacing));
        project.setProperty("sdfgi.baseProbeSpacing", String.valueOf(baseProbeSpacing));
        project.setProperty("sdfgi.minCellSize", String.valueOf(minCellSize));
        project.setProperty("sdfgi.gpuDistanceFieldCascades", Integer.toString(gpuDistanceFieldCascades));
        project.setProperty("sdfgi.linkDistanceFieldCascades", Boolean.toString(linkDistanceFieldCascades));
        project.setProperty("sdfgi.gpuGridSize", String.valueOf(gpuGridSize));
        project.setProperty("sdfgi.halfJumpFlood", String.valueOf(halfJumpFlood));
        project.setProperty("sdfgi.visibilityGridSize", String.valueOf(visibilityGridSize));
        project.setProperty("sdfgi.halfVisibility", String.valueOf(halfVisibility));
        project.setProperty("sdfgi.propagationCells", String.valueOf(propagationCells));
        project.setProperty("sdfgi.useOcclusion", String.valueOf(useOcclusion));
        project.setProperty("sdfgi.readSkyLight", String.valueOf(readSkyLight));
        project.setProperty("sdfgi.unifiedSkySH", String.valueOf(unifiedSkySH));
        project.setProperty("sdfgi.matchSkyIntensity", String.valueOf(matchSkyIntensity));
        project.setProperty("sdfgi.openBoundary", String.valueOf(openBoundary));
        project.setProperty("sdfgi.smoothDistanceTransition", String.valueOf(smoothDistanceTransition));
        project.setProperty("sdfgi.automaticTraceSteps", String.valueOf(automaticTraceSteps));
        project.setProperty("sdfgi.cachedBounces", String.valueOf(cachedBounces));
        project.setProperty("sdfgi.bounceCount", String.valueOf(bounceCount));
        project.setProperty("sdfgi.bounceFeedback", String.valueOf(bounceFeedback));
        project.setProperty("sdfgi.probeBias", String.valueOf(probeBias));
        project.setProperty("sdfgi.yScale", String.valueOf(yScale));
        project.setProperty("sdfgi.updateFrames", String.valueOf(updateFrames));
        project.setProperty("sdfgi.convergenceFrames", String.valueOf(convergenceFrames));
        project.setProperty("sdfgi.probeCascades", String.valueOf(probeCascades));
        project.setProperty("sdfgi.maxProbesPerFrame", String.valueOf(maxProbesPerFrame));
        project.setProperty("sdfgi.raysPerProbe", String.valueOf(raysPerProbe));
        project.setProperty("sdfgi.intensity", String.valueOf(intensity));
        project.setProperty("sdfgi.hysteresis", String.valueOf(hysteresis));
        project.setProperty("sdfgi.normalBias", String.valueOf(normalBias));
        project.setProperty("sdfgi.maxTraceSteps", String.valueOf(maxTraceSteps));
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** Sets automatic startup. Default false. */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isHalfResolution() {
        return halfResolution;
    }

    /** @return whether the receiver requests runtime voxel visibility */
    public boolean isVoxelOcclusion() {
        return voxelOcclusion;
    }

    /**
     * Selects local mesh voxel visibility instead of distance moments. Default
     * true. See {@link SDFGIAppState#setVoxelOcclusion} for limits and usage.
     */
    public void setVoxelOcclusion(boolean value) {
        voxelOcclusion = value;
    }

    /** @return the shared voxelization request, retained even when a prerequisite is off */
    public boolean isSharedVoxelization() {
        return sharedVoxelization;
    }

    /**
     * Requests shared voxelization of near distances and visibility. Defaults
     * to false. Requires GPU near fields, voxel occlusion, a 64-cubed
     * visibility grid and a vertical scale of one.
     * The choice of surface cards or mesh materials remains independent.
     * See {@link SDFGIAppState#setSharedVoxelization(boolean)} for live switching.
     *
     * @param value true to request sharing, false to use independent passes
     */
    public void setSharedVoxelization(boolean value) {
        sharedVoxelization = value;
    }

    /** @return whether material shader voxelization is requested (default false) */
    public boolean isShaderVoxelization() {
        return shaderVoxelization;
    }

    /**
     * Selects material rasterization for the GPU mesh near field. Requires
     * GLSL 4.30 and fragment storage writes. Uses separate visibility grids.
     * The compute pass determines rigid surface coverage and samples UV0
     * at each triangle centroid. The Voxelization pass refines the selected
     * plane's diffuse color and emission. Cutouts use raster coverage.
     * Materials without this technique retain the compute result. Unsupported
     * devices use CPU triangle sampling. Transparent queues are excluded.
     * Card-only scenes retain their baked surfaces. The default is false.
     * Geometry, surface parameter and resident texture edits can rebuild a
     * snapshot. Temporary GiProbeSet receiver bindings do not change the
     * voxel surface and may be installed and restored every frame.
     * With stable inputs the renderer draws only on grid changes. Retained
     * cells skip writes, so time-driven vertex motion is sampled at refresh
     * time. Per-fragment sampling uses three orthographic projections.
     * Uncovered opaque cells retain the compute result. Cutouts can miss
     * subpixel detail. Each level reserves two 32-byte records per cell.
     * See {@link #setTriangleColor(boolean)} for the single-color option.
     * Set sdfgi.shaderVoxelization in project properties or change between
     * frames on the application thread. With an unchanged grid layout the
     * next live update rebuilds mesh voxels and refreshes existing probes
     * over their normal update budget. Frozen views defer this refresh.
     * Changing the effective shared grid layout still rebuilds the field.
     * <pre>{@code
     * // 第一步：保留原配置，在更新线程获取独立副本。
     * SDFGISettings saved = gi.getEffectiveSettings();
     * SDFGISettings trial = new SDFGISettings(saved);
     * // 第二步：开启网格近场，使用材质 Shader 写入体素。
     * trial.setGpuDistanceField(true);
     * trial.setSurfaceCards(false);
     * trial.setShaderVoxelization(true);
     * gi.setSettings(trial);
     * // 第三步：切回 CPU 采样，或恢复进入测试时的全部配置。
     * trial.setShaderVoxelization(false);
     * gi.setSettings(trial);
     * gi.setSettings(saved);
     * }</pre>
     * @param enabled true to request the Voxelization technique
     */
    public void setShaderVoxelization(boolean enabled) {
        shaderVoxelization = enabled;
    }

    /** @return the retained GPU triangle color preference, false by default */
    public boolean isTriangleColor() {
        return triangleColor;
    }

    /**
     * Selects one color per triangle in GPU voxelization. The options are
     * independent. CPU sampling ignores this preference. Rigid meshes use
     * UV0 centroid sampling and the same low mip and tint as the CPU path.
     * The CPU supplies mesh data and decodes the low mip once per source
     * texture per page. Compute evaluates per-triangle samples and transforms.
     * Layered terrain evaluates its material with a point per triangle at
     * snapshot time. Cutouts and wind use static triangle coverage in this
     * mode. Uncheck for material cutouts and per-fragment color.
     * Set sdfgi.triangleColor in project or scene properties, or switch on
     * the application thread between frames. In GPU mode the next live
     * update replaces the mesh snapshot and retains compatible probes.
     * <pre>{@code
     * // 第一步：保留原配置，打开 GPU 网格近场。
     * SDFGISettings saved = gi.getEffectiveSettings();
     * SDFGISettings trial = new SDFGISettings(saved);
     * trial.setGpuDistanceField(true);
     * trial.setShaderVoxelization(true);
     * // 第二步：在 GPU 上按三角形重心取色，地形仍混合各层。
     * trial.setTriangleColor(true);
     * gi.setSettings(trial);
     * // 第三步：恢复逐片元采样，或恢复原设置。
     * trial.setTriangleColor(false);
     * gi.setSettings(trial);
     * gi.setSettings(saved);
     * }</pre>
     * @param enabled true for one color per triangle
     */
    public void setTriangleColor(boolean enabled) {
        triangleColor = enabled;
    }

    /** @return whether rigid near-field transform updates are requested */
    public boolean isIncrementalTransforms() {
        return incrementalTransforms;
    }

    /**
     * Reuse GPU triangle pages for rigid placements and eligible mesh edits. Enabled by
     * default. Requires GPU near fields and one color per triangle.
     * In a fixed near-only window without cards or streaming, additions and
     * removals of ordinary opaque triangle geometries can reuse empty ranges.
     * Budget changes, incompatible meshes, a page layout change or exhausted
     * ordering bits fall back to a new snapshot. With five or more independent GPU fields, fixed
     * voxel LOD and no cards or stream, bounded scenes cache mesh inputs
     * and reuse GPU pages as the camera moves. This trades extra resident
     * memory for fewer snapshot rebuilds. Larger or unsupported catalogs
     * retain the camera-local selection. The per-object
     * {@link com.jme3.scene.Spatial#setRayFluxMode} policy separately determines
     * whether motion invalidates retained cells. Static placements still
     * update resident triangle transforms for future scrolls. Without the
     * patch path, a static transform refreshes the mesh snapshot on demand.
     * Set sdfgi.incrementalTransforms in project or scene properties, or apply
     * a copy on the application thread between frames.
     * <pre>{@code
     * // 第一步：复制当前配置，开启 GPU 近场和每三角形单色。
     * SDFGISettings trial = new SDFGISettings(original);
     * trial.setGpuDistanceField(true);
     * trial.setShaderVoxelization(true);
     * trial.setTriangleColor(true);
     * // 第二步：在渲染线程帧间启用增量更新。
     * trial.setIncrementalTransforms(true);
     * trial.setFarField(false);
     * trial.setSurfaceCards(false);
     * gi.setSettings(trial);
     * // 第三步：在应用更新线程将移动遮挡物设为 Dynamic，保留其他物体的槽位。
     * crate.setRayFluxMode(com.jme3.scene.RayFluxMode.Dynamic);
     * rootNode.attachChild(crate);
     * // 第四步：在后续帧移除该物体。关闭增量更新可恢复完整快照路径。
     * crate.removeFromParent();
     * crate.setRayFluxMode(com.jme3.scene.RayFluxMode.Inherit);
     * // 第五步：测试结束后恢复原配置。
     * gi.setSettings(original);
     * }</pre>
     * @param enabled true to update eligible placements and membership in place
     */
    public void setIncrementalTransforms(boolean enabled) {
        incrementalTransforms = enabled;
    }

    boolean useSharedVoxelization() {
        return !shaderVoxelization && !linkProbeSpacing && sharedVoxelization && gpuDistanceField && voxelOcclusion
                && visibilityGridSize == 64 && yScale == 1f;
    }

    /** @return the requested gpuDistanceField switch, true by default */
    public boolean isGpuDistanceField() {
        return gpuDistanceField;
    }

    /**
     * Use GPU jump flooding for resident rigid mesh data. Enabled by default.
     * With automatic sizing the independent closest grid targets 0.25 world units per
     * voxel, clamped to four through eight voxels per base probe spacing.
     * Each subsequent level doubles the span. Explicit CPU mode and the optional
     * outer level use 64 cells per axis regardless of the GPU resolution.
     * Shared voxelization keeps the two-to-one visibility layout.
     * See {@link SDFGIAppState} for switching and fallback.
     */
    public void setGpuDistanceField(boolean value) {
        gpuDistanceField = value;
    }

    /** @return the requested asyncFarField switch, true by default */
    public boolean isAsyncFarField() {
        return asyncFarField;
    }

    /**
     * Compose distant CPU field updates on a single worker. First use and
     * teleports remain synchronous. See {@link SDFGIAppState} for usage.
     */
    public void setAsyncFarField(boolean value) {
        asyncFarField = value;
    }


    /** @return whether the optional CPU far field and its cards are requested (default false) */
    public boolean isFarField() {
        return farField;
    }

    /** Enable the baked third CPU level when fewer than three GPU levels are active. */
    public void setFarField(boolean value) {
        farField = value;
    }

    /** @return whether GPU near hits should use the baked surface cards (default false) */
    public boolean isSurfaceCards() {
        return surfaceCards;
    }

    /**
     * Enable to prefer baked surface cards for GPU near hits. In local scenes,
     * unbaked opaque rigid meshes automatically use their own material. The
     * far field resumes when baked sources return. Explicit streaming indices
     * retain proxy-backed card selection. The default (false) uses colors and
     * emission from CPU-readable UV0 textures and material multipliers.
     * Mesh hits distinguish the direct diffuse response of Lighting.j3md
     * from the Lambert-normalized PBR response. CPU levels always use cards
     * with the Lambert convention. See {@link SDFGIAppState} for fallbacks.
     */
    public void setSurfaceCards(boolean value) {
        surfaceCards = value;
    }

    /** @return the near triangle policy, Prioritize by default */
    public NearBudgetPolicy getNearBudgetPolicy() {
        return nearBudgetPolicy;
    }

    /**
     * Selects how the voxel snapshot handles excess triangles. ReduceLod and Prioritize
     * first simplify distant meshes. No GPU failure starts CPU near composition. CPU distance fields need available
     * baked surfaces for lighting. Prioritize can omit geometry and cause
     * light leaks, especially with large meshes that have no LODs.
     * Changes to a live view must be applied on the render thread.
     * <pre>{@code
     * // 第一步：复制当前配置，保留其他渲染参数。
     * SDFGISettings saved = gi.getEffectiveSettings();
     * SDFGISettings trial = new SDFGISettings(saved);
     * // 第二步：仅为体素化选择较粗的索引，超预算时优先保留近处的完整物体。
     * trial.setVoxelLodBias(1);
     * trial.setNearBudgetPolicy(SDFGISettings.NearBudgetPolicy.Prioritize);
     * gi.setSettings(trial);
     * // 第三步：观察状态和遮挡后恢复原配置。
     * gi.setSettings(saved);
     * }</pre>
     * @param policy non-null strategy, stored as sdfgi.nearBudgetPolicy
     */
    public void setNearBudgetPolicy(NearBudgetPolicy policy) {
        nearBudgetPolicy = java.util.Objects.requireNonNull(policy);
    }

    /** @return whether the near mesh budget policy is enabled (default true) */
    public boolean isAutomaticVoxelLod() {
        return automaticVoxelLod;
    }

    /**
     * Enables budget-based admission. When disabled all eligible triangles at
     * the requested bias are rasterized in bounded GPU batches. This uses more
     * memory and may increase update times. Neither mode opts into CPU fields.
     * Apply a copy on the render thread. Existing views rebuild their snapshot.
     * <pre>{@code
     * // 第一步：备份当前配置。
     * SDFGISettings saved = gi.getEffectiveSettings();
     * SDFGISettings trial = new SDFGISettings(saved);
     * // 第二步：取消总面数限制，手动偏移对两种模式均有效。
     * trial.setAutomaticVoxelLod(false);
     * trial.setVoxelLodBias(1);
     * gi.setSettings(trial);
     * // 第三步：测试后恢复原设置。
     * gi.setSettings(saved);
     * }</pre>
     * @param enabled stored as sdfgi.automaticVoxelLod
     */
    public void setAutomaticVoxelLod(boolean enabled) {
        automaticVoxelLod = enabled;
    }

    /** @return the requested minimum voxel LOD, zero by default */
    public int getVoxelLodBias() {
        return voxelLodBias;
    }

    /**
     * Zero retains the original base mesh. Positive values request the
     * additional levels after automatic selection, clamped to the last usable LOD.
     * No draw packet, source mesh or Geometry LOD is changed.
     * @param bias nonnegative integer, stored as sdfgi.voxelLodBias
     * @see #setNearBudgetPolicy(NearBudgetPolicy)
     */
    public void setVoxelLodBias(int bias) {
        if (bias < 0) {
            throw new IllegalArgumentException("Negative voxel LOD bias");
        }
        voxelLodBias = bias;
    }

    /** @return the requested sdfShadows switch, false by default */
    public boolean isSdfShadows() {
        return sdfShadows;
    }

    /** Trace directional shadows in the local SDF on supported receivers. See {@link SDFGIAppState} for usage. */
    public void setSdfShadows(boolean value) {
        sdfShadows = value;
    }


    public float getGpuTargetMs() {
        return gpuTargetMs;
    }

    /**
     * Optional GPU update time target in milliseconds, excluding screen reconstruction.
     * Zero (default) or unavailable timestamp queries retain the fixed work budget.
     * This is a soft target. The configured maximum probe count always applies.
     */
    public void setGpuTargetMs(float value) {
        if (!Float.isFinite(value) || value < 0f || value > 16f) {
            throw new IllegalArgumentException("sdfgi.gpuTargetMs must be in [0, 16]");
        }
        gpuTargetMs = value;
    }

    public String getWorldIndex() {
        return worldIndex;
    }

    /** Optional GI-only proxy index asset key. Empty uses only the attached scene. */
    public void setWorldIndex(String value) {
        String key = value.trim().replace('\\', '/');
        if (key.startsWith("/") || key.contains(":") || key.contains("../") || key.equals("..")
                || key.endsWith("/..") || key.indexOf(0) >= 0) {
            throw new IllegalArgumentException("Expected a relative GI index asset key");
        }
        worldIndex = key;
    }

    public int getStreamMiB() {
        return streamMiB;
    }

    /** CPU proxy content reservation in MiB, independent of GPU pools and game models. */
    public void setStreamMiB(int value) {
        if (value < 8 || value > 4096) {
            throw new IllegalArgumentException("sdfgi.streamMiB must be in [8, 4096]");
        }
        streamMiB = value;
    }

    /**
     * Requests half-width, half-height deferred evaluation. Full resolution is
     * the default and always applies to Forward draws, including transparency.
     */
    public void setHalfResolution(boolean value) {
        halfResolution = value;
    }

    /** @return whether fast deferred reconstruction is requested, independent of the legacy half-size setting */
    public boolean isFastReconstruction() {
        return fastReconstruction;
    }

    /**
     * Optimizes the deferred GI receiver at the selected resolution.
     * Disabled by default. Full resolution still evaluates every receiver,
     * using the eight cell corners instead of a wider diffuse recovery kernel.
     * This can change shading at dark contacts.
     * At half resolution thin edges can borrow light from nearby surfaces.
     * Forward draws and debug views retain the regular receiver. Without two
     * spare texture units deferred GI uses the full-resolution variant.
     * The {@code sdfgi.halfResolution} preference is preserved when switching.
     * Set {@code sdfgi.fastReconstruction=true} in Render/project.properties
     * or apply a copy on the application thread between frames.
     * <pre>{@code
     * // 第一步：保存当前配置，在副本上启用快速重建。
     * SDFGISettings saved = gi.getEffectiveSettings();
     * SDFGISettings trial = new SDFGISettings(saved);
     * trial.setFastReconstruction(true);
     * gi.setSettings(trial);
     * // 第二步：对比结束后恢复原来的分辨率和重建方式。
     * gi.setSettings(saved);
     * }</pre>
     * @param enabled true to opt in
     */
    public void setFastReconstruction(boolean enabled) {
        fastReconstruction = enabled;
    }

    /** @return effective horizontal probe spacing in world units */
    public float getBaseProbeSpacing() {
        return linkProbeSpacing ? 8f * effectiveMinCellSize() : baseProbeSpacing;
    }

    /** @return saved manual spacing, including while the eight-cell rule is active */
    public float getManualProbeSpacing() {
        return baseProbeSpacing;
    }

    /** @return whether spacing follows the finest cell size (default false) */
    public boolean isLinkProbeSpacing() {
        return linkProbeSpacing;
    }

    /**
     * Links horizontal probe spacing to eight distance cells. With automatic
     * cell size, use 0.125 world units for a spacing of one.
     * The shared grid has a different fixed ratio, so linking suspends sharing.
     * Disabling the link restores the saved spacing and sharing request.
     * Apply a changed snapshot on the application thread.
     * <pre>{@code
     * // 第一步：保留手动间距，选择最细体素边长。
     * SDFGISettings options = state.getEffectiveSettings();
     * options.setMinCellSize(0.25f);
     * // 第二步：启用联动，间距自动变为 2。
     * options.setLinkProbeSpacing(true);
     * state.setSettings(options);
     * // 第三步：取消联动并重新应用，恢复手动间距。
     * options.setLinkProbeSpacing(false);
     * state.setSettings(options);
     * }</pre>
     * @param value true to use eight cells per horizontal interval
     */
    public void setLinkProbeSpacing(boolean value) {
        linkProbeSpacing = value;
    }

    /** Sets the saved manual spacing (default 2). Dormant while linked. */
    public void setBaseProbeSpacing(float value) {
        if (!Float.isFinite(value) || value < 0.125f || value > 128f) {
            throw new IllegalArgumentException("sdfgi.baseProbeSpacing must be in [0.125, 128]");
        }
        baseProbeSpacing = value;
    }

    /** @return requested finest distance-field cell size, or zero for automatic sizing */
    public float getMinCellSize() {
        return minCellSize;
    }

    /**
     * Sets the finest distance-field pitch in world units on independent CPU
     * and GPU paths. Zero restores automatic sizing (half the probe spacing
     * on CPU, four to eight cells per probe interval on GPU). Shared
     * voxelization retains this request but uses its fixed ratio.
     * Smaller cells reduce coverage for a fixed grid. Probe spacing,
     * visibility resolution and the probe-relative normal bias remain separate
     * unless {@link #setLinkProbeSpacing(boolean)} links the horizontal spacing.
     * Apply the snapshot on the application thread as shown above.
     *
     * @param value zero for automatic sizing or a finite value in [0.015625, 64] (default 0.5)
     * @throws IllegalArgumentException if the value is outside this range
     */
    public void setMinCellSize(float value) {
        if (!Float.isFinite(value) || (value != 0f && (value < 0.015625f || value > 64f))) {
            throw new IllegalArgumentException("sdfgi.minCellSize must be 0 or in [0.015625, 64]");
        }
        minCellSize = value;
    }

    float effectiveMinCellSize() {
        if (linkProbeSpacing && minCellSize == 0f) {
            return 0.125f;
        }
        return useSharedVoxelization() ? 0f : minCellSize;
    }

    /** @return requested independent GPU distance-field resolution per axis */
    public int getGpuGridSize() {
        return gpuGridSize;
    }

    /**
     * Sets the number of distance cells per axis in each independent GPU
     * near cascade. At the same pitch, 128 doubles the span and stores eight
     * times as many cells. CPU and shared layouts stay at 64 and retain the
     * request for later use. Applying a changed layout rebuilds the field.
     *
     * @param value 64 or 128 (default)
     * @throws IllegalArgumentException if the value is unsupported
     */
    public void setGpuGridSize(int value) {
        if (value != 64 && value != 128) {
            throw new IllegalArgumentException("sdfgi.gpuGridSize must be 64 or 128");
        }
        gpuGridSize = value;
    }

    /** @return manual GPU distance level count, retained while linked (default 2) */
    public int getGpuDistanceFieldCascades() {
        return gpuDistanceFieldCascades;
    }

    /**
     * Sets the manual GPU distance level count. Each extra level doubles the
     * horizontal span at fixed pitch and adds a distance volume and seed storage.
     * The baked CPU far level occupies level 3 only when fewer than three GPU
     * levels are requested. The CPU-only layout is unchanged.
     * <pre>{@code
     * // 第一步，在渲染线程复制当前配置，保留现有场景选项。
     * SDFGISettings options = new SDFGISettings(state.getEffectiveSettings());
     * options.setGpuDistanceField(true);
     * options.setGpuDistanceFieldCascades(2);
     * // 第二步，固定最近一级精度，让两种级联同步扩展。
     * options.setProbeCascades(5);
     * options.setLinkProbeSpacing(true);
     * options.setMinCellSize(0.2f);
     * options.setLinkDistanceFieldCascades(true);
     * state.setSettings(options);
     * // 第三步，取消联动可恢复手动两级。改变级数会重建相关资源。
     * options.setLinkDistanceFieldCascades(false);
     * state.setSettings(options);
     * }</pre>
     * @param value number of GPU distance levels, 1 through 8
     */
    public void setGpuDistanceFieldCascades(int value) {
        if (value < 1 || value > 8) {
            throw new IllegalArgumentException("sdfgi.gpuDistanceFieldCascades must be in [1, 8]");
        }
        gpuDistanceFieldCascades = value;
    }

    /** @return whether GPU distance levels follow probe levels (default false) */
    public boolean isLinkDistanceFieldCascades() {
        return linkDistanceFieldCascades;
    }

    /**
     * Links counts only. Probe spacing and cell pitch are independent settings.
     * @param value true to follow probe cascades, false to restore the manual count
     */
    public void setLinkDistanceFieldCascades(boolean value) {
        linkDistanceFieldCascades = value;
    }

    /** @return GPU distance level count when the GPU near field is in use */
    public int getEffectiveGpuDistanceFieldCascades() {
        return linkDistanceFieldCascades ? probeCascades : gpuDistanceFieldCascades;
    }

    int effectiveGpuGridSize() {
        return gpuDistanceField && !useSharedVoxelization() ? gpuGridSize : 64;
    }

    /** @return the requested half-size jump flood setting, including when inactive */
    public boolean isHalfJumpFlood() {
        return halfJumpFlood;
    }

    /**
     * Propagate nearby seeds on a 64-cubed lattice before refining the independent
     * 128-cubed GPU fields. This can change the nearest seed at edges. Voxelization,
     * world coverage, visibility and the final distance textures retain their sizes.
     * CPU, shared and 64-cubed fields ignore the request. The default is true.
     * Apply the settings between frames to rebuild the fields after a switch.
     * @param enabled true for coarse propagation, false for full-size jumps
     */
    public void setHalfJumpFlood(boolean enabled) {
        halfJumpFlood = enabled;
    }

    boolean useHalfJumpFlood() {
        return halfJumpFlood && effectiveGpuGridSize() == 128;
    }

    /** @return visibility grid size (default 128) */
    public int getVisibilityGridSize() {
        return visibilityGridSize;
    }

    /**
     * Visibility cells per axis. 128 uses eight cells per probe interval and independent voxelization.
     * @param value requested visibility grid size
     */
    public void setVisibilityGridSize(int value) {
        if (value != 64 && value != 128) {
            throw new IllegalArgumentException("Invalid sdfgi.visibilityGridSize value " + value);
        }
        visibilityGridSize = value;
    }

    /** @return 64 → 128 visibility (default true) */
    public boolean isHalfVisibility() {
        return halfVisibility;
    }

    /**
     * Propagate visibility at 64 then resolve 128 with the fine surface mask.
     * @param value requested 64 → 128 visibility
     */
    public void setHalfVisibility(boolean value) {
        halfVisibility = value;
    }

    /** @return propagation cells (default 6) */
    public int getPropagationCells() {
        return propagationCells;
    }

    /**
     * GPU distance limit in cells (2–222). 0 covers the full grid. Larger values increase scroll work.
     * @param value requested propagation cells
     */
    public void setPropagationCells(int value) {
        if (value != 0 && (value < 2 || value > 222)) {
            throw new IllegalArgumentException("Invalid sdfgi.propagationCells value " + value);
        }
        propagationCells = value;
    }

    /** @return use occlusion (default true) */
    public boolean isUseOcclusion() {
        return useOcclusion;
    }

    /**
     * Weight diffuse return by visibility from voxels or distance moments.
     * Sparse samples with unlit neighbours borrow diffuse light along the
     * surface. The same falloff applies across cell boundaries. Blocked
     * paths attenuate this estimate when same-side lighting is missing.
     * With voxel visibility, well-connected neighbours reduce the influence
     * of probes with neither sky nor diffuse return. At contacts, signed
     * voxel faces reject sky from probes behind the adjoining surface.
     * Disable for a wider, smooth interpolation of same-side diffuse return
     * without cross-wall rejection. Light may cross thin dividers. Geometric
     * ray hits and sky occlusion still apply. Re-enable to restore
     * the default. Apply the snapshot on the application thread.
     * @param value whether to weight the diffuse return by visibility
     */
    public void setUseOcclusion(boolean value) {
        useOcclusion = value;
    }

    /** @return read sky light (default true) */
    public boolean isReadSkyLight() {
        return readSkyLight;
    }

    /**
     * Include environment diffuse illumination at ray hits. The light must
     * be ready, enabled, diffuse-enabled and have positive intensity.
     * Direct sky visibility at receivers is independent of this switch.
     * Disabling it also suspends unified integration and restores separate sky shading.
     * Narrow, grazing openings use an approximate one-spacing projection
     * at the receiver for diffuse sky only. Broad skies keep their probe
     * estimate and distant reflections use the original opening direction.
     * Escaping probe rays also steer diffuse sky color and reduce distant
     * reflections away from openings, without dimming local probes. Narrow
     * openings restore directional sky color while preserving luminance.
     * When the sky follows a directional light, the history test accounts
     * for that sun's diffuse energy as well as the projected sky. This keeps
     * near-black sky updates from repeatedly discarding direct-light history.
     * Static environment maps continue to use their own energy.
     * @param value requested read sky light
     */
    public void setReadSkyLight(boolean value) {
        readSkyLight = value;
    }

    /**
     * @return true to integrate escaping rays into probe RGB. New configurations
     * default to true. Older project snapshots with sdfgi.enabled but no
     * sdfgi.unifiedSkySH retain separate sky lighting until explicitly enabled.
     */
    public boolean isUnifiedSkySH() {
        return unifiedSkySH;
    }

    /**
     * Project directional sky radiance and surface returns together into SH9.
     * Requires readSkyLight and a ready diffuse EnvironmentLight with a cubemap.
     * Otherwise the separate receiver sky is retained. Specular visibility uses
     * the original alpha. Sky changes now converge at the probe update rate.
     * Apply on the render thread. Switching invalidates incompatible histories.
     * <pre>{@code
     * // 第一步：在应用线程保留原设置。
     * SDFGISettings before = state.getEffectiveSettings();
     * SDFGISettings live = new SDFGISettings(before);
     * // 第二步：让逃逸射线的天光和反弹光一起积分，等待探针收敛。
     * live.setReadSkyLight(true);
     * live.setUnifiedSkySH(true);
     * state.setSettings(live);
     * // 第三步：在后续帧恢复原设置，重新积累探针。
     * state.setSettings(before);
     * }</pre>
     * @param value requested mode, persisted as sdfgi.unifiedSkySH
     */
    public void setUnifiedSkySH(boolean value) {
        unifiedSkySH = value;
    }

    /** @return whether unified probes should approximate separate sky shading (default false) */
    public boolean isMatchSkyIntensity() {
        return matchSkyIntensity;
    }

    /**
     * Match the normal-dependent brightness of separate sky shading in the probe
     * atlas and receiver. Retain one quarter of the directional sky integral
     * in probe RGB and use the separate normal-energy and opening-tint estimate
     * for the remainder. This approximation leaves specular visibility, surface
     * returns and emission at full weight.
     * Ignored when unified sky is inactive. Apply on the render thread and allow
     * probe history to converge after switching.
     * <pre>{@code
     * // 第一步：保留原配置，在渲染线程启用统一积分和环境光。
     * SDFGISettings before = state.getEffectiveSettings();
     * SDFGISettings live = new SDFGISettings(before);
     * live.setReadSkyLight(true);
     * live.setUnifiedSkySH(true);
     * // 第二步：按探针方向匹配旧版天光强度。
     * live.setMatchSkyIntensity(true);
     * state.setSettings(live);
     * // 第三步：取消匹配可恢复原统一积分，或在后续帧恢复整个配置。
     * state.setSettings(before);
     * }</pre>
     * @param value requested mode, persisted as sdfgi.matchSkyIntensity
     */
    public void setMatchSkyIntensity(boolean value) {
        matchSkyIntensity = value;
    }

    /** @return whether unobstructed probe rays can escape at the outer distance field */
    public boolean isOpenBoundary() {
        return openBoundary;
    }

    /**
     * Allows sky and directional light through the outer field boundary.
     * The default is false, preserving conservative escape tests. Enable for
     * open landscapes when distant meshes extend beyond field coverage.
     * With this option on, a probe or diffuse sky ray that spends its step
     * budget without a hit also receives sky. Unvisited occluders can then
     * leak light. Missing grid data does not count as budget exhaustion.
     * Direct light shadows retain their occlusion test. Sky radiance still
     * requires an enabled sky input.
     * Apply between frames on the application thread and allow probes to settle.
     * <pre>{@code
     * // 第一步：备份当前设置，在副本上开启开放边界。
     * SDFGISettings saved = gi.getEffectiveSettings();
     * SDFGISettings trial = new SDFGISettings(saved);
     * trial.setOpenBoundary(true);
     * gi.setSettings(trial);
     * // 第二步：观察探针收敛后，在后续帧恢复原设置。
     * gi.setSettings(saved);
     * }</pre>
     * @param value requested mode, persisted as sdfgi.openBoundary
     */
    public void setOpenBoundary(boolean value) {
        openBoundary = value;
    }

    /** @return the requested spatial transition, off for existing projects */
    public boolean isSmoothDistanceTransition() {
        return smoothDistanceTransition;
    }

    /**
     * Softens distance-field handoffs in open landscapes with independent GPU
     * fields and no CPU far field. The receiver fades toward the environment
     * near the common trace boundary. This can reduce distant contrast.
     * Nearby rays select the last field relative to their fixed probe site.
     * Distant probes gradually resume tracking the continuous field center.
     * Disabling the option removes this shader variant and the receiver fade.
     * Other layouts retain their original sampling. The existing time-based
     * probe fade operates in both modes. Apply between frames on the application
     * thread and allow the probe history to refill after switching.
     * <pre>{@code
     * // 第一步：在应用线程备份设置，选择独立 GPU 距离场和开放边界。
     * SDFGISettings saved = gi.getEffectiveSettings();
     * SDFGISettings live = new SDFGISettings(saved);
     * live.setGpuDistanceField(true);
     * live.setSharedVoxelization(false);
     * live.setFarField(false);
     * live.setOpenBoundary(true);
     * // 第二步：启用距离混合，移动相机跨过体素边界后停下观察。
     * live.setSmoothDistanceTransition(true);
     * gi.setSettings(live);
     * // 第三步：在后续帧恢复原设置，原有的移动渐变始终保留。
     * gi.setSettings(saved);
     * }</pre>
     * @param value requested mode, stored as sdfgi.smoothDistanceTransition
     */
    public void setSmoothDistanceTransition(boolean value) {
        smoothDistanceTransition = value;
    }

    /** @return whether diffuse continuations use the previous probe cache (default true) */
    public boolean isCachedBounces() {
        return cachedBounces;
    }

    /**
     * Enables batch feedback from the previous probe irradiance at each first
     * hit. Each order reads only the preceding order, so the bounce limit still
     * applies. Automatic mode requests two hits. One hit or zero feedback
     * skips the cache. Cold probes contribute only after subsequent visits.
     * Changing the active layout resets history and releases the old buffers.
     * With three cascades and 256 updates, two hits add 1.5 MiB of history
     * and a 32 KiB batch. Four hits add 3.75 MiB and 80 KiB. Disabling
     * restores traced continuations with no cache or extra dispatch.
     * Each additional bounce reads the previous order from an earlier
     * update. During gradual light changes, cached returns fade after four
     * light revisions and expire at sixteen. Higher orders can lag during
     * motion. Light cuts and transport changes invalidate all orders.
     * <pre>{@code
     * // 第一步：在应用更新线程保留当前配置。
     * SDFGISettings saved = state.getEffectiveSettings();
     * SDFGISettings live = new SDFGISettings(saved);
     * // 第二步：启用两次反弹。第二次从前一批已发布的探针读取。
     * live.setBounceCount(2);
     * live.setCachedBounces(true);
     * state.setSettings(live);
     * // 第三步：之后恢复原配置，或将开关设为 false 再调用 setSettings。
     * state.setSettings(saved);
     * }</pre>
     * @param value true for cached continuation, false for traced paths
     */
    public void setCachedBounces(boolean value) {
        cachedBounces = value;
    }

    int cachedOrders() {
        if (!cachedBounces || bounceFeedback == 0f) {
            return 0;
        }
        return bounceCount == 0 ? 1 : bounceCount - 1;
    }

    /** @return bounces (default 1) */
    public int getBounceCount() {
        return bounceCount;
    }

    /**
     * With cached bounces, 0 or 2 requests one cached continuation, 1
     * requests none and 3-4 request two or three. In traced mode the
     * automatic setting 0 estimates a second diffuse hit with at most 16 steps.
     * Values 1–4 allow that many hits with the full configured step budget
     * per segment. With 2-4 hits, the finest cascade averages two complementary
     * paths in the same probe update. Other levels and automatic mode use
     * one path. Zero feedback skips every continuation.
     * @param value requested bounces
     */
    public void setBounceCount(int value) {
        if (value < 0 || value > 4) {
            throw new IllegalArgumentException("Invalid sdfgi.bounceCount value " + value);
        }
        bounceCount = value;
    }

    /** @return bounce feedback (default 1f) */
    public float getBounceFeedback() {
        return bounceFeedback;
    }

    /**
     * 0–1 fraction of indirect return. 0 removes secondary bounces.
     * @param value requested bounce feedback
     */
    public void setBounceFeedback(float value) {
        if (!Float.isFinite(value) || value < 0f || value > 1f) {
            throw new IllegalArgumentException("Invalid sdfgi.bounceFeedback value " + value);
        }
        bounceFeedback = value;
    }

    /** @return probe bias (default 0f) */
    public float getProbeBias() {
        return probeBias;
    }

    /**
     * Advance ray origins by 0–4 distance cells. Excessive bias can cross thin walls.
     * @param value requested probe bias
     */
    public void setProbeBias(float value) {
        if (!Float.isFinite(value) || value < 0f || value > 4f) {
            throw new IllegalArgumentException("Invalid sdfgi.probeBias value " + value);
        }
        probeBias = value;
    }

    /** @return y scale (default 1f) */
    public float getYScale() {
        return yScale;
    }

    /**
     * Vertical coverage of probes and visibility relative to X and Z, 0.25–2. Distance voxels stay cubic.
     * @param value requested y scale
     */
    public void setYScale(float value) {
        if (!Float.isFinite(value) || value < 0.25f || value > 2f) {
            throw new IllegalArgumentException("Invalid sdfgi.yScale value " + value);
        }
        yScale = value;
    }

    /** @return light update frames (default 0) */
    public int getUpdateFrames() {
        return updateFrames;
    }

    /**
     * Zero uses Probes per frame and prioritizes visible entering probes
     * within that budget. Values 1-16 request a uniform full-grid cycle
     * in frames. The GPU target can throttle either mode.
     * @param value requested light update frames
     */
    public void setUpdateFrames(int value) {
        if (value < 0 || value > 16) {
            throw new IllegalArgumentException("Invalid sdfgi.updateFrames value " + value);
        }
        updateFrames = value;
    }

    /** @return convergence frames (default 0) */
    public int getConvergenceFrames() {
        return convergenceFrames;
    }

    /**
     * 0 uses Hysteresis. 1–120 sets the time for history to decay to 5%, measured in rendering frames.
     * @param value requested convergence frames
     */
    public void setConvergenceFrames(int value) {
        if (value < 0 || value > 120) {
            throw new IllegalArgumentException("Invalid sdfgi.convergenceFrames value " + value);
        }
        convergenceFrames = value;
    }

    /** @return nominal horizontal radius of the first probe cascade */
    public float getCascade0Distance() {
        return 8f * getBaseProbeSpacing();
    }

    /** @return nominal full horizontal width of the final probe cascade */
    public float getMaxDistance() {
        return Math.scalb(getCascade0Distance(), probeCascades);
    }

    /**
     * Sets first probe radius and matches the first distance field to it.
     * @throws IllegalStateException when probe spacing is linked
     */
    public void setCascade0Distance(float radius) {
        if (linkProbeSpacing) {
            throw new IllegalStateException("Set minCellSize or unlink probe spacing before setting distance");
        }
        float pitch = 2f * radius / effectiveGpuGridSize();
        if (pitch < 0.015625f || pitch > 64f) {
            throw new IllegalArgumentException("Distance outside cell size limits");
        }
        setBaseProbeSpacing(radius / 8f);
        setMinCellSize(pitch);
    }

    /**
     * Sets nominal outer width using the current cascade count and grid size.
     * @throws IllegalStateException when probe spacing is linked
     */
    public void setMaxDistance(float width) {
        setCascade0Distance(Math.scalb(width, -probeCascades));
    }

    int updateBudget() {
        int total = probeCascades * SdfGiGrid.COUNT;
        return updateFrames == 0 ? maxProbesPerFrame : (total + updateFrames - 1) / updateFrames;
    }

    public int getProbeCascades() {
        return probeCascades;
    }

    /** Sets the number of camera-centered probe levels (1 through 8, default 3). */
    public void setProbeCascades(int value) {
        if (value < 1 || value > 8) {
            throw new IllegalArgumentException("sdfgi.probeCascades must be in [1, 8]");
        }
        probeCascades = value;
    }

    public int getMaxProbesPerFrame() {
        return maxProbesPerFrame;
    }

    /**
     * Limits traced probes per frame. Default 256. When light parameters
     * change, spare slots prioritize probes near visible surfaces for two
     * sweeps, leaving at least a quarter for ordinary circulation at one
     * to four levels, or an eighth for longer grids, unless missing moments
     * need reconstruction. With five to eight levels the regular jobs are
     * split evenly. Visible strips and their second samples take priority
     * during travel. During continuous light changes,
     * refresh the visible finest-level corners of a bounded scene together
     * if they fit within the remaining priority budget. Otherwise up to a
     * quarter of the total budget goes to nearby visible probes first.
     * Explicit uniform update cycles keep their original order.
     * Clearing invalid tiles costs no rays.
     * <pre>{@code
     * // 第一步：在应用线程保存当前预算。
     * SDFGISettings saved = gi.getEffectiveSettings();
     * // 第二步：转灯时若需要更快覆盖，可尝试增加探针数，减少单次射线数。
     * SDFGISettings live = new SDFGISettings(saved);
     * live.setMaxProbesPerFrame(512);
     * live.setRaysPerProbe(32);
     * gi.setSettings(live);
     * // 第三步：在后续帧恢复原设置。
     * gi.setSettings(saved);
     * }</pre>
     * @param value maximum traced probes per frame, from 1 to 4096
     */
    public void setMaxProbesPerFrame(int value) {
        if (value < 1 || value > 4096) {
            throw new IllegalArgumentException("sdfgi.maxProbesPerFrame must be in [1, 4096]");
        }
        maxProbesPerFrame = value;
    }

    public int getRaysPerProbe() {
        return raysPerProbe;
    }

    /**
     * Sets the spherical samples per scheduled probe visit. Default 64.
     * A change starts fresh pairs as probes update within the frame budget.
     */
    public void setRaysPerProbe(int value) {
        if (value < 8 || value > 128) {
            throw new IllegalArgumentException("sdfgi.raysPerProbe must be in [8, 128]");
        }
        raysPerProbe = value;
    }

    public float getIntensity() {
        return intensity;
    }

    /**
     * Scales bounced light and visible diffuse sky inside the field once,
     * fading to ordinary environment lighting outside. Positive values leave
     * direct lights, sky visibility and specular gain unchanged. Zero releases the field
     * and restores the normal environment lighting on the next view update.
     * @param value gain in [0, 16], default 1
     */
    public void setIntensity(float value) {
        if (!Float.isFinite(value) || value < 0f || value > 16f) {
            throw new IllegalArgumentException("sdfgi.intensity must be in [0, 16]");
        }
        intensity = value;
    }

    public float getHysteresis() {
        return hysteresis;
    }

    /**
     * Sets the weight of valid previous lighting. Default 0.9. A positive
     * value combines successive complementary ray sets before smoothing the
     * nine spherical harmonic coefficients. Zero selects a fixed ray set
     * on each visit and disables history. After a scroll or field upload,
     * the history cap eases between 0.125 at rest and 0.5 in motion.
     * Explicit convergence frames override this cap. New slots discard
     * previous occupants. With history enabled, the first two visits on
     * a new strip may blend in settled, compatible coarser lighting for
     * display only. Small light steps may pair across up to 16 revisions
     * at the same probe position. A lighting edit advances one to sixteen
     * revisions according to the largest relative change. Rotation uses the
     * angular area per ray, limited by the spot cone. Local light travel
     * uses probe spacing and reach. Changes spanning that footprint, light
     * type changes and switching finite range on or off start a fresh pair.
     * Moving lights retain at most 70 percent filtered history. The next
     * three stationary visits cap it at 67.5, 57.5 and 47.5 percent. Streaming
     * pages discard raw hits and can retain up to 78 percent filtered SH
     * during motion. Cuts keep the 35 percent first-visit cap and use only
     * the new light on the next complete pair.
     * <p>
     * When history is enabled, camera scrolling also eases the displayed
     * irradiance, sky opening and probe offset over half a second. Revisits
     * after the scroll sweep preserve the time left on the display fade.
     * Surface uploads discard provisional ray pairs but retain the displayed
     * tile for the same world cell under unchanged lighting.
     * Frozen frames pause this transition. A new slot can start from a
     * compatible parent and ramps up its contribution from zero. The outer
     * grid fades to the environment over the final two probe intervals.
     * This does not delay new ray samples or affect bounce feedback.
     * <pre>{@code
     * // 第一步：在应用线程帧间保存当前设置，使用默认历史权重和移动过渡。
     * SDFGISettings saved = gi.getEffectiveSettings();
     * SDFGISettings live = gi.getEffectiveSettings();
     * live.setConvergenceFrames(0);
     * live.setHysteresis(0.9f);
     * gi.setSettings(live);
     * // 第二步：需要逐次直接显示时，同时关闭累积和移动过渡。
     * live.setHysteresis(0f);
     * gi.setSettings(live);
     * // 第三步：对照结束后，恢复原设置。
     * gi.setSettings(saved);
     * }</pre>
     */
    public void setHysteresis(float value) {
        if (!Float.isFinite(value) || value < 0f || value > 0.99f) {
            throw new IllegalArgumentException("sdfgi.hysteresis must be in [0, 0.99]");
        }
        hysteresis = value;
    }

    public float getNormalBias() {
        return normalBias;
    }

    /** Sets the receiver bias as a fraction of probe spacing. Default 0.2. */
    public void setNormalBias(float value) {
        if (!Float.isFinite(value) || value < 0f || value > 0.5f) {
            throw new IllegalArgumentException("sdfgi.normalBias must be in [0, 0.5]");
        }
        normalBias = value;
    }

    /** @return whether the GPU derives the trace budget from each ray's field extent */
    public boolean isAutomaticTraceSteps() {
        return automaticTraceSteps;
    }

    /**
     * Derive a conservative step limit from the distance to the field edge
     * and the smallest supported advance. Hits still stop the march early.
     * This may increase GPU cost for grazing rays. The default is false.
     * The sky fallback remains controlled by {@link #setOpenBoundary(boolean)}.
     * <pre>{@code
     * // 第一步：在应用线程的帧间保存当前设置，启用按射线距离计算步数。
     * SDFGISettings saved = gi.getEffectiveSettings();
     * SDFGISettings live = new SDFGISettings(saved);
     * live.setAutomaticTraceSteps(true);
     * gi.setSettings(live);
     * // 第二步：观察收敛效果，在后续帧恢复原设置。手动步数始终保留。
     * gi.setSettings(saved);
     * }</pre>
     * @param value requested mode, persisted as sdfgi.automaticTraceSteps
     */
    public void setAutomaticTraceSteps(boolean value) {
        automaticTraceSteps = value;
    }

    /** @return the manual step limit, retained while automatic tracing is on */
    public int getMaxTraceSteps() {
        return maxTraceSteps;
    }

    /**
     * Sets the manual trace limit (4 to 96, default 32). A ray shares this
     * budget across all cascades. On exhaustion without a hit, probe and
     * diffuse sky rays sample sky if the boundary is open, or remain
     * unresolved otherwise. See {@link #setOpenBoundary(boolean)} for live
     * application and restoration.
     */
    public void setMaxTraceSteps(int value) {
        if (value < 4 || value > 96) {
            throw new IllegalArgumentException("sdfgi.maxTraceSteps must be in [4, 96]");
        }
        maxTraceSteps = value;
    }
}
