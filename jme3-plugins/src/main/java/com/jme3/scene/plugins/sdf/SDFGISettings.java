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
    private float gpuTargetMs;
    private String worldIndex = "";
    private int streamMiB = 128;
    private float baseProbeSpacing = 1f;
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
        gpuTargetMs = source.gpuTargetMs;
        worldIndex = source.worldIndex;
        streamMiB = source.streamMiB;
        baseProbeSpacing = source.baseProbeSpacing;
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
        settings.setGpuTargetMs(Float.parseFloat(project.getProperty("sdfgi.gpuTargetMs", "0").trim()));
        settings.setWorldIndex(project.getProperty("sdfgi.worldIndex", ""));
        settings.setStreamMiB(Integer.parseInt(project.getProperty("sdfgi.streamMiB", "128").trim()));
        settings.setBaseProbeSpacing(Float.parseFloat(project.getProperty(
                "sdfgi.baseProbeSpacing", String.valueOf(settings.baseProbeSpacing)).trim()));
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

    /** Changes only the SDFGI keys, preserving unrelated project settings. */
    public void writeTo(Properties project) {
        project.setProperty("sdfgi.enabled", String.valueOf(enabled));
        project.setProperty("sdfgi.halfResolution", String.valueOf(halfResolution));
        project.setProperty("sdfgi.gpuTargetMs", String.valueOf(gpuTargetMs));
        project.setProperty("sdfgi.worldIndex", worldIndex);
        project.setProperty("sdfgi.streamMiB", String.valueOf(streamMiB));
        project.setProperty("sdfgi.baseProbeSpacing", String.valueOf(baseProbeSpacing));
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

    /** Limits traced probes per frame. Default 256. Clearing invalid tiles costs no rays. */
    public void setMaxProbesPerFrame(int value) {
        if (value < 1 || value > 4096) {
            throw new IllegalArgumentException("sdfgi.maxProbesPerFrame must be in [1, 4096]");
        }
        maxProbesPerFrame = value;
    }

    public int getRaysPerProbe() {
        return raysPerProbe;
    }

    /** Sets the spherical samples per scheduled probe. Default 64. */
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

    /** Sets the weight of valid previous lighting during a stable update. Default 0.9. */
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
