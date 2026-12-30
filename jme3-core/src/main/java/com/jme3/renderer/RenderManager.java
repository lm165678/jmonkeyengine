/*
 * Copyright (c) 2025 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer;

import com.jme3.renderer.deferred.TiledDeferredProcessor;
import com.jme3.renderer.framegraph.FrameGraph;
import com.jme3.asset.AssetManager;
import com.jme3.environment.sky.SkyControl;
import com.jme3.environment.sky.SkyRenderer;
import com.jme3.environment.sky.SkySettings;
import com.jme3.renderer.framegraph.RenderTarget;
import com.jme3.renderer.framegraph.RenderTargetDefinition;
import com.jme3.texture.Image;
import com.jme3.util.SkyFactory;
import java.util.IdentityHashMap;
import java.util.Map;
import com.jme3.renderer.pipeline.OpaquePipeline;
import com.jme3.renderer.pipeline.ViewportPipelines;
import com.jme3.renderer.deferred.ShadingModelRegistry;
import java.util.Objects;
import com.jme3.light.DefaultLightFilter;
import com.jme3.light.LightFilter;
import com.jme3.light.LightList;
import com.jme3.material.MatParamOverride;
import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.material.RenderState;
import com.jme3.material.Technique;
import com.jme3.material.TechniqueDef;
import com.jme3.math.FastMath;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector2f;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.SceneProcessor;
import com.jme3.profile.AppProfiler;
import com.jme3.profile.AppStep;
import com.jme3.profile.VpStep;
import com.jme3.profile.SpStep;
import com.jme3.renderer.pipeline.DefaultPipelineContext;
import com.jme3.renderer.pipeline.ForwardPipeline;
import com.jme3.renderer.pipeline.PipelineContext;
import com.jme3.renderer.pipeline.RenderPipeline;
import com.jme3.renderer.queue.GeometryList;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.renderer.queue.RenderQueue.Bucket;
import com.jme3.renderer.queue.RenderQueue.ShadowMode;
import com.jme3.scene.Geometry;
import com.jme3.scene.instancing.InstancedGeometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.UniformBinding;
import com.jme3.shader.UniformBindingManager;
import com.jme3.shader.VarType;
import com.jme3.system.NullRenderer;
import com.jme3.system.Timer;
import com.jme3.texture.FrameBuffer;
import com.jme3.util.SafeArrayList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The `RenderManager` is a high-level rendering interface that manages
 * {@link ViewPort}s, {@link SceneProcessor}s, and the overall rendering pipeline.
 * It is responsible for orchestrating the rendering of scenes into various
 * viewports.
 */
public class RenderManager {

    private com.jme3.renderer.temporal.TemporalScene currentTemporal;
    private final java.util.Map<ViewPort, com.jme3.shadow.ShadowManager> shadowManagers = new java.util.IdentityHashMap<>();
    private com.jme3.shadow.ShadowManager currentShadows;

    /**
     * Returns the mesh index level for a direct draw on the render thread.
     * Only managed shadow cameras override the source level, without changing
     * scene state. GPU visibility packets own their own indirect LOD commands.
     * @see com.jme3.shadow.LightShadowSettings#setLodBias(float)
     */
    public int getDrawLod(Geometry geometry) {
        return currentShadows == null ? geometry.getLodLevel() : currentShadows.getCasterLod(geometry);
    }
    private ViewPort currentViewPort;
    private DepthPrePass forwardDepth;
    private final Vector2f giSpecularRoughness = new Vector2f();

    /**
     * Internal draw-time hook for ordinary materials, including transparent
     * queues in a deferred viewport. Captures and forced passes stay independent.
     * Configure the field through {@link ViewPort#setSdfGiLighting} before rendering.
     *
     * @return the active viewport's borrowed field or null
     */
    public com.jme3.renderer.deferred.SdfGiLighting getForwardSdfGi() {
        return currentViewPort == null || forcedTechnique != null || forcedMaterial != null
                || currentViewPort.isEnvironmentCapture() ? null : currentViewPort.getSdfGiLighting();
    }

    /** Internal screen effects for ordinary material draws. Forced and capture passes opt out. */
    public ViewPort getScreenEffectView() {
        return currentViewPort == null || forcedTechnique != null || forcedMaterial != null
                || currentViewPort.isEnvironmentCapture() ? null : currentViewPort;
    }

    /** Internal terrain variant policy; captures keep their material settings. */
    public Boolean getTerrainDetailOverride() {
        return currentViewPort == null || currentViewPort.isEnvironmentCapture()
                || (forcedTechnique != null && !TechniqueDef.G_BUFFER.equals(forcedTechnique)) || forcedMaterial != null
                ? null : currentViewPort.getTerrainDetailOverride();
    }

    /** Internal compile-time terrain tile multiplier. */
    public float getTerrainDetailTileScale() {
        return currentViewPort == null ? 1f : currentViewPort.getTerrainDetailTileScale();
    }

    /** Internal compile-time terrain roughness floor. */
    public float getTerrainDetailRoughnessFloor() {
        return currentViewPort == null ? 0f : currentViewPort.getTerrainDetailRoughnessFloor();
    }

    /**
     * Internal technique-selection hook for the active viewport's GI specular
     * macro in Forward and all deferred paths. Configure WorldSettings or ViewPort
     * on the render thread instead. The native GBuffer technique is allowed;
     * forced capture techniques and forced materials are excluded. No source
     * material parameters are modified.
     *
     * @return whether the current draw may use GI-driven specular occlusion
     * @see ViewPort#setGiSpecularOcclusionEnabled(boolean)
     */
    public boolean isGiSpecularOcclusionEnabled() {
        return currentViewPort != null && currentViewPort.isGiSpecularOcclusionEnabled()
                && (forcedTechnique == null || TechniqueDef.G_BUFFER.equals(forcedTechnique))
                && forcedMaterial == null;
    }

    /** Internal environment-specular policy; private bake captures retain their original transport. */
    public boolean allowsGiEnvironmentSpecular() {
        return currentViewPort != null && !currentViewPort.isEnvironmentCapture()
                && (forcedTechnique == null || TechniqueDef.G_BUFFER.equals(forcedTechnique))
                && forcedMaterial == null;
    }

    /** Internal lighting hook; uploads two scalars without changing source materials. */
    public void bindGiSpecularOcclusion(Shader shader) {
        if (isGiSpecularOcclusionEnabled()) {
            // Viewport globals survive material resets between otherwise identical draws.
            giSpecularRoughness.set(currentViewPort.getGiSpecularOcclusionRoughnessStart(),
                    currentViewPort.getGiSpecularOcclusionRoughnessEnd());
            shader.getUniform("g_GiSpecularOcclusionRoughness").setValue(
                    com.jme3.shader.VarType.Vector2, giSpecularRoughness);
        }
    }

    /**
     * Returns the viewport's automatic, per-light shadow policy. See ShadowManager
     * for configuration, defaults and render-thread usage. Lights cast by default;
     * Light.castShadow and viewport settings can independently disable casting.
     */
    public com.jme3.shadow.ShadowManager getShadowManager(ViewPort viewport) {
        return shadowManagers.computeIfAbsent(viewport, key -> new com.jme3.shadow.ShadowManager(this, key));
    }

    /** Releases shadow resources of a temporary viewport, outside rendering. */
    public void releaseShadowManager(ViewPort viewport) {
        com.jme3.shadow.ShadowManager shadows = shadowManagers.remove(viewport);
        if (shadows != null) {
            shadows.close();
        }
    }

    /** Index of the active managed draw record, or -1 outside that path. */
    public int getShadowLightIndex(com.jme3.light.Light light) {
        return currentShadows == null ? -1 : currentShadows.getLightIndex(light);
    }

    /** Internal per-draw lookup for a resident direct Lightmap band. */
    public int getBakedShadowLightIndex(String id) {
        return currentShadows == null || getForcedTechnique() != null || getForcedMaterial() != null
                ? -1 : currentShadows.getBakedLightIndex(id);
    }

    /** @return whether the current view can play saved direct Lightmap bands */
    public boolean hasBakedDirectLighting() {
        return currentShadows != null && getForcedTechnique() == null && getForcedMaterial() == null
                && currentShadows.hasBakedDirectLighting();
    }

    /** @return the light identity for a valid baked direct band in the current view */
    public com.jme3.light.Light findBakedDirectLight(String id) {
        return hasBakedDirectLighting() ? currentShadows.findBakedDirectLight(id) : null;
    }

    /** @return whether the current shadow record layout includes static directional depth */
    public boolean hasBakedShadowRecords() {
        return currentShadows != null && getForcedTechnique() == null && getForcedMaterial() == null
                && currentShadows.hasBakedShadowRecords();
    }

    /**
     * Reports the active receiver variant for the current draw. Forced
     * techniques (including atlas generation) never sample this attachment.
     * @return true when the local depth atlas is available to this draw
     * @see com.jme3.shadow.ShadowManager#setTileBasedShadowsEnabled(boolean)
     */
    public boolean hasTileBasedShadows() {
        return currentShadows != null && currentShadows.isTileBasedShadowsActive()
                && getForcedTechnique() == null && getForcedMaterial() == null;
    }

    /** Internal material/deferred binding hook; returns the next free texture unit. */
    public int bindManagedShadows(Shader shader, int unit) {
        if (currentShadows == null || getForcedTechnique() != null || getForcedMaterial() != null) {
            shader.getUniform("g_ManagedShadows").setValue(com.jme3.shader.VarType.Boolean, false);
            return unit;
        }
        return currentShadows.bind(shader, unit);
    }
    private RenderPath renderPath = RenderPath.Auto;
    private int deferredTileSize = 16;
    private boolean deferredProbeGiInLighting = true;
    private final ViewportPipelines pipelines = new ViewportPipelines(this);

    /**
     * Selects probe GI in the deferred lighting pass (default) where supported.
     * Materials and devices outside that path retain material-pass sampling.
     * Call on the render thread before rendering the affected viewport.
     * <pre>{@code
     * // 第一步：选择延迟渲染，默认在光照通道计算兼容材质的探针 GI。
     * renderManager.setRenderPath(RenderPath.TiledDeferredGPU);
     * // 第二步：需要对照旧版时，在下一帧之前恢复 GBuffer 采样。
     * renderManager.setDeferredProbeGiInLighting(false);
     * // 第三步：传 true 恢复默认路径。
     * renderManager.setDeferredProbeGiInLighting(true);
     * }</pre>
     * @param enabled true to evaluate eligible GI in the lighting pass
     */
    public void setDeferredProbeGiInLighting(boolean enabled) {
        deferredProbeGiInLighting = enabled;
    }

    /** @return whether deferred lighting-pass probe GI is requested */
    public boolean isDeferredProbeGiInLighting() {
        return deferredProbeGiInLighting;
    }

    /**
     * Sets the tile width and height in pixels for managed CPU and GPU paths.
     * Example: {@code renderManager.setDeferredTileSize(16)} before selecting
     * {@code RenderPath.TiledDeferredGPU}. For a directly installed
     * DeferredPipeline, use its {@code setTileSize(16)} instead. Render-thread only.
     * @param size tile dimension, from 1 through 256 inclusive
     */
    public void setDeferredTileSize(int size) {
        if (size < 1 || size > 256) {
            throw new IllegalArgumentException("Tile size must be 1..256");
        }
        deferredTileSize = size;
    }

    public int getDeferredTileSize() {
        return deferredTileSize;
    }

    /**
     * Changes the default strategy at the next viewport render. Render-thread only.
     * The initial strategy is {@link RenderPath#Auto}, which prefers GPU tiled
     * lighting, falls back to CPU tiled lighting and keeps unsupported
     * viewports or geometry on the forward path.
     * <pre>{@code
     * // 第一步：默认使用 Auto，无需在 simpleInitApp 中显式设置。
     * // 第二步：需要前向渲染时，可单独覆盖当前视口。
     * viewPort.setRenderPath(RenderPath.Forward);
     * // 第三步：切回继承模式，跟随管理器的默认路径。
     * viewPort.setRenderPath(RenderPath.Inherit);
     * // 若曾修改管理器的默认路径，可在渲染线程恢复 Auto。
     * renderManager.setRenderPath(RenderPath.Auto);
     * }</pre>
     * Applies to viewports using Inherit without an explicitly installed pipeline
     * or TiledDeferredProcessor. To remove a direct pipeline override, first call
     * {@code renderManager.setPipeline(viewPort, null)}.
     * @param path concrete default path; neither null nor Inherit
     */
    public void setRenderPath(RenderPath path) {
        if (path == null || path == RenderPath.Inherit) {
            throw new IllegalArgumentException("A concrete default path is required");
        }
        renderPath = path;
    }

    /** @return the requested manager default, initially {@link RenderPath#Auto} */
    public RenderPath getRenderPath() {
        return renderPath;
    }

    /**
     * Registers a custom deferred model for all managed viewports. Registration
     * survives Forward transitions and viewport recreation. Render-thread only.
     * @see TiledDeferredProcessor#registerShadingModel(int, String)
     */
    public void registerDeferredShadingModel(int id, String glsl) {
        pipelines.getShadingModels().register(id, glsl);
    }

    /** The shared registry used by the manager's default deferred pipelines. */
    public ShadingModelRegistry getDeferredShadingModels() {
        return pipelines.getShadingModels();
    }

