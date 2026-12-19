package com.jme3.environment;

import com.jme3.asset.AssetManager;
import com.jme3.environment.baker.IBLGLEnvBakerLight;
import com.jme3.environment.sky.SkyControl;
import com.jme3.environment.sky.SkySettings;
import com.jme3.export.*;
import com.jme3.light.EnvironmentLight;
import com.jme3.math.Vector3f;
import com.jme3.renderer.*;
import com.jme3.scene.*;
import com.jme3.scene.control.AbstractControl;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.clone.Cloner;
import java.io.IOException;

/**
 * On-demand HDR environment capture independent of visible background rendering.
 * New SkyFactory settings overloads optionally install this control beside
 * SkyControl. The parent node is the light scope, so attach the owning spatial
 * to the scene root for global coverage. Capture has no local light falloff.
 * Defaults: 128-pixel faces, quality SH, one capture on first render, savable HDR
 * results. Settings revisions and source selection trigger recapture. Legacy
 * spatial texture replacement, rotation and NormalScale remain supported.
 * Incomplete or incompatible texture layouts remain pending and contribute no
 * lighting until corrected. With a linked directional sun the private lighting
 * cube retains sky scattering and excludes the directly lit solar disk. The
 * visible sky and manual suns keep their disk. Old linked captures refresh
 * once on load. Use requestRebake() to refresh a live capture explicitly.
 * In-place image edits require requestRebake(); existing GI volumes
 * need separate rebaking. LDR sRGB skies are decoded to linear radiance; their
 * missing HDR intensity range cannot be recovered. Disable the control for a background-only sky; re-enable to restore.
 * Attach/detach, enable changes and rebake requests belong on the render thread,
 * before geometric updates. GPU capture occurs in controlRender and restores the
 * previous framebuffer/camera. It requires floating-point render targets.
 * <pre>{@code
 * // 第一步：创建天空及环境光；false 可创建只显示的背景。
 * SkySettings skySettings = new SkySettings();
 * skySettings.setMode(SkySettings.Mode.Procedural);
 * Spatial sky = SkyFactory.createSky(assetManager, skySettings, true);
 * EnvironmentLightControl lighting = sky.getControl(EnvironmentLightControl.class);
 * // 第二步：挂在场景根节点下，全局天光只捕捉这个天空，不捕捉室内物体。
 * rootNode.attachChild(sky);
 * // 第三步：使用独立环境源；普通帧不会重复捕获，强度变化也不触发捕获。
 * SkySettings otherSkySettings = new SkySettings();
 * otherSkySettings.setColor(new ColorRGBA(0.2f, 0.3f, 0.5f, 1f));
 * lighting.getLight().setCustomSource(otherSkySettings);
 * lighting.getLight().setSourceMode(EnvironmentLight.SourceMode.Custom);
 * // 原地修改图像数据后显式请求；常规 SkySettings 修改会自动识别。
 * lighting.requestRebake();
 * // 第四步：关闭照明但保留组件和基础 Enabled，随后恢复跟随背景设置。
 * lighting.getLight().setSourceMode(EnvironmentLight.SourceMode.Off);
 * lighting.getLight().setSourceMode(EnvironmentLight.SourceMode.FollowSky);
 * // 第五步：在渲染线程旋转场景中已关联的平行光，自动分帧更新环境光。
 * com.jme3.light.DirectionalLight sun = skySettings.getResolvedSunLight();
 * if (sun != null) {
 *     sun.setDirection(new Vector3f(1, -1, 1).normalizeLocal());
 * }
 * }</pre>
 * Linked procedural and physical suns use compute SH and time-sliced GGX by
 * default. A completed reflection snapshot stays visible until the next one
 * finishes. Motion can therefore lag by several frames. After motion stops,
 * filtering converges and no further live passes run. GPU snapshots are
 * transient. Reloading a dirty scene or calling requestRebake() while stationary
 * rebuilds the savable capture. Set -Djme.sky.liveIbl=false before startup for
 * synchronous baking, also used without compute, SSBO or async readback.
 */
