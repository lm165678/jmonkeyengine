/*
 * Copyright (c) 2024 jMonkeyEngine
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

import com.jme3.asset.AssetManager;
import com.jme3.math.ColorRGBA;
import com.jme3.post.SceneProcessor;
import com.jme3.post.WorldSettings;
import com.jme3.renderer.deferred.SdfGiLighting;
import com.jme3.renderer.pipeline.PipelineContext;
import com.jme3.renderer.pipeline.RenderPipeline;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Texture2D;
import com.jme3.util.SafeArrayList;

/**
 * Represents a view inside the display
 * window or a {@link FrameBuffer} to which scenes will be rendered.
 *
 * <p>A viewport has a {@link #ViewPort(java.lang.String, com.jme3.renderer.Camera) camera}
 * which is used to render a set of {@link #attachScene(com.jme3.scene.Spatial) scenes}.
 * A view port has a location on the screen as set by the
 * {@link Camera#setViewPort(float, float, float, float) } method.
 * By default, a view port does not clear the framebuffer, but it can be
 * set to {@link #setClearFlags(boolean, boolean, boolean) clear the framebuffer}.
 * The background color which the color buffer is cleared to can be specified
 * via the {@link #setBackgroundColor(com.jme3.math.ColorRGBA)} method.
 *
 * <p>A ViewPort has a list of {@link SceneProcessor}s which can
 * control how the ViewPort is rendered by the {@link RenderManager}.
 *
 * @author Kirill Vainer
 *
 * @see RenderManager
 * @see SceneProcessor
 * @see Spatial
 * @see Camera
 */
public class ViewPort {
    private DepthPrePassMode depthMode;
    private DepthPrePassMode projectDepthMode;
    private boolean projectTileBasedShadows;
    private float projectGpuLodThresholdScale = 1f;
    private DepthPrePass depthPass;

    /**
     * Selects the opaque depth policy on the render thread between frames.
     * Null restores the project setting. With Auto, an active virtual texture
     * session recommends OpaqueAndMasked, otherwise the default is Disabled.
     * Unsupported shaders and nonstandard depth states retain normal writes.
     * Each participating .j3md must declare a SceneDepth technique whose
     * world-position offset, skinning, time and discard rules match its
     * color technique. Shadow bias is not appropriate here. A material's
     * IsOpaqueMasked hint only selects a group. It cannot provide a missing
     * shader. The prepass works independently of virtual texturing. In the
     * color technique only, map the Boolean SceneDepthEqual parameter to
     * SCENE_DEPTH_EQUAL and import Common/ShaderLib/SceneDepthTests.glsllib
     * before declarations to request early tests where supported. Leave this
     * parameter unset on the material. The renderer sets it only for draws
     * using equal depth with writes disabled. Keep the same alpha test for
     * coplanar surfaces. See the WindCutout material in TestDepthPrePass.
     * OccludersOnly requires GPU Scene. Its legacy occlusion switch is
     * independent when no viewport mode is specified.
     * <pre>{@code
     * // 第一步：在 .j3md 的 Technique SceneDepth 中复用颜色阶段的顶点偏移与裁剪。
     * // 第二步：在视口渲染前选择包含裁剪材质的深度预绘制。
     * viewPort.setDepthPrePassMode(DepthPrePassMode.OpaqueAndMasked);
     * // 第三步：即使启用 VT，也可以显式关闭。
     * viewPort.setDepthPrePassMode(DepthPrePassMode.Disabled);
     * // 第四步：恢复项目配置，项目为 Auto 时再由活动处理器决定。
     * viewPort.setDepthPrePassMode(null);
     * }</pre>
     * @param mode explicit policy or null
     */
    public void setDepthPrePassMode(DepthPrePassMode mode) {
        depthMode = mode;
    }

    /**
     * Sets the project default on the render thread, leaving any application
     * override intact. See {@link ProjectRenderSettings} for startup and usage.
     * @param mode project default, null to consult active processors
     */
    public void setProjectDepthPrePassMode(DepthPrePassMode mode) {
        projectDepthMode = mode;
    }

    void setProjectTileBasedShadowsEnabled(boolean enabled) {
        projectTileBasedShadows = enabled;
    }

    /**
     * Returns the project request before per-view overrides and capability checks.
     * See {@link ProjectRenderSettings} for startup, switching and restoration.
     * @return true for the shared point and spot atlas, false by default
     */
    public boolean isProjectTileBasedShadowsEnabled() {
        return projectTileBasedShadows;
    }

    /**
     * Sets the automatic GPU Scene multiplier between frames on the render thread.
     * See {@link ProjectRenderSettings} for startup and scene overrides.
     * @param scale positive pixel threshold multiplier, 1 to restore the default
     */
    public void setProjectGpuLodThresholdScale(float scale) {
        if (!Float.isFinite(scale) || scale <= 0f) {
            throw new IllegalArgumentException("Invalid GPU Scene LOD threshold scale");
        }
        projectGpuLodThresholdScale = scale;
    }