    /**
     * Installs a replacement opaque pipeline for a viewport owned by this manager.
     * The manager owns initialization, resize and cleanup. Pass null to return to
     * RenderPath selection. Use one instance per viewport. Render-thread only.
     * A replacement takes precedence over RenderPath; remove an explicit
     * TiledDeferredProcessor before installing one.
     * <pre>{@code
     * DeferredPipeline pipeline = new DeferredPipeline(
     *         assetManager, renderManager.getDeferredShadingModels());
     * pipeline.setLightCullingMode(LightCullingMode.GPU);
     * renderManager.setPipeline(viewPort, pipeline);
     * // Restore the manager/viewport RenderPath settings:
     * renderManager.setPipeline(viewPort, null);
     * }</pre>
     * Import DeferredPipeline and LightCullingMode from
     * {@code com.jme3.renderer.deferred}. Removing the override does not change
     * those RenderPath settings; it does not necessarily select Forward.
     * @param viewport viewport owned by this manager
     * @param pipeline replacement instance, or null to restore path selection
     */
    public void setPipeline(ViewPort viewport, OpaquePipeline pipeline) {
        pipelines.set(viewport, pipeline);
    }

    /** Returns the installed/allocated pipeline. Automatic Forward may have a GPU Scene decorator. */
    public OpaquePipeline getPipeline(ViewPort viewport) {
        return pipelines.get(viewport);
    }

    /** Compatibility diagnostic accessor for the default managed adapter. */
    public TiledDeferredProcessor getRenderPipeline(ViewPort viewport) {
        return pipelines.getDeferred(viewport);
    }

    /**
     * Installs automatic GPU Scene policy. LegacyApplication calls this at startup;
     * standalone RenderManager owners may call it before rendering. Explicit
     * replacement pipelines are not wrapped or destroyed by this policy.
     * <pre>{@code
     * // 第一步：独立使用 RenderManager 时传入资源管理器和启动配置。
     * renderManager.configureGpuScene(assetManager, settings);
     * // 第二步：运行时可分别切换 GPU Scene 与 Bindless，调用必须在渲染线程。
     * renderManager.setGpuSceneBindlessEnabled(false);
     * renderManager.setGpuSceneEnabled(false);
     * // 第三步：恢复后按当前场景注册，继续沿用各视口的 Forward/Deferred 选择。
     * renderManager.setGpuSceneEnabled(true);
     * renderManager.setGpuSceneBindlessEnabled(true);
     * }</pre>
     */
    public void configureGpuScene(com.jme3.asset.AssetManager assets, com.jme3.system.AppSettings settings) {
        pipelines.configureGpuScene(assets, settings.isGpuSceneEnabled(), settings.isGpuSceneBindlessEnabled());
    }

    /**
     * Changes automatic main-view GPU Scene policy on the render thread. Releases
     * automatic pipelines immediately so the next queue traversal cannot skip old
     * GPU-owned objects. Explicit pipelines remain caller-configured. See
     * configureGpuScene for complete usage. Requested mode may fall back by caps.
     */
    public void setGpuSceneEnabled(boolean enabled) {
        pipelines.setGpuSceneEnabled(enabled);
    }

    /** @return requested automatic GPU Scene policy, not hardware capability */
    public boolean isGpuSceneEnabled() {
        return pipelines.isGpuSceneEnabled();
    }

    /**
     * Changes automatic bindless policy on the render thread. False preserves GPU
     * Scene with ordinary texture binding. Recreates automatic pipelines safely;
     * see configureGpuScene for complete switching/restoration usage.
     */
    public void setGpuSceneBindlessEnabled(boolean enabled) {
        pipelines.setBindlessEnabled(enabled);
    }

    /** @return requested automatic bindless policy */
    public boolean isGpuSceneBindlessEnabled() {
        return pipelines.isBindlessEnabled();
    }

    private final Map<ViewPort, FrameGraph> viewportGraphs = new IdentityHashMap<>();
    private final Map<ViewPort, FrameGraph> queueGraphs = new IdentityHashMap<>();
    private final Map<AssetManager, SkyRenderer> skyRenderers = new IdentityHashMap<>();
    private final Map<ViewPort, SkyRenderer> viewportSkies = new IdentityHashMap<>();
    private final Map<ViewPort, SkyControl> queuedSkies = new IdentityHashMap<>();
    private boolean liveSkyUnsupported;
    private final Map<SkySettings, EnvironmentWarmup> environmentWarmups = new IdentityHashMap<>();
    private final Map<com.jme3.light.EnvironmentLight, LiveSkyLighting> liveSkies = new IdentityHashMap<>();

    /**
     * Called by EnvironmentLightControl during scene collection. Queue sky-only
     * lighting after the physical LUTs on the owning viewport. Capture views
     * and renderers without compute keep the original full bake.
     */
    public boolean queueLiveSky(ViewPort view, AssetManager assets, com.jme3.light.EnvironmentLight light,
            int size, com.jme3.math.Quaternion rotation) {
        if (liveSkyUnsupported || view.isEnvironmentCapture() || !renderer.getCaps().contains(Caps.ComputeShader)
                || !renderer.getCaps().contains(Caps.ShaderStorageBufferObject)) {
            return false;
        }
        SkySettings source = light.getEffectiveSource();
        if (source == null || source.getMode() == SkySettings.Mode.PhysicalAtmosphere
                && !SkyRenderer.isSupported(renderer)) {
            return false;
        }
        LiveSkyLighting live = liveSkies.get(light);
        if (live != null && (live.source != source || live.size != size)) {
            live.close();
            liveSkies.remove(light);
            live = null;
        }
        if (live == null) {
            live = new LiveSkyLighting(this, assets, light, size, view);
            liveSkies.put(light, live);
        }
        if (live.owner == view) {
            live.requested = true;
            live.rotation.set(rotation);
            live.observe();
            if (!live.settled && source.getMode() == SkySettings.Mode.PhysicalAtmosphere) {
                EnvironmentWarmup warmup = environmentWarmups.get(source);
                if (live.due || warmup == null) {
                    prepareEnvironmentSource(view, assets, source);
                } else {
                    // Keep the capture LUT allocated between coalesced solar updates.
                    warmup.requested = true;
                }
            }
        }
        return true;
    }

    private void appendLiveSkies(ViewPort view, FrameGraph graph) {
        var iterator = liveSkies.values().iterator();
        while (iterator.hasNext()) {
            LiveSkyLighting live = iterator.next();
            if (live.owner != view) {
                continue;
            }
            if (graph == null || !live.requested) {
                live.close();
                iterator.remove();
                continue;
            }
            if (!live.due) {
                continue;
            }
            graph.addPass("Sky.LiveIBL", context -> {
                EnvironmentWarmup warmup = environmentWarmups.get(live.source);
                if (live.source.getMode() == SkySettings.Mode.PhysicalAtmosphere) {
                    if (warmup == null || !warmup.renderer.isReady(warmup.viewport)) {
                        return;
                    }
                }
                if (!live.update(warmup == null ? null : (Geometry) warmup.control.getSpatial())) {
                    liveSkyUnsupported = true;
                }
            }).sideEffect();
        }
    }

    private final Map<ViewPort, RenderTarget> skyOutputs = new IdentityHashMap<>();
    private com.jme3.renderer.fog.VolumetricFogRenderer transparentFog;
    private static final RenderTargetDefinition SKY_OUTPUT =
            new RenderTargetDefinition(1f, 1, Image.Format.Depth24, Image.Format.RGBA16F);

    /** @return whether the current transparent queue has integrated volumetric fog */
    public boolean hasTransparentVolumetricFog() {
        return transparentFog != null;
    }

    /** Internal standard transparent-material binding. */
    public int bindTransparentVolumetricFog(Shader shader, int unit) {
        return transparentFog.bind(shader, unit);
    }

    private static final class EnvironmentWarmup {
        ViewPort owner;
        ViewPort viewport;
        SkyControl control;
        SkyRenderer renderer;
        boolean requested;
    }

    /** Internal SkyControl queue hook; does not scan scene materials or geometry. */
    public void registerSky(ViewPort viewport, SkyControl control) {
        queuedSkies.put(viewport, control);
    }

    /**
     * Tests whether the selected physical sky's current optical and view tables
     * have executed. Analytic, legacy, pending and unsupported skies return false.
     * Query on the render thread after the viewport render; see TestSkyModels for
     * a complete load, warm-up and restoration example.
     */
    public boolean isPhysicalSkyReady(ViewPort viewport) {
        SkyRenderer sky = viewportSkies.get(viewport);
        return sky != null && sky.isReady(viewport);
    }

    /** Internal capture gate, equivalent to isPhysicalSkyReady. */
    public boolean isSkyReady(ViewPort viewport) {
        return isPhysicalSkyReady(viewport);
    }

    /**
     * Internal EnvironmentLightControl hook. Requests optical/SkyView warm-up in
     * the owner's FrameGraph before capturing a physical lighting source. The
     * private view has no scene geometry, AP volume or post-processing. Returns
     * true only after physical tables have executed, never for analytic fallback.
     */
    public boolean prepareEnvironmentSource(ViewPort owner, AssetManager assets, SkySettings source) {
        if (source.getMode() != SkySettings.Mode.PhysicalAtmosphere) {
            return true;
        }
        EnvironmentWarmup warmup = environmentWarmups.get(source);
        if (warmup == null) {
            warmup = new EnvironmentWarmup();
            warmup.owner = owner;
            warmup.viewport = new ViewPort("EnvironmentSourceWarmup", new Camera(8, 8));
            warmup.viewport.setEnvironmentCapture(true);
            Spatial background = SkyFactory.createSky(assets, source, false);
            background.updateLogicalState(0);
            background.updateGeometricState();
            warmup.control = background.getControl(SkyControl.class);
            warmup.renderer = skyRenderers.computeIfAbsent(assets, SkyRenderer::new);
            environmentWarmups.put(source, warmup);
        }
        warmup.owner = owner;
        warmup.requested = true;
        warmup.renderer.prepare(this, warmup.viewport, warmup.control);
        return warmup.renderer.isReady(warmup.viewport);
    }

    /**
     * Releases viewport-owned sky resources on the render thread with a current
     * graphics context. Required for caller-created capture viewports; managed
     * viewports are released automatically on removal. Ordinary sky modes own no
     * physical resources. Calling repeatedly is safe.
     */
    public void releaseSkyResources(ViewPort viewport) {
        SkyRenderer sky = viewportSkies.remove(viewport);
        if (sky != null) {
            sky.release(viewport);
        }
        queuedSkies.remove(viewport);
        appendLiveSkies(viewport, null);
        RenderTarget output = skyOutputs.remove(viewport);
        if (output != null) {
            SKY_OUTPUT.destroy(output);
        }
        java.util.Iterator<EnvironmentWarmup> pending = environmentWarmups.values().iterator();
        while (pending.hasNext()) {
            EnvironmentWarmup warmup = pending.next();
            if (warmup.owner == viewport) {
                warmup.renderer.release(warmup.viewport);
                pending.remove();
            }
        }
    }

    /**
     * Releases all renderer-owned state for a caller-owned private capture view,
     * including pipelines, graphs, shadows and sky tables. Its framebuffer and
     * scenes remain caller-owned. Call on the render thread after the final use;
     * reusable capture views may retain this state until their operation closes.
     * See EnvironmentCapture for the complete try/finally capture example.
     */
    public void releaseCaptureResources(ViewPort viewport) {
        if (isManagedViewPort(viewport)) {
            throw new IllegalArgumentException("Remove managed viewports through their RenderManager owner");
        }
        cleanupRenderPath(viewport);
    }

    private void appendSkyUpdates(FrameGraph graph, ViewPort viewport) {
        SkyControl control = queuedSkies.get(viewport);
        SkyRenderer previous = viewportSkies.get(viewport);
        SkyRenderer next = control == null || control.getSettings().getMode() != SkySettings.Mode.PhysicalAtmosphere
                ? null : skyRenderers.computeIfAbsent(control.getAssetManager(), SkyRenderer::new);
        if (previous != null && previous != next) {
            previous.release(viewport);
        }
        if (next == null) {
            viewportSkies.remove(viewport);
        } else {
            viewportSkies.put(viewport, next);
            next.prepare(this, viewport, control);
            graph.addExpansionPass("Atmosphere", target -> next.appendLutPasses(target, viewport));
        }
        int index = 0;
        java.util.Iterator<EnvironmentWarmup> pending = environmentWarmups.values().iterator();
        while (pending.hasNext()) {
            EnvironmentWarmup warmup = pending.next();
            if (warmup.owner != viewport) {
                continue;
            }
            if (!warmup.requested) {
                warmup.renderer.release(warmup.viewport);
                pending.remove();
            } else {
                graph.addExpansionPass("EnvironmentSource[" + index++ + "]",
                        target -> warmup.renderer.appendLutPasses(target, warmup.viewport));
            }
        }
    }

