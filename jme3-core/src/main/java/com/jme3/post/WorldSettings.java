package com.jme3.post;

import com.jme3.asset.AssetManager;
import com.jme3.export.*;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.control.AbstractControl;
import com.jme3.system.AppSettings;
import com.jme3.util.clone.Cloner;
import java.io.*;
import java.util.*;

/**
 * Rendering settings saved with the scene. GPU resources are created at runtime.
 * SimpleApplication scene services apply the highest-priority attached settings
 * to the main viewport. Equal priorities use scene traversal order. Existing
 * application-owned FPPs take precedence; disabling scene services restores
 * manual ownership. Loading alone has no viewport side effects. Detached worlds
 * release their processor on the next update. Capture/GUI viewports are untouched.
 * Defaults: enabled, priority zero, no filters until configured. HDR uses RGBA16F
 * or RGBA32F; unsupported devices bypass the automatic chain.
 * Mutate settings and attach/detach scenes on the application thread.
 * Filter classes and their referenced assets must be shipped with the game.
 * <pre>{@code
 * // 第一步：创建配置；也可以直接加载 SDK 保存的 J3O，跳过配置步骤。
 * FilterPostProcessor chain = new FilterPostProcessor(assetManager);
 * chain.addFilter(new com.jme3.post.filters.FXAAFilter());
 * WorldSettings settings = new WorldSettings();
 * settings.setPostProcessing(chain, Collections.emptyMap()); // throws IOException
 * scene.addControl(settings);
 * // 第二步：保存 scene 后，普通加载并挂载会在下一帧自动启用主视口后处理。
 * rootNode.attachChild(assetManager.loadModel("Scenes/World.j3o"));
 * // 第三步：settings.setEnabled(false) 关闭；true 恢复；移除场景自动释放。
 * // 手动管理时先 getSceneServices().setEnabled(false)，再添加自己的 FPP。
 * // 非 SimpleApplication 可使用 WorldSettingsRuntime，在主线程每帧调用 sync。
 * }</pre>
 */
public final class WorldSettings extends AbstractControl {
    /**
     * Serialized editor option for optional virtual texturing. 0 or absent
     * inherits the project, 1 opts this scene in, 2 keeps ordinary textures.
     * <pre>{@code
     * // 第一步：保留原有编辑器设置，按场景开启 VT。
     * Map<String, Double> values = new LinkedHashMap<>(world.getEditorOptions());
     * values.put(WorldSettings.GAME_VIRTUAL_TEXTURES, 1d);
     * // 第二步：用当前后处理链保存配置，将场景导出为 J3O。
     * world.setPostProcessing(processor, values);
     * }</pre>
     */
    public static final String GAME_VIRTUAL_TEXTURES = "GameVirtualTextures";

    /** Selects the standalone game window's display output while the scene is attached. */
    public enum DisplayOutput {
        Application,
        Sdr,
        Hdr
    }

    /**
     * Immutable SDR preferences from the scene's saved post-processing options.
     * Each missing key follows the live application preference independently.
     * The destination still determines hardware support and whether SDR encoding
     * applies. See {@link WorldSettings#setPostProcessing} for usage.
     */
    public static final class SdrOutput {
        /** No scene override, including scenes predating the two options. */
        public static final SdrOutput APPLICATION = new SdrOutput(null, null);

        private final Boolean shader;
        private final Boolean dither;

        private SdrOutput(Double shader, Double dither) {
            this.shader = shader == null ? null : shader != 0.0;
            this.dither = dither == null ? null : dither != 0.0;
        }

        private static SdrOutput from(Map<String, Double> options) {
            Double shader = options.get("ShaderSrgbOutput");
            Double dither = options.get("SrgbOutputDithering");
            return shader == null && dither == null ? APPLICATION : new SdrOutput(shader, dither);
        }

        /** Returns the shader preference before hardware capability fallback. */
        public boolean isShaderSrgbOutput(AppSettings application) {
            return shader != null ? shader : application.isShaderSrgbOutput();
        }

        /** Returns the dither preference. Only the SDR shader encoder applies it. */
        public boolean isSrgbOutputDithering(AppSettings application) {
            return dither != null ? dither : application.isSrgbOutputDithering();
        }
    }

    private SdrOutput sdrOutput = SdrOutput.APPLICATION;
    private byte[] postProcessing = new byte[0];
    private Map<String, Double> options = new LinkedHashMap<>();
    private Properties sdfGiOverrides = new Properties();
    private transient long sdfGiOverridesVersion;
    private int priority;
    private long revision;
    private DisplayOutput displayOutput = DisplayOutput.Sdr;
    private float[] gpuLodThresholds = new float[0];
    private float gpuLodThresholdScale;
    private GiStreaming giStreaming = GiStreaming.DEFAULTS;
    /** New scenes prefer one hardware-filtered moment lookup per probe. */
    public static final boolean DEFAULT_SINGLE_PROBE_VISIBILITY = true;
    /** New scenes prefer baked octahedral irradiance, with SH-only fallback. */
    public static final boolean DEFAULT_OCTAHEDRAL_PROBE_IRRADIANCE = true;
    private boolean singleProbeVisibility = DEFAULT_SINGLE_PROBE_VISIBILITY;
    private boolean octahedralProbeIrradiance = DEFAULT_OCTAHEDRAL_PROBE_IRRADIANCE;
    /** Use stored Lightmap mip levels unless a scene explicitly disables them. */
    public static final boolean DEFAULT_LIGHTMAP_MIP_ENABLED = true;
    /** Use resident directional companions, with ordinary RGB fallback. */
    public static final boolean DEFAULT_DIRECTIONAL_LIGHTMAP_ENABLED = true;
    private float lightmapIndirectIntensity = 1f;
    private ColorRGBA lightmapIndirectColor = new ColorRGBA(1f, 1f, 1f, 1f);
    private boolean lightmapMipEnabled = DEFAULT_LIGHTMAP_MIP_ENABLED;
    private boolean directionalLightmapEnabled = DEFAULT_DIRECTIONAL_LIGHTMAP_ENABLED;
    private boolean giSpecularOcclusionEnabled;
    private boolean terrainDetailPreservationEnabled;
    private float terrainDetailTileScale = 1f;
    private float terrainDetailRoughnessFloor = 0.55f;
    /** Preserve environment reflections below this perceptual roughness by default. */
    public static final float DEFAULT_GI_SPECULAR_OCCLUSION_ROUGHNESS_START = 0.1f;
    /** Apply the full GI attenuation estimate above this roughness by default. */
    public static final float DEFAULT_GI_SPECULAR_OCCLUSION_ROUGHNESS_END = 0.3f;
    private float giSpecularOcclusionRoughnessStart = DEFAULT_GI_SPECULAR_OCCLUSION_ROUGHNESS_START;
    private float giSpecularOcclusionRoughnessEnd = DEFAULT_GI_SPECULAR_OCCLUSION_ROUGHNESS_END;
    private boolean volumetricFogEnabled;
    private float volumetricFogDensity = 0.02f;
    private float volumetricFogHeightFalloff = 0.08f;
    private float volumetricFogBaseHeight;
    private float volumetricFogMaxDistance = 80f;
    private int volumetricFogGridPixelSize;
    private int volumetricFogGridSizeZ = 48;
    private float volumetricFogAnisotropy = 0.35f;
    private ColorRGBA volumetricFogColor = ColorRGBA.White.clone();