    /** @return the project GPU Scene threshold multiplier before scene overrides */
    public float getProjectGpuLodThresholdScale() {
        return projectGpuLodThresholdScale;
    }

    /** @return the effective depth mode, including project and processor defaults */
    public DepthPrePassMode getDepthPrePassMode() {
        if (depthMode != null) {
            return depthMode;
        }
        if (projectDepthMode != null) {
            return projectDepthMode;
        }
        for (SceneProcessor processor : processors.getArray()) {
            if (processor instanceof DepthPrePassMode.Provider) {
                DepthPrePassMode preferred = ((DepthPrePassMode.Provider) processor).preferredDepthPrePass();
                if (preferred != null) {
                    return preferred;
                }
            }
        }
        return DepthPrePassMode.Disabled;
    }

    /** @return whether the application explicitly suppressed even the GPU Scene prepass */
    public boolean isDepthPrePassDisabled() {
        return (depthMode != null ? depthMode : projectDepthMode) == DepthPrePassMode.Disabled;
    }

    void beginDepthPrePass(RenderManager manager) {
        DepthPrePassMode mode = getDepthPrePassMode();
        if (depthPass != null) {
            depthPass.reset();
        }
        if ((mode == DepthPrePassMode.OpaqueOnly || mode == DepthPrePassMode.MaskedOnly
                || mode == DepthPrePassMode.OpaqueAndMasked)
                && !isEnvironmentCapture() && manager.getForcedMaterial() == null
                && manager.getForcedTechnique() == null && manager.getForcedRenderState() == null
                && manager.getClass() == RenderManager.class) {
            if (depthPass == null) {
                depthPass = new DepthPrePass();
            }
            depthPass.mode = mode;
        }
    }

    /** @return current frame's full-depth coordinator or null outside its scope */
    public DepthPrePass getDepthPrePass() {
        return depthPass == null || depthPass.mode == null ? null : depthPass;
    }
    private boolean environmentCapture;
    private boolean environmentBackgroundOverride;
    private Spatial environmentBackground;
    private WorldSettings volumetricFogSettings;
    private AssetManager volumetricFogAssets;
    private VolumetricFogOutput volumetricFogOutput;

    /**
     * Applies per-scene volumetric fog to this viewport independently of post-processing.
     * Ordinary application viewports receive this binding from the world settings runtime.
     * Custom viewports can bind on the render thread before rendering. The setting is
     * off by default, and unsupported viewports retain their existing pipeline.
     * <pre>{@code
     * // 第一步：在场景的 WorldSettings 里启用体积雾。
     * settings.setVolumetricFogEnabled(true);
     * // 第二步：为自定义视口绑定场景设置。
     * viewPort.setVolumetricFog(settings, assetManager);
     * // 第三步：恢复原有视口渲染并释放体积雾资源。
     * viewPort.setVolumetricFog(null, null);
     * }</pre>
     *
     * @param settings the viewport's world settings, or null to disable fog
     * @param assets assets for internal fog shaders, required when settings are supplied
     */
    public void setVolumetricFog(WorldSettings settings, AssetManager assets) {
        if (settings != null && assets == null) {
            throw new IllegalArgumentException("Volumetric fog requires an asset manager");
        }
        if (settings == null || volumetricFogAssets != assets) {
            releaseVolumetricFogOutput();
        }
        volumetricFogSettings = settings;
        volumetricFogAssets = assets;
    }

    WorldSettings getVolumetricFogSettings() {
        return volumetricFogSettings;
    }

    VolumetricFogOutput getVolumetricFogOutput() {
        if (volumetricFogOutput == null) {
            volumetricFogOutput = new VolumetricFogOutput(volumetricFogAssets);
        }
        return volumetricFogOutput;
    }

    void releaseVolumetricFogOutput() {
        if (volumetricFogOutput != null) {
            volumetricFogOutput.close();
            volumetricFogOutput = null;
        }
    }

    /** @return the sampleable scene depth for the currently executing fog composite */
    public Texture2D getVolumetricFogSceneDepth() {
        return volumetricFogOutput == null ? null : volumetricFogOutput.sceneDepth();
    }

    /** @return the color output for the currently executing fog composite */
    public FrameBuffer getVolumetricFogCompositeTarget() {
        return volumetricFogOutput == null ? null : volumetricFogOutput.compositeTarget();
    }

    /**
     * Marks a private linear-radiance capture. Such views do not apply the main
     * camera's aerial perspective. Set before rendering on the render thread.
     * <pre>{@code
     * // 第一步：私有环境捕获保持线性辐亮度，不叠主相机的空气透视。
     * capture.setEnvironmentCapture(true);
     * // 第二步：普通显示视口保留默认 false，使用自身的大气传播结果。
     * }</pre>
     * @param capture whether this is a private environment capture
     */
    public void setEnvironmentCapture(boolean capture) {
        environmentCapture = capture;
    }

    /** @return whether the view captures environment radiance */
    public boolean isEnvironmentCapture() {
        return environmentCapture;
    }