    /**
     * Returns the engine-owned whole-viewport graph after the first rendered frame.
     * For diagnostics only: do not rebuild, execute or close it yourself.
     * Processor stages are ordered side effects because legacy processors may
     * change camera, queues and output targets. Their owned resources remain borrowed.
     * <pre>{@code
     * // 第一步：照常添加阴影/后处理，整帧 FG 自动启用，不需要手动安装。
     * viewPort.addProcessor(shadowRenderer);
     * viewPort.addProcessor(filterPostProcessor);
     * // 第二步：在 simpleRender 中查看本帧阶段（首次渲染前可能为 null）。
     * FrameGraph graph = renderManager.getViewPortFrameGraph(viewPort);
     * if (graph != null) {
     *     System.out.println(graph.getExecutionOrder());
     * }
     * // 第三步：照常切换 Forward/Deferred；两者都在整帧图的 OpaquePipeline 中执行。
     * renderManager.setRenderPath(RenderPath.Forward);
     * }</pre>
     * @param viewport rendered viewport
     * @return viewport graph, or null before its first render or for a standalone viewport
     */
    public FrameGraph getViewPortFrameGraph(ViewPort viewport) {
        return viewportGraphs.get(viewport);
    }

    /** Releases pipelines owned by this manager while the graphics context is current. */
    public void cleanupRenderPaths() {
        for (ViewPort viewport : preViewPorts) {
            viewport.releaseVolumetricFogOutput();
        }
        for (ViewPort viewport : viewPorts) {
            viewport.releaseVolumetricFogOutput();
        }
        for (ViewPort viewport : postViewPorts) {
            viewport.releaseVolumetricFogOutput();
        }
        for (SkyRenderer sky : skyRenderers.values()) {
            sky.close();
        }
        skyRenderers.clear();
        viewportSkies.clear();
        queuedSkies.clear();
        environmentWarmups.clear();
        liveSkies.values().forEach(LiveSkyLighting::close);
        liveSkies.clear();
        for (RenderTarget output : skyOutputs.values()) {
            SKY_OUTPUT.destroy(output);
        }
        skyOutputs.clear();
        for (com.jme3.shadow.ShadowManager shadows : shadowManagers.values()) {
            shadows.close();
        }
        shadowManagers.clear();
        try {
            pipelines.cleanup();
        } finally {
            for (FrameGraph graph : viewportGraphs.values()) {
                graph.close();
            }
            viewportGraphs.clear();
            for (FrameGraph graph : queueGraphs.values()) {
                graph.close();
            }
            queueGraphs.clear();
        }
    }

    private void cleanupRenderPath(ViewPort viewport) {
        viewport.releaseVolumetricFogOutput();
        releaseSkyResources(viewport);
        releaseShadowManager(viewport);
        try {
            pipelines.remove(viewport);
        } finally {
            FrameGraph queues = queueGraphs.remove(viewport);
            if (queues != null) {
                queues.close();
            }
            FrameGraph graph = viewportGraphs.remove(viewport);
            if (graph != null) {
                graph.close();
            }
        }
    }

    private boolean isManagedViewPort(ViewPort viewport) {
        return preViewPorts.contains(viewport) || viewPorts.contains(viewport)
                || postViewPorts.contains(viewport);
    }

    private void renderOpaquePath(ViewPort viewport) {
        pipelines.render(viewport);
    }

    private static final Logger logger = Logger.getLogger(RenderManager.class.getName());

    /**
     * Number of vec4 fragment uniform vectors consumed per light in g_LightData (lightColor, lightData1,
     * lightData2/spotDir).
     */
    private static final int VEC4_UNIFORMS_PER_LIGHT = 3;
    /**
     * Fraction of the total fragment uniform budget reserved for shader parameters other than g_LightData
     * (material params, transforms, etc.). A value of 4 means one quarter is reserved.
     */
    private static final int RESERVED_UNIFORM_FRACTION = 4;
    /**
     * Hard upper limit for reserved uniform budget
     */
    private static final int RESERVED_UNIFORMS_MAX = 16;

    private final Renderer renderer;
    private final UniformBindingManager uniformBindingManager = new UniformBindingManager();
    private final ArrayList<ViewPort> preViewPorts = new ArrayList<>();
    private final ArrayList<ViewPort> viewPorts = new ArrayList<>();
    private final ArrayList<ViewPort> postViewPorts = new ArrayList<>();
    private final HashMap<Class<? extends PipelineContext>, PipelineContext> contexts = new HashMap<>();
    private final LinkedList<PipelineContext> usedContexts = new LinkedList<>();
    private final LinkedList<RenderPipeline<? extends PipelineContext>> usedPipelines = new LinkedList<>();
    private RenderPipeline<? extends PipelineContext> defaultPipeline = new com.jme3.renderer.pipeline.FrameGraphPipeline();
    private Camera prevCam = null;
    private int prevViewportWidth = -1;
    private int prevViewportHeight = -1;
    private int defaultFramebufferWidth = -1;
    private int defaultFramebufferHeight = -1;
    private Material forcedMaterial = null;
    private String forcedTechnique = null;
    private RenderState forcedRenderState = null;
    private boolean forcedRenderStateOverridesTechnique;
    private final SafeArrayList<MatParamOverride> forcedOverrides = new SafeArrayList<>(MatParamOverride.class);

    private final Matrix4f orthoMatrix = new Matrix4f();
    private final LightList filteredLightList = new LightList(null);
    private boolean handleTranslucentBucket = true;
    private AppProfiler prof;
    private LightFilter lightFilter = new DefaultLightFilter();
    private TechniqueDef.LightMode preferredLightMode = TechniqueDef.LightMode.SinglePass;
    private int singlePassLightBatchSize = 1;
    private int maxSinglePassLightBatchSize = 16;
    private final MatParamOverride boundDrawBufferId = new MatParamOverride(VarType.Int, "BoundDrawBuffer", 0);
    private Predicate<Geometry> renderFilter;


    /**
     * Creates a high-level rendering interface over the
     * low-level rendering interface.
     *
     * @param renderer The low-level renderer implementation.
     */
    public RenderManager(Renderer renderer) {
        this.renderer = renderer;
        this.forcedOverrides.add(boundDrawBufferId);
        // register default pipeline context
        contexts.put(PipelineContext.class, new DefaultPipelineContext());
        setMaxSinglePassLightBatchSize(maxSinglePassLightBatchSize);
    }

    /**
     * Gets the default pipeline used when a ViewPort does not have a
     * pipeline already assigned to it.
     *
     * @return The default {@link RenderPipeline}, which is {@link com.jme3.renderer.pipeline.FrameGraphPipeline} by default.
     */
    public RenderPipeline<? extends PipelineContext> getPipeline() {
        return defaultPipeline;
    }

    /**
     * Sets the default pipeline used when a ViewPort does not have a
     * pipeline already assigned to it.
     * <p>
     * default={@link com.jme3.renderer.pipeline.FrameGraphPipeline}
     *
     * @param pipeline The default rendering pipeline (not null).
     */
    public void setPipeline(RenderPipeline<? extends PipelineContext> pipeline) {
        assert pipeline != null;
        this.defaultPipeline = pipeline;
    }

    /**
     * Gets the default pipeline context registered under
     * {@link PipelineContext}.
     *
     * @return The default {@link PipelineContext}.
     */
    public PipelineContext getDefaultContext() {
        return getContext(PipelineContext.class);
    }

    /**
     * Gets the pipeline context registered under the given class type.
     *
     * @param type The class type of the context to retrieve.
     * @param <T>  The type of the {@link PipelineContext}.
     * @return The registered context instance, or null if not found.
     */
    @SuppressWarnings("unchecked")
    public <T extends PipelineContext> T getContext(Class<T> type) {
        return (T) contexts.get(type);
    }

    /**
     * Gets the pipeline context registered under the class or creates
     * and registers a new context from the supplier.
     *
     * @param <T>      The type of the {@link PipelineContext}.
     * @param type     The class type under which the context is registered.
     * @param supplier A function interface for creating a new context
     *                 if one is not already registered under the given type.
     * @return The registered or newly created context.
     */
    public <T extends PipelineContext> T getOrCreateContext(Class<T> type, Supplier<T> supplier) {
        T c = getContext(type);
        if (c == null) {
            c = supplier.get();
            registerContext(type, c);
        }
        return c;
    }

    /**
     * Gets the pipeline context registered under the class or creates
     * and registers a new context from the function.
     *
     * @param <T>      The type of the {@link PipelineContext}.
     * @param type     The class type under which the context is registered.
     * @param function A function interface for creating a new context, taking the {@code RenderManager} as an argument,
     *                 if one is not already registered under the given type.
     * @return The registered or newly created context.
     */
    public <T extends PipelineContext> T getOrCreateContext(Class<T> type, Function<RenderManager, T> function) {
        T c = getContext(type);
        if (c == null) {
            c = function.apply(this);
            registerContext(type, c);
        }
        return c;
    }

    /**
     * Registers a pipeline context under the given class type.
     * <p>
     * If another context is already registered under the class, that
     * context will be replaced by the given context.
     *
     * @param type    The class type under which the context is registered.
     * @param context The context instance to register.
     * @param <T>     The type of the {@link PipelineContext}.
     */
    public <T extends PipelineContext> void registerContext(Class<T> type, T context) {
        assert type != null;
        if (context == null) {
            throw new NullPointerException("Context to register cannot be null.");
        }
        contexts.put(type, context);
    }

    /**
     * Gets the application profiler.
     *
     * @return The {@link AppProfiler} instance, or null if none is set.
     */
    public AppProfiler getProfiler() {
        return prof;
    }

    /**
     * Returns the pre ViewPort with the given name.
     *
     * @param viewName The name of the pre ViewPort to look up
     * @return The ViewPort, or null if not found.
     *
     * @see #createPreView(java.lang.String, com.jme3.renderer.Camera)
     */
    public ViewPort getPreView(String viewName) {
        for (int i = 0; i < preViewPorts.size(); i++) {
            if (preViewPorts.get(i).getName().equals(viewName)) {
                return preViewPorts.get(i);
            }
        }
        return null;
    }

    /**
     * Removes the pre ViewPort with the specified name.
     *
     * @param viewName The name of the pre ViewPort to remove
     * @return True if the ViewPort was removed successfully.
     *
     * @see #createPreView(java.lang.String, com.jme3.renderer.Camera)
     */
    public boolean removePreView(String viewName) {
        for (int i = 0; i < preViewPorts.size(); i++) {
            if (preViewPorts.get(i).getName().equals(viewName)) {
                cleanupRenderPath(preViewPorts.get(i));
                preViewPorts.remove(i);
                return true;
            }
        }
        return false;
    }

    /**
     * Removes the specified pre ViewPort.
     *
     * @param view The pre ViewPort to remove
     * @return True if the ViewPort was removed successfully.
     *
     * @see #createPreView(java.lang.String, com.jme3.renderer.Camera)
     */
    public boolean removePreView(ViewPort view) {
        boolean removed=preViewPorts.remove(view);
        if(removed)cleanupRenderPath(view);
        return removed;
    }

    /**
     * Returns the main ViewPort with the given name.
     *
     * @param viewName The name of the main ViewPort to look up
     * @return The ViewPort, or null if not found.
     *
     * @see #createMainView(java.lang.String, com.jme3.renderer.Camera)
     */
    public ViewPort getMainView(String viewName) {
        for (int i = 0; i < viewPorts.size(); i++) {
            if (viewPorts.get(i).getName().equals(viewName)) {
                return viewPorts.get(i);
            }
        }
        return null;
    }

    /**
     * Removes the main ViewPort with the specified name.
     *
     * @param viewName The main ViewPort name to remove
     * @return True if the ViewPort was removed successfully.
     *
     * @see #createMainView(java.lang.String, com.jme3.renderer.Camera)
     */
    public boolean removeMainView(String viewName) {
        for (int i = 0; i < viewPorts.size(); i++) {
            if (viewPorts.get(i).getName().equals(viewName)) {
                cleanupRenderPath(viewPorts.get(i));
                viewPorts.remove(i);
                return true;
            }
        }
        return false;
    }

    /**
     * Removes the specified main ViewPort.
     *
     * @param view The main ViewPort to remove
     * @return True if the ViewPort was removed successfully.
     *
     * @see #createMainView(java.lang.String, com.jme3.renderer.Camera)
     */
    public boolean removeMainView(ViewPort view) {
        boolean removed=viewPorts.remove(view);
        if(removed)cleanupRenderPath(view);
        return removed;
    }

    /**
     * Returns the post ViewPort with the given name.
     *
     * @param viewName The name of the post ViewPort to look up
     * @return The ViewPort, or null if not found.
     *
     * @see #createPostView(java.lang.String, com.jme3.renderer.Camera)
     */
    public ViewPort getPostView(String viewName) {
        for (int i = 0; i < postViewPorts.size(); i++) {
            if (postViewPorts.get(i).getName().equals(viewName)) {
                return postViewPorts.get(i);
            }
        }
        return null;
    }

    /**
     * Removes the post ViewPort with the specified name.
     *
     * @param viewName The post ViewPort name to remove
     * @return True if the ViewPort was removed successfully.
     *
     * @see #createPostView(java.lang.String, com.jme3.renderer.Camera)
     */
    public boolean removePostView(String viewName) {
        for (int i = 0; i < postViewPorts.size(); i++) {
            if (postViewPorts.get(i).getName().equals(viewName)) {
                cleanupRenderPath(postViewPorts.get(i));
                postViewPorts.remove(i);

                return true;
            }
        }
        return false;
    }

    /**
     * Removes the specified post ViewPort.
     *
     * @param view The post ViewPort to remove
     * @return True if the ViewPort was removed successfully.
     *
     * @see #createPostView(java.lang.String, com.jme3.renderer.Camera)
     */
    public boolean removePostView(ViewPort view) {
        boolean removed=postViewPorts.remove(view);
        if(removed)cleanupRenderPath(view);
        return removed;
    }