public class EnvironmentLightControl extends AbstractControl {
    private AssetManager assets;
    private EnvironmentLight light;
    private transient Node registered;
    private boolean dirty = true;
    private transient boolean capturing;
    private static final boolean LIVE_IBL = Boolean.parseBoolean(System.getProperty("jme.sky.liveIbl", "true"));
    private transient com.jme3.math.Quaternion previousSkyRotation;
    private transient SkySettings.Mode previousSkyMode;
    private transient boolean liveSun;
    private transient Vector3f previousSun;
    private int resolution = 128;
    private transient Object previousTexture;
    private transient com.jme3.math.Quaternion previousRotation;
    private transient Vector3f previousNormalScale;
    private transient boolean sourceObserved;
    private transient SkySettings previousSource;
    private transient long previousSourceRevision;
    private transient EnvironmentLight.SourceMode previousSourceMode;
    private transient SkySettings preparedSource;
    private transient long preparedSourceRevision;
    private transient boolean preparedSourceReady;

    /** Creates a serializable control; captures begin after an asset manager is restored on load. */
    public EnvironmentLightControl() {
        this(null, new EnvironmentLight());
    }

    /**
     * Creates an on-demand control using the default 128-pixel capture. See the
     * class example for attachment, source selection, switching and restoration.
     * @param assets asset manager for capture materials, not null
     */
    public EnvironmentLightControl(AssetManager assets) {
        this(java.util.Objects.requireNonNull(assets), new EnvironmentLight());
    }

    /** Supplies a compatibility light without changing capture or serialization ownership. */
    protected EnvironmentLightControl(AssetManager assets, EnvironmentLight light) {
        this.assets = assets;
        this.light = java.util.Objects.requireNonNull(light);
    }

    /** Returns the independently configurable environment light; see the class usage example. */
    public EnvironmentLight getLight() {
        return light;
    }

    /** Returns the capture asset manager, or null before a serializable control is loaded. */
    public AssetManager getAssetManager() {
        return assets;
    }

    /**
     * Requests one capture on the next eligible render, after in-place source
     * edits. Call on the render thread; stable frames do not repeat the capture.
     * Existing static GI is only marked stale and requires a separate rebake.
     */
    public void requestRebake() {
        liveSun = false;
        dirty = true;
        light.invalidateCaptureRevision();
    }

    /**
     * Returns whether a source capture is pending. Physical sources retain this
     * state while their renderer-owned LUTs are preparing; stable captured
     * environments do not allocate or recapture. Query on the render thread.
     * @return true until a requested capture has completed
     */
    public boolean isCapturePending() {
        return dirty && !(liveSun && light.isLiveSkyComplete());
    }

    /**
     * Renderer integration hook publishing readiness for the exact physical
     * settings revision. Notify on the render thread after the real physical
     * capture LUTs are ready, and notify false when those resources are lost.
     * A pending physical capture never publishes an analytic fallback. Other
     * source modes and historical spatial captures do not require this hook.
     * Already saved, ready captures remain usable until a recapture is requested.
     * <pre>{@code
     * // 第一步：渲染器读取正在等待捕获的实际环境源；Custom 可以与背景不同。
     * SkySettings source = control.getLight().getEffectiveSource();
     * // 第二步：对应物理源的 LUT 完整就绪后，发布该版本可捕获。
     * control.setCaptureSourceReady(source, true);
     * // 第三步：释放或失效该源的 GPU 数据时清除就绪信号，防止保存回退结果。
     * control.setCaptureSourceReady(source, false);
     * }</pre>
     * @param source physical settings whose renderer-owned resources changed
     * @param ready true only when captures can use the requested physical model
     */
    public void setCaptureSourceReady(SkySettings source, boolean ready) {
        java.util.Objects.requireNonNull(source, "source");
        if (source != light.getEffectiveSource() && (ready || source != preparedSource)) {
            return;
        }
        preparedSource = source;
        preparedSourceRevision = source.getRevision();
        preparedSourceReady = ready;
        if (!ready && dirty) {
            light.setReady(false);
        }
    }

    /** Returns the per-face capture resolution. */
    public int getResolution() {
        return resolution;
    }

    /** Power-of-two capture size, 16..1024; changing schedules a new capture. */
    public void setResolution(int value) {
        if (value < 16 || value > 1024 || (value & (value - 1)) != 0) {
            throw new IllegalArgumentException("Power-of-two size 16..1024 required");
        }
        if (resolution != value) {
            resolution = value;
            requestRebake();
        }
    }