    /**
     * Replaces only this view's visible Sky bucket without modifying the scene.
     * A null background intentionally captures black sky; clear the override to
     * restore ordinary scene skies. The caller owns the background and releases
     * its viewport resources after the private capture.
     * <pre>{@code
     * // 第一步：捕获使用独立背景；不临时隐藏或修改主场景。
     * capture.setEnvironmentBackground(independentSky);
     * // 第二步：结束后释放视口资源并取消覆盖。
     * renderManager.releaseSkyResources(capture);
     * capture.clearEnvironmentBackground();
     * }</pre>
     * @param sky independent background, or null for black sky
     */
    public void setEnvironmentBackground(Spatial sky) {
        environmentCapture = true;
        environmentBackgroundOverride = true;
        environmentBackground = sky;
    }

    /** Restores the scene's Sky bucket; does not change the private-capture flag. */
    public void clearEnvironmentBackground() {
        environmentBackgroundOverride = false;
        environmentBackground = null;
    }

    /** @return whether this view supplies its own environment background */
    public boolean hasEnvironmentBackgroundOverride() {
        return environmentBackgroundOverride;
    }

    /** @return the independently owned capture background, possibly null */
    public Spatial getEnvironmentBackground() {
        return environmentBackground;
    }

    private Boolean terrainDetailOverride;
    private float terrainDetailTileScale = 1f;
    private float terrainDetailRoughnessFloor;

    /**
     * Selects terrain shader variants without editing shared materials. Null uses
     * material settings; false forces the old surface path; true applies scene
     * settings. Defaults null/1/0. Set on the render thread; changes reset history.
     * Ordinary scenes should configure WorldSettings.setTerrainDetailSettings().
     * <pre>{@code
     * // 第一步：手动管理视口时统一启用，无需遍历地形材质。
     * viewPort.setTerrainDetailSettings(Boolean.TRUE, 0.5f, 0.55f);
     * // 第二步：false 恢复旧路径；null 恢复各材质独立策略。
     * viewPort.setTerrainDetailSettings(Boolean.FALSE, 1f, 0f);
     * viewPort.setTerrainDetailSettings(null, 1f, 0f);
     * }</pre>
     * @param enabled nullable override
     * @param tileScale positive tile multiplier, 0.05..20
     * @param roughnessFloor minimum roughness, 0..1
     */
    public void setTerrainDetailSettings(Boolean enabled, float tileScale, float roughnessFloor) {
        if (!Float.isFinite(tileScale) || tileScale < 0.05f || tileScale > 20f
                || !Float.isFinite(roughnessFloor) || roughnessFloor < 0f || roughnessFloor > 1f) {
            throw new IllegalArgumentException("Invalid terrain detail policy");
        }
        if (!java.util.Objects.equals(terrainDetailOverride, enabled)
                || terrainDetailTileScale != tileScale || terrainDetailRoughnessFloor != roughnessFloor) {
            terrainDetailOverride = enabled;
            terrainDetailTileScale = tileScale;
            terrainDetailRoughnessFloor = roughnessFloor;
            if (temporalScene != null) {
                temporalScene.resetHistory();
            }
        }
    }

    /** @return nullable terrain override, default null */
    public Boolean getTerrainDetailOverride() {
        return terrainDetailOverride;
    }

    /** @return terrain tile multiplier, default 1 */
    public float getTerrainDetailTileScale() {
        return terrainDetailTileScale;
    }

    /** @return terrain roughness floor, default 0 */
    public float getTerrainDetailRoughnessFloor() {
        return terrainDetailRoughnessFloor;
    }

    final com.jme3.math.Vector3f lightmapMultiplier = new com.jme3.math.Vector3f(1f, 1f, 1f);

    /**
     * Sets the combined linear RGB gain for a manually managed view on the
     * rendering thread. Scene services own the main view when active.
     * <pre>{@code
     * // 第一步：为独立视口设置已经合并强度的 RGB 乘数。
     * view.setLightmapMultiplier(1.5f, 1.2f, .9f);
     * // 第二步：恢复白色默认值。
     * view.setLightmapMultiplier(1f, 1f, 1f);
     * }</pre>
     * @param red finite nonnegative red gain
     * @param green finite nonnegative green gain
     * @param blue finite nonnegative blue gain
     * @see com.jme3.post.WorldSettings#setLightmapIndirect
     */
    public void setLightmapMultiplier(float red, float green, float blue) {
        if (red < 0f || green < 0f || blue < 0f || !Float.isFinite(red)
                || !Float.isFinite(green) || !Float.isFinite(blue)) {
            throw new IllegalArgumentException("Expected a finite nonnegative lightmap multiplier");
        }
        lightmapMultiplier.set(red, green, blue);
    }

    private boolean giSpecularOcclusionEnabled;
    private float giSpecularOcclusionRoughnessStart = com.jme3.post.WorldSettings.DEFAULT_GI_SPECULAR_OCCLUSION_ROUGHNESS_START;
    private float giSpecularOcclusionRoughnessEnd = com.jme3.post.WorldSettings.DEFAULT_GI_SPECULAR_OCCLUSION_ROUGHNESS_END;
    private boolean halfResolutionProbeGi;
    private boolean probeGiFullFallback = true;
    private ProbeGiObserver probeGiObserver;
    private SdfGiLighting sdfGiLighting;

