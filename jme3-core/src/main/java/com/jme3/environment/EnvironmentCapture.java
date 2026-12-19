package com.jme3.environment;

import com.jme3.asset.AssetManager;
import com.jme3.environment.sky.SkyControl;
import com.jme3.environment.sky.SkySettings;
import com.jme3.light.EnvironmentLight;
import com.jme3.light.Light;
import com.jme3.light.SkyLight;
import com.jme3.material.Material;
import com.jme3.material.MatParamTexture;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Quaternion;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.SkyFactory;
import java.util.ArrayList;
import java.util.List;

/**
 * Internal background ownership shared by private GI and reflection captures.
 * New environment sources replace only a capture viewport's Sky bucket. Legacy
 * SkyLight spatial captures and isolated source-only sky geometries retain their scene
 * background. Source radiance remains linear HDR; diffuse capture applies the
 * environment multiplier once when consuming sky pixels, not to surface pixels.
 * A linked directional light supplies the solar disk separately. Its atmospheric
 * scattering remains in the capture. Manual skies retain the authored disk.
 * No scene geometry, cull hint, material or source settings are temporarily edited.
 *
 * <pre>{@code
 * // 第一步：创建私有捕获背景；false 表示局部反射捕获。
 * try (EnvironmentCapture background = EnvironmentCapture.create(scene, assetManager, false)) {
 *     // 第二步：仅覆盖私有视口，主场景背景保持独立。
 *     background.apply(capture);
 *     try {
 *         renderManager.renderViewPort(capture, 0f);
 *         background.requireReady(renderManager, capture);
 *         // 在此读取线性 HDR；GI 天空像素另乘 getDiffuseScale() 一次。
 *     } finally {
 *         // 第三步：释放该私有视口的大气资源；close 释放借用图像的捕获副本。
 *         renderManager.releaseCaptureResources(capture);
 *         capture.clearEnvironmentBackground();
 *     }
 * }
 * }</pre>
 * All methods belong on the render thread. A cold physical atmosphere fails
 * capture rather than publishing an analytic fallback; prepare it before baking.
 */
public final class EnvironmentCapture implements AutoCloseable {
    private Spatial background;
    private boolean override;
    private boolean physical;
    private float diffuseScale = 1f;
    private final List<Image> ownedImages = new ArrayList<>();

    private EnvironmentCapture() {
    }

    /**
     * Resolves the environment once for a capture operation. An explicit asset
     * manager wins; otherwise paired sky/environment controls supply it. A
     * manually configured source without those controls must provide assets.
     * See the class example for application, readiness and resource restoration.
     * @param scene captured scene or isolated source sky
     * @param assets capture asset manager, or null to resolve paired controls
     * @param diffuse true for GI, which must start with a completed configured environment capture
     * @return privately owned background selection
     */
    public static EnvironmentCapture create(Spatial scene, AssetManager assets, boolean diffuse) {
        java.util.Objects.requireNonNull(scene, "scene");
        EnvironmentCapture capture = new EnvironmentCapture();
        try {
            capture.resolve(scene, assets, diffuse);
            return capture;
        } catch (RuntimeException failure) {
            capture.close();
            throw failure;
        }
    }