    @Override
    public void setSpatial(Spatial spatial) {
        synchronizeParent();
        if (registered != null) {
            registered.removeLight(light);
            registered = null;
        }
        super.setSpatial(spatial);
        synchronizeParent();
    }

    /** Internal parent-change hook; prevents orphan lighting after sky removal. */
    public void synchronizeParent() {
        Node parent = spatial != null && enabled ? spatial.getParent() : null;
        if (registered != parent) {
            if (registered != null) {
                registered.removeLight(light);
            }
            registered = parent;
            boolean present = false;
            if (parent != null) {
                for (com.jme3.light.Light existing : parent.getLocalLightList()) {
                    present |= existing == light;
                }
            }
            if (parent != null && !present) {
                parent.addLight(light);
            }
        }
    }

    @Override
    public void setEnabled(boolean enabled) {
        synchronizeParent();
        super.setEnabled(enabled);
        light.setEnabled(enabled);
        synchronizeParent();
    }

    @Override
    protected void controlUpdate(float tpf) {
        synchronizeParent();
        synchronizeSource();
        if (light.getSourceMode() != EnvironmentLight.SourceMode.FollowSky) {
            return;
        }
        if (spatial instanceof Geometry) {
            com.jme3.material.Material material = ((Geometry) spatial).getMaterial();
            if (material == null) {
                return;
            }
            com.jme3.material.MatParam texture = material.getParam("Texture");
            com.jme3.material.MatParam normalScale = material.getParam("NormalScale");
            Object currentTexture = texture == null ? null : texture.getValue();
            Vector3f scale = normalScale == null ? Vector3f.UNIT_XYZ : (Vector3f) normalScale.getValue();
            com.jme3.math.Quaternion rotation = spatial.getWorldRotation();
            boolean legacy = light.getEffectiveSource() == null;
            if (previousRotation != null && (!rotation.equals(previousRotation)
                    || legacy && (currentTexture != previousTexture || !scale.equals(previousNormalScale)))) {
                requestRebake();
            }
            previousTexture = currentTexture;
            if (previousRotation == null) {
                previousRotation = rotation.clone();
                previousNormalScale = scale.clone();
            } else {
                previousRotation.set(rotation);
                previousNormalScale.set(scale);
            }
        }
    }

    private void synchronizeSource() {
        SkyControl sky = spatial == null ? null : spatial.getControl(SkyControl.class);
        if (sky != null) {
            light.setFollowSource(sky.getSettings());
        }
        SkySettings source = light.getEffectiveSource();
        if (source != null && spatial != null && spatial.getParent() != null
                && (source.getMode() == SkySettings.Mode.Procedural
                || source.getMode() == SkySettings.Mode.PhysicalAtmosphere)) {
            source.resolveSunFor(spatial);
        }
        long revision = source == null ? 0 : source.getRevision();
        boolean moved = false;
        if (EnvironmentCapture.hasLinkedSun(source)) {
            Vector3f direction = source.getResolvedSunLight().getDirection();
            if (source == previousSource && previousSun != null
                    && (!direction.equals(previousSun) || !source.getRotation().equals(previousSkyRotation))) {
                moved = true;
            }
            if (previousSun == null) {
                previousSkyRotation = source.getRotation().clone();
                previousSun = direction.clone();
            } else {
                previousSkyRotation.set(source.getRotation());
                previousSun.set(direction);
            }
        } else {
            previousSun = null;
            liveSun = false;
        }
        EnvironmentLight.SourceMode mode = light.getSourceMode();
        if (sourceObserved && (source != previousSource || revision != previousSourceRevision
                || mode != previousSourceMode)) {
            requestRebake();
            liveSun = LIVE_IBL && moved && mode == previousSourceMode && source.getMode() == previousSkyMode;
        }
        sourceObserved = true;
        previousSkyMode = source == null ? null : source.getMode();
        previousSource = source;
        previousSourceRevision = revision;
        previousSourceMode = mode;
        if (source != null && !isSourceComplete(source)) {
            light.setReady(false);
        }
    }