    /**
     * Publishes a dynamic probe field to deferred and Forward Lighting and
     * PBRLighting draws, including Forward transparency in deferred views.
     * Call on the render thread before the view is drawn. Passing null restores
     * material lighting, without releasing any producer-owned textures.
     * See {@link SdfGiLighting} for the atlas layout and publication example.
     *
     * @param lighting borrowed field or null (default)
     */
    public void setSdfGiLighting(SdfGiLighting lighting) {
        if (temporalScene != null && sdfGiLighting != lighting
                && (sdfGiLighting == null || lighting == null
                || sdfGiLighting.getDebugMode() != lighting.getDebugMode()
                || sdfGiLighting.isHalfResolution() != lighting.isHalfResolution()
                || sdfGiLighting.isFastReconstruction() != lighting.isFastReconstruction())) {
            temporalScene.resetHistory();
        }
        sdfGiLighting = lighting;
    }

    /** @return the borrowed SDFGI field or null when no producer is attached */
    public SdfGiLighting getSdfGiLighting() {
        return sdfGiLighting;
    }

    /**
     * Selects the GI_SPECULAR_OCCLUSION shader variant without mutating materials.
     * Defaults false. Forward PBR and all deferred paths reuse existing diffuse
     * GI to attenuate rough environment reflections and enable corrected local
     * probe sampling. No textures, buffers or passes are allocated. GUI and
     * capture viewports have their own disabled default; forced capture techniques
     * and forced materials are excluded.
     * Set on the render thread; changes reset this viewport's temporal history.
     * Ordinary SimpleApplication scenes use the selected WorldSettings instead.
     * First use can compile a shader variant. Off restores the original shader.
     * <pre>{@code
     * // 第一步：手动管理视口时，在渲染线程设置场景反射选项。
     * viewPort.setGiSpecularOcclusionEnabled(true);
     * // 第二步：已有材质和 GPU Scene 批次自动选择对应宏，无须遍历材质。
     * // 第三步：传 false 恢复原着色路径。
     * viewPort.setGiSpecularOcclusionEnabled(false);
     * }</pre>
     *
     * @param enabled whether to select GI-driven specular occlusion
     */
    public void setGiSpecularOcclusionEnabled(boolean enabled) {
        if (giSpecularOcclusionEnabled != enabled) {
            giSpecularOcclusionEnabled = enabled;
            if (temporalScene != null) {
                temporalScene.resetHistory();
            }
        }
    }

    /** @return this viewport's GI specular policy, default false */
    public boolean isGiSpecularOcclusionEnabled() {
        return giSpecularOcclusionEnabled;
    }

    /**
     * Sets the scene-wide perceptual roughness transition, default 0.1 to 0.3.
     * At or below start, preserve reflections; at or above end, use the full
     * GI attenuation estimate. No material parameters or GPU batches are changed.
     * Use WorldSettings for automatically managed scenes. Set on the render
     * thread; changing an enabled policy resets this viewport's temporal history.
     * <pre>{@code
     * // 第一步：手动管理视口时设置粗糙度过渡，无须遍历材质。
     * viewPort.setGiSpecularOcclusionRoughnessRange(0.1f, 0.3f);
     * // 第二步：启用宏；关闭时数值保留，但不参与着色。
     * viewPort.setGiSpecularOcclusionEnabled(true);
     * viewPort.setGiSpecularOcclusionEnabled(false);
     * }</pre>
     * @param start no attenuation at or below this roughness
     * @param end full attenuation at or above this roughness
     * @throws IllegalArgumentException unless 0 <= start < end <= 1 and both are finite
     */
    public void setGiSpecularOcclusionRoughnessRange(float start, float end) {
        if (!Float.isFinite(start) || !Float.isFinite(end) || start < 0f || start >= end || end > 1f) {
            throw new IllegalArgumentException("GI specular roughness requires 0 <= start < end <= 1.");
        }
        if (giSpecularOcclusionRoughnessStart != start || giSpecularOcclusionRoughnessEnd != end) {
            giSpecularOcclusionRoughnessStart = start;
            giSpecularOcclusionRoughnessEnd = end;
            if (giSpecularOcclusionEnabled && temporalScene != null) {
                temporalScene.resetHistory();
            }
        }
    }

    /** @return the viewport's no-attenuation roughness boundary */
    public float getGiSpecularOcclusionRoughnessStart() {
        return giSpecularOcclusionRoughnessStart;
    }

    /** @return the viewport's full-attenuation roughness boundary */
    public float getGiSpecularOcclusionRoughnessEnd() {
        return giSpecularOcclusionRoughnessEnd;
    }

