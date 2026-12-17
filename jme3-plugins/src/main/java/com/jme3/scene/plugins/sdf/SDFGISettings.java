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
 * // 可选：切换近景为 GPU 生成距离，CPU 保留六向卡片和第三级远景。
 * settings.setGpuDistanceField(true);
 * settings.setSurfaceCards(true);
 * settings.setFarField(true);
 * settings.setAsyncFarField(true);
 * settings.setVoxelOcclusion(true);
 * // 可选：独立距离场设为每格 0.25 世界单位，GPU 近景每轴 128 格。
 * settings.setSharedVoxelization(false);
 * settings.setMinCellSize(0.25f);
 * settings.setGpuGridSize(128);
 * // 设回 0 和 64 恢复默认。启用共享体素化时保留设置并使用共享布局。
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
    private boolean enabled;
    private boolean halfResolution;
    private boolean voxelOcclusion;
    private boolean sharedVoxelization;
    private boolean gpuDistanceField;
    private boolean asyncFarField;
    private boolean farField = true;
    private boolean surfaceCards = true;
    private boolean sdfShadows;
    private float gpuTargetMs;
    private String worldIndex = "";
    private int streamMiB = 128;
    private float baseProbeSpacing = 1f;
    private float minCellSize;
    private int gpuGridSize = 64;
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
        voxelOcclusion = source.voxelOcclusion;
        sharedVoxelization = source.sharedVoxelization;
        gpuDistanceField = source.gpuDistanceField;
        asyncFarField = source.asyncFarField;
        farField = source.farField;
        surfaceCards = source.surfaceCards;
        sdfShadows = source.sdfShadows;
        gpuTargetMs = source.gpuTargetMs;
        worldIndex = source.worldIndex;
        streamMiB = source.streamMiB;
        baseProbeSpacing = source.baseProbeSpacing;
        minCellSize = source.minCellSize;
        gpuGridSize = source.gpuGridSize;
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
        if (assets == null) {
            return new SDFGISettings();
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
                return fromProperties(project);
            }
        } catch (IOException | RuntimeException error) {
            Logger.getLogger(SDFGISettings.class.getName()).log(Level.WARNING,
                    "Unable to load SDFGI settings. Leaving SDFGI disabled.", error);
        }
        return new SDFGISettings();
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
        settings.setVoxelOcclusion(readSwitch(project, "sdfgi.voxelOcclusion"));
        settings.setSharedVoxelization(readSwitch(project, "sdfgi.sharedVoxelization"));
        settings.setFarField(readSwitch(project, "sdfgi.farField", true));
        settings.setSurfaceCards(readSwitch(project, "sdfgi.surfaceCards", true));
        settings.setGpuDistanceField(readSwitch(project, "sdfgi.gpuDistanceField"));
        settings.setAsyncFarField(readSwitch(project, "sdfgi.asyncFarField"));
        settings.setSdfShadows(readSwitch(project, "sdfgi.sdfShadows"));
        settings.setGpuTargetMs(Float.parseFloat(project.getProperty("sdfgi.gpuTargetMs", "0").trim()));
        settings.setWorldIndex(project.getProperty("sdfgi.worldIndex", ""));
        settings.setStreamMiB(Integer.parseInt(project.getProperty("sdfgi.streamMiB", "128").trim()));
        settings.setBaseProbeSpacing(Float.parseFloat(project.getProperty(
                "sdfgi.baseProbeSpacing", String.valueOf(settings.baseProbeSpacing)).trim()));
        settings.setMinCellSize(Float.parseFloat(project.getProperty(
                "sdfgi.minCellSize", String.valueOf(settings.minCellSize)).trim()));
        settings.setGpuGridSize(Integer.parseInt(project.getProperty(
                "sdfgi.gpuGridSize", String.valueOf(settings.gpuGridSize)).trim()));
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
        project.setProperty("sdfgi.voxelOcclusion", String.valueOf(voxelOcclusion));
        project.setProperty("sdfgi.sharedVoxelization", String.valueOf(sharedVoxelization));
        project.setProperty("sdfgi.farField", String.valueOf(farField));
        project.setProperty("sdfgi.surfaceCards", String.valueOf(surfaceCards));
        project.setProperty("sdfgi.gpuDistanceField", String.valueOf(gpuDistanceField));
        project.setProperty("sdfgi.asyncFarField", String.valueOf(asyncFarField));
        project.setProperty("sdfgi.sdfShadows", String.valueOf(sdfShadows));
        project.setProperty("sdfgi.gpuTargetMs", String.valueOf(gpuTargetMs));
        project.setProperty("sdfgi.worldIndex", worldIndex);
        project.setProperty("sdfgi.streamMiB", String.valueOf(streamMiB));
        project.setProperty("sdfgi.baseProbeSpacing", String.valueOf(baseProbeSpacing));
        project.setProperty("sdfgi.minCellSize", String.valueOf(minCellSize));
        project.setProperty("sdfgi.gpuGridSize", String.valueOf(gpuGridSize));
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
     * false. See {@link SDFGIAppState#setVoxelOcclusion} for limits and usage.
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
     * to false. Only applies with GPU near fields and voxel occlusion enabled.
     * The choice of surface cards or mesh materials remains independent.
     * See {@link SDFGIAppState#setSharedVoxelization(boolean)} for live switching.
     *
     * @param value true to request sharing, false to use independent passes
     */
    public void setSharedVoxelization(boolean value) {
        sharedVoxelization = value;
    }

    boolean useSharedVoxelization() {
        return sharedVoxelization && gpuDistanceField && voxelOcclusion;
    }

    /** @return the requested gpuDistanceField switch, false by default */
    public boolean isGpuDistanceField() {
        return gpuDistanceField;
    }

    /**
     * Use GPU jump flooding for resident rigid mesh data. Disabled by default.
     * By default the independent closest grid targets 0.25 world units per
     * voxel, clamped to four through eight voxels per base probe spacing.
     * Each subsequent level doubles the span. CPU fallback and the optional
     * outer level use 64 cells per axis regardless of the GPU resolution.
     * Shared voxelization keeps the two-to-one visibility layout.
     * See {@link SDFGIAppState} for switching and fallback.
     */
    public void setGpuDistanceField(boolean value) {
        gpuDistanceField = value;
    }

    /** @return the requested asyncFarField switch, false by default */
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


    /** @return whether the outer CPU cascade and its cards are requested (default true) */
    public boolean isFarField() {
        return farField;
    }

    /** Disable to restrict tracing and CPU composition to the two near levels. */
    public void setFarField(boolean value) {
        farField = value;
    }

    /** @return whether GPU near hits should use the baked surface cards (default true) */
    public boolean isSurfaceCards() {
        return surfaceCards;
    }

    /** With GPU near fields, false selects mesh colors and emission. CPU levels always use cards. */
    public void setSurfaceCards(boolean value) {
        surfaceCards = value;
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

    public float getBaseProbeSpacing() {
        return baseProbeSpacing;
    }

    /** Sets the world units between probes in the finest cascade. Default 1. */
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
     * visibility resolution and the probe-relative normal bias remain separate.
     * Apply the snapshot on the application thread as shown above.
     *
     * @param value zero (default) or a finite value in [0.015625, 64]
     * @throws IllegalArgumentException if the value is outside this range
     */
    public void setMinCellSize(float value) {
        if (!Float.isFinite(value) || (value != 0f && (value < 0.015625f || value > 64f))) {
            throw new IllegalArgumentException("sdfgi.minCellSize must be 0 or in [0.015625, 64]");
        }
        minCellSize = value;
    }

    float effectiveMinCellSize() {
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
     * @param value 64 (default) or 128
     * @throws IllegalArgumentException if the value is unsupported
     */
    public void setGpuGridSize(int value) {
        if (value != 64 && value != 128) {
            throw new IllegalArgumentException("sdfgi.gpuGridSize must be 64 or 128");
        }
        gpuGridSize = value;
    }

    int effectiveGpuGridSize() {
        return gpuDistanceField && !useSharedVoxelization() ? gpuGridSize : 64;
    }

    public int getProbeCascades() {
        return probeCascades;
    }

    /** Sets the number of camera-centered levels. Default 3. */
    public void setProbeCascades(int value) {
        if (value < 1 || value > 3) {
            throw new IllegalArgumentException("sdfgi.probeCascades must be in [1, 3]");
        }
        probeCascades = value;
    }

    public int getMaxProbesPerFrame() {
        return maxProbesPerFrame;
    }

    /**
     * Limits traced probes per frame. Default 256. When light parameters
     * change, spare slots prioritize probes near visible surfaces for two
     * sweeps, leaving at least a quarter for ordinary circulation unless
     * missing moments need reconstruction. Clearing invalid tiles costs no rays.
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

    /** Sets the diffuse bounce multiplier. Default 1. */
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
     * on each visit and disables history. After a grid
     * scroll or field upload, a stationary camera caps this weight at 0.125
     * for the slowest cascade's update budget. Moving views keep the chosen
     * value. New slots discard history. For a changed light, a stationary
     * probe keeps at most 35 percent of the filtered result for its first
     * visit. The next complete ray pair uses only the new light.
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

    public int getMaxTraceSteps() {
        return maxTraceSteps;
    }

    /** Sets the maximum steps per primary ray. Default 32. */
    public void setMaxTraceSteps(int value) {
        if (value < 4 || value > 96) {
            throw new IllegalArgumentException("sdfgi.maxTraceSteps must be in [4, 96]");
        }
        maxTraceSteps = value;
    }
}