    private void resolve(Spatial scene, AssetManager assets, boolean diffuse) {
        Spatial root = scene;
        while (root.getParent() != null) {
            root = root.getParent();
        }
        EnvironmentLight[] first = {null};
        EnvironmentLight[] enabled = {null};
        EnvironmentLight[] selected = {null};
        AssetManager[] discoveredAssets = {null};
        List<EnvironmentLightControl> controls = new ArrayList<>();
        root.depthFirstTraversal(spatial -> {
            for (Light light : spatial.getLocalLightList()) {
                if (light instanceof EnvironmentLight) {
                    EnvironmentLight environment = (EnvironmentLight) light;
                    if (first[0] == null) {
                        first[0] = environment;
                    }
                    if (environment.isEnabled()) {
                        if (enabled[0] == null) {
                            enabled[0] = environment;
                        }
                        if (selected[0] == null && environment.isReady()) {
                            selected[0] = environment;
                        }
                    }
                }
            }
            for (int index = 0; index < spatial.getNumControls(); index++) {
                var control = spatial.getControl(index);
                if (control instanceof EnvironmentLightControl) {
                    EnvironmentLightControl environment = (EnvironmentLightControl) control;
                    controls.add(environment);
                    if (discoveredAssets[0] == null) {
                        discoveredAssets[0] = environment.getAssetManager();
                    }
                } else if (control instanceof SkyControl && discoveredAssets[0] == null) {
                    discoveredAssets[0] = ((SkyControl) control).getAssetManager();
                }
            }
        });
        EnvironmentLight light = selected[0] != null ? selected[0]
                : enabled[0] != null ? enabled[0] : first[0];
        if (light == null) {
            boolean[] hasNewSky = {false};
            scene.depthFirstTraversal(spatial -> {
                SkyControl sky = spatial.getControl(SkyControl.class);
                hasNewSky[0] |= sky != null;
                physical |= sky != null
                        && sky.getSettings().getMode() == SkySettings.Mode.PhysicalAtmosphere;
            });
            boolean isolatedSource = scene instanceof Geometry && scene.getParent() == null
                    && scene.getControl(SkyControl.class) != null;
            if (hasNewSky[0] && (diffuse || !isolatedSource)) {
                // A new display-only world sky must not become implicit lighting.
                // The inner IBL source baker passes its isolated sky Geometry.
                override = true;
                physical = false;
                diffuseScale = 0f;
            }
            return;
        }
        diffuseScale = light.isEnabled() && light.isReady() && light.isDiffuseEnabled()
                ? light.getIntensity() : 0f;
        SkySettings source = light.getEffectiveSource();
        boolean legacy = light instanceof SkyLight && source == null
                && light.getSourceMode() == EnvironmentLight.SourceMode.FollowSky;
        if (legacy) {
            return;
        }
        override = true;
        if (!light.isEnabled() || light.getIntensity() == 0f
                || source == null || !EnvironmentLightControl.isSourceComplete(source)) {
            diffuseScale = 0f;
            return;
        }
        Quaternion rotation = null;
        Spatial sunScope = scene;
        for (EnvironmentLightControl control : controls) {
            if (control.getLight() == light) {
                if (assets == null) {
                    assets = control.getAssetManager();
                }
                if (light.getSourceMode() == EnvironmentLight.SourceMode.FollowSky
                        && control.getSpatial() != null) {
                    rotation = control.getSpatial().getWorldRotation();
                }
                if (control.getSpatial() != null) {
                    sunScope = control.getSpatial();
                }
                break;
            }
        }
        physical = source.getMode() == SkySettings.Mode.PhysicalAtmosphere;
        if (physical || source.getMode() == SkySettings.Mode.Procedural) {
            source.resolveSunFor(sunScope);
        }
        if (diffuse && !light.isReady()) {
            String kind = physical ? "Physical environment" : "Environment source";
            throw new IllegalStateException(kind + " is not ready for GI capture; "
                    + "wait for EnvironmentLightControl source capture"
                    + (physical ? " and atmosphere LUTs" : "") + " before baking");
        }
        if (assets == null) {
            assets = discoveredAssets[0];
        }
        if (assets == null) {
            throw new IllegalStateException("Independent environment capture requires an AssetManager; "
                    + "use paired sky controls or set GiSceneBaker.Settings.assetManager");
        }
        SkySettings captureSource = source;
        if (!diffuse) {
            captureSource = source.clone();
            captureSource.setIntensity(source.getIntensity() * light.getIntensity());
        }
        background = SkyFactory.createSky(assets, captureSource, false);
        if (rotation != null) {
            background.setLocalRotation(rotation);
        }
        background.updateLogicalState(0f);
        background.updateGeometricState();
        prepareImages(source);
    }

    static boolean hasLinkedSun(SkySettings source) {
        return source != null && (source.getMode() == SkySettings.Mode.Procedural
                || source.getMode() == SkySettings.Mode.PhysicalAtmosphere)
                && source.getResolvedSunLight() != null;
    }

    private void prepareImages(SkySettings source) {
        background.depthFirstTraversal(spatial -> {
            if (!(spatial instanceof Geometry)) {
                return;
            }
            Material material = ((Geometry) spatial).getMaterial();
            if (hasLinkedSun(source)) {
                material.setBoolean("ExcludeSunDisk", true);
            }
            MatParamTexture parameter = material.getTextureParam("Texture");
            if (parameter == null) {
                parameter = material.getTextureParam("CubeTexture");
            }
            if (parameter == null) {
                return;
            }
            Texture texture = parameter.getTextureValue();
            Image image = texture.getImage();
            if (source.getMode() == SkySettings.Mode.Texture
                    && source.getTextureMode() == SkySettings.TextureMode.SixFaces) {
                ownedImages.add(image);
            }
            if (image.getColorSpace() == ColorSpace.sRGB
                    && material.getMaterialDef().getMaterialParam("CaptureDecodeSrgb") != null) {
                Texture copy = texture.clone();
                Image linear = image.clone();
                linear.setColorSpace(ColorSpace.Linear);
                copy.setImage(linear);
                material.setTexture(parameter.getName(), copy);
                material.setBoolean("CaptureDecodeSrgb", true);
                ownedImages.add(linear);
            }
        });
    }

    /** Applies this selection only to a private viewport; see the class usage example. */
    public void apply(ViewPort view) {
        view.setEnvironmentCapture(true);
        if (override) {
            view.setEnvironmentBackground(background);
            view.setBackgroundColor(ColorRGBA.Black);
        } else {
            view.clearEnvironmentBackground();
        }
    }

    /** Returns the existing diffuse-only environment multiplier for sky pixels, applied once. */
    public float getDiffuseScale() {
        return diffuseScale;
    }

    /**
     * Rejects a physical fallback before readback or publication. Ordinary skies
     * have no readiness check or LUT dependency. See the class example.
     * @param manager rendering owner
     * @param view just-rendered private capture
     */
    public void requireReady(RenderManager manager, ViewPort view) {
        if (physical && !manager.isSkyReady(view)) {
            throw new IllegalStateException("Physical atmosphere LUTs are not ready for environment capture; "
                    + "prepare the physical sky and retry instead of baking the analytic fallback");
        }
    }

    /** Releases capture-owned image copies; borrowed source images retain their owner. */
    @Override
    public void close() {
        for (Image image : ownedImages) {
            image.dispose();
        }
        ownedImages.clear();
        background = null;
    }
}