    /**
     * Requests spatial half-resolution diffuse probe GI, default false.
     * Eligible deferred Lighting batches use a quarter-pixel-count evaluation
     * and depth/normal/coverage-guided reconstruction. Rejected pixels execute
     * the original full query. Forward, MSAA and unsupported draws keep their
     * original path. Direct lights, reflections and UI keep their resolution.
     * No history is reused and no bake changes. Switching Off restores the
     * original query; graph resources are viewport-owned and released normally.
     * This is an approximation, not pixel-identical GI. Call on the render thread.
     * At least 24 fragment texture units are required. Reconstruction and fallback
     * can outweigh saved queries; this experimental option is not a speed guarantee.
     * <pre>{@code
     * // 第一步：选择延迟渲染；手动管理场景服务时直接配置视口。
     * renderManager.setRenderPath(RenderPath.TiledDeferredGPU);
     * // 第二步：开启独立 GI 半分辨率选项，先对照边缘、薄墙和曲面。
     * viewPort.setHalfResolutionProbeGi(true);
     * // 第三步：传 false 恢复原全分辨率；普通场景使用 WorldSettings 同名设置。
     * }</pre>
     * @param enabled whether to request half-resolution probe evaluation
     */
    public void setHalfResolutionProbeGi(boolean enabled) {
        if (halfResolutionProbeGi != enabled) {
            halfResolutionProbeGi = enabled;
            if (temporalScene != null) {
                temporalScene.resetHistory();
            }
        }
    }

    /**
     * Controls full probe queries at pixels rejected by half-resolution reconstruction.
     * Defaults true; ignored when half-resolution GI is off. Disabling this diagnostic
     * option reconstructs rejected pixels with normalized, surface-guided neighboring
     * cache samples, expanding the search when needed. Missing compatible samples
     * remain dark; no full queries are issued. This may leak light
     * or miss contact shadows. No fallback pass is scheduled when disabled.
     * Call on the render thread; changing the active option resets temporal history.
     * <pre>{@code
     * // 第一步：先开启半分辨率 GI，默认保留完整查询回退。
     * viewPort.setHalfResolutionProbeGi(true);
     * // 第二步：仅做性能/画质对照时关闭回退；不改变烘焙数据。
     * viewPort.setProbeGiFullFallback(false);
     * // 第三步：恢复 true 保留画质保护，或关闭半分辨率恢复原路径。
     * viewPort.setProbeGiFullFallback(true);
     * }</pre>
     * @param enabled whether rejected pixels execute the original probe query
     */
    public void setProbeGiFullFallback(boolean enabled) {
        if (probeGiFullFallback != enabled) {
            probeGiFullFallback = enabled;
            if (halfResolutionProbeGi && temporalScene != null) {
                temporalScene.resetHistory();
            }
        }
    }

    /** @return full-query fallback policy, default true */
    public boolean isProbeGiFullFallback() {
        return probeGiFullFallback;
    }

    /** @return requested GI resolution policy, not a guarantee of hardware support */
    public boolean isHalfResolutionProbeGi() {
        return halfResolutionProbeGi;
    }

    /** Render-thread diagnostic callback. Targets are borrowed only during this call.
     * Resolved attachment2 has R=full-query fallback, G=GI receiver, B=rejected, A=1.
     * Half attachment2 has world position XYZ and boundary distance W (-1 invalid).
     * Do not dispose/retain targets or block on per-frame GPU readbacks in production.
     */
    public interface ProbeGiObserver {
        void completed(int batch, com.jme3.renderer.framegraph.RenderTarget half,
                com.jme3.renderer.framegraph.RenderTarget resolved);
    }

    /**
     * Installs a borrowed-target observer, or null to remove it. No observer by default.
     * <pre>{@code
     * // 第一步：仅在诊断时观察 GI 重建输出，回调运行于渲染线程。
     * viewPort.setProbeGiObserver((batch, half, resolved) -> {
     *     // 第二步：统计 resolved.getColorTexture(2) 的 R/G；避免逐帧同步读回。
     * });
     * // 第三步：诊断结束后恢复 null。
     * viewPort.setProbeGiObserver(null);
     * }</pre>
     * @param observer optional render-thread diagnostic observer
     */
    public void setProbeGiObserver(ProbeGiObserver observer) {
        probeGiObserver = observer;
    }

    /** Internal graph notification; target ownership remains with the graph. */
    public void notifyProbeGi(int batch, com.jme3.renderer.framegraph.RenderTarget half,
            com.jme3.renderer.framegraph.RenderTarget resolved) {
        if (probeGiObserver != null) {
            probeGiObserver.completed(batch, half, resolved);
        }
    }

    private com.jme3.renderer.temporal.TemporalScene temporalScene;

    /** @return viewport-owned temporal inputs, or null when temporal rendering is inactive */
    public com.jme3.renderer.temporal.TemporalScene getTemporalScene() {
        return temporalScene;
    }

    /**
     * Internal render-thread installation by a temporal effect during preFrame.
     * FrameGraph refreshes this claim each frame so an effect skipped by
     * post-processing does not retain it. Never share the scene across views.
     * Applications install TAA or temporal upscaling through FPP.
     */
    public void setTemporalScene(com.jme3.renderer.temporal.TemporalScene scene) {
        if (scene != null && temporalScene != null && scene != temporalScene) {
            throw new IllegalStateException("Only one temporal renderer per viewport");
        }
        temporalScene = scene;
    }