    /**
     * Returns a read-only list of all pre ViewPorts.
     *
     * @return a read-only list of all pre ViewPorts
     * @see #createPreView(java.lang.String, com.jme3.renderer.Camera)
     */
    public List<ViewPort> getPreViews() {
        return Collections.unmodifiableList(preViewPorts);
    }

    /**
     * Returns a read-only list of all main ViewPorts.
     *
     * @return a read-only list of all main ViewPorts
     * @see #createMainView(java.lang.String, com.jme3.renderer.Camera)
     */
    public List<ViewPort> getMainViews() {
        return Collections.unmodifiableList(viewPorts);
    }

    /**
     * Returns a read-only list of all post ViewPorts.
     *
     * @return a read-only list of all post ViewPorts
     * @see #createPostView(java.lang.String, com.jme3.renderer.Camera)
     */
    public List<ViewPort> getPostViews() {
        return Collections.unmodifiableList(postViewPorts);
    }

    /**
     * Creates a new pre ViewPort, to display the given camera's content.
     *
     * <p>The view will be processed before the main and post viewports.
     *
     * @param viewName the desired viewport name
     * @param cam the Camera to use for rendering (alias created)
     * @return a new instance
     */
    public ViewPort createPreView(String viewName, Camera cam) {
        ViewPort vp = new ViewPort(viewName, cam);
        applyDefaultFramebufferSize(vp);
        preViewPorts.add(vp);
        return vp;
    }

    /**
     * Creates a new main ViewPort, to display the given camera's content.
     *
     * <p>The view will be processed before the post viewports but after
     * the pre viewports.
     *
     * @param viewName the desired viewport name
     * @param cam the Camera to use for rendering (alias created)
     * @return a new instance
     */
    public ViewPort createMainView(String viewName, Camera cam) {
        ViewPort vp = new ViewPort(viewName, cam);
        applyDefaultFramebufferSize(vp);
        viewPorts.add(vp);
        return vp;
    }

    /**
     * Creates a new post ViewPort, to display the given camera's content.
     *
     * <p>The view will be processed after the pre and main viewports.
     *
     * @param viewName the desired viewport name
     * @param cam the Camera to use for rendering (alias created)
     * @return a new instance
     */
    public ViewPort createPostView(String viewName, Camera cam) {
        ViewPort vp = new ViewPort(viewName, cam);
        applyDefaultFramebufferSize(vp);
        postViewPorts.add(vp);
        return vp;
    }

    private void applyDefaultFramebufferSize(ViewPort vp) {
        if (defaultFramebufferWidth > 0 && defaultFramebufferHeight > 0) {
            vp.setRenderTargetSize(defaultFramebufferWidth, defaultFramebufferHeight);
        }
    }

    private void notifyReshape(ViewPort vp, int w, int h) {
        vp.setRenderTargetSize(w, h);
        pipelines.reshape(vp, w, h);
        List<SceneProcessor> processors = vp.getProcessors();
        for (SceneProcessor proc : processors) {
            if (!proc.isInitialized()) {
                proc.initialize(this, vp);
            } else {
                proc.reshape(vp, w, h);
            }
        }
    }

    @Deprecated
    private void notifyRescale(ViewPort vp, float x, float y) {
        List<SceneProcessor> processors = vp.getProcessors();
        for (SceneProcessor proc : processors) {
            if (!proc.isInitialized()) {
                proc.initialize(this, vp);
            } else {
                proc.rescale(vp, x, y);
            }
        }
    }

    /**
     * Internal use only.
     * Updates the resolution of all on-screen cameras to match
     * the given width and height.
     *
     * @param w the new width (in pixels)
     * @param h the new height (in pixels)
     */
    public void notifyReshape(int w, int h) {
        notifyReshape(w, h, w, h);
    }

    /**
     * Internal use only.
     * Updates logical on-screen camera sizes while keeping the physical size of
     * the default framebuffer available for viewport and post-processing work.
     *
     * @param logicalWidth the logical application width
     * @param logicalHeight the logical application height
     * @param framebufferWidth the physical default framebuffer width
     * @param framebufferHeight the physical default framebuffer height
     */
    public void notifyReshape(int logicalWidth, int logicalHeight, int framebufferWidth, int framebufferHeight) {
        prevCam = null;
        int surfaceWidth = Math.max(framebufferWidth, 1);
        int surfaceHeight = Math.max(framebufferHeight, 1);
        defaultFramebufferWidth = surfaceWidth;
        defaultFramebufferHeight = surfaceHeight;
        reshapeViewPorts(preViewPorts, logicalWidth, logicalHeight, surfaceWidth, surfaceHeight);
        reshapeViewPorts(viewPorts, logicalWidth, logicalHeight, surfaceWidth, surfaceHeight);
        reshapeViewPorts(postViewPorts, logicalWidth, logicalHeight, surfaceWidth, surfaceHeight);
    }

    private void reshapeViewPorts(List<ViewPort> viewPorts, int logicalWidth, int logicalHeight,
                                  int surfaceWidth, int surfaceHeight) {
        for (ViewPort vp : viewPorts) {
            FrameBuffer frameBuffer = vp.getOutputFrameBuffer();
            if (vp.isResizeWithDefaultFramebuffer() || frameBuffer == null) {
                Camera cam = vp.getCamera();
                cam.resize(logicalWidth, logicalHeight, true);
                notifyReshape(vp, surfaceWidth, surfaceHeight);
            } else {
                notifyReshape(vp, getFrameBufferWidth(frameBuffer, logicalWidth),
                        getFrameBufferHeight(frameBuffer, logicalHeight));
            }
        }
    }

    private int getFrameBufferWidth(FrameBuffer frameBuffer, int fallbackWidth) {
        return frameBuffer.getWidth() > 0 ? frameBuffer.getWidth() : fallbackWidth;
    }

    private int getFrameBufferHeight(FrameBuffer frameBuffer, int fallbackHeight) {
        return frameBuffer.getHeight() > 0 ? frameBuffer.getHeight() : fallbackHeight;
    }

    /**
     * Internal use only.
     * Updates the scale of all on-screen ViewPorts
     *
     * @deprecated Display scale changes are handled by {@link #notifyReshape(int, int, int, int)}
     * using logical and framebuffer sizes. Built-in contexts no longer call
     * this method.
     *
     * @param x the new horizontal scale
     * @param y the new vertical scale
     */
    @Deprecated
    public void notifyRescale(float x, float y) {
        for (ViewPort vp : preViewPorts) {
            notifyRescale(vp, x, y);
        }
        for (ViewPort vp : viewPorts) {
            notifyRescale(vp, x, y);
        }
        for (ViewPort vp : postViewPorts) {
            notifyRescale(vp, x, y);
        }
    }

    /**
     * Sets a material that will be forced on all rendered geometries.
     * This can be used for debugging (e.g., solid color) or special effects.
     *
     * @param forcedMaterial The material to force, or null to disable forcing.
     */
    public void setForcedMaterial(Material forcedMaterial) {
        this.forcedMaterial = forcedMaterial;
    }

    /**
     * Gets the forced material that overrides materials set on geometries.
     *
     * @return The forced {@link Material}, or null if no material is forced.
     */
    public Material getForcedMaterial() {
        return forcedMaterial;
    }


    /**
     * Returns the forced render state previously set with
     * {@link #setForcedRenderState(com.jme3.material.RenderState) }.
     *
     * @return the forced render state
     */
    public RenderState getForcedRenderState() {
        return forcedRenderState;
    }

    /**
     * Sets the render state to use for all future objects.
     * This overrides the render state set on the material and instead
     * forces this render state to be applied for all future materials
     * rendered. Set to null to return to normal functionality.
     *
     * @param forcedRenderState The forced render state to set, or null
     *     to return to normal
     */
    public void setForcedRenderState(RenderState forcedRenderState) {
        this.forcedRenderState = forcedRenderState;
    }

    /**
     * Returns whether pass-owned state takes precedence over forced techniques.
     * @return false by default, preserving material-owned forced technique state
     */
    public boolean isForcedRenderStateOverridesTechnique() {
        return forcedRenderStateOverridesTechnique;
    }

    /**
     * Gives a non-null forced render state precedence over a technique's state.
     * Use on the render thread only and restore the previous value in a finally
     * block. A null forced state always leaves technique state in effect.
     * This is intended for passes that own their rasterization policy, such as
     * managed shadow maps, whose receiver bias must not stack with material bias.
     * <pre>
     * // 第一步：保存当前通道的状态和优先级。
     * RenderState previous = renderManager.getForcedRenderState();
     * boolean priority = renderManager.isForcedRenderStateOverridesTechnique();
     * try {
     *     // 第二步：设置通道状态并绘制。
     *     renderManager.setForcedRenderState(passState);
     *     renderManager.setForcedRenderStateOverridesTechnique(true);
     *     renderManager.renderGeometry(geometry);
     * } finally {
     *     // 第三步：恢复状态，避免影响后续通道。
     *     renderManager.setForcedRenderState(previous);
     *     renderManager.setForcedRenderStateOverridesTechnique(priority);
     * }
     * </pre>
     * @param override true to prioritize the pass state; false restores the
     * default technique-first behavior
     */
    public void setForcedRenderStateOverridesTechnique(boolean override) {
        forcedRenderStateOverridesTechnique = override;
    }

    /**
     * Sets the timer that should be used to query the time based
     * {@link UniformBinding}s for material world parameters.
     *
     * @param timer The timer to query time world parameters
     */
    public void setTimer(Timer timer) {
        uniformBindingManager.setTimer(timer);
    }

    /**
     * Sets an AppProfiler hook that will be called back for
     * specific steps within a single update frame.  Value defaults
     * to null.
     *
     * @param prof the AppProfiler to use (alias created, default=null)
     */
    public void setAppProfiler(AppProfiler prof) {
        this.prof = prof;
    }

    /**
     * Returns the name of the forced technique.
     *
     * @return The name of the forced technique, or null if none is forced.
     * @see #setForcedTechnique(java.lang.String)
     */
    public String getForcedTechnique() {
        return forcedTechnique;
    }

    /**
     * Sets the forced technique to use when rendering geometries.
     *
     * <p>If the specified technique name is available on the geometry's
     * material, then it is used, otherwise, the
     * {@link #setForcedMaterial(com.jme3.material.Material) forced material} is used.
     * If a forced material is not set and the forced technique name cannot
     * be found on the material, the geometry will <em>not</em> be rendered.
     *
     * @param forcedTechnique The technique to force, or null to disable forcing.
     * @see #renderGeometry(com.jme3.scene.Geometry)
     */
    public void setForcedTechnique(String forcedTechnique) {
        this.forcedTechnique = forcedTechnique;
    }

    /**
     * Adds a forced material parameter to use when rendering geometries.
     * <p>
     * The provided parameter takes precedence over parameters set on the
     * material or any overrides that exist in the scene graph that have the
     * same name.
     *
     * @param override The material parameter override to add.
     * @see #removeForcedMatParam(com.jme3.material.MatParamOverride)
     */
    public void addForcedMatParam(MatParamOverride override) {
        forcedOverrides.add(override);
    }

    /**
     * Removes a material parameter override.
     *
     * @param override The material parameter override to remove.
     * @see #addForcedMatParam(com.jme3.material.MatParamOverride)
     */
    public void removeForcedMatParam(MatParamOverride override) {
        forcedOverrides.remove(override);
    }

    /**
     * Gets the forced material parameters applied to rendered geometries.
     *
     * <p>Forced parameters can be added via
     * {@link #addForcedMatParam(com.jme3.material.MatParamOverride)} or removed
     * via {@link #removeForcedMatParam(com.jme3.material.MatParamOverride)}.
     *
     * @return The forced material parameters.
     */
    public SafeArrayList<MatParamOverride> getForcedMatParams() {
        return forcedOverrides;
    }

    /**
     * Enables or disables alpha-to-coverage.
     *
     * <p>When alpha to coverage is enabled and the renderer implementation
     * supports it, then alpha blending will be replaced with alpha dissolve
     * if multi-sampling is also set on the renderer.
     * This feature allows avoiding of alpha blending artifacts due to
     * lack of triangle-level back-to-front sorting.
     *
     * @param value True to enable alpha-to-coverage, false otherwise.
     */
    public void setAlphaToCoverage(boolean value) {
        renderer.setAlphaToCoverage(value);
    }

    /**
     * True if the translucent bucket should automatically be rendered
     * by the RenderManager.
     *
     * @return true if the translucent bucket is rendered
     *
     * @see #setHandleTranslucentBucket(boolean)
     */
    public boolean isHandleTranslucentBucket() {
        return handleTranslucentBucket;
    }

    /**
     * Enables or disables rendering of the
     * {@link Bucket#Translucent translucent bucket}
     * by the RenderManager. The default is enabled.
     *
     * @param handleTranslucentBucket true to render the translucent bucket
     */
    public void setHandleTranslucentBucket(boolean handleTranslucentBucket) {
        this.handleTranslucentBucket = handleTranslucentBucket;
    }

    /**
     * Internal use only. Sets the world matrix to use for future
     * rendering. This has no effect unless objects are rendered manually
     * using {@link Material#render(com.jme3.scene.Geometry, com.jme3.renderer.RenderManager) }.
     * Using {@link #renderGeometry(com.jme3.scene.Geometry) } will
     * override this value.
     *
     * @param mat The world matrix to set
     */
    public void setWorldMatrix(Matrix4f mat) {
        uniformBindingManager.setWorldMatrix(mat);
    }

