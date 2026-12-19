package com.jme3.light;

import com.jme3.bounding.BoundingBox;
import com.jme3.bounding.BoundingSphere;
import com.jme3.environment.baker.SpecularMipLayout;
import com.jme3.environment.sky.SkySettings;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.scene.Spatial;
import com.jme3.util.TempVars;

/**
 * Distant, direction-only environment light, independent of the visible sky.
 * Position is irrelevant; no local
 * parallax correction or distance falloff is applied. The sky SH contains
 * diffuse irradiance/pi and the prefiltered cubemap contains specular radiance.
 * This is an unoccluded fallback, NOT a replacement for local GI visibility.
 * Default total-irradiance GI volumes replace this diffuse light inside coverage.
 * Opt-in separated volumes add bounced radiance and modulate this sky by local
 * sky visibility. Disabling GI or leaving coverage restores sky diffuse. Specular
 * falls back to this sky when no local reflection probe covers the geometry.
 * One enabled ready sky per light scope is supported; the first wins.
 * Use EnvironmentLightControl on the sky for automatic baking and lifecycle management.
 * Saved prefiltered maps from the older GPU baker have their mip layout repaired
 * on load when the original pixel data is complete.
 * New standalone lights start at intensity one. SkyFactory uses a source-specific
 * initial value for paired lights. Saved values are retained; legacy files
 * without an intensity field keep their historical value of one.
 * <pre>{@code
 * // 第一步：创建新天空及其配对环境光；false 可创建仅显示的天空。
 * SkySettings skySettings = new SkySettings();
 * skySettings.setMode(SkySettings.Mode.Procedural);
 * Spatial sky = SkyFactory.createSky(assetManager, skySettings, true);
 * rootNode.attachChild(sky);
 * EnvironmentLight light = sky.getControl(EnvironmentLightControl.class).getLight();
 * // 第二步：选择独立环境源，不改变背景；设置变化后自动重新捕获。
 * SkySettings otherSkySettings = new SkySettings();
 * otherSkySettings.setColor(new ColorRGBA(0.2f, 0.3f, 0.5f, 1f));
 * light.setCustomSource(otherSkySettings);
 * light.setSourceMode(EnvironmentLight.SourceMode.Custom);
 * // 第三步：只调整照明强度；这一步不重新捕获，已有 GI 不会自动重烘焙。
 * light.setIntensity(0.5f);
 * // 第四步：关闭贡献但保留组件和基础 Enabled；随后恢复跟随天空。
 * light.setSourceMode(EnvironmentLight.SourceMode.Off);
 * light.setSourceMode(EnvironmentLight.SourceMode.FollowSky);
 * }</pre>
 * Source changes, attachment and capture requests belong on the render thread
 * before geometric updates. SourceMode.Off retains the component and base
 * Enabled flag. Captured textures remain scene-owned; capture GPU state is
 * transient. Sky changes require rebaking existing GI volumes too. No automatic indoor
 * shadowing, dynamic occlusion, or multi-bounce solution is implied.
 */
public class EnvironmentLight extends Light implements com.jme3.util.clone.JmeCloneable {
    /** Initial intensity for newly created environment lights; saved values are independent. */
    public static final float DEFAULT_INTENSITY = 1f;

    /** Selects illumination independently of the visible background. */
    public enum SourceMode {
        /** Disable contribution, retaining captured data and the base Enabled flag. */
        Off,
        /** Follow paired SkyControl settings; null retains legacy spatial capture. */
        FollowSky,
        /** Use custom settings; incomplete texture sources never fall back to the visible sky. */
        Custom
    }

    private Vector3f[] shCoefficients;
    private com.jme3.texture.TextureCubeMap prefilteredEnvMap;
    private int nbMipMaps;
    private boolean ready;
    // GPU-only runtime overlays never replace the savable, completed capture.
    private transient com.jme3.texture.TextureCubeMap liveMap;
    private transient Vector3f[] liveSh;
    private transient boolean liveComplete;
    private boolean diffuseEnabled = true;
    private String captureRevision = "legacy";
    private SourceMode sourceMode = SourceMode.FollowSky;
    private SkySettings customSource = createDefaultCustomSource();
    private SkySettings followSource;