    /**
     * Name for this viewport.
     */
    protected final String name;
    /**
     * Camera used for rendering.
     */
    protected Camera cam;
    /**
     * Geometries for rendering, sorted.
     */
    protected final RenderQueue queue = new RenderQueue();
    /**
     * Scene-graph hierarchies for rendering.
     */
    protected final SafeArrayList<Spatial> sceneList = new SafeArrayList<>(Spatial.class);
    /**
     * Scene processors currently applied.
     */
    protected final SafeArrayList<SceneProcessor> processors = new SafeArrayList<>(SceneProcessor.class);
    /**
     * Dedicated pipeline.
     */
    protected RenderPipeline<? extends PipelineContext> pipeline;
    /**
     * FrameBuffer for output.
     */
    protected FrameBuffer out = null;
    private boolean resizeWithDefaultFramebuffer;
    protected int renderTargetWidth;
    protected int renderTargetHeight;

    /**
     * Color applied when the color buffer is cleared.
     */
    protected final ColorRGBA backColor = new ColorRGBA(0, 0, 0, 0);
    /**
     * Enables clearing the depth buffer.
     */
    protected boolean clearDepth = false;
    /**
     * Enables clearing the color buffer.
     */
    protected boolean clearColor = false;
    /**
     * Enables clearing the stencil buffer.
     */
    protected boolean clearStencil = false;
    private boolean enabled = true;
    private RenderPath renderPath = RenderPath.Inherit;

    /**
     * Overrides the manager's rendering path for this viewport. Render-thread only.
     * <pre>{@code
     * viewPort.setRenderPath(RenderPath.TiledDeferredGPU);
     * // Later, follow RenderManager.setRenderPath again:
     * viewPort.setRenderPath(RenderPath.Inherit);
     * }</pre>
     * Inherit is the default. An explicitly installed pipeline or attached
     * TiledDeferredProcessor takes precedence over this setting. For example,
     * remove a direct pipeline with {@code renderManager.setPipeline(viewPort, null)}
     * before relying on this override.
     * @param path non-null viewport path or Inherit
     */
    public void setRenderPath(RenderPath path) { renderPath=java.util.Objects.requireNonNull(path); }
    public RenderPath getRenderPath() { return renderPath; }


    /**
     * Creates a new viewport. User code should generally use these methods instead:<br>
     * <ul>
     * <li>{@link RenderManager#createPreView(java.lang.String, com.jme3.renderer.Camera) }</li>
     * <li>{@link RenderManager#createMainView(java.lang.String, com.jme3.renderer.Camera)  }</li>
     * <li>{@link RenderManager#createPostView(java.lang.String, com.jme3.renderer.Camera)  }</li>
     * </ul>
     *
     * @param name The name of the viewport. Used for debugging only.
     * @param cam The camera through which the viewport is rendered (not null).
     */
    public ViewPort(String name, Camera cam) {
        if (cam == null) {
            throw new IllegalArgumentException("Camera cannot be null.");
        }
        this.name = name;
        this.cam = cam;
    }

    /**
     * Returns the name of the viewport as set in the constructor.
     *
     * @return the name of the viewport
     *
     * @see #ViewPort(java.lang.String, com.jme3.renderer.Camera)
     */
    public String getName() {
        return name;
    }

    /**
     * Gets the list of {@link SceneProcessor scene processors} that were
     * added to this <code>ViewPort</code>.
     *
     * @return the list of processors attached to this ViewPort
     *
     * @see #addProcessor(com.jme3.post.SceneProcessor)
     */
    public SafeArrayList<SceneProcessor> getProcessors() {
        return processors;
    }

    /**
     * Adds a {@link SceneProcessor} to this ViewPort.
     *
     * <p>SceneProcessors that are added to the ViewPort will be notified
     * of events as the ViewPort is being rendered by the {@link RenderManager}.
     *
     * @param processor The processor to add
     *
     * @see SceneProcessor
     */
    public void addProcessor(SceneProcessor processor) {
        if (processor == null) {
            throw new IllegalArgumentException("Processor cannot be null.");
        }
        processors.add(processor);
    }

    /**
     * Removes a {@link SceneProcessor} from this ViewPort.
     *
     * <p>The processor will no longer receive events occurring to this ViewPort.
     *
     * @param processor The processor to remove
     *
     * @see SceneProcessor
     */
    public void removeProcessor(SceneProcessor processor) {
        if (processor == null) {
            throw new IllegalArgumentException("Processor cannot be null.");
        }
        processors.remove(processor);
        processor.cleanup();
    }

    /**
     * Removes all {@link SceneProcessor scene processors} from this
     * ViewPort.
     *
     * @see SceneProcessor
     */
    public void clearProcessors() {
        for (SceneProcessor proc : processors) {
            proc.cleanup();
        }
        processors.clear();
    }