    /**
     * Internal use only.
     * Updates the given list of uniforms with {@link UniformBinding uniform bindings}
     * based on the current world state.
     *
     * @param shader (not null)
     */
    public void updateUniformBindings(Shader shader) {
        // A compiled backend may omit unused automatic values; unknown programs
        // and backends without reflection retain the complete binding list.
        updatePreparedUniformBindings(renderer.getShaderUniformBindings(shader));
    }

    /**
     * Updates a backend's already validated automatic bindings on the rendering
     * owner thread. The caller must set the current view/world context first and
     * revalidate the borrowed list after shader/binding edits. This avoids repeating
     * shader import validation inside a retained draw; it never freezes dynamic values.
     * Ordinary material rendering continues to use {@link #updateUniformBindings(Shader)}.
     * <pre>{@code
     * // 第一步：普通调用让 renderer 验证当前 shader 并选择自动参数。
     * List<Uniform> bindings = renderer.getShaderUniformBindings(shader);
     * // 第二步：低层集成在同一渲染线程立即更新，不跨帧保留未经验证的列表。
     * renderManager.updatePreparedUniformBindings(bindings);
     * }</pre>
     * @param bindings validated automatic uniforms, consumed without modifying the list
     */
    public void updatePreparedUniformBindings(java.util.List<com.jme3.shader.Uniform> bindings) {
        uniformBindingManager.updateUniformBindings(bindings, currentViewPort == null
                || currentViewPort.isEnvironmentCapture() ? null : currentViewPort.lightmapMultiplier);
    }

    /**
     * Renders the given geometry.
     *
     * <p>First the proper world matrix is set, if
     * the geometry's {@link Geometry#setIgnoreTransform(boolean) ignore transform}
     * feature is enabled, the identity world matrix is used, otherwise, the
     * geometry's {@link Geometry#getWorldMatrix() world transform matrix} is used.
     *
     * <p>Once the world matrix is applied, the proper material is chosen for rendering.
     * If a {@link #setForcedMaterial(com.jme3.material.Material) forced material} is
     * set on this RenderManager, then it is used for rendering the geometry,
     * otherwise, the {@link Geometry#getMaterial() geometry's material} is used.
     *
     * <p>If a {@link #setForcedTechnique(java.lang.String) forced technique} is
     * set on this RenderManager, then it is selected automatically
     * on the geometry's material and is used for rendering. Otherwise, one
     * of the {@link com.jme3.material.MaterialDef#getTechniqueDefsNames() default techniques} is
     * used.
     *
     * <p>If a {@link #setForcedRenderState(com.jme3.material.RenderState) forced
     * render state} is set on this RenderManager, then it is used
     * for rendering the material, and the material's own render state is ignored.
     * Otherwise, the material's render state is used as intended.
     *
     * @param geom The geometry to render
     *
     * @see Technique
     * @see RenderState
     * @see com.jme3.material.Material#selectTechnique(java.lang.String, com.jme3.renderer.RenderManager)
     * @see com.jme3.material.Material#render(com.jme3.scene.Geometry, com.jme3.renderer.RenderManager)
     */
    public void renderGeometry(Geometry geom) {

        if (renderFilter != null && !isEnvironmentBackground(geom) && !renderFilter.test(geom)) {
            return;
        }

        LightList lightList = geom.getWorldLightList();
        if (lightFilter != null) {
            filteredLightList.clear();
            lightFilter.filterLights(geom, filteredLightList);
            lightList = filteredLightList;
        }

        if (forwardDepth == null) {
            renderGeometry(geom, lightList);
        } else {
            RenderState previous = forcedRenderState;
            boolean overridden = forwardDepth.beginColor(this, geom);
            try {
                renderGeometry(geom, lightList);
            } finally {
                forwardDepth.endColor(this, previous, overridden);
            }
        }
    }

    /**
     * Auto-scale singlePassLightBatchSize exponentially (powers of 2) up to maxSinglePassLightBatchSize only
     * when a tecnique needs it
     *
     * @param tech
     * @param nLights
     */
    private void maybeResizeLightBatch(TechniqueDef tech, int nLights) {
        boolean isSPL = tech.getLightMode() == TechniqueDef.LightMode.SinglePass || tech.getLightMode() == TechniqueDef.LightMode.SinglePassAndImageBased;
        if (isSPL && nLights > singlePassLightBatchSize && singlePassLightBatchSize < maxSinglePassLightBatchSize) {
            singlePassLightBatchSize = Math.min(FastMath.nearestPowerOfTwo(nLights), maxSinglePassLightBatchSize);
        }
    }

    /**
     * Renders a single {@link Geometry} with a specific list of lights.
     * This method applies the world transform, handles forced materials and techniques,
     * and manages the `BoundDrawBuffer` parameter for multi-target frame buffers.
     * Debug groups are closed even when material rendering fails; the original
     * rendering exception still propagates to the caller.
     *
     * @param geom The {@link Geometry} to render.
     * @param lightList The {@link LightList} containing the lights that affect this geometry.
     */
    public void renderGeometry(Geometry geom, LightList lightList) {

        if (renderFilter != null && !isEnvironmentBackground(geom) && !renderFilter.test(geom)) {
            return;
        }

        if ("PreShadow".equals(forcedTechnique) && geom.isDistanceCulled(getViewCamera())) {
            return;
        }
        if (geom instanceof InstancedGeometry) {
            ((InstancedGeometry) geom).prepareForDraw();
        }
        this.renderer.pushDebugGroup(geom.getName());
        try (Renderer.GeometryScope sourceScope = forcedTechnique == null
                ? renderer.beginGeometrySource(geom) : renderer.beginGeometrySource(geom, forcedTechnique);
                com.jme3.renderer.temporal.TemporalScene.Draw temporalDraw = currentTemporal == null ? null : currentTemporal.beginGeometry(geom)) {
            if (geom.isIgnoreTransform()) {
                setWorldMatrix(Matrix4f.IDENTITY);
            } else {
                setWorldMatrix(geom.getWorldMatrix());
            }

            // Use material override to pass the current target index (used in api such as GL ES
            // that do not support glDrawBuffer)
            FrameBuffer currentFb = this.renderer.getCurrentFrameBuffer();
            if (currentFb != null && !currentFb.isMultiTarget()) {
                this.boundDrawBufferId.setValue(currentFb.getTargetIndex());
            }

            Material material = geom.getMaterial();

            if (forcedTechnique == null && forcedMaterial == null
                    && renderer.renderRetainedGeometry(geom, this)) {
                return;
            }

            // If forcedTechnique exists, we try to force it for the render.
            // If it does not exist in the mat def, we check for forcedMaterial and render the geom if not null.
            // Otherwise, the geometry is not rendered.
            if (forcedTechnique != null) {
                MaterialDef matDef = material.getMaterialDef();
                if (matDef.getTechniqueDefs(forcedTechnique) != null) {

                    Technique activeTechnique = material.getActiveTechnique();

                    String previousTechniqueName = activeTechnique != null
                            ? activeTechnique.getDef().getName()
                            : TechniqueDef.DEFAULT_TECHNIQUE_NAME;

                    geom.getMaterial().selectTechnique(forcedTechnique, this);
                    //saving forcedRenderState for future calls
                    RenderState tmpRs = forcedRenderState;
                    if ((!forcedRenderStateOverridesTechnique || forcedRenderState == null)
                            && geom.getMaterial().getActiveTechnique().getDef().getForcedRenderState() != null) {
                        //forcing forced technique renderState
                        forcedRenderState = geom.getMaterial().getActiveTechnique().getDef().getForcedRenderState();
                    }
                    try {
                        material.render(geom, lightList, this);
                        maybeResizeLightBatch(geom.getMaterial().getActiveTechnique().getDef(), lightList.size());
                    } finally {
                        forcedRenderState = tmpRs;
                        material.selectTechnique(previousTechniqueName, this);
                    }

                    //Reverted this part from revision 6197
                    // If forcedTechnique does not exist and forcedMaterial is not set,
                    // the geometry MUST NOT be rendered.
                } else if (forcedMaterial != null) {
                    // use forced material
                    forcedMaterial.render(geom, lightList, this);

                    // resize light batch if needed before rendering
                    maybeResizeLightBatch(forcedMaterial.getActiveTechnique().getDef(), lightList.size());
                }
            } else if (forcedMaterial != null) {
                // use forced material
                forcedMaterial.render(geom, lightList, this);
                // resize light batch if needed before rendering
                maybeResizeLightBatch(forcedMaterial.getActiveTechnique().getDef(), lightList.size());
            } else {
                material.render(geom, lightList, this);
                // resize light batch if needed before rendering
                maybeResizeLightBatch(geom.getMaterial().getActiveTechnique().getDef(), lightList.size());
            }
        } finally {
            this.renderer.popDebugGroup();
        }
    }

    /**
     * Renders the given GeometryList.
     *
     * <p>For every geometry in the list, the
     * {@link #renderGeometry(com.jme3.scene.Geometry) } method is called.
     *
     * @param gl The geometry list to render.
     *
     * @see GeometryList
     * @see #renderGeometry(com.jme3.scene.Geometry)
     */
    public void renderGeometryList(GeometryList gl) {
        for (int i = 0; i < gl.size(); i++) {
            renderGeometry(gl.get(i));
        }
    }

    /**
     * Preloads a scene for rendering.
     *
     * <p>After invocation of this method, the underlying
     * renderer would have uploaded any textures, shaders and meshes
     * used by the given scene to the video driver.
     * Using this method is useful when wishing to avoid the initial pause
     * when rendering a scene for the first time. Note that it is not
     * guaranteed that the underlying renderer will actually choose to upload
     * the data to the GPU so some pause is still to be expected.
     *
     * @param scene The scene to preload
     */
    public void preloadScene(Spatial scene) {
        if (scene instanceof Node) {
            // recurse for all children
            Node n = (Node) scene;
            List<Spatial> children = n.getChildren();
            for (int i = 0; i < children.size(); i++) {
                preloadScene(children.get(i));
            }
        } else if (scene instanceof Geometry) {
            // addUserEvent to the render queue
            Geometry gm = (Geometry) scene;
            if (gm.getMaterial() == null) {
                throw new IllegalStateException("No material is set for Geometry: " + gm.getName());
            }

            gm.getMaterial().preload(this, gm);
            Mesh mesh = gm.getMesh();
            if (mesh != null
                    && mesh.getVertexCount() != 0
                    && mesh.getTriangleCount() != 0) {
                for (VertexBuffer vb : mesh.getBufferList().getArray()) {
                    if (vb.getData() != null && vb.getUsage() != VertexBuffer.Usage.CpuOnly) {
                        renderer.updateBufferData(vb);
                    }
                }
            }
        }
    }

    /**
     * Flattens the given scene graph into the ViewPort's RenderQueue,
     * checking for culling as the call goes down the graph recursively.
     *
     * <p>First, the scene is checked for culling based on the <code>Spatial</code>s
     * {@link Spatial#setCullHint(com.jme3.scene.Spatial.CullHint) cull hint},
     * if the camera frustum contains the scene, then this method is recursively
     * called on its children.
     *
     * <p>When the scene's leaves or {@link Geometry geometries} are reached,
     * they are each enqueued into the
     * {@link ViewPort#getQueue() ViewPort's render queue}.
     *
     * <p>In addition to enqueuing the visible geometries, this method
     * also scenes which cast or receive shadows, by putting them into the
     * RenderQueue's
     * {@link RenderQueue#addToQueue(com.jme3.scene.Geometry, com.jme3.renderer.queue.RenderQueue.Bucket)
     * shadow queue}. Each Spatial which has its
     * {@link Spatial#setShadowMode(com.jme3.renderer.queue.RenderQueue.ShadowMode) shadow mode}
     * set to not off, will be put into the appropriate shadow queue, note that
     * this process does not check for frustum culling on any
     * {@link ShadowMode#Cast shadow casters}, as they don't have to be
     * in the eye camera frustum to cast shadows on objects that are inside it.
     *
     * @param scene The scene to flatten into the queue
     * @param vp The ViewPort provides the {@link ViewPort#getCamera() camera}
     *     used for culling and the {@link ViewPort#getQueue() queue} used to
     *     contain the flattened scene graph.
     */
    public void renderScene(Spatial scene, ViewPort vp) {
        // reset of the camera plane state for proper culling
        // (must be 0 for the first note of the scene to be rendered)
        vp.getCamera().setPlaneState(0);
        // queue the scene for rendering
        renderSubScene(scene, vp);
    }

    /**
     * Recursively renders the scene.
     *
     * @param scene the scene to be rendered (not null)
     * @param vp the ViewPort to render in (not null)
     */
    private boolean isEnvironmentBackground(Geometry geometry) {
        return currentViewPort != null && currentViewPort.hasEnvironmentBackgroundOverride()
                && currentViewPort.getEnvironmentBackground() == geometry;
    }