    /**
     * Migrates a legacy global environment asset into an independent sky.
     * Shares immutable captured textures; copies SH and never copies local bounds.
     * Use on the render thread before attaching the light.
     * <pre>{@code
     * // 第一步：读取旧预览环境中的 LightProbe。
     * LightProbe legacy = (LightProbe) environment.getLocalLightList().get(0);
     * // 第二步：转换全局环境；局部反射探针不要执行此转换。
     * EnvironmentLight sky = EnvironmentLight.fromEnvironment(legacy);
     * preview.addLight(sky);
     * // 第三步：关闭预览时移除；共享纹理由资源所有者释放。
     * preview.removeLight(sky);
     * }</pre>
     * @param source legacy global environment capture
     * @return independent sky at unit intensity, preserving the legacy preview response
     */
    public static EnvironmentLight fromEnvironment(LightProbe source) {
        EnvironmentLight result = new EnvironmentLight();
        copyEnvironment(source, result);
        return result;
    }

    /** Copies the historical unit-intensity preview response for compatibility subclasses. */
    protected static void copyEnvironment(LightProbe source, EnvironmentLight result) {
        java.util.Objects.requireNonNull(source, "source");
        result.setIntensity(1f);
        result.setPrefilteredMap(source.getPrefilteredEnvMap());
        result.setNbMipMaps(source.getNbMipMaps());
        if (source.getShCoeffs() != null) {
            Vector3f[] copy = new Vector3f[source.getShCoeffs().length];
            for (int i = 0; i < copy.length; i++) {
                copy[i] = source.getShCoeffs()[i].clone();
            }
            result.setShCoeffs(copy);
        }
        result.setReady(source.isReady());
    }

    @Override
    public EnvironmentLight clone() {
        return new com.jme3.util.clone.Cloner().clone(this);
    }

    @Override
    public Object jmeClone() {
        return super.clone();
    }

    @Override
    public void cloneFields(com.jme3.util.clone.Cloner cloner, Object original) {
        liveComplete = false;
        liveMap = null;
        liveSh = null;
        shCoefficients = cloner.clone(shCoefficients);
        customSource = cloner.clone(customSource);
        followSource = cloner.clone(followSource);
    }

    @Override
    public Type getType() {
        return Type.Sky;
    }

    /** Returns the selected source mode; see the class example for switching and restoration. */
    public SourceMode getSourceMode() {
        return sourceMode;
    }

    /**
     * Selects the illumination source on the render thread. Off affects
     * {@link #isEnabled()} without overwriting the serialized base Enabled flag
     * or removing the light from its scope. A paired control observes source
     * changes and captures on demand. Background rendering is independent.
     * @param mode source selection, not null
     */
    public void setSourceMode(SourceMode mode) {
        java.util.Objects.requireNonNull(mode, "mode");
        if (sourceMode != mode) {
            sourceMode = mode;
            invalidateCaptureRevision();
        }
    }

    /** Returns custom settings, initially an unassigned Texture source; never null. */
    public SkySettings getCustomSource() {
        return customSource;
    }

    /**
     * Assigns independent illumination settings without switching modes or
     * changing the background. Null resets to an unassigned Texture source,
     * which never captures the visible sky as a fallback. Call on the render thread;
     * see the class usage example.
     * @param source custom settings, or null to restore the unassigned Texture default
     */
    public void setCustomSource(SkySettings source) {
        if (source == null) {
            source = createDefaultCustomSource();
        }
        if (customSource != source) {
            customSource = source;
            if (sourceMode == SourceMode.Custom) {
                invalidateCaptureRevision();
            }
        }
    }

    /** Returns paired sky settings, or null for historical spatial capture. */
    public SkySettings getFollowSource() {
        return followSource;
    }