    /**
     * Checks if depth buffer clearing is enabled.
     *
     * @return true if depth buffer clearing is enabled.
     *
     * @see #setClearDepth(boolean)
     */
    public boolean isClearDepth() {
        return clearDepth;
    }

    /**
     * Enables or disables clearing of the depth buffer for this ViewPort.
     *
     * <p>By default depth clearing is disabled.
     *
     * @param clearDepth Enable/disable depth buffer clearing.
     */
    public void setClearDepth(boolean clearDepth) {
        this.clearDepth = clearDepth;
    }

    /**
     * Checks if color buffer clearing is enabled.
     *
     * @return true if color buffer clearing is enabled.
     *
     * @see #setClearColor(boolean)
     */
    public boolean isClearColor() {
        return clearColor;
    }

    /**
     * Enables or disables clearing of the color buffer for this ViewPort.
     *
     * <p>By default color clearing is disabled.
     *
     * @param clearColor Enable/disable color buffer clearing.
     */
    public void setClearColor(boolean clearColor) {
        this.clearColor = clearColor;
    }

    /**
     * Checks if stencil buffer clearing is enabled.
     *
     * @return true if stencil buffer clearing is enabled.
     *
     * @see #setClearStencil(boolean)
     */
    public boolean isClearStencil() {
        return clearStencil;
    }

    /**
     * Enables or disables clearing of the stencil buffer for this ViewPort.
     *
     * <p>By default stencil clearing is disabled.
     *
     * @param clearStencil Enable/disable stencil buffer clearing.
     */
    public void setClearStencil(boolean clearStencil) {
        this.clearStencil = clearStencil;
    }

    /**
     * Sets the clear flags (color, depth, stencil) in one call.
     *
     * @param color If color buffer clearing should be enabled.
     * @param depth If depth buffer clearing should be enabled.
     * @param stencil If stencil buffer clearing should be enabled.
     *
     * @see #setClearColor(boolean)
     * @see #setClearDepth(boolean)
     * @see #setClearStencil(boolean)
     */
    public void setClearFlags(boolean color, boolean depth, boolean stencil) {
        this.clearColor = color;
        this.clearDepth = depth;
        this.clearStencil = stencil;
    }

    private java.util.function.BiConsumer<Integer, com.jme3.renderer.framegraph.RenderTarget> gBufferObserver;

    /**
     * Installs a render-thread diagnostic observer, null by default. Called once per
     * deferred batch immediately after its GBuffer pass. Targets are borrowed only
     * during the callback: copy on GPU into owned targets to display them later.
     * Forward/capability fallback produces no callback. No channel semantics are
     * promised beyond each shading model's documented encoding. The observer must
     * restore any render state it changes and must not modify scene data.
     * <pre>{@code
     * // 第一步：在绘制前安装观察器，buffer 仅在回调期间有效。
     * viewPort.setGBufferObserver((batch, buffer) -> {
     *     System.out.println("Batch " + batch + ": " + buffer.getColorCount());
     * });
     * // 第二步：选择延迟路径；前向渲染没有 GBuffer。
     * viewPort.setRenderPath(RenderPath.Deferred);
     * // 第三步：关闭诊断并恢复原先的渲染路径。
     * viewPort.setGBufferObserver(null);
     * viewPort.setRenderPath(RenderPath.Forward);
     * }</pre>
     * @param observer callback or null to disable
     */
    public void setGBufferObserver(java.util.function.BiConsumer<Integer,
            com.jme3.renderer.framegraph.RenderTarget> observer) {
        gBufferObserver = observer;
    }

    /** Internal deferred-pass dispatch; targets must not escape the callback. */
    public void notifyGBuffer(int batch, com.jme3.renderer.framegraph.RenderTarget target) {
        if (gBufferObserver != null) {
            gBufferObserver.accept(batch, target);
        }
    }

    /**
     * Returns the framebuffer where this ViewPort's scenes are
     * rendered to.
     *
     * @return the framebuffer where this ViewPort's scenes are
     *     rendered to.
     *
     * @see #setOutputFrameBuffer(com.jme3.texture.FrameBuffer)
     */
    public FrameBuffer getOutputFrameBuffer() {
        return out;
    }

    /**
     * Sets the output framebuffer for the ViewPort.
     *
     * <p>The output framebuffer specifies where the scenes attached
     * to this ViewPort are rendered to. By default, this is <code>null</code>,
     * which indicates the scenes are rendered to the display window.
     *
     * @param out The framebuffer to render scenes to, or null if to render
     *     to the screen.
     */
    public void setOutputFrameBuffer(FrameBuffer out) {
        this.out = out;
        resizeWithDefaultFramebuffer = false;
    }

    /**
     * Determines whether reshape notifications for this viewport should follow
     * the default framebuffer size.
     *
     * @return true if reshape should use the default framebuffer size, otherwise
     *     false
     */
    public boolean isResizeWithDefaultFramebuffer() {
        return resizeWithDefaultFramebuffer;
    }