    private void renderSubScene(Spatial scene, ViewPort vp) {
        if (vp.hasEnvironmentBackgroundOverride() && scene.getQueueBucket() == Bucket.Sky) {
            return;
        }
        OpaquePipeline pipeline = getPipeline(vp);
        if (pipeline != null && pipeline.handlesSceneQueue(scene)) {
            return;
        }

        // Opaque registration can finish later in this frame, even with view
        // processors. Only the GPU pipeline knows the actual fallback draws.
        boolean gpu = pipeline instanceof com.jme3.renderer.gpuscene.GpuScenePipeline
                && ((com.jme3.renderer.gpuscene.GpuScenePipeline) pipeline).isActive();
        if (scene instanceof Geometry && !(scene instanceof InstancedGeometry)
                && (!gpu || scene.getQueueBucket() != Bucket.Opaque)
                && !((Geometry) scene).isGrouped() && scene.isDistanceCulled(vp.getCamera())) {
            return;
        }

        // check culling first.
        if (!scene.checkCulling(vp.getCamera())) {
            return;
        }
        scene.runControlRender(this, vp);
        if (scene instanceof Node) {
            // Recurse for all children
            Node n = (Node) scene;
            List<Spatial> children = n instanceof com.jme3.scene.GeometryGroupNode
                    ? ((com.jme3.scene.GeometryGroupNode) n).getRenderChildren() : n.getChildren();
            // Saving cam state for culling
            int camState = vp.getCamera().getPlaneState();
            boolean skipInstances = !gpu && n instanceof com.jme3.scene.instancing.InstancedNode
                    && n.isDistanceCulled(vp.getCamera());
            for (int i = 0; i < children.size(); i++) {
                Spatial child = children.get(i);
                if (child instanceof InstancedGeometry && (skipInstances
                        || (gpu && child.getQueueBucket() != Bucket.Opaque && child.isDistanceCulled(vp.getCamera())))) {
                    continue;
                }
                // Restoring cam state before proceeding children recursively
                vp.getCamera().setPlaneState(camState);
                renderSubScene(child, vp);
            }
        } else if (scene instanceof Geometry) {
            // addUserEvent to the render queue
            Geometry gm = (Geometry) scene;
            if (gm.getMaterial() == null) {
                throw new IllegalStateException("No material is set for Geometry: " + gm.getName());
            }
            vp.getQueue().addToQueue(gm, scene.getQueueBucket());
        }
    }

    /**
     * Returns the camera currently used for rendering.
     *
     * <p>The camera can be set with {@link #setCamera(com.jme3.renderer.Camera, boolean) }.
     *
     * @return the camera currently used for rendering.
     */
    public Camera getCurrentCamera() {
        return prevCam;
    }

    /**
     * Returns the viewer for distance culling even while a shadow camera is
     * bound. Outside viewport rendering falls back to the current camera.
     * @return the borrowed camera, or null before the first camera binding
     * @see Spatial#setDistanceCull(float)
     */
    public Camera getViewCamera() {
        return currentViewPort == null ? prevCam : currentViewPort.getCamera();
    }

    /**
     * The renderer implementation used for rendering operations.
     *
     * @return The renderer implementation
     *
     * @see #RenderManager(com.jme3.renderer.Renderer)
     * @see Renderer
     */
    public Renderer getRenderer() {
        return renderer;
    }

    /**
     * Flushes the ViewPort's {@link ViewPort#getQueue() render queue}
     * by rendering each of its visible buckets.
     * By default, the queues will be cleared automatically after rendering,
     * so there's no need to clear them manually.
     *
     * @param vp The ViewPort of which the queue will be flushed
     *
     * @see RenderQueue#renderQueue(com.jme3.renderer.queue.RenderQueue.Bucket,
     *     com.jme3.renderer.RenderManager, com.jme3.renderer.Camera)
     * @see #renderGeometryList(com.jme3.renderer.queue.GeometryList)
     */
    public void flushQueue(ViewPort vp) {
        renderViewPortQueues(vp, true);
    }

    /**
     * Clears the queue of the given ViewPort.
     * Simply calls {@link RenderQueue#clear() } on the ViewPort's
     * {@link ViewPort#getQueue() render queue}.
     *
     * @param vp The ViewPort of which the queue will be cleared.
     *
     * @see RenderQueue#clear()
     * @see ViewPort#getQueue()
     */
    public void clearQueue(ViewPort vp) {
        vp.getQueue().clear();
    }

    /**
     * Sets the light filter to use when rendering lit Geometries.
     *
     * @see LightFilter
     * @param lightFilter The light filter. Set it to null if you want all lights to be rendered.
     */
    public void setLightFilter(LightFilter lightFilter) {
        this.lightFilter = lightFilter;
    }

    /**
     * Returns the current LightFilter.
     *
     * @return the current light filter
     */
    public LightFilter getLightFilter() {
        return this.lightFilter;
    }

    /**
     * Defines what light mode will be selected when a technique offers several light modes.
     *
     * @param preferredLightMode The light mode to use.
     */
    public void setPreferredLightMode(TechniqueDef.LightMode preferredLightMode) {
        this.preferredLightMode = preferredLightMode;
    }

    /**
     * Returns the preferred light mode.
     *
     * @return the light mode.
     */
    public TechniqueDef.LightMode getPreferredLightMode() {
        return preferredLightMode;
    }

    /**
     * Returns the number of lights used for each pass when the light mode is single pass.
     *
     * <p>
     * This value is automatically scaled up (in powers of two, up to
     * {@link #getMaxSinglePassLightBatchSize()}) during rendering whenever a geometry has more lights than
     * the current batch size.
     *
     * @return the number of lights.
     */
    public int getSinglePassLightBatchSize() {
        return singlePassLightBatchSize;
    }

    /**
     * Sets the number of lights to use for each pass when the light mode is single pass, and simultaneously
     * sets the maximum batch size to the same value.
     *
     * <p>
     * This effectively pins the batch size and disables the automatic scaling, which is useful when you know
     * in advance how many lights your scene uses.
     *
     * <p>
     * To set only the upper limit while still allowing automatic scaling, use
     * {@link #setMaxSinglePassLightBatchSize(int)} instead.
     *
     * @param singlePassLightBatchSize the number of lights (minimum 1).
     */
    public void setSinglePassLightBatchSize(int singlePassLightBatchSize) {
        this.singlePassLightBatchSize = Math.max(singlePassLightBatchSize, 1);
        this.maxSinglePassLightBatchSize = this.singlePassLightBatchSize;
    }

    /**
     * Returns the maximum number of lights allowed in a single pass batch.
     *
     * <p>
     * The batch size will never be auto-scaled beyond this value.
     *
     * @return the maximum single pass light batch size.
     */
    public int getMaxSinglePassLightBatchSize() {
        return maxSinglePassLightBatchSize;
    }

    /**
     * Sets the maximum number of lights allowed in a single pass batch.
     *
     * <p>
     * The requested value is clamped to a hardware-safe upper bound.
     *
     * <p>
     * If the current {@link #getSinglePassLightBatchSize() batch size} exceeds the new maximum, it is clamped
     * down to the new maximum. Otherwise the current batch size is left unchanged and will continue to
     * auto-scale up to the new limit.
     *
     * @param maxSinglePassLightBatchSize    the maximum number of lights (minimum 1).
     */
    public void setMaxSinglePassLightBatchSize(int maxSinglePassLightBatchSize) {
        this.maxSinglePassLightBatchSize = Math.max(maxSinglePassLightBatchSize, 1);
        // Clamp to a hardware-safe value.
        Integer fragUniformVecs = renderer.getLimits().get(Limits.FragmentUniformVectors);
        if (fragUniformVecs != null && fragUniformVecs > 0) {
            int reservedUniforms = Math.min(Math.max(fragUniformVecs / RESERVED_UNIFORM_FRACTION, 1), RESERVED_UNIFORMS_MAX);
            int maxBatchForHardware = Math.max((fragUniformVecs - reservedUniforms) / VEC4_UNIFORMS_PER_LIGHT, 1);
            if (this.maxSinglePassLightBatchSize > 16 && maxBatchForHardware < 16) {
                logger.log(Level.WARNING,
                        "setMaxSinglePassLightBatchSize({0}) was requested but hardware only supports"
                                + " {1} lights per pass (FragmentUniformVectors={2}); clamping to {1}.",
                        new Object[] { maxSinglePassLightBatchSize, maxBatchForHardware, fragUniformVecs });
            }
            this.maxSinglePassLightBatchSize = Math.min(this.maxSinglePassLightBatchSize, maxBatchForHardware);
        }
        if (singlePassLightBatchSize > this.maxSinglePassLightBatchSize) {
            singlePassLightBatchSize = this.maxSinglePassLightBatchSize;
        }
    }

    /**
     * Renders the given viewport queues.
     *
     * <p>Changes the {@link Renderer#setDepthRange(float, float) depth range}
     * appropriately as expected by each queue and then calls
     * {@link RenderQueue#renderQueue(com.jme3.renderer.queue.RenderQueue.Bucket,
     * com.jme3.renderer.RenderManager, com.jme3.renderer.Camera, boolean) }
     * on the queue. Makes sure to restore the depth range to [0, 1]
     * at the end of the call.
     * Note that the {@link Bucket#Translucent translucent bucket} is NOT
     * rendered by this method. Instead, the user should call
     * {@link #renderTranslucentQueue(com.jme3.renderer.ViewPort) }
     * after this call.
     *
     * @param vp the viewport of which queue should be rendered
     * @param flush If true, the queues will be cleared after
     *     rendering.
     *
     * @see RenderQueue
     * @see #renderTranslucentQueue(com.jme3.renderer.ViewPort)
     */
    public void renderViewPortQueues(ViewPort vp, boolean flush) {
        boolean managed = isManagedViewPort(vp);
        FrameGraph graph = managed
                ? queueGraphs.computeIfAbsent(vp, key -> new FrameGraph()) : new FrameGraph();
        graph.beginFrame();
        FrameGraph.PassBuilder previous = null;
        for (Bucket bucket : new Bucket[] {Bucket.Opaque, Bucket.Sky, Bucket.Transparent, Bucket.Gui}) {
            FrameGraph.PassBuilder pass = graph.addPass(bucket.name(), context -> {
                renderGraphBucket(vp, bucket, flush);
            }).sideEffect();
            if (previous != null) {
                pass.after(previous);
            }
            previous = pass;
        }
        try {
            graph.execute(this, vp, vp.getQueue());
        } finally {
            if (!managed) {
                graph.close();
            }
        }
    }

    /**
     * Declares ordinary geometry buckets in an existing planning scope. Native
     * pre-normal/glow passes use this to avoid creating a second graph.
     * <pre>{@code
     * // 在 addExpansionPass 回调中，先声明绑定目标/技术的 Prepare Pass。
     * renderManager.appendQueuePasses(graph, viewPort, false);
     * // false 保留队列，供后面的正式绘制使用；随后声明 Restore Pass 恢复状态。
     * }</pre>
     * @param graph viewport graph currently being declared
     * @param viewport geometry source
     * @param flush whether to consume rendered geometry
     */
    public void appendQueuePasses(FrameGraph graph, ViewPort viewport, boolean flush) {
        for (Bucket bucket : new Bucket[] {Bucket.Opaque, Bucket.Sky, Bucket.Transparent, Bucket.Gui}) {
            graph.addScenePass(bucket.name(), context -> renderGraphBucket(viewport, bucket, flush)).sideEffect();
        }
    }

    private void renderGraphBucket(ViewPort vp, Bucket bucket, boolean flush) {
        RenderQueue queue = vp.getQueue();
        Camera camera = vp.getCamera();
        if (bucket != Bucket.Opaque && queue.isQueueEmpty(bucket)) {
            return;
        }
        if (prof != null) {
            prof.vpStep(VpStep.RenderBucket, vp, bucket);
        }
        if (bucket == Bucket.Sky) {
            renderer.setDepthRange(1, 1);
        } else if (bucket == Bucket.Gui) {
            renderer.setDepthRange(0, 0);
            setCamera(camera, true, vp.getRenderTargetWidth(), vp.getRenderTargetHeight());
        }
        try {
            if (bucket == Bucket.Opaque && flush && vp == currentViewPort) {
                forwardDepth = vp.getDepthPrePass();
            }
            queue.renderQueue(bucket, this, camera, flush);
        } finally {
            forwardDepth = null;
            if (bucket == Bucket.Gui) {
                setCamera(camera, false, vp.getRenderTargetWidth(), vp.getRenderTargetHeight());
            }
            if (bucket == Bucket.Gui || bucket == Bucket.Sky) {
                renderer.setDepthRange(0, 1);
            }
        }
    }

    /**
     * Renders the {@link Bucket#Translucent translucent queue} on the viewPort.
     *
     * <p>This call does nothing unless {@link #setHandleTranslucentBucket(boolean) }
     * is set to true. This method clears the translucent queue after rendering
     * it.
     *
     * @param vp The viewport of which the translucent queue should be rendered.
     *
     * @see #renderViewPortQueues(com.jme3.renderer.ViewPort, boolean)
     * @see #setHandleTranslucentBucket(boolean)
     */
    public void renderTranslucentQueue(ViewPort vp) {
        if (prof != null) {
            prof.vpStep(VpStep.RenderBucket, vp, Bucket.Translucent);
        }

        RenderQueue rq = vp.getQueue();
        if (!rq.isQueueEmpty(Bucket.Translucent) && handleTranslucentBucket) {
            rq.renderQueue(Bucket.Translucent, this, vp.getCamera(), true);
        }
    }

