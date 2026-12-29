/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer;

import com.jme3.asset.AssetInfo;
import com.jme3.asset.AssetKey;
import com.jme3.asset.AssetManager;
import com.jme3.asset.DesktopAssetManager;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Project defaults for the main game camera and the SDK scene viewer.
 * LegacyApplication reads the asset once before simpleInitApp. Missing or
 * invalid depth settings use Auto. An active VT processor then recommends
 * OpaqueAndMasked, otherwise the existing depth policy is unchanged.
 * <pre>{@code
 * // 第一步：项目属性 Build → Render 选择 OpaqueAndMasked，或在资源目录
 * // Render/project.properties 中写入 depthPrePass=OpaqueAndMasked。
 * // 第二步：需要覆盖时，在 simpleInitApp 或渲染线程的帧间调用。
 * viewPort.setDepthPrePassMode(DepthPrePassMode.MaskedOnly);
 * // 第三步：强制关闭，或传入 null 恢复项目默认值。
 * viewPort.setDepthPrePassMode(DepthPrePassMode.Disabled);
 * viewPort.setDepthPrePassMode(null);
 * // 第四步：在 Render/project.properties 启用 GPU Scene LOD 倍率并重启游戏。
 * // gpuScene.lodThresholdScaleEnabled=true
 * // gpuScene.lodThresholdScale=1.25
 * // 第五步：自动 GPU Scene 使用项目倍率，场景可单独覆盖。关闭项目倍率恢复 1。
 * rootNode.attachChild(assetManager.loadModel("Scenes/Forest.j3o"));
 * // 第一步：在 SDK 项目属性的 Render → Shadows 勾选 TileBasedShadows，或写入
 * // assets/Render/project.properties 中的 tileBasedShadows=true。旧项目默认关闭。
 * // 第二步：重启游戏，主视口在 simpleInitApp 前自动读取。点光与聚光共用策略，
 * // 各灯仍可单独关闭投影，平行光保持原有路径。其他视口可在渲染线程显式应用。
 * ProjectRenderSettings.apply(otherView, ProjectRenderSettings.load(assetManager));
 * // 第三步：需要临时对比时，在渲染线程帧间覆盖，再恢复项目值。
 * var shadows = renderManager.getShadowManager(viewPort);
 * shadows.setTileBasedShadowsEnabled(false);
 * shadows.clearTileBasedShadowsOverride();
 * }</pre>
 */
public final class ProjectRenderSettings {
    public static final String DIRECTORY = "Render";
    public static final String ASSET = DIRECTORY + "/project.properties";
    public static final String DEPTH_PRE_PASS = "depthPrePass";
    /** Opt-in local shadow atlas. Missing and invalid values request conventional shadows. */
    public static final String TILE_BASED_SHADOWS = "tileBasedShadows";
    public static final String VULKAN_ASYNC_COMPUTE = "vulkan.asyncCompute";
    public static final String GPU_LOD_SCALE_ENABLED = "gpuScene.lodThresholdScaleEnabled";
    public static final String GPU_LOD_SCALE = "gpuScene.lodThresholdScale";
    public static final String AUTO = "Auto";
    private static final Logger LOG = Logger.getLogger(ProjectRenderSettings.class.getName());

    private ProjectRenderSettings() {
    }

    /**
     * Read the Vulkan queue request before the asset manager exists. The project
     * assets directory or its packaged JAR must be on the startup classpath.
     * See {@link com.jme3.system.AppSettings#setVulkanAsyncComputeEnabled(boolean)}.
     *
     * @return false if the project setting is missing or invalid
     */
    public static boolean loadVulkanAsyncCompute() {
        try {
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            InputStream resource = loader == null ? null : loader.getResourceAsStream(ASSET);
            if (resource == null) {
                resource = ProjectRenderSettings.class.getResourceAsStream("/" + ASSET);
            }
            if (resource == null) {
                return false;
            }
            Properties values = new Properties();
            try (var reader = new InputStreamReader(resource, StandardCharsets.UTF_8)) {
                values.load(reader);
            }
            return Boolean.parseBoolean(values.getProperty(VULKAN_ASYNC_COMPUTE, "").trim());
        } catch (IOException | RuntimeException failure) {
            LOG.log(Level.WARNING, "Using a single Vulkan queue for " + ASSET, failure);
            return false;
        }
    }

    /** Parse a saved mode. Auto is represented by a null project default. */
    public static DepthPrePassMode depthMode(Properties values) {
        String value = values.getProperty(DEPTH_PRE_PASS, AUTO).trim();
        return AUTO.equals(value) ? null : DepthPrePassMode.valueOf(value);
    }

    /** @return the stored positive multiplier, or 1 for missing or invalid input */
    public static float gpuLodThresholdScale(Properties values) {
        try {
            float value = Float.parseFloat(values.getProperty(GPU_LOD_SCALE, "1"));
            return Float.isFinite(value) && value > 0f ? value : 1f;
        } catch (NumberFormatException invalid) {
            return 1f;
        }
    }

    /** Load the main viewport defaults once per project, before rendering. */
    public static Properties load(AssetManager assets) {
        Properties values = new Properties();
        if (assets == null) {
            return values;
        }
        try {
            AssetKey<?> key = new AssetKey<>(ASSET);
            AssetInfo info = assets instanceof DesktopAssetManager
                    ? ((DesktopAssetManager) assets).locateOptionalAsset(key) : assets.locateAsset(key);
            if (info != null) {
                try (var reader = new InputStreamReader(info.openStream(), StandardCharsets.UTF_8)) {
                    values.load(reader);
                }
            }
        } catch (IOException | RuntimeException failure) {
            LOG.log(Level.WARNING, "Using default render settings for " + ASSET, failure);
            values.clear();
        }
        return values;
    }

    /** Apply a snapshot on the render thread, retaining explicit viewport overrides. */
    public static void apply(ViewPort viewport, Properties values) {
        boolean enabled = Boolean.parseBoolean(values.getProperty(GPU_LOD_SCALE_ENABLED, "").trim());
        viewport.setProjectGpuLodThresholdScale(enabled ? gpuLodThresholdScale(values) : 1f);
        viewport.setProjectDepthPrePassMode(safeDepthMode(values));
        viewport.setProjectTileBasedShadowsEnabled(
                Boolean.parseBoolean(values.getProperty(TILE_BASED_SHADOWS, "").trim()));
    }

    /** Read a project without caching the result across editor projects. */
    public static DepthPrePassMode loadDepthMode(AssetManager assets) {
        return safeDepthMode(load(assets));
    }

    private static DepthPrePassMode safeDepthMode(Properties values) {
        try {
            return depthMode(values);
        } catch (IllegalArgumentException failure) {
            LOG.log(Level.WARNING, "Using automatic depth mode for " + ASSET, failure);
        }
        return null;
    }
}