    static boolean isSourceComplete(SkySettings source) {
        if (source.getMode() != SkySettings.Mode.Texture) {
            return true;
        }
        if (source.getTextureMode() == SkySettings.TextureMode.SixFaces) {
            com.jme3.texture.Texture[] faces = {source.getPositiveX(), source.getNegativeX(),
                source.getPositiveY(), source.getNegativeY(), source.getPositiveZ(), source.getNegativeZ()};
            Image first = null;
            for (com.jme3.texture.Texture face : faces) {
                if (!(face instanceof com.jme3.texture.Texture2D) || !hasImage(face)) {
                    return false;
                }
                Image image = face.getImage();
                if (image.getWidth() != image.getHeight() || image.getData().isEmpty()
                        || image.getData(0) == null) {
                    return false;
                }
                if (first != null && (first.getWidth() != image.getWidth()
                        || first.getFormat() != image.getFormat()
                        || first.getColorSpace() != image.getColorSpace()
                        || !java.util.Arrays.equals(first.getMipMapSizes(), image.getMipMapSizes())
                        || first.getData(0).capacity() != image.getData(0).capacity())) {
                    return false;
                }
                first = image;
            }
            return true;
        }
        com.jme3.texture.Texture texture = source.getTexture();
        if (!hasImage(texture)) {
            return false;
        }
        return source.getTextureMode() == SkySettings.TextureMode.Hdri
                ? texture instanceof com.jme3.texture.Texture2D
                : texture instanceof com.jme3.texture.TextureCubeMap
                        && texture.getImage().getWidth() == texture.getImage().getHeight();
    }

    private static boolean hasImage(com.jme3.texture.Texture texture) {
        return texture != null && texture.getImage() != null
                && texture.getImage().getWidth() > 0 && texture.getImage().getHeight() > 0;
    }