    private void setViewPort(Camera cam, int surfaceWidth, int surfaceHeight) {
        // this will make sure to clearReservations viewport only if needed
        if (cam != prevCam || cam.isViewportChanged()
                || surfaceWidth != prevViewportWidth || surfaceHeight != prevViewportHeight) {
            int viewX  = (int) (cam.getViewPortLeft() * surfaceWidth);
            int viewY  = (int) (cam.getViewPortBottom() * surfaceHeight);
            int viewX2 = (int) (cam.getViewPortRight() * surfaceWidth);
            int viewY2 = (int) (cam.getViewPortTop() * surfaceHeight);
            int viewWidth  = viewX2 - viewX;
            int viewHeight = viewY2 - viewY;
            uniformBindingManager.setViewPort(viewX, viewY, viewWidth, viewHeight);
            renderer.setViewPort(viewX, viewY, viewWidth, viewHeight);
            renderer.setClipRect(viewX, viewY, viewWidth, viewHeight);
            cam.clearViewportChanged();
            prevCam = cam;
            prevViewportWidth = surfaceWidth;
            prevViewportHeight = surfaceHeight;

//            float translateX = viewWidth == viewX ? 0 : -(viewWidth + viewX) / (viewWidth - viewX);
//            float translateY = viewHeight == viewY ? 0 : -(viewHeight + viewY) / (viewHeight - viewY);
//            float scaleX = viewWidth == viewX ? 1f : 2f / (viewWidth - viewX);
//            float scaleY = viewHeight == viewY ? 1f : 2f / (viewHeight - viewY);
//
//            orthoMatrix.loadIdentity();
//            orthoMatrix.setTranslation(translateX, translateY, 0);
//            orthoMatrix.setScale(scaleX, scaleY, 0);

            orthoMatrix.loadIdentity();
            orthoMatrix.setTranslation(-1f, -1f, 0f);
            orthoMatrix.setScale(2f / cam.getWidth(), 2f / cam.getHeight(), 0f);
        }
    }

    private void setViewProjection(Camera cam, boolean ortho) {
        if (ortho) {
            uniformBindingManager.setCamera(cam, Matrix4f.IDENTITY, orthoMatrix, orthoMatrix);
        } else {
            uniformBindingManager.setCamera(cam, cam.getViewMatrix(), cam.getProjectionMatrix(),
                    cam.getViewProjectionMatrix());
        }
    }

    /**
     * Sets the camera to use for rendering.
     *
     * <p>First, the camera's
     * {@link Camera#setViewPort(float, float, float, float) view port parameters}
     * are applied. Then, the camera's {@link Camera#getViewMatrix() view} and
     * {@link Camera#getProjectionMatrix() projection} matrices are set
     * on the renderer. If <code>ortho</code> is <code>true</code>, then
     * instead of using the camera's view and projection matrices, an ortho
     * matrix is computed and used instead of the view projection matrix.
     * The ortho matrix converts from the range (0 ~ Width, 0 ~ Height, -1 ~ +1)
     * to the clip range (-1 ~ +1, -1 ~ +1, -1 ~ +1).
     *
     * @param cam The camera to set
     * @param ortho True if to use orthographic projection (for GUI rendering),
     *     false if to use the camera's view and projection matrices.
     */
    public void setCamera(Camera cam, boolean ortho) {
        setCamera(cam, ortho, cam.getWidth(), cam.getHeight());
    }

    /**
     * Sets the camera while applying its normalized viewport to an explicit
     * render-target size.
     *
     * <p>This overload is intended for rendering paths where camera dimensions
     * are logical coordinates but the framebuffer uses a different physical
     * size, such as HiDPI, supersampling, and post-processing.</p>
     *
     * @param cam the camera to set
     * @param ortho true to use GUI orthographic projection
     * @param targetWidth physical render-target width
     * @param targetHeight physical render-target height
     */
    public void setCamera(Camera cam, boolean ortho, int targetWidth, int targetHeight) {
        // Tell the light filter which camera to use for filtering.
        if (lightFilter != null) {
            lightFilter.setCamera(cam);
        }
        setViewPort(cam, targetWidth, targetHeight);
        setViewProjection(cam, ortho);
    }

    /**
     * Draws the viewport but without notifying {@link SceneProcessor scene
     * processors} of any rendering events.
     *
     * @param vp The ViewPort to render
     *
     * @see #renderViewPort(com.jme3.renderer.ViewPort, float)
     */
    public void renderViewPortRaw(ViewPort vp) {
        setCamera(vp.getCamera(), false, vp.getRenderTargetWidth(), vp.getRenderTargetHeight());
        List<Spatial> scenes = vp.getScenes();
        for (int i = scenes.size() - 1; i >= 0; i--) {
            renderScene(scenes.get(i), vp);
        }
        flushQueue(vp);
    }

    /**
     * Applies the ViewPort's Camera and FrameBuffer in preparation
     * for rendering.
     *
     * @param vp The ViewPort to apply.
     */
    public void applyViewPort(ViewPort vp) {
        renderer.setFrameBuffer(vp.getOutputFrameBuffer());
        setCamera(vp.getCamera(), false, vp.getRenderTargetWidth(), vp.getRenderTargetHeight());
        if (vp.isClearDepth() || vp.isClearColor() || vp.isClearStencil()) {
            if (vp.isClearColor()) {
                renderer.setBackgroundColor(vp.getBackgroundColor());
            }
            renderer.clearBuffers(vp.isClearColor(), vp.isClearDepth(), vp.isClearStencil());
        }
    }

    /**
     * Renders the {@link ViewPort} using the ViewPort's {@link RenderPipeline}.
     * <p>
     * If the ViewPort's RenderPipeline is null, the pipeline returned by
     * {@link #getPipeline()} is used instead.
     * <p>
     * If the ViewPort is disabled, no rendering will occur.
     *
     * @param vp View port to render
     * @param tpf Time per frame value
     */
    public void renderViewPort(ViewPort vp, float tpf) {
        if (!vp.isEnabled()) {
            vp.releaseVolumetricFogOutput();
            releaseSkyResources(vp);
            return;
        }
        RenderPipeline<? extends PipelineContext> pipeline = vp.getPipeline();
        if (pipeline == null) {
            pipeline = defaultPipeline;
        }
        renderViewPort(vp, tpf, pipeline);
    }

    private <T extends PipelineContext> void renderViewPort(ViewPort vp, float tpf, RenderPipeline<T> pipeline) {
        ViewPort previousViewPort = currentViewPort;
        currentViewPort = vp;
        try {
            renderViewPortPipeline(vp, tpf, pipeline);
        } finally {
            currentViewPort = previousViewPort;
        }
    }

    private <T extends PipelineContext> void renderViewPortPipeline(ViewPort vp, float tpf, RenderPipeline<T> pipeline) {
        T context = pipeline.fetchPipelineContext(this);
        if (context == null) {
            throw new NullPointerException("Failed to fetch pipeline context.");
        }
        if (!context.startViewPortRender(this, vp)) {
            usedContexts.add(context);
        }
        if (!pipeline.hasRenderedThisFrame()) {
            usedPipelines.add(pipeline);
            pipeline.startRenderFrame(this);
        }

        pipeline.pipelineRender(this, context, vp, tpf);
        context.endViewPortRender(this, vp);
    }