    /**
     * Sets whether reshape notifications for this viewport should follow the
     * default framebuffer size.
     *
     * @param resizeWithDefaultFramebuffer true to use the default framebuffer size, false to
     *     use the explicit output framebuffer size
     */
    public void setResizeWithDefaultFramebuffer(boolean resizeWithDefaultFramebuffer) {
        this.resizeWithDefaultFramebuffer = resizeWithDefaultFramebuffer;
    }

    void setRenderTargetSize(int width, int height) {
        renderTargetWidth = Math.max(width, 1);
        renderTargetHeight = Math.max(height, 1);
    }

    /**
     * Returns the width of this ViewPort's current render target.
     *
     * @return the width in pixels
     */
    public int getRenderTargetWidth() {
        if (out != null && out.getWidth() > 0) {
            return out.getWidth();
        }
        if (renderTargetWidth > 0) {
            return renderTargetWidth;
        }
        return cam.getWidth();
    }

    /**
     * Returns the height of this ViewPort's current render target.
     *
     * @return the height in pixels
     */
    public int getRenderTargetHeight() {
        if (out != null && out.getHeight() > 0) {
            return out.getHeight();
        }
        if (renderTargetHeight > 0) {
            return renderTargetHeight;
        }
        return cam.getHeight();
    }

    /**
     * Returns the camera which renders the attached scenes.
     *
     * @return the camera which renders the attached scenes.
     *
     * @see Camera
     */
    public Camera getCamera() {
        return cam;
    }

    /**
     * Replaces the camera used by this viewport.
     *
     * <p>Scene processors can use this method to install a temporary camera
     * for a render pass. They are responsible for restoring the previous
     * camera when the pass completes.</p>
     *
     * @param camera the camera to use (not null)
     */
    public void setCamera(Camera camera) {
        if (camera == null) {
            throw new IllegalArgumentException("Camera cannot be null.");
        }
        this.cam = camera;
    }

    /**
     * Internal use only.
     *
     * @return the pre-existing instance
     */
    public RenderQueue getQueue() {
        return queue;
    }

    /**
     * Attaches a new scene to render in this ViewPort.
     *
     * @param scene The scene to attach
     *
     * @see Spatial
     */
    public void attachScene(Spatial scene) {
        if (scene == null) {
            throw new IllegalArgumentException("Scene cannot be null.");
        }
        sceneList.add(scene);
        if (scene instanceof Geometry) {
            scene.forceRefresh(true, false, true);
        }
    }

    /**
     * Detaches a scene from rendering.
     *
     * @param scene The scene to detach
     *
     * @see #attachScene(com.jme3.scene.Spatial)
     */
    public void detachScene(Spatial scene) {
        if (scene == null) {
            throw new IllegalArgumentException("Scene cannot be null.");
        }
        sceneList.remove(scene);
        if (scene instanceof Geometry) {
            scene.forceRefresh(true, false, true);
        }
    }

    /**
     * Removes all attached scenes.
     *
     * @see #attachScene(com.jme3.scene.Spatial)
     */
    public void clearScenes() {
        sceneList.clear();
    }

    /**
     * Returns a list of all attached scenes.
     *
     * @return a list of all attached scenes.
     *
     * @see #attachScene(com.jme3.scene.Spatial)
     */
    public SafeArrayList<Spatial> getScenes() {
        return sceneList;
    }

    /**
     * Sets the background color.
     *
     * <p>When the ViewPort's color buffer is cleared
     * (if {@link #setClearColor(boolean) color clearing} is enabled),
     * this specifies the color to which the color buffer is set to.
     * By default, the background color is black without alpha.
     *
     * @param background the background color.
     */
    public void setBackgroundColor(ColorRGBA background) {
        backColor.set(background);
    }

    /**
     * Returns the background color of this ViewPort.
     *
     * @return the background color of this ViewPort
     *
     * @see #setBackgroundColor(com.jme3.math.ColorRGBA)
     */
    public ColorRGBA getBackgroundColor() {
        return backColor;
    }

    /**
     * Enables or disables this ViewPort.
     *
     * <p>Disabled ViewPorts are skipped by the {@link RenderManager} when
     * rendering. By default, all viewports are enabled.
     *
     * @param enable If the viewport should be disabled or enabled.
     */
    public void setEnabled(boolean enable) {
        this.enabled = enable;
    }

    /**
     * Returns true if the viewport is enabled, false otherwise.
     *
     * @return true if the viewport is enabled, false otherwise.
     * @see #setEnabled(boolean)
     */
    public boolean isEnabled() {
        return enabled;
    }
    
    /**
     * Sets the pipeline used by this viewport for rendering.
     * <p>
     * If null, the render manager's default pipeline will be used
     * to render this viewport.
     * <p>
     * default=null
     * 
     * @param pipeline pipeline, or null to use render manager's pipeline
     */
    public void setPipeline(RenderPipeline<? extends PipelineContext> pipeline) {
        this.pipeline = pipeline;
    }
    
    /**
     * Gets the framegraph used by this viewport for rendering.
     * 
     * @return 
     */
    public RenderPipeline<? extends PipelineContext> getPipeline() {
        return pipeline;
    }

}