    /**
     * Enables the main viewport's froxel fog on supported compute renderers.
     * Defaults to false, including worlds saved before volumetric fog was available.
     * Change this on the application thread. Scene services bind the attached
     * world automatically. Custom applications can bind it through ViewPort.
     * <pre>{@code
     * // 第一步：在场景根节点挂载设置，或加载已经保存设置的 J3O。
     * WorldSettings settings = new WorldSettings();
     * rootNode.addControl(settings);
     * // 第二步：设置全局雾。密度 0 时仍可使用局部 FogVolume。
     * settings.setVolumetricFogDensity(0.02f);
     * settings.setVolumetricFogEnabled(true);
     * // 第三步：关闭即恢复原渲染路径，不需要修改材质或灯光。
     * settings.setVolumetricFogEnabled(false);
     * }</pre>
     * @param enabled whether to add volumetric fog to the viewport
     */
    public void setVolumetricFogEnabled(boolean enabled) {
        volumetricFogEnabled = enabled;
    }

    /** @return whether this world requests volumetric fog */
    public boolean isVolumetricFogEnabled() {
        return volumetricFogEnabled;
    }

    /** @param density extinction at and below the base height, in inverse world units */
    public void setVolumetricFogDensity(float density) {
        volumetricFogDensity = fogRange(density, 0f, Float.MAX_VALUE);
    }

    /** @return extinction at the base height, default 0.02 */
    public float getVolumetricFogDensity() {
        return volumetricFogDensity;
    }

    /** @param falloff exponential falloff above the base height, in inverse world units */
    public void setVolumetricFogHeightFalloff(float falloff) {
        volumetricFogHeightFalloff = fogRange(falloff, 0f, Float.MAX_VALUE);
    }

    /** @return height falloff, default 0.08 */
    public float getVolumetricFogHeightFalloff() {
        return volumetricFogHeightFalloff;
    }

    /** @param height world Y at which the full density starts to fall off */
    public void setVolumetricFogBaseHeight(float height) {
        volumetricFogBaseHeight = fogRange(height, -Float.MAX_VALUE, Float.MAX_VALUE);
    }

    /** @return base height in world units, default 0 */
    public float getVolumetricFogBaseHeight() {
        return volumetricFogBaseHeight;
    }

    /** @param distance positive camera-space fog distance in world units */
    public void setVolumetricFogMaxDistance(float distance) {
        volumetricFogMaxDistance = fogRange(distance, 0.01f, Float.MAX_VALUE);
    }

    /** @return camera-space fog distance, default 80 */
    public float getVolumetricFogMaxDistance() {
        return volumetricFogMaxDistance;
    }

    /**
     * Sets the screen-space footprint of a fog column. Zero keeps the original
     * adaptive 12-pixel minimum and 192 by 108 limit. Explicit sizes are bounded
     * to 512 columns per axis. Smaller pixels and more slices cost GPU time and
     * memory. Apply edits on the application thread. Resizing invalidates fog
     * history on the next render. Unsupported viewports still skip fog.
     * <pre>{@code
     * // 第一步：取得场景设置并启用体积雾。
     * WorldSettings world = rootNode.getControl(WorldSettings.class);
     * if (world == null) {
     *     world = new WorldSettings();
     *     rootNode.addControl(world);
     * }
     * world.setVolumetricFogEnabled(true);
     * // 第二步：每 8 像素一格，沿深度分 64 层。保存 J3O 可保留配置。
     * world.setVolumetricFogGridPixelSize(8);
     * world.setVolumetricFogGridSizeZ(64);
     * // 第三步：需要恢复原分辨率时，设置自动模式和 48 层。
     * world.setVolumetricFogGridPixelSize(0);
     * world.setVolumetricFogGridSizeZ(48);
     * }</pre>
     * @param pixels pixels per column (1 to 64), or 0 for automatic sizing
     * @throws IllegalArgumentException if outside the supported range
     */
    public void setVolumetricFogGridPixelSize(int pixels) {
        if (pixels < 0 || pixels > 64) {
            throw new IllegalArgumentException("Fog grid pixel size must be between 0 and 64");
        }
        volumetricFogGridPixelSize = pixels;
    }

    /** @return requested pixels per column, default 0 (automatic) */
    public int getVolumetricFogGridPixelSize() {
        return volumetricFogGridPixelSize;
    }

    /**
     * Sets the fog grid depth independently of its screen-space resolution.
     * See {@link #setVolumetricFogGridPixelSize(int)} for usage and lifecycle.
     * @param slices number of depth slices (8 to 128)
     * @throws IllegalArgumentException if outside the supported range
     */
    public void setVolumetricFogGridSizeZ(int slices) {
        if (slices < 8 || slices > 128) {
            throw new IllegalArgumentException("Fog depth slices must be between 8 and 128");
        }
        volumetricFogGridSizeZ = slices;
    }

    /** @return depth slices, default 48 */
    public int getVolumetricFogGridSizeZ() {
        return volumetricFogGridSizeZ;
    }

    /** @param anisotropy scattering phase asymmetry, from -0.95 to 0.95 */
    public void setVolumetricFogAnisotropy(float anisotropy) {
        volumetricFogAnisotropy = fogRange(anisotropy, -0.95f, 0.95f);
    }

    /** @return scattering asymmetry, default 0.35 (forward scattering) */
    public float getVolumetricFogAnisotropy() {
        return volumetricFogAnisotropy;
    }

    /** @param color linear RGB scattering albedo, each channel between 0 and 1 */
    public void setVolumetricFogColor(ColorRGBA color) {
        volumetricFogColor.set(fogRange(color.r, 0f, 1f), fogRange(color.g, 0f, 1f),
                fogRange(color.b, 0f, 1f), 1f);
    }

    /** @return a copy of the linear scattering albedo, default white */
    public ColorRGBA getVolumetricFogColor() {
        return getVolumetricFogColor(new ColorRGBA());
    }

    /** @param store destination color
     *  @return the destination with the current linear scattering albedo */
    public ColorRGBA getVolumetricFogColor(ColorRGBA store) {
        return store.set(volumetricFogColor);
    }

    private static float fogRange(float value, float min, float max) {
        if (!Float.isFinite(value) || value < min || value > max) {
            throw new IllegalArgumentException("Volumetric fog value outside its supported range: " + value);
        }
        return value;
    }