    /**
     * Assigns paired settings on the render thread. EnvironmentLightControl
     * synchronizes this reference from SkyControl on the same spatial; a
     * standalone light may assign it explicitly before capture. Null preserves
     * the historical spatial source. See the class example for restoration.
     * @param source paired settings, or null for legacy spatial capture
     */
    public void setFollowSource(SkySettings source) {
        if (followSource != source) {
            followSource = source;
            if (sourceMode == SourceMode.FollowSky) {
                invalidateCaptureRevision();
            }
        }
    }

    /**
     * Returns selected settings without performing atmosphere work. Off returns
     * null, as does FollowSky with a legacy spatial source. Callers must inspect
     * the source mode before applying that legacy fallback.
     * @return selected settings, or null
     */
    public SkySettings getEffectiveSource() {
        switch (sourceMode) {
            case Custom:
                return customSource;
            case FollowSky:
                return followSource;
            default:
                return null;
        }
    }

    /** Effective enablement; Off preserves the serialized base Enabled flag. */
    @Override
    public boolean isEnabled() {
        return sourceMode != SourceMode.Off && super.isEnabled();
    }

    /**
     * Renderer hook for temporary moving-sky results. Only publish complete maps
     * on the render thread. Clear both inputs and completion before retiring GPU resources.
     * Applications use EnvironmentLightControl. Its requestRebake() restores
     * the savable capture while the sun is stationary.
     */
    public void setLiveSky(com.jme3.texture.TextureCubeMap map, Vector3f[] coefficients, boolean complete) {
        liveComplete = complete;
        liveMap = map;
        liveSh = coefficients;
    }

    /** True when both live GPU reflections and SH have settled for a stationary sun. */
    public boolean isLiveSkyComplete() {
        return liveComplete;
    }

    /** Captured diffuse irradiance/pi, in native polynomial SH order. */
    public Vector3f[] getShCoeffs() {
        return liveSh != null ? liveSh : shCoefficients;
    }

    /** Install captured SH on the render thread, then mark ready after all maps. */
    public void setShCoeffs(Vector3f[] coefficients) {
        shCoefficients = coefficients;
        invalidateCaptureRevision();
    }

    /** Returns captured prefiltered specular radiance. */
    public com.jme3.texture.TextureCubeMap getPrefilteredEnvMap() {
        return liveMap != null ? liveMap : prefilteredEnvMap;
    }

    /** Install captured specular radiance; see EnvironmentLightControl for full capture usage. */
    public void setPrefilteredMap(com.jme3.texture.TextureCubeMap map) {
        prefilteredEnvMap = map;
        invalidateCaptureRevision();
    }

    /** Returns the number of captured specular mip levels. */
    public int getNbMipMaps() {
        return liveMap != null ? liveMap.getImage().getMipMapSizes().length : nbMipMaps;
    }

    /** Installs the captured mip count before publishing ready on the render thread. */
    public void setNbMipMaps(int count) {
        nbMipMaps = count;
    }

    /** Returns completed capture readiness; the control clears it for incomplete sources. */
    public boolean isReady() {
        return ready || (liveMap != null && liveSh != null);
    }

    /** Publishes capture readiness on the render thread after all captured maps are installed. */
    public void setReady(boolean value) {
        ready = value;
    }

    /** Returns whether diffuse environment illumination is enabled independently of reflections. */
    public boolean isDiffuseEnabled() {
        return diffuseEnabled;
    }

    /** Disables diffuse sky lighting and leaves reflections active. Call on the render thread. */
    public void setDiffuseEnabled(boolean value) {
        diffuseEnabled = value;
    }

    /** Stable across save/load; changes when capture is requested or replaced. */
    public String getCaptureRevision() {
        return captureRevision;
    }

    /** Notify after in-place environment edits; normally called by EnvironmentLightControl. */
    public void invalidateCaptureRevision() {
        liveComplete = false;
        captureRevision = java.util.UUID.randomUUID().toString();
    }


