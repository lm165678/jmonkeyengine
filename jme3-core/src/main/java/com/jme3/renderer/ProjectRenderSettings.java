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
 * invalid settings use Auto. An active VT processor then recommends
 * OpaqueAndMasked, otherwise the existing depth policy is unchanged.
 * <pre>{@code
 * // 第一步：项目属性 Build → Render 选择 OpaqueAndMasked，或在资源目录
 * // Render/project.properties 中写入 depthPrePass=OpaqueAndMasked。
 * // 第二步：需要覆盖时，在 simpleInitApp 或渲染线程的帧间调用。
 * viewPort.setDepthPrePassMode(DepthPrePassMode.MaskedOnly);
 * // 第三步：强制关闭，或传入 null 恢复项目默认值。
 * viewPort.setDepthPrePassMode(DepthPrePassMode.Disabled);
 * viewPort.setDepthPrePassMode(null);
 * }</pre>
 */
public final class ProjectRenderSettings {
    public static final String DIRECTORY = "Render";
    public static final String ASSET = DIRECTORY + "/project.properties";
    public static final String DEPTH_PRE_PASS = "depthPrePass";
    public static final String VULKAN_ASYNC_COMPUTE = "vulkan.asyncCompute";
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

    /** Read a project without caching the result across editor projects. */
    public static DepthPrePassMode loadDepthMode(AssetManager assets) {
        if (assets == null) {
            return null;
        }
        try {
            AssetKey<?> key = new AssetKey<>(ASSET);
            AssetInfo info = assets instanceof DesktopAssetManager
                    ? ((DesktopAssetManager) assets).locateOptionalAsset(key) : assets.locateAsset(key);
            if (info != null) {
                Properties values = new Properties();
                try (var reader = new InputStreamReader(info.openStream(), StandardCharsets.UTF_8)) {
                    values.load(reader);
                }
                return depthMode(values);
            }
        } catch (IOException | RuntimeException failure) {
            LOG.log(Level.WARNING, "Using automatic depth mode for " + ASSET, failure);
        }
        return null;
    }
}