    /**
     * Selects optional GI-driven environment specular occlusion for this world.
     * Defaults false, including old scenes without the saved field. Scene services
     * apply the selected world's policy to the main viewport; attaching a saved
     * J3O is sufficient. No material edits, additional GPU resources or rebake are
     * required. Forward PBR and all deferred paths reuse existing GI data;
     * capture techniques remain excluded. Disabling restores the original
     * reflection shader.
     * Change on the application thread. See ViewPort for manual viewport ownership.
     * <pre>{@code
     * // 第一步：编辑器勾选 GI specular occlusion 并保存场景。
     * // 第二步：普通加载并挂载，自动场景服务会应用已保存的宏开关。
     * Spatial scene = assetManager.loadModel("Scenes/World.j3o");
     * rootNode.attachChild(scene);
     * // 第三步：也可在应用线程修改并保存 WorldSettings，无须遍历材质。
     * WorldSettings world = scene.getControl(WorldSettings.class);
     * world.setGiSpecularOcclusionEnabled(true);
     * // 第四步：关闭回到原 shader；移除场景或禁用服务同样清除场景策略。
     * world.setGiSpecularOcclusionEnabled(false);
     * }</pre>
     *
     * @param enabled whether to select GI-driven specular occlusion
     */
    public void setGiSpecularOcclusionEnabled(boolean enabled) {
        giSpecularOcclusionEnabled = enabled;
    }

    /** @return the saved scene policy, default false */
    public boolean isGiSpecularOcclusionEnabled() {
        return giSpecularOcclusionEnabled;
    }

    /**
     * Sets the perceptual roughness interval for GI-driven specular attenuation.
     * Reflections at or below start are retained; at or above end the full GI
     * estimate is applied, with a smooth transition between them. This controls
     * attenuation, not whether a material has specular reflection. Defaults are
     * 0.1 and 0.3, including old J3O files. No rebake or material edit is required.
     * Set on the application thread; ignored while the feature is disabled.
     * <pre>{@code
     * // 第一步：获取已加载场景的配置，设置粗糙度平滑过渡区间。
     * WorldSettings world = scene.getControl(WorldSettings.class);
     * world.setGiSpecularOcclusionRoughnessRange(0.1f, 0.3f);
     * // 第二步：开启场景宏；低粗糙度保留反射，高粗糙度完整应用 GI 衰减。
     * world.setGiSpecularOcclusionEnabled(true);
     * // 第三步：保存 J3O 可保留数值；关闭开关恢复原反射。
     * world.setGiSpecularOcclusionEnabled(false);
     * }</pre>
     * @param start no attenuation at or below this perceptual roughness
     * @param end full attenuation at or above this perceptual roughness
     * @throws IllegalArgumentException unless 0 <= start < end <= 1 and both are finite
     */
    public void setGiSpecularOcclusionRoughnessRange(float start, float end) {
        if (!Float.isFinite(start) || !Float.isFinite(end) || start < 0f || start >= end || end > 1f) {
            throw new IllegalArgumentException("GI specular roughness requires 0 <= start < end <= 1.");
        }
        giSpecularOcclusionRoughnessStart = start;
        giSpecularOcclusionRoughnessEnd = end;
    }

    /** @return roughness below which GI does not attenuate reflections, default 0.1 */
    public float getGiSpecularOcclusionRoughnessStart() {
        return giSpecularOcclusionRoughnessStart;
    }

    /** @return roughness above which the full GI estimate is used, default 0.3 */
    public float getGiSpecularOcclusionRoughnessEnd() {
        return giSpecularOcclusionRoughnessEnd;
    }

    /**
     * Selects trilinear filtering for streamed lightmaps with baked mip levels.
     * Enabled by default, including scenes without a saved choice. Lightmaps
     * with only a base level keep their existing filtering. Desktop OpenGL and OpenGL
     * ES 3 scene services apply the change during the next render update.
     * Set from the application thread. Existing resident textures are reused
     * and mip levels are never generated at runtime for this setting.
     * <pre>{@code
     * // 第一步：烘焙并保存含有安全 mip 层的 Lightmap。
     * WorldSettings world = scene.getControl(WorldSettings.class);
     * if (world == null) {
     *     world = new WorldSettings();
     *     scene.addControl(world);
     * }
     * // 第二步：开启场景的 mip 采样；保存场景即可保留设置。
     * world.setLightmapMipEnabled(true);
     * // 第三步：关闭后回到基级采样，无需重新加载或烘焙。
     * world.setLightmapMipEnabled(false);
     * }</pre>
     *
     * @param enabled whether to sample stored lightmap mip levels
     */
    public void setLightmapMipEnabled(boolean enabled) {
        lightmapMipEnabled = enabled;
    }

    /** @return whether stored lightmap mip levels are enabled for this world */
    public boolean isLightmapMipEnabled() {
        return lightmapMipEnabled;
    }

    /**
     * Enables optional directional indirect Lightmap playback. Enabled by default,
     * including missing saved fields; scenes without companions retain RGB playback.
     * Set on the scene thread. Scene services stream the companion while
     * enabled and release it when disabled.
     * <pre>{@code
     * // 第一步：在 SDK 中烘焙方向性间接光贴图并保存场景。
     * // 第二步：在渲染线程开启方向性间接光，等待伴随贴图驻留。
     * world.setDirectionalLightmapEnabled(true);
     * // 第三步：恢复原 RGB Lightmap，释放方向数据。
     * world.setDirectionalLightmapEnabled(false);
     * }</pre>
     * @param enabled true to sample baked directional companions when available
     */
    public void setDirectionalLightmapEnabled(boolean enabled) {
        directionalLightmapEnabled = enabled;
    }

    /** @return whether directional indirect Lightmap playback is enabled */
    public boolean isDirectionalLightmapEnabled() {
        return directionalLightmapEnabled;
    }

    /**
     * Adjusts only baked indirect irradiance on static receivers. Components
     * and intensity must be finite and nonnegative. Alpha is ignored. Zero
     * leaves the receiver static. No texture, direct band or bake is changed.
     * Scene services apply the selected world to the main view on update.
     * Use on the rendering thread, including after loading an older scene.
     * <pre>{@code
     * // 第一步：取得场景根节点上已有的 WorldSettings。
     * WorldSettings world = scene.getControl(WorldSettings.class);
     * // 第二步：实时调整强度和线性颜色，保存场景即可保留设置。
     * world.setLightmapIndirect(1.5f, new ColorRGBA(1f, .8f, .6f, 1f));
     * // 第三步：恢复旧场景默认值，不需重新烘焙。
     * world.setLightmapIndirect(1f, ColorRGBA.White);
     * }</pre>
     * @param intensity linear gain (default 1)
     * @param color linear RGB tint (default white), copied
     */
    public void setLightmapIndirect(float intensity, ColorRGBA color) {
        if (color == null || intensity < 0f || !Float.isFinite(intensity)
                || color.r < 0f || color.g < 0f || color.b < 0f
                || !Float.isFinite(intensity * color.r) || !Float.isFinite(intensity * color.g)
                || !Float.isFinite(intensity * color.b)) {
            throw new IllegalArgumentException("Expected a finite nonnegative lightmap multiplier");
        }
        lightmapIndirectIntensity = intensity;
        lightmapIndirectColor.set(color.r, color.g, color.b, 1f);
    }