    /**
     * Scales sky diffuse and fallback specular lighting, independently of the
     * visible background and local reflection probes. No environment recapture
     * is needed. Existing baked GI is not recomputed. New lights use 0.05;
     * saved intensities and historical missing-field defaults are retained.
     * Call on the render thread.
     * <pre>{@code
     * // 第一步：获取 SkyFactory 创建的天空上的天光。
     * EnvironmentLight light = sky.getControl(EnvironmentLightControl.class).getLight();
     * // 第二步：调节天光；0 关闭贡献，允许设置大于 1 的强度系数。
     * light.setIntensity(2f);
     * // 第三步：恢复新建默认 0.05；保存 J3O 会保留强度，旧文件缺省仍为 1。
     * light.setIntensity(EnvironmentLight.DEFAULT_INTENSITY);
     * }</pre>
     * @param intensity finite, nonnegative multiplier
     * @throws IllegalArgumentException for negative or non-finite values
     */
    @Override
    public void setIntensity(float intensity) {
        super.setIntensity(intensity);
    }

    @Override
    public void write(com.jme3.export.JmeExporter exporter) throws java.io.IOException {
        super.write(exporter);
        com.jme3.export.OutputCapsule out = exporter.getCapsule(this);
        out.write(shCoefficients, "shCoeffs", null);
        out.write(prefilteredEnvMap, "prefilteredEnvMap", null);
        out.write(nbMipMaps, "nbMipMaps", 0);
        out.write(ready, "ready", false);
        out.write(diffuseEnabled, "diffuseEnabled", true);
        out.write(captureRevision, "captureRevision", "legacy");
        out.write(sourceMode, "sourceMode", SourceMode.FollowSky);
        out.write(customSource, "customSource", null);
        out.write(followSource, "followSource", null);
    }

    @Override
    public void read(com.jme3.export.JmeImporter importer) throws java.io.IOException {
        super.read(importer);
        com.jme3.export.InputCapsule in = importer.getCapsule(this);
        com.jme3.export.Savable[] values = in.readSavableArray("shCoeffs", null);
        if (values != null) {
            shCoefficients = new Vector3f[values.length];
            for (int i = 0; i < values.length; i++) {
                shCoefficients[i] = (Vector3f) values[i];
            }
        }
        prefilteredEnvMap = (com.jme3.texture.TextureCubeMap) in.readSavable("prefilteredEnvMap", null);
        SpecularMipLayout.repairLegacy(prefilteredEnvMap);
        nbMipMaps = in.readInt("nbMipMaps", 0);
        ready = in.readBoolean("ready", false) && values != null && values.length == 9;
        diffuseEnabled = in.readBoolean("diffuseEnabled", true);
        captureRevision = in.readString("captureRevision", "legacy");
        sourceMode = in.readEnum("sourceMode", SourceMode.class, SourceMode.FollowSky);
        customSource = (SkySettings) in.readSavable("customSource", null);
        if (customSource == null) {
            customSource = createDefaultCustomSource();
        }
        followSource = (SkySettings) in.readSavable("followSource", null);
    }

    private static SkySettings createDefaultCustomSource() {
        SkySettings source = new SkySettings();
        source.setMode(SkySettings.Mode.Texture);
        return source;
    }

    /** Creates an environment light with intensity {@link #DEFAULT_INTENSITY}. */
    public EnvironmentLight() {
        setIntensity(DEFAULT_INTENSITY);
        setName("EnvironmentLight");
    }

    @Override
    public boolean intersectsBox(BoundingBox box, TempVars vars) {
        return true;
    }

    @Override
    public boolean intersectsSphere(BoundingSphere sphere, TempVars vars) {
        return true;
    }

    @Override
    public boolean intersectsFrustum(Camera camera, TempVars vars) {
        return true;
    }

    @Override
    protected void computeLastDistance(Spatial owner) {
        lastDistance = Float.MAX_VALUE;
    }
}