    /**
     * Executes the FrameGraph viewport stages through the upstream pipeline lifecycle.
     * Internal entry point for FrameGraphPipeline; call renderViewPort normally.
     * Runs on the render thread with a current context. Temporary state and queues
     * are restored in finally blocks. See FrameGraphPipeline for switching examples.
     * @param vp viewport being rendered
     * @param tpf elapsed time in seconds
     */
    public void renderFrameGraphViewPort(ViewPort vp, float tpf) {
        if (!vp.isEnabled()) {
            vp.releaseVolumetricFogOutput();
            releaseSkyResources(vp);
            return;
        }
        final com.jme3.post.WorldSettings fogSettings = vp.getVolumetricFogSettings();
        final VolumetricFogOutput fog;
        if (fogSettings == null) {
            fog = null;
        } else if (fogSettings.isVolumetricFogEnabled() && getClass() == RenderManager.class
                && !vp.isEnvironmentCapture()
                && com.jme3.renderer.fog.VolumetricFogRenderer.isSupported(renderer)) {
            fog = vp.getVolumetricFogOutput();
        } else {
            vp.releaseVolumetricFogOutput();
            fog = null;
        }
        if (prof != null) {
            prof.vpStep(VpStep.BeginRender, vp, null);
        }
        final SafeArrayList<SceneProcessor> processors =
                vp.getProcessors().isEmpty() ? null : vp.getProcessors();
        boolean managed = isManagedViewPort(vp);
        FrameGraph graph = managed
                ? viewportGraphs.computeIfAbsent(vp, key -> new FrameGraph()) : new FrameGraph();
        // Rebuild logical stages each frame; processor preFrame may change the output target.
        // Do not capture that framebuffer before preFrame has executed.
        graph.beginFrame();
        FrameGraph.PassBuilder preFrame = graph.addPass("PreFrame", context -> {
            // Each frame needs a live consumer. A diagnostic filter can cut off
            // a temporal effect without disabling it or calling its preFrame.
            var previousTemporal = vp.getTemporalScene();
            if (previousTemporal != null) {
                previousTemporal.restoreCamera();
                vp.setTemporalScene(null);
            }
            try {
                if (processors != null) {
                    if (prof != null) {
                        prof.vpStep(VpStep.PreFrame, vp, null);
                    }
                    for (SceneProcessor proc : processors.getArray()) {
                        if (!proc.isInitialized()) {
                            proc.initialize(this, vp);
                        }
                        proc.setProfiler(this.prof);
                        if (prof != null) {
                            prof.spStep(SpStep.ProcPreFrame, proc.getClass().getSimpleName());
                        }
                        proc.preFrame(tpf);
                    }
                }
            } finally {
                if (previousTemporal != null && previousTemporal != vp.getTemporalScene()) {
                    previousTemporal.resetHistory();
                }
            }
        }).sideEffect();
        if (processors != null) {
            for (SceneProcessor processor : processors.getArray()) {
                if (processor instanceof FrameGraph.SceneInputs) {
                    ((FrameGraph.SceneInputs) processor).declareSceneInputs(graph, preFrame);
                }
            }
        }
        FrameGraph.PassBuilder prepareOutput = graph.addPass("PrepareOutput", context -> {
            renderer.setFrameBuffer(vp.getOutputFrameBuffer());
            setCamera(vp.getCamera(), false, vp.getRenderTargetWidth(), vp.getRenderTargetHeight());
            if (vp.isClearDepth() || vp.isClearColor() || vp.isClearStencil()) {
                if (vp.isClearColor()) {
                    renderer.setBackgroundColor(vp.getBackgroundColor());
                }
                renderer.clearBuffers(vp.isClearColor(),
                        vp.isClearDepth(),
                        vp.isClearStencil());
            }
        }).sideEffect().after(preFrame);
        FrameGraph.PassBuilder sceneQueue = graph.addPass("SceneQueue", context -> {
            queuedSkies.remove(vp);
            for (LiveSkyLighting live : liveSkies.values()) {
                if (live.owner == vp) {
                    live.requested = false;
                }
            }
            for (EnvironmentWarmup warmup : environmentWarmups.values()) {
                if (warmup.owner == vp) {
                    warmup.requested = false;
                }
            }
            OpaquePipeline selected = getPipeline(vp);
            if (selected != null && selected.isInitialized()) {
                selected.prepareSceneQueue();
            }
            if (prof != null) {
                prof.vpStep(VpStep.RenderScene, vp, null);
            }
            List<Spatial> scenes = vp.getScenes();
            for (int i = scenes.size() - 1; i >= 0; i--) {
                renderScene(scenes.get(i), vp);
            }
            Spatial background = vp.getEnvironmentBackground();
            if (vp.hasEnvironmentBackgroundOverride() && background != null) {
                background.updateLogicalState(0);
                background.updateGeometricState();
                background.runControlRender(this, vp);
                if (background instanceof Geometry) {
                    vp.getQueue().addToQueue((Geometry) background, Bucket.Sky);
                }
            }
        }).sideEffect().after(prepareOutput);
        FrameBuffer[] skyOriginalOutput = new FrameBuffer[1];
        boolean[] skyRedirected = new boolean[1];
        FrameGraph.PassBuilder shadowAndPostQueue = graph.addExpansionPass("ShadowAndPostQueue", current -> {
            appendSkyUpdates(current, vp);
            appendLiveSkies(vp, current);
            SkyRenderer sky = viewportSkies.get(vp);
            if (sky != null && sky.isPhysical(vp) && !vp.isEnvironmentCapture()
                    && vp.getOutputFrameBuffer() == null) {
                // Physical AP needs sampled depth. Only the physical default-output
                // path owns this target; old skies and existing FPP targets bypass it.
                current.addPass("Sky.PrepareSceneOutput", context -> {
                    int width = vp.getRenderTargetWidth();
                    int height = vp.getRenderTargetHeight();
                    RenderTarget output = skyOutputs.get(vp);
                    if (output != null && (output.getFrameBuffer().getWidth() != width
                            || output.getFrameBuffer().getHeight() != height)) {
                        SKY_OUTPUT.destroy(output);
                        output = null;
                    }
                    if (output == null) {
                        output = SKY_OUTPUT.create(renderer, width, height);
                        skyOutputs.put(vp, output);
                    }
                    skyOriginalOutput[0] = vp.getOutputFrameBuffer();
                    skyRedirected[0] = true;
                    vp.setOutputFrameBuffer(output.getFrameBuffer());
                    renderer.setFrameBuffer(output.getFrameBuffer());
                    setCamera(vp.getCamera(), false, width, height);
                    renderer.setBackgroundColor(vp.getBackgroundColor());
                    renderer.clearBuffers(vp.isClearColor(), vp.isClearDepth(), vp.isClearStencil());
                }).sideEffect();
            } else if (skyOutputs.containsKey(vp)) {
                SKY_OUTPUT.destroy(skyOutputs.remove(vp));
            }
            if (fog != null && fog.renderer().hasMedia(vp, fogSettings)) {
                current.addPass("Fog.PrepareOutput", context -> fog.begin(this, vp)).sideEffect();
            }
            current.addExpansionPass("ManagedShadows", target -> getShadowManager(vp).appendPasses(target));
            if (processors != null) {
                if (prof != null) {
                    prof.vpStep(VpStep.PostQueue, vp, null);
                }
                int index = 0;
                for (SceneProcessor proc : processors.getArray()) {
                    if (prof != null) {
                        prof.spStep(SpStep.ProcPostQueue, proc.getClass().getSimpleName());
                    }
                    if (!(proc instanceof TiledDeferredProcessor)) {
                        current.addExpansionPass("Processor[" + index + "]:" + proc.getClass().getSimpleName(),
                            target -> proc.appendPostQueuePasses(target, vp.getQueue()));
                    }
                    index++;
                }
            }
        }).sideEffect().after(sceneQueue);
        FrameGraph.PassBuilder opaquePipeline = graph.addExpansionPass("OpaquePipeline", current -> {
            vp.beginDepthPrePass(this);
            current.addPass("BeginTemporalMain", context -> {
                currentTemporal = vp.getTemporalScene();
                var temporalPipeline = getPipeline(vp);
                if (currentTemporal != null
                        && !(temporalPipeline instanceof com.jme3.renderer.gpuscene.GpuScenePipeline
                        && ((com.jme3.renderer.gpuscene.GpuScenePipeline) temporalPipeline).isActive())) {
                    currentTemporal.captureScene();
                }
            }).sideEffect();
            pipelines.appendPasses(current, vp);
        }).sideEffect().after(shadowAndPostQueue);
        FrameGraph.PassBuilder forwardAndBuckets = graph.addExpansionPass("ForwardAndBuckets", current -> {
            // An unsupported deferred viewport can fall back before creating any batch.
            current.planSceneNormals(null, null);
            DepthPrePass depthPass = vp.getDepthPrePass();
            if (depthPass != null && !vp.getQueue().isQueueEmpty(Bucket.Opaque)) {
                current.addPass("DepthPrePass", context -> depthPass.forward(this, vp)).sideEffect();
            }
            if (prof != null) {
                prof.vpStep(VpStep.FlushQueue, vp, null);
            }
            if (getClass() != RenderManager.class) {
                // Preserve legacy RenderManager subclasses overriding flushQueue.
                current.addScenePass("CompatibilityFlush", context -> flushQueue(vp)).sideEffect();
            } else if (fog != null && fog.isReady()) {
                current.addScenePass("Opaque", context -> renderGraphBucket(vp, Bucket.Opaque, true)).sideEffect();
                current.addPass("Sky", context -> renderGraphBucket(vp, Bucket.Sky, true)).sideEffect();
                SkyRenderer sky = viewportSkies.get(vp);
                if (sky != null && sky.isPhysical(vp)) {
                    current.addExpansionPass("AtmosphereComposite",
                            target -> sky.appendAerialPerspectivePass(target, vp)).sideEffect();
                }
                if (fog.needsDepthResolve()) {
                    current.addPass("Fog.ResolveDepth", context -> fog.resolveDepth(vp, renderer)).sideEffect();
                }
                if (processors != null) {
                    for (SceneProcessor processor : processors.getArray()) {
                        if (processor instanceof FilterPostProcessor) {
                            ((FilterPostProcessor) processor).appendBeforeVolumetricFog(current, vp);
                        }
                    }
                }
                current.addPass("Fog.ScatterAndIntegrate", context ->
                        fog.renderer().prepare(this, vp, fogSettings, currentShadows)).sideEffect();
                current.addPass("Fog.Composite", context -> fog.renderer().composite(this, vp)).sideEffect();
                current.addScenePass("Transparent", context -> {
                    com.jme3.renderer.fog.VolumetricFogRenderer previousFog = transparentFog;
                    transparentFog = fog.renderer().isPrepared() ? fog.renderer() : null;
                    try {
                        renderGraphBucket(vp, Bucket.Transparent, true);
                    } finally {
                        transparentFog = previousFog;
                    }
                }).sideEffect();
                current.addPass("Gui", context -> renderGraphBucket(vp, Bucket.Gui, true)).sideEffect();
            } else {
                SkyRenderer sky = viewportSkies.get(vp);
                if (sky != null && sky.isPhysical(vp) && !vp.isEnvironmentCapture()) {
                    for (Bucket bucket : new Bucket[] {Bucket.Opaque, Bucket.Sky, Bucket.Transparent}) {
                        current.addScenePass(bucket.name(), context -> renderGraphBucket(vp, bucket, true)).sideEffect();
                    }
                } else {
                    appendQueuePasses(current, vp, true);
                }
            }
        }).sideEffect().after(opaquePipeline);
        FrameGraph.PassBuilder postProcessing = graph.addExpansionPass("PostProcessing", current -> {
            SkyRenderer sky = viewportSkies.get(vp);
            if (sky != null && !vp.isEnvironmentCapture() && (fog == null || !fog.isReady())) {
                current.addExpansionPass("AtmosphereComposite", target -> sky.appendAerialPerspectivePass(target, vp));
                if (getClass() == RenderManager.class && sky.isPhysical(vp)) {
                    current.addPass("Gui", context -> renderGraphBucket(vp, Bucket.Gui, true)).sideEffect();
                }
            }
            // Active processors install temporal inputs during PreFrame. With
            // no consumer, leave the motion passes out of the viewport graph.
            if (vp.getTemporalScene() != null) {
                current.addScenePass("OpaqueVelocityPass", context -> {
                    currentTemporal = null;
                    if (vp.getTemporalScene() != null) {
                        vp.getTemporalScene().renderSupplement(false);
                    }
                }).sideEffect();
                current.addScenePass("TranslucentVelocityPass", context -> {
                    if (vp.getTemporalScene() != null) {
                        vp.getTemporalScene().renderSupplement(true);
                    }
                }).sideEffect();
                if (processors != null) {
                    current.addExpansionPass("Processors", target -> appendViewPortPostProcessing(target, vp, processors));
                }
                return;
            }
            if (currentTemporal != null) {
                current.addPass("EndTemporalMain", context -> currentTemporal = null).sideEffect();
            }
            appendViewPortPostProcessing(current, vp, processors);
        }).sideEffect().after(forwardAndBuckets);
        FrameGraph.PassBuilder translucent = graph.addScenePass("Translucent", context -> {
            renderTranslucentQueue(vp);
            if (fog != null) {
                fog.finish(vp, renderer, true);
            }
            if (skyRedirected[0]) {
                renderer.copyFrameBuffer(vp.getOutputFrameBuffer(), skyOriginalOutput[0], true, false);
                vp.setOutputFrameBuffer(skyOriginalOutput[0]);
                renderer.setFrameBuffer(skyOriginalOutput[0]);
                skyRedirected[0] = false;
            }
        }).sideEffect().after(postProcessing);
        Material previousMaterial = forcedMaterial;
        String previousTechnique = forcedTechnique;
        RenderState previousState = forcedRenderState;
        com.jme3.shadow.ShadowManager previousShadows = currentShadows;
        ViewPort previousViewPort = currentViewPort;
        currentViewPort = vp;
        currentShadows = getShadowManager(vp);
        try {
            graph.execute(this, vp, vp.getQueue());
        } finally {
            if (fog != null) {
                fog.finish(vp, renderer, false);
            }
            if (skyRedirected[0]) {
                vp.setOutputFrameBuffer(skyOriginalOutput[0]);
                renderer.setFrameBuffer(skyOriginalOutput[0]);
            }
            if (vp.getDepthPrePass() != null) {
                vp.getDepthPrePass().reset();
            }
            currentViewPort = previousViewPort;
            setForcedMaterial(previousMaterial);
            setForcedTechnique(previousTechnique);
            setForcedRenderState(previousState);
            currentTemporal = null;
            if (vp.getTemporalScene() != null) {
                vp.getTemporalScene().restoreCamera();
            }
            currentShadows.finishFrame();
            currentShadows = previousShadows;
            // Do not retain queued geometry or overridden depth ranges after a failed pass.
            clearQueue(vp);
            renderer.setDepthRange(0, 1);
            renderer.clearClipRect();
            if (!managed) {
                graph.close();
            }
        }
        if (prof != null) {
            prof.vpStep(VpStep.EndRender, vp, null);
        }
    }

    private void appendViewPortPostProcessing(FrameGraph graph, ViewPort vp, SafeArrayList<SceneProcessor> processors) {
        graph.planSceneOverlays();
        if (processors == null) {
            return;
        }
        if (prof != null) {
            prof.vpStep(VpStep.PostFrame, vp, null);
        }
        int index = 0;
        for (SceneProcessor proc : processors.getArray()) {
            if (prof != null) {
                prof.spStep(SpStep.ProcPostFrame, proc.getClass().getSimpleName());
            }
            graph.addExpansionPass("Processor[" + index++ + "]:" + proc.getClass().getSimpleName(),
                    target -> proc.appendPostFramePasses(target, vp));
        }
        if (prof != null) {
            prof.vpStep(VpStep.ProcEndRender, vp, null);
        }
    }

    /**
     * Called by the application to render any ViewPorts
     * added to this RenderManager.
     *
     * <p>Renders any viewports that were added using the following methods:
     * <ul>
     * <li>{@link #createPreView(java.lang.String, com.jme3.renderer.Camera) }</li>
     * <li>{@link #createMainView(java.lang.String, com.jme3.renderer.Camera) }</li>
     * <li>{@link #createPostView(java.lang.String, com.jme3.renderer.Camera) }</li>
     * </ul>
     *
     * @param tpf Time per frame value
     * @param mainFrameBufferActive true to render viewports with no output
     *     FrameBuffer, false to skip them
     */
    public void render(float tpf, boolean mainFrameBufferActive) {
        if (renderer instanceof NullRenderer) {
            return;
        }

        uniformBindingManager.newFrame();

        if (prof != null) {
            prof.appStep(AppStep.RenderPreviewViewPorts);
        }
        for (int i = 0; i < preViewPorts.size(); i++) {
            ViewPort vp = preViewPorts.get(i);
            if (vp.getOutputFrameBuffer() != null || mainFrameBufferActive) {
                renderViewPort(vp, tpf);
            }
        }

        if (prof != null) {
            prof.appStep(AppStep.RenderMainViewPorts);
        }
        for (int i = 0; i < viewPorts.size(); i++) {
            ViewPort vp = viewPorts.get(i);
            if (vp.getOutputFrameBuffer() != null || mainFrameBufferActive) {
                renderViewPort(vp, tpf);
            }
        }

        if (prof != null) {
            prof.appStep(AppStep.RenderPostViewPorts);
        }
        for (int i = 0; i < postViewPorts.size(); i++) {
            ViewPort vp = postViewPorts.get(i);
            if (vp.getOutputFrameBuffer() != null || mainFrameBufferActive) {
                renderViewPort(vp, tpf);
            }
        }

        // cleanup for used render pipelines and pipeline contexts only
        for (int i = 0; i < usedContexts.size(); i++) {
            usedContexts.get(i).endContextRenderFrame(this);
        }
        for (RenderPipeline<?> p : usedPipelines) {
            p.endRenderFrame(this);
        }
        usedContexts.clear();
        usedPipelines.clear();
    }

    /**
     * Returns true if the draw buffer target id is passed to the shader.
     *
     * @return True if the draw buffer target id is passed to the shaders.
     */
    public boolean getPassDrawBufferTargetIdToShaders() {
        return forcedOverrides.contains(boundDrawBufferId);
    }

    /**
     * Enable or disable passing the draw buffer target id to the shaders. This
     * is needed to handle FrameBuffer.setTargetIndex correctly in some
     * backends. When enabled, a material parameter named "BoundDrawBuffer" of
     * type Int will be added to forced material parameters.
     *
     * @param enable True to enable, false to disable (default is true)
     */
    public void setPassDrawBufferTargetIdToShaders(boolean enable) {
        if (enable) {
            if (!forcedOverrides.contains(boundDrawBufferId)) {
                forcedOverrides.add(boundDrawBufferId);
            }
        } else {
            forcedOverrides.remove(boundDrawBufferId);
        }
    }

    /**
     * Set a render filter. Every geometry will be tested against this filter
     * before rendering and will only be rendered if the filter returns true.
     * This allows for custom culling or selective rendering based on geometry properties.
     *
     * @param filter The render filter to apply, or null to remove any existing filter.
     */
    public void setRenderFilter(Predicate<Geometry> filter) {
        renderFilter = filter;
    }

    /**
     * Returns the render filter that the RenderManager is currently using.
     *
     * @return The currently active render filter, or null if no filter is set.
     */
    public Predicate<Geometry> getRenderFilter() {
        return renderFilter;
    }

}