    /** @return the saved gain before tinting */
    public float getLightmapIndirectIntensity() {
        return lightmapIndirectIntensity;
    }

    /** @return a copy of the saved linear RGB tint with unit alpha */
    public ColorRGBA getLightmapIndirectColor() {
        return lightmapIndirectColor.clone();
    }

    /**
     * Synchronizes an independently rendered view on its owner thread.
     * <pre>{@code
     * // 第一步：在预览渲染前应用当前场景。
     * WorldSettings.applyLightmapIndirect(view, world);
     * // 第二步：关闭场景时恢复中性值。
     * WorldSettings.applyLightmapIndirect(view, null);
     * }</pre>
     * @param view target viewport
     * @param world active settings or null for identity
     */
    public static void applyLightmapIndirect(ViewPort view, WorldSettings world) {
        if (world == null || !world.isEnabled()) {
            view.setLightmapMultiplier(1f, 1f, 1f);
            return;
        }
        float gain = world.lightmapIndirectIntensity;
        ColorRGBA tint = world.lightmapIndirectColor;
        view.setLightmapMultiplier(gain * tint.r, gain * tint.g, gain * tint.b);
    }

    /**
     * Selects the baked octahedral irradiance atlas instead of SH9. The
     * automatic scene service uses one representation per resident chunk.
     * Enabled for new settings. Historical serialized choices are preserved.
     * Old SH-only data and chunks that cannot fit fall back to SH. Call on
     * the render thread; changing the format repopulates resident GPU pages.
     * <pre>{@code
     * // 第一步：用当前引擎烘焙并保存双格式探针。
     * // 第二步：场景 WorldSettings 选用八面体方向辐照度。
     * world.setOctahedralProbeIrradiance(true);
     * // 第三步：恢复 SH9，无需再次烘焙。
     * world.setOctahedralProbeIrradiance(false);
     * }</pre>
     * @param enabled whether to prefer octahedral irradiance
     */
    public void setOctahedralProbeIrradiance(boolean enabled) {
        octahedralProbeIrradiance = enabled;
    }

    /** @return whether octahedral irradiance is preferred */
    public boolean isOctahedralProbeIrradiance() {
        return octahedralProbeIrradiance;
    }

    /**
     * Selects one hardware bilinear moment lookup and one Chebyshev evaluation
     * per probe. Enabled for new settings; historical serialized choices remain.
     * Runtime-only float32 tiles add mirrored gutters and preserve independent
     * variance; no rebake or asset rewrite is needed. Switching rebuilds resident
     * atlas pages and can temporarily use coarser data during upload. Set on the
     * render thread; this also applies to half-resolution GI. Filtering moments
     * differs from filtering probabilities and can change silhouette occlusion.
     * <pre>{@code
     * // 第一步：给场景挂上 WorldSettings 并启用自动场景服务。
     * WorldSettings world = scene.getControl(WorldSettings.class);
     * // 第二步：启用单次评估，复用已有烘焙数据，无需重新烘焙。
     * world.setSingleProbeVisibility(true);
     * // 第三步：关闭时恢复原有四点概率过滤；宽邻域仍使用原有宽核。
     * world.setSingleProbeVisibility(false);
     * }</pre>
     * @param enabled whether to use a single hardware-filtered moment lookup
     */
    public void setSingleProbeVisibility(boolean enabled) {
        singleProbeVisibility = enabled;
    }

    /** @return whether the scene uses a single visibility evaluation per probe */
    public boolean isSingleProbeVisibility() {
        return singleProbeVisibility;
    }
    private boolean halfResolutionProbeGi;
    private boolean probeGiFullFallback = true;

    /**
     * Stores the opt-in diffuse probe GI resolution policy. Missing fields default
     * false; no rebake is required. SimpleApplication applies this to its main
     * viewport while this enabled WorldSettings wins scene selection. Off restores
     * the full-resolution algorithm. See ViewPort.setHalfResolutionProbeGi for
     * reconstruction/fallback and supported-path limits. Application-thread only.
     * <pre>{@code
     * // 第一步：加载并挂载场景，获取或创建配置控制器。
     * Spatial scene = assetManager.loadModel("Scenes/World.j3o");
     * rootNode.attachChild(scene);
     * WorldSettings world = scene.getControl(WorldSettings.class);
     * if (world == null) {
     *     world = new WorldSettings();
     *     scene.addControl(world);
     * }
     * // 第二步：开启半分辨率 GI；保存 J3O 可以保留设置，烘焙数据不变。
     * world.setHalfResolutionProbeGi(true);
     * // 第三步：设为 false 恢复原效果。
     * }</pre>
     * @param enabled whether to request half-resolution probe GI
     */
    public void setHalfResolutionProbeGi(boolean enabled) {
        halfResolutionProbeGi = enabled;
    }

    /** @return saved GI policy; default false */
    public boolean isHalfResolutionProbeGi() {
        return halfResolutionProbeGi;
    }

    /**
     * Persists the half-resolution GI full-query fallback, default true (also for
     * old scenes). Ignored while half-resolution GI is disabled. Disabling may
     * introduce light leaks or missing indirect light; see ViewPort for details.
     * Application-thread only. No rebake is required.
     * <pre>{@code
     * // 第一步：在已有场景配置中开启半分辨率 GI。
     * world.setHalfResolutionProbeGi(true);
     * // 第二步：关闭完整回退测量性能；保存 J3O 可保留此独立选项。
     * world.setProbeGiFullFallback(false);
     * // 第三步：恢复 true 保留重建失败像素的原完整查询。
     * world.setProbeGiFullFallback(true);
     * }</pre>
     * @param enabled whether to retain full-query fallback
     */
    public void setProbeGiFullFallback(boolean enabled) {
        probeGiFullFallback = enabled;
    }

    /** @return saved full-query fallback policy, default true */
    public boolean isProbeGiFullFallback() {
        return probeGiFullFallback;
    }

    /** Immutable streaming policy shared by the scene and its editor preview. */
    public static final class GiStreaming {
        /** Applies to ordinary grid bakes with a brick directory. */
        public enum Mode {
            /** Reassemble the original grid once, without duplicated halos. */
            FullResolution,
            /** Keep the coarse root and page in nearby fine bricks. */
            Streaming,
            /** Use only the embedded fallback. */
            CoarseOnly
        }