    @Override
    protected void controlRender(RenderManager manager, ViewPort view) {
        synchronizeSource();
        if (!dirty || capturing || assets == null || !light.isEnabled()) {
            return;
        }
        SkySettings source = light.getEffectiveSource();
        if (source != null && !isSourceComplete(source)) {
            return;
        }
        if (liveSun && EnvironmentCapture.hasLinkedSun(source)) {
            if (view.isEnvironmentCapture()) {
                return;
            }
            if (manager.queueLiveSky(view, assets, light, resolution,
                    light.getSourceMode() == EnvironmentLight.SourceMode.FollowSky
                            ? spatial.getWorldRotation() : com.jme3.math.Quaternion.IDENTITY)) {
                return;
            }
        }
        if (source != null && source.getMode() == SkySettings.Mode.PhysicalAtmosphere) {
            setCaptureSourceReady(source, manager.prepareEnvironmentSource(view, assets, source));
            if (preparedSource != source || !preparedSourceReady
                    || preparedSourceRevision != source.getRevision()) {
                light.setReady(false);
                return;
            }
        }
        capturing = true;
        Camera oldCamera = manager.getCurrentCamera();
        int oldPlaneState = oldCamera == null ? 0 : oldCamera.getPlaneState();
        FrameBuffer oldBuffer = manager.getRenderer().getCurrentFrameBuffer();
        IBLGLEnvBakerLight baker = null;
        java.util.List<Image> captureImages = new java.util.ArrayList<>();
        try {
            baker = new IBLGLEnvBakerLight(manager, assets,
                    Image.Format.RGBA16F, Image.Format.Depth, resolution, resolution);
            boolean legacy = source == null;
            Spatial sky = legacy ? spatial.clone(true)
                    : com.jme3.util.SkyFactory.createSky(assets, source, false);
            if (light.getSourceMode() == EnvironmentLight.SourceMode.FollowSky) {
                sky.setLocalRotation(spatial.getWorldRotation());
            }
            if (!legacy) {
                sky.updateLogicalState(0);
            }
            sky.depthFirstTraversal(child -> {
                if (child instanceof Geometry) {
                    com.jme3.material.Material material = ((Geometry) child).getMaterial();
                    if (EnvironmentCapture.hasLinkedSun(source)) {
                        material.setBoolean("ExcludeSunDisk", true);
                    }
                    com.jme3.material.MatParamTexture sourceTexture = material.getTextureParam("Texture");
                    if (sourceTexture == null) {
                        sourceTexture = material.getTextureParam("CubeTexture");
                    }
                    if (!legacy && source.getMode() == SkySettings.Mode.Texture
                            && source.getTextureMode() == SkySettings.TextureMode.SixFaces
                            && sourceTexture != null) {
                        // This image wraps borrowed face buffers but owns its
                        // derived cubemap GPU object, unlike the source images.
                        captureImages.add(sourceTexture.getTextureValue().getImage());
                    }
                    if (sourceTexture != null && sourceTexture.getTextureValue().getImage().getColorSpace()
                            == com.jme3.texture.image.ColorSpace.sRGB
                            && material.getMaterialDef().getMaterialParam("CaptureDecodeSrgb") != null) {
                        com.jme3.texture.Texture texture = sourceTexture.getTextureValue().clone();
                        Image image = texture.getImage().clone();
                        image.setColorSpace(com.jme3.texture.image.ColorSpace.Linear);
                        texture.setImage(image);
                        material.setTexture(sourceTexture.getName(), texture);
                        material.setBoolean("CaptureDecodeSrgb", true);
                        captureImages.add(image);
                    }
                }
                if (legacy) {
                    for (int i = child.getNumControls() - 1; i >= 0; i--) {
                        child.removeControl(child.getControl(i));
                    }
                }
            });
            sky.setLocalTranslation(Vector3f.ZERO);
            sky.updateGeometricState();
            baker.setTexturePulling(true);
            baker.setSphericalHarmonicsMode(IBLGLEnvBakerLight.SphericalHarmonicsMode.QUALITY);
            baker.bakeEnvironment(sky, Vector3f.ZERO, 0.1f, 1000f, null);
            baker.bakeSpecularIBL();
            baker.bakeSphericalHarmonicsCoefficients();
            light.setPrefilteredMap(baker.getSpecularIBL());
            int[] mips = baker.getSpecularIBL().getImage().getMipMapSizes();
            light.setNbMipMaps(mips == null ? 1 : mips.length);
            light.setShCoeffs(baker.getSphericalHarmonicsCoefficients());
            light.setReady(true);
            dirty = false;
        } finally {
            capturing = false;
            try {
                if (baker != null) {
                    baker.clean();
                    // The light retains the filtered result, not the raw
                    // intermediate environment cubemap used by this capture.
                    baker.getEnvMap().getImage().dispose();
                }
                for (Image image : captureImages) {
                    image.dispose();
                }
            } finally {
                try {
                    manager.getRenderer().setFrameBuffer(oldBuffer);
                } finally {
                    if (oldCamera != null) {
                        oldCamera.setPlaneState(oldPlaneState);
                        manager.setCamera(oldCamera, false);
                    }
                }
            }
        }
    }

    @Override
    public void cloneFields(Cloner cloner, Object original) {
        super.cloneFields(cloner, original);
        light = cloner.clone(light);
        registered = null;
        previousSun = null;
        liveSun = false;
        capturing = false;
        recordSource();
        previousRotation = null;
        previousTexture = null;
        previousNormalScale = null;
        preparedSource = null;
        preparedSourceReady = false;
    }

    private void recordSource() {
        previousSource = light.getEffectiveSource();
        previousSourceRevision = previousSource == null ? 0 : previousSource.getRevision();
        previousSourceMode = light.getSourceMode();
        sourceObserved = true;
    }

    /** Historical subclass overrides this to retain its existing J3O field name. */
    protected String getLightStorageName() {
        return "environmentLight";
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        super.write(exporter);
        OutputCapsule out = exporter.getCapsule(this);
        out.write(light, getLightStorageName(), null);
        out.write(resolution, "resolution", 128);
        out.write(dirty, "dirty", true);
        out.write(EnvironmentCapture.hasLinkedSun(light.getEffectiveSource()), "excludeSunDisk", false);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        super.read(importer);
        assets = importer.getAssetManager();
        InputCapsule in = importer.getCapsule(this);
        light = (EnvironmentLight) in.readSavable(getLightStorageName(), light);
        resolution = in.readInt("resolution", 128);
        dirty = in.readBoolean("dirty", true) || !light.isReady();
        if (in.readBoolean("excludeSunDisk", false) != EnvironmentCapture.hasLinkedSun(light.getEffectiveSource())) {
            requestRebake();
        }
        recordSource();
    }
}