        public static final GiStreaming DEFAULTS = new GiStreaming(Mode.FullResolution,
                64f, 83.2f, 8f, 0.35f, 8192, 64);
        private final Mode mode;
        private final float unloadDistance;
        private final float transitionDistance;
        private final float transitionSeconds;
        public static final int MIN_ATLAS_MIB = 8;
        public static final int MAX_ATLAS_MIB = 256;
        private final float preloadDistance;
        private final int maxFineProbes;
        private final int atlasMiB;

        /**
         * Compatibility constructor for Streaming with 1.3x hysteresis and immediate transitions.
         * @param preloadDistance camera-to-brick preload distance in world units
         * @param maxFineProbes scene-wide budget including sampling halos; zero uses coarse only
         * @param atlasMiB GPU atlas budget in MiB, including coarse and legacy volume pages
         */
        public GiStreaming(float preloadDistance, int maxFineProbes, int atlasMiB) {
            this(Mode.Streaming, preloadDistance, preloadDistance * 1.3f, 0f, 0f, maxFineProbes, atlasMiB);
        }

        /**
         * @param mode regular-grid residency policy
         * @param preloadDistance fine load radius in world units, measured to the brick bounds
         * @param unloadDistance fine retention radius, at least the load radius
         * @param transitionDistance width of the receiver blend inside the load radius, zero disables it
         * @param transitionSeconds time to fade a published brick in or out, zero for immediate changes
         * @param maxFineProbes streaming target including halos, zero for coarse only in Streaming
         * @param atlasMiB fixed GPU page budget for all modes
         * @see WorldSettings#setGiStreaming(GiStreaming)
         */
        public GiStreaming(Mode mode, float preloadDistance, float unloadDistance,
                float transitionDistance, float transitionSeconds, int maxFineProbes, int atlasMiB) {
            if (!Float.isFinite(unloadDistance) || unloadDistance < preloadDistance
                    || !Float.isFinite(transitionDistance) || transitionDistance < 0 || transitionDistance > preloadDistance
                    || !Float.isFinite(transitionSeconds) || transitionSeconds < 0
                    || !Float.isFinite(preloadDistance) || preloadDistance <= 0 || maxFineProbes < 0
                    || atlasMiB < MIN_ATLAS_MIB || atlasMiB > MAX_ATLAS_MIB) {
                throw new IllegalArgumentException("Invalid GI streaming budget");
            }
            this.mode = Objects.requireNonNull(mode, "mode");
            this.unloadDistance = unloadDistance;
            this.transitionDistance = transitionDistance;
            this.transitionSeconds = transitionSeconds;
            this.preloadDistance = preloadDistance;
            this.maxFineProbes = maxFineProbes;
            this.atlasMiB = atlasMiB;
        }

        public Mode getMode() {
            return mode;
        }

        public float getUnloadDistance() {
            return unloadDistance;
        }

        public float getTransitionDistance() {
            return transitionDistance;
        }

        public float getTransitionSeconds() {
            return transitionSeconds;
        }

        public float getPreloadDistance() {
            return preloadDistance;
        }

        public int getMaxFineProbes() {
            return maxFineProbes;
        }

        public int getAtlasMiB() {
            return atlasMiB;
        }
    }

    /**
     * Sets baked grid residency on the scene thread. FullResolution (default)
     * assembles one grid asynchronously from existing bricks. Keep the brick
     * assets installed. Missing data or insufficient capacity falls back to the
     * coarse grid where possible. Legacy whole bakes and SDFGI are independent.
     * Mode and atlas changes rebuild the pool on the next frame. Streaming
     * budgets can override distance and fading pages briefly occupy slots.
     * Old files without a mode select FullResolution unless the saved fine
     * budget is zero (CoarseOnly). The streaming defaults are 64/83.2 world
     * units, 8 units of distance blending and a 0.35 second fade. The default
     * atlas is 64 MiB. The 8192-sample target only applies in Streaming.
     * <pre>{@code
     * // 第一步：取得已挂载场景的设置，保留原始策略以便恢复。
     * Spatial world = assetManager.loadModel("Scenes/World.j3o");
     * rootNode.attachChild(world);
     * WorldSettings settings = world.getControl(WorldSettings.class);
     * WorldSettings.GiStreaming saved = settings.getGiStreaming();
     * // 第二步：完整常驻原始网格。仅查看粗层时改用 Mode.CoarseOnly。
     * settings.setGiStreaming(WorldSettings.GiStreaming.DEFAULTS);
     * // 第三步：大世界按需流送，在加载半径内侧 8 个单位混合，淡入淡出 0.35 秒。
     * settings.setGiStreaming(new WorldSettings.GiStreaming(
     *         WorldSettings.GiStreaming.Mode.Streaming, 64, 84, 8, 0.35f, 8192, 128));
     * // 第四步：后续帧恢复原配置，无须重新烘焙。
     * settings.setGiStreaming(saved);
     * }</pre>
     *
     * @param settings immutable settings for the attached world
     */
    public void setGiStreaming(GiStreaming settings) {
        giStreaming = Objects.requireNonNull(settings, "settings");
    }

    /** @return current GI streaming policy, including defaults for older files */
    public GiStreaming getGiStreaming() {
        return giStreaming;
    }

    /**
     * Replaces the scene's SDFGI overrides. Only explicitly set string entries
     * with the {@code sdfgi.} prefix are saved. Unspecified keys inherit the
     * project. The optional jme3-plugins module validates the combined settings
     * on activation. Invalid settings fall back to the project as a unit.
     * SimpleApplication selects the highest-priority WorldSettings for its main
     * viewport. Apply edits on the application thread between frames.
     * <pre>{@code
     * // 第一步：在场景根节点上找到或创建 WorldSettings。
     * WorldSettings world = scene.getControl(WorldSettings.class);
     * if (world == null) {
     *     world = new WorldSettings();
     *     scene.addControl(world);
     * }
     * // 第二步：只覆盖本场景的开关与探针间距，其余参数继承项目设置。
     * Properties local = world.getSdfGiOverrides();
     * local.setProperty("sdfgi.enabled", "true");
     * local.setProperty("sdfgi.baseProbeSpacing", "0.5");
     * world.setSdfGiOverrides(local);
     * // 第三步：保存 J3O。游戏加载并挂载后自动应用，移除后恢复。
     * BinaryExporter.getInstance().save(scene, new File("assets/Scenes/Room.j3o"));
     * rootNode.attachChild(assetManager.loadModel("Scenes/Room.j3o"));
     * // 可选：清空覆盖并重新保存，恢复整个场景继承项目设置。
     * world.setSdfGiOverrides(null);
     * }</pre>
     *
     * @param overrides scene values, null or empty to inherit all project settings
     */
    public void setSdfGiOverrides(Properties overrides) {
        Properties copy = new Properties();
        if (overrides != null) {
            for (Map.Entry<Object, Object> entry : overrides.entrySet()) {
                if (!(entry.getKey() instanceof String) || !entry.getKey().toString().startsWith("sdfgi.")
                        || !(entry.getValue() instanceof String)) {
                    throw new IllegalArgumentException("Expected sdfgi.* string properties");
                }
                copy.put(entry.getKey(), entry.getValue());
            }
        }
        if (!copy.equals(sdfGiOverrides)) {
            sdfGiOverrides = copy;
            sdfGiOverridesVersion++;
        }
    }

    /** @return an independent copy of the scene overrides, empty for legacy scenes */
    public Properties getSdfGiOverrides() {
        return (Properties) sdfGiOverrides.clone();
    }

    /**
     * @return the local change counter for SDFGI only. Compare alongside world
     * identity. Editing SDFGI does not invalidate post-processing history.
     */
    public long getSdfGiOverridesVersion() {
        return sdfGiOverridesVersion;
    }

    /**
     * Selects display output independently of the scene's post-processing filters.
     * New settings default to SDR; older files without an output field follow
     * AppSettings. HDR requires a supported standalone LWJGL3 OpenGL or
     * Vulkan window on Windows and falls back to SDR when unavailable.
     * SimpleApplication uses the highest-priority world and restores the
     * application setting on detach.
     * Change the mode on the application thread.
     *
     * <pre>{@code
     * // 第一步：加载 SDK 保存的场景并挂载，自动应用其中的输出模式。
     * Spatial world = assetManager.loadModel("Scenes/World.j3o");
     * rootNode.attachChild(world);
     * // 第二步：需要恢复应用设置时，在渲染线程切回 Application。
     * world.getControl(WorldSettings.class).setDisplayOutput(WorldSettings.DisplayOutput.Application);
     * }</pre>
     *
     * @param displayOutput requested output mode
     */
    public void setDisplayOutput(DisplayOutput displayOutput) {
        this.displayOutput = Objects.requireNonNull(displayOutput, "displayOutput");
    }

    /** @return the display output stored with the scene */
    public DisplayOutput getDisplayOutput() {
        return displayOutput;
    }

    /**
     * Copies the filter settings as a unit. The snapshot holds no GPU objects.
     * SimpleApplication windows use the highest-priority world's saved
     * ShaderSrgbOutput and SrgbOutputDithering even when its filters are disabled.
     * Zero means off. Omit a key to inherit that AppSettings preference.
     * LWJGL3 resolves these at the final blit. Vulkan selects the output
     * at its next frame boundary. A missing hardware sRGB target falls back
     * to shader encoding. Dithering applies only during shader encoding.
     * These options do not change gamma correction, HDR output or capture targets.
     * <pre>{@code
     * // 第一步：在应用线程配置场景，SDK 保存的 J3O 已经携带这些选项时可直接加载。
     * WorldSettings world = new WorldSettings();
     * Map<String, Double> options = new HashMap<>();
     * options.put("ShaderSrgbOutput", 1d);
     * options.put("SrgbOutputDithering", 1d);
     * world.setPostProcessing(new FilterPostProcessor(assetManager), options);
     * // 第二步：挂载场景，场景服务下次更新后由窗口应用设置。
     * Node scene = new Node("World");
     * scene.addControl(world);
     * rootNode.attachChild(scene);
     * // 第三步：之后移除场景，恢复应用设置或下一个生效场景的设置。
     * scene.removeFromParent();
     * }</pre>
     */
    public void setPostProcessing(FilterPostProcessor processor, Map<String, Double> editorOptions)
            throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new BinaryExporter().save(processor, bytes);
        Map<String, Double> copy = new LinkedHashMap<>(editorOptions);
        postProcessing = bytes.toByteArray();
        options = copy;
        sdrOutput = SdrOutput.from(copy);
        revision++;
    }

    /** Creates a processor with fresh filter histories for this viewport. */
    public FilterPostProcessor createPostProcessor(AssetManager assets) throws IOException {
        if (postProcessing.length == 0) {
            return null;
        }
        BinaryImporter importer = new BinaryImporter();
        importer.setAssetManager(assets);
        return (FilterPostProcessor) importer.load(new ByteArrayInputStream(postProcessing));
    }

    /** Returns the decoded SDR preferences without scanning the options during rendering. */
    public SdrOutput getSdrOutput() {
        return sdrOutput;
    }

    public Map<String, Double> getEditorOptions() {
        return Collections.unmodifiableMap(options);
    }

    /**
     * Sets the projected diameter thresholds for automatic GPU Scene LOD.
     * Use up to seven finite, positive pixels in decreasing order. An empty
     * list restores the automatic pipeline's 80, 30, 10 and 3 pixel defaults
     * when no other scene override applies. Edit on the render thread when attached.
     * <pre>{@code
     * // 第一步：在 SceneComposer 设置 80, 30, 10, 3，应用并保存场景。
     * // 第二步：游戏启动时请求 GPU Scene。
     * AppSettings settings = new AppSettings(true);
     * settings.setGpuSceneEnabled(true);
     * app.setSettings(settings);
     * app.start();
     * // 第三步：在 simpleInitApp 中加载并挂载场景。
     * rootNode.attachChild(assetManager.loadModel("Scenes/Level.j3o"));
     * // 第四步：如需恢复默认，清空场景的阈值并重新保存。
     * }</pre>
     * @param pixels projected diameters in pixels
     */
    public void setGpuLodThresholds(float... pixels) {
        com.jme3.renderer.gpuscene.GpuScenePipeline.validateLodThresholds(pixels);
        if (!Arrays.equals(gpuLodThresholds, pixels)) {
            gpuLodThresholds = pixels.clone();
            revision++;
        }
    }

    /** @return a copy of the authored thresholds, empty by default */
    public float[] getGpuLodThresholds() {
        return gpuLodThresholds.clone();
    }

    /** @return whether this scene supplies a GPU Scene LOD override */
    public boolean hasGpuLodThresholds() {
        return gpuLodThresholds.length != 0;
    }

    /**
     * Overrides the automatic GPU Scene pixel threshold multiplier for this
     * subtree. The nearest enabled override replaces the project multiplier.
     * Larger values switch earlier, without skipping LOD0 at close range.
     * Edit between frames on the render thread. No effect on CPU fallback.
     * <pre>{@code
     * // 第一步：在项目 Render → GPU Scene LOD 启用倍率，加载有 WorldSettings 的场景。
     * Spatial forest = assetManager.loadModel("Scenes/Forest.j3o");
     * WorldSettings world = forest.getControl(WorldSettings.class);
     * // 第二步：覆盖项目倍率，80 像素的切换阈值变为 100 像素。
     * world.setGpuLodThresholdScale(1.25f);
     * rootNode.attachChild(forest);
     * // 第三步：需要恢复继承时清除覆盖。显式设置 1 则始终使用原阈值。
     * world.clearGpuLodThresholdScale();
     * }</pre>
     * @param scale finite positive multiplier
     */
    public void setGpuLodThresholdScale(float scale) {
        if (!Float.isFinite(scale) || scale <= 0f) {
            throw new IllegalArgumentException("GPU Scene LOD threshold scale must be finite and positive");
        }
        if (gpuLodThresholdScale != scale) {
            gpuLodThresholdScale = scale;
            revision++;
        }
    }

    /** Restore inheritance on the render thread. See {@link #setGpuLodThresholdScale(float)}. */
    public void clearGpuLodThresholdScale() {
        if (gpuLodThresholdScale != 0f) {
            gpuLodThresholdScale = 0f;
            revision++;
        }
    }

    /** @return the authored multiplier or zero for inheritance (default) */
    public float getGpuLodThresholdScale() {
        return gpuLodThresholdScale;
    }

    public int getPriority() {
        return priority;
    }

    public void setPriority(int priority) {
        this.priority = priority;
    }

    public long getRevision() {
        return revision;
    }

    @Override
    protected void controlUpdate(float tpf) {
    }

    @Override
    protected void controlRender(RenderManager manager, ViewPort view) {
    }

    @Override
    public void cloneFields(Cloner cloner, Object original) {
        super.cloneFields(cloner, original);
        postProcessing = postProcessing.clone();
        options = new LinkedHashMap<>(options);
        sdfGiOverrides = getSdfGiOverrides();
        lightmapIndirectColor = cloner.clone(lightmapIndirectColor);
        volumetricFogColor = cloner.clone(volumetricFogColor);
    }

    /**
     * Configures terrain-only detail preservation for the selected scene. Defaults
     * disabled, tile multiplier 1 and perceptual roughness floor 0.55. A multiplier
     * below 1 makes texture features smaller. Only terrain surface-feature variants
     * opt into this policy; no source material is edited and no resources are added.
     * Modify on the scene thread. SceneServicesState applies it automatically after
     * attachment; SDK preview applies the same policy. Captures retain material policy.
     * <pre>{@code
     * // 第一步：在场景根节点创建或取得 WorldSettings。
     * WorldSettings world = scene.getControl(WorldSettings.class);
     * if (world == null) {
     *     world = new WorldSettings();
     *     scene.addControl(world);
     * }
     * // 第二步：统一启用地形细节；0.5 表示原平铺尺寸的一半。
     * world.setTerrainDetailSettings(true, 0.5f, 0.55f);
     * // 第三步：保存 J3O。SimpleApplication 挂载场景后自动应用。
     * // 第四步：关闭恢复原着色、平铺尺寸和粗糙度，不修改材质。
     * world.setTerrainDetailSettings(false, 0.5f, 0.55f);
     * }</pre>
     * @param enabled use the improved terrain variant, default false
     * @param tileScale positive world tile size multiplier, 0.05..20
     * @param roughnessFloor minimum perceptual roughness, 0..1; 0 adds no floor
     */
    public void setTerrainDetailSettings(boolean enabled, float tileScale, float roughnessFloor) {
        if (!Float.isFinite(tileScale) || tileScale < 0.05f || tileScale > 20f
                || !Float.isFinite(roughnessFloor) || roughnessFloor < 0f || roughnessFloor > 1f) {
            throw new IllegalArgumentException("Invalid terrain detail settings");
        }
        terrainDetailPreservationEnabled = enabled;
        terrainDetailTileScale = tileScale;
        terrainDetailRoughnessFloor = roughnessFloor;
    }

    /** @return scene terrain detail policy, default false */
    public boolean isTerrainDetailPreservationEnabled() {
        return terrainDetailPreservationEnabled;
    }

    /** @return world tile multiplier, default 1 */
    public float getTerrainDetailTileScale() {
        return terrainDetailTileScale;
    }

    /** @return perceptual roughness floor, default 0.55 */
    public float getTerrainDetailRoughnessFloor() {
        return terrainDetailRoughnessFloor;
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        super.write(exporter);
        OutputCapsule capsule = exporter.getCapsule(this);
        capsule.write(postProcessing, "postProcessing", new byte[0]);
        capsule.write(priority, "priority", 0);
        if (!sdfGiOverrides.isEmpty()) {
            String[] pairs = new String[2 * sdfGiOverrides.size()];
            int offset = 0;
            for (String key : new TreeSet<>(sdfGiOverrides.stringPropertyNames())) {
                pairs[offset++] = key;
                pairs[offset++] = sdfGiOverrides.getProperty(key);
            }
            capsule.write(pairs, "sdfGiOverrides", null);
        }
        capsule.write(displayOutput, "displayOutput", DisplayOutput.Application);
        capsule.write(gpuLodThresholds, "gpuLodThresholds", null);
        capsule.write(gpuLodThresholdScale, "gpuLodThresholdScale", 0f);
        capsule.write(giStreaming.mode, "giResidencyMode", null);
        capsule.write(giStreaming.unloadDistance, "giUnloadDistance", -1f);
        capsule.write(giStreaming.transitionDistance, "giTransitionDistance", -1f);
        capsule.write(giStreaming.transitionSeconds, "giTransitionSeconds", -1f);
        capsule.write(giStreaming.preloadDistance, "giPreloadDistance", GiStreaming.DEFAULTS.preloadDistance);
        capsule.write(giStreaming.maxFineProbes, "giMaxFineProbes", GiStreaming.DEFAULTS.maxFineProbes);
        capsule.write(giStreaming.atlasMiB, "giAtlasMiB", GiStreaming.DEFAULTS.atlasMiB);
        capsule.write(halfResolutionProbeGi, "halfResolutionProbeGi", false);
        capsule.write(probeGiFullFallback, "probeGiFullFallback", true);
        capsule.write(singleProbeVisibility, "singleProbeVisibility", false);
        capsule.write(octahedralProbeIrradiance, "octahedralProbeIrradiance", false);
        capsule.write(lightmapIndirectIntensity, "lightmapIndirectIntensity", 1f);
        capsule.write(lightmapIndirectColor, "lightmapIndirectColor", ColorRGBA.White);
        capsule.write(lightmapMipEnabled, "lightmapMipEnabled", DEFAULT_LIGHTMAP_MIP_ENABLED);
        capsule.write(directionalLightmapEnabled, "directionalLightmapEnabled", DEFAULT_DIRECTIONAL_LIGHTMAP_ENABLED);
        capsule.write(giSpecularOcclusionEnabled, "giSpecularOcclusionEnabled", false);
        capsule.write(terrainDetailPreservationEnabled, "terrainDetailPreservationEnabled", false);
        capsule.write(terrainDetailTileScale, "terrainDetailTileScale", 1f);
        capsule.write(terrainDetailRoughnessFloor, "terrainDetailRoughnessFloor", 0.55f);
        capsule.write(volumetricFogEnabled, "volumetricFogEnabled", false);
        capsule.write(volumetricFogDensity, "volumetricFogDensity", 0.02f);
        capsule.write(volumetricFogHeightFalloff, "volumetricFogHeightFalloff", 0.08f);
        capsule.write(volumetricFogBaseHeight, "volumetricFogBaseHeight", 0f);
        capsule.write(volumetricFogMaxDistance, "volumetricFogMaxDistance", 80f);
        capsule.write(volumetricFogGridPixelSize, "volumetricFogGridPixelSize", 0);
        capsule.write(volumetricFogGridSizeZ, "volumetricFogGridSizeZ", 48);
        capsule.write(volumetricFogAnisotropy, "volumetricFogAnisotropy", 0.35f);
        capsule.write(volumetricFogColor, "volumetricFogColor", ColorRGBA.White);
        capsule.write(giSpecularOcclusionRoughnessStart, "giSpecularOcclusionRoughnessStart",
                DEFAULT_GI_SPECULAR_OCCLUSION_ROUGHNESS_START);
        capsule.write(giSpecularOcclusionRoughnessEnd, "giSpecularOcclusionRoughnessEnd",
                DEFAULT_GI_SPECULAR_OCCLUSION_ROUGHNESS_END);
        capsule.write(options.keySet().toArray(new String[0]), "optionNames", new String[0]);
        double[] values = new double[options.size()];
        int index = 0;
        for (double value : options.values()) {
            values[index++] = value;
        }
        capsule.write(values, "optionValues", new double[0]);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        super.read(importer);
        InputCapsule capsule = importer.getCapsule(this);
        singleProbeVisibility = capsule.readBoolean("singleProbeVisibility", false);
        octahedralProbeIrradiance = capsule.readBoolean("octahedralProbeIrradiance", false);
        try {
            setLightmapIndirect(capsule.readFloat("lightmapIndirectIntensity", 1f),
                    (ColorRGBA) capsule.readSavable("lightmapIndirectColor", ColorRGBA.White));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid indirect lightmap multiplier", invalid);
        }
        lightmapMipEnabled = capsule.readBoolean("lightmapMipEnabled", DEFAULT_LIGHTMAP_MIP_ENABLED);
        directionalLightmapEnabled = capsule.readBoolean("directionalLightmapEnabled", DEFAULT_DIRECTIONAL_LIGHTMAP_ENABLED);
        giSpecularOcclusionEnabled = capsule.readBoolean("giSpecularOcclusionEnabled", false);
        try {
            setTerrainDetailSettings(capsule.readBoolean("terrainDetailPreservationEnabled", false),
                    capsule.readFloat("terrainDetailTileScale", 1f),
                    capsule.readFloat("terrainDetailRoughnessFloor", 0.55f));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid terrain detail settings", invalid);
        }
        volumetricFogEnabled = capsule.readBoolean("volumetricFogEnabled", false);
        try {
            setVolumetricFogDensity(capsule.readFloat("volumetricFogDensity", 0.02f));
            setVolumetricFogHeightFalloff(capsule.readFloat("volumetricFogHeightFalloff", 0.08f));
            setVolumetricFogBaseHeight(capsule.readFloat("volumetricFogBaseHeight", 0f));
            setVolumetricFogMaxDistance(capsule.readFloat("volumetricFogMaxDistance", 80f));
            setVolumetricFogGridPixelSize(capsule.readInt("volumetricFogGridPixelSize", 0));
            setVolumetricFogGridSizeZ(capsule.readInt("volumetricFogGridSizeZ", 48));
            setVolumetricFogAnisotropy(capsule.readFloat("volumetricFogAnisotropy", 0.35f));
            setVolumetricFogColor((ColorRGBA) capsule.readSavable("volumetricFogColor", ColorRGBA.White));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid volumetric fog settings", invalid);
        }
        try {
            setGiSpecularOcclusionRoughnessRange(
                    capsule.readFloat("giSpecularOcclusionRoughnessStart", DEFAULT_GI_SPECULAR_OCCLUSION_ROUGHNESS_START),
                    capsule.readFloat("giSpecularOcclusionRoughnessEnd", DEFAULT_GI_SPECULAR_OCCLUSION_ROUGHNESS_END));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid GI specular roughness range", invalid);
        }
        postProcessing = capsule.readByteArray("postProcessing", new byte[0]);
        priority = capsule.readInt("priority", 0);
        String[] pairs = capsule.readStringArray("sdfGiOverrides", new String[0]);
        if (pairs.length % 2 != 0) {
            throw new IOException("Incomplete SDFGI scene overrides");
        }
        sdfGiOverrides = new Properties();
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i] == null || !pairs[i].startsWith("sdfgi.") || pairs[i + 1] == null) {
                throw new IOException("Invalid SDFGI scene override");
            }
            sdfGiOverrides.setProperty(pairs[i], pairs[i + 1]);
        }
        displayOutput = capsule.readEnum("displayOutput", DisplayOutput.class, DisplayOutput.Application);
        gpuLodThresholds = capsule.readFloatArray("gpuLodThresholds", new float[0]);
        gpuLodThresholdScale = capsule.readFloat("gpuLodThresholdScale", 0f);
        if (!Float.isFinite(gpuLodThresholdScale) || gpuLodThresholdScale < 0f) {
            throw new IOException("Invalid GPU Scene LOD threshold scale");
        }
        try {
            com.jme3.renderer.gpuscene.GpuScenePipeline.validateLodThresholds(gpuLodThresholds);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid GPU Scene LOD thresholds", invalid);
        }
        halfResolutionProbeGi = capsule.readBoolean("halfResolutionProbeGi", false);
        probeGiFullFallback = capsule.readBoolean("probeGiFullFallback", true);
        try {
            float load = capsule.readFloat("giPreloadDistance", GiStreaming.DEFAULTS.preloadDistance);
            int probes = capsule.readInt("giMaxFineProbes", GiStreaming.DEFAULTS.maxFineProbes);
            GiStreaming.Mode mode = capsule.readEnum("giResidencyMode", GiStreaming.Mode.class,
                    probes == 0 ? GiStreaming.Mode.CoarseOnly : GiStreaming.Mode.FullResolution);
            giStreaming = new GiStreaming(mode, load,
                    capsule.readFloat("giUnloadDistance", load * 1.3f),
                    capsule.readFloat("giTransitionDistance", Math.min(load, GiStreaming.DEFAULTS.transitionDistance)),
                    capsule.readFloat("giTransitionSeconds", GiStreaming.DEFAULTS.transitionSeconds), probes,
                    capsule.readInt("giAtlasMiB", GiStreaming.DEFAULTS.atlasMiB));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid scene GI streaming settings", invalid);
        }
        String[] names = capsule.readStringArray("optionNames", new String[0]);
        double[] values = capsule.readDoubleArray("optionValues", new double[0]);
        if (names.length != values.length) {
            throw new IOException("Invalid WorldSettings option data");
        }
        options = new LinkedHashMap<>();
        for (int i = 0; i < names.length; i++) {
            options.put(names[i], values[i]);
        }
        sdrOutput = SdrOutput.from(options);
    }
}
