/* Copyright (c) 2026 jMonkeyEngine. All rights reserved. */
package com.jme3.environment.sky;

import com.jme3.asset.AssetManager;
import com.jme3.export.*;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.scene.control.AbstractControl;
import com.jme3.texture.*;
import com.jme3.util.clone.Cloner;
import com.jme3.shader.VarType;
import com.jme3.light.DirectionalLight;
import com.jme3.math.ColorRGBA;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * Applies a scene-owned sky appearance to one sky Geometry without adding lights.
 * The main viewport FrameGraph owns physical LUT updates; controlRender only binds
 * material parameters. Without a prepared physical renderer the analytic model is
 * used. Configure from the update thread. Disabling this control does not hide the
 * geometry: detach it or change its cull hint when hiding a sky.
 * Incomplete or mismatched texture edits display Color until valid sources are
 * supplied; {@link #getFallbackReason()} explains that temporary authoring state.
 * <pre>{@code
 * // 第一步：通过 SkyFactory 创建天空并挂入场景。
 * SkySettings settings = new SkySettings();
 * settings.setMode(SkySettings.Mode.Procedural);
 * Spatial sky = com.jme3.util.SkyFactory.createSky(assetManager, settings, false);
 * rootNode.attachChild(sky);
 * // 第二步：在更新线程改太阳；不自动创建或改变场景灯光。
 * settings.getAtmosphere().setSunDirection(new Vector3f(1, 0.2f, 0));
 * // 第三步：切回纯色；主图自动释放物理天空资源。
 * settings.setMode(SkySettings.Mode.SolidColor);
 * }</pre>
 */
public class SkyControl extends AbstractControl {
    private SkySettings settings = new SkySettings();
    private transient AssetManager assets;
    private transient Material material;
    private transient long appliedRevision = Long.MIN_VALUE;
    private transient TextureCubeMap assembledCube;
    private transient long assembledRevision = Long.MIN_VALUE;
    private transient AtmosphereSettings effectiveAtmosphere;
    private transient long effectiveRevision = Long.MIN_VALUE;
    private transient String fallbackReason;

    public SkyControl() {
    }

    public SkyControl(AssetManager assets) {
        this.assets = java.util.Objects.requireNonNull(assets);
    }

    public SkyControl(AssetManager assets, SkySettings settings) {
        this(assets);
        setSettings(settings);
    }

    public SkySettings getSettings() {
        return settings;
    }

    public AssetManager getAssetManager() {
        return assets;
    }

    /** Explains an incomplete texture source shown as Color, or null for a valid source. */
    public String getFallbackReason() {
        return fallbackReason;
    }

    public void setSettings(SkySettings settings) {
        this.settings = java.util.Objects.requireNonNull(settings);
        appliedRevision = Long.MIN_VALUE;
    }

    @Override
    public void setSpatial(Spatial spatial) {
        if (spatial != null && !(spatial instanceof Geometry)) {
            throw new IllegalArgumentException("SkyControl requires a Geometry");
        }
        super.setSpatial(spatial);
        appliedRevision = Long.MIN_VALUE;
    }

    @Override
    protected void controlUpdate(float tpf) {
        applySettings();
    }

    @Override
    protected void controlRender(RenderManager manager, ViewPort viewport) {
        applySettings();
        manager.registerSky(viewport, this);
    }

    /** Updates ordinary material state only. All LUT work belongs to the viewport graph. */
    public void applySettings() {
        if (spatial == null || assets == null) {
            return;
        }
        resolveSun();
        long revision = settings.getRevision();
        if (revision == appliedRevision && material != null) {
            return;
        }
        fallbackReason = null;
        if (material == null) {
            material = new Material(assets, "Common/MatDefs/Sky/Sky.j3md");
        }
        ((Geometry) spatial).setMaterial(material);
        material.setColor("Color", settings.getColor());
        material.setFloat("Intensity", settings.getIntensity());
        material.setParam("SkyRotation", VarType.Matrix3, settings.getRotation().toRotationMatrix());
        material.setBoolean("Solid", settings.getMode() == SkySettings.Mode.SolidColor);
        material.setBoolean("Textured", settings.getMode() == SkySettings.Mode.Texture);
        material.setBoolean("Cube", settings.getTextureMode() != SkySettings.TextureMode.Hdri);
        material.setBoolean("Physical", false);
        if (settings.getMode() == SkySettings.Mode.Texture) {
            Texture texture = settings.getTexture();
            if (settings.getTextureMode() == SkySettings.TextureMode.SixFaces) {
                texture = assembleCube();
            }
            if (texture != null && (texture.getImage() == null
                    || settings.getTextureMode() == SkySettings.TextureMode.Hdri && !(texture instanceof Texture2D)
                    || settings.getTextureMode() != SkySettings.TextureMode.Hdri && !(texture instanceof TextureCubeMap))) {
                fallbackReason = "Sky texture does not match its selected layout; using Color until the source is complete.";
                texture = null;
            }
            if (texture != null) {
                material.setTexture(settings.getTextureMode() == SkySettings.TextureMode.Hdri ? "Texture" : "CubeTexture", texture);
            } else {
                if (fallbackReason == null) {
                    fallbackReason = "Sky texture source is incomplete; using Color.";
                }
                material.setBoolean("Textured", false);
                material.setBoolean("Solid", true);
            }
        }
        AtmosphereSettings atmosphere = getEffectiveAtmosphere();
        bindAtmosphere(material, atmosphere);
        material.setVector3("SunDirection", settings.getRotation().inverse()
                .mult(atmosphere.getSunDirection()).normalizeLocal());
        appliedRevision = revision;
    }

    private void resolveSun() {
        if (settings.getSunMode() == SkySettings.SunMode.Manual) {
            settings.resolveSunLight(null);
            return;
        }
        // Parentless private sky copies retain the source's last resolved light.
        if (spatial == null || spatial.getParent() == null && spatial.getWorldLightList().size() == 0) {
            return;
        }
        settings.resolveSunFrom(spatial.getWorldLightList());
    }

    /** Derived sun state; the author-owned atmosphere is never changed by a linked light. */
    public AtmosphereSettings getEffectiveAtmosphere() {
        resolveSun();
        long revision = settings.getRevision();
        if (effectiveAtmosphere == null || effectiveRevision != revision) {
            effectiveAtmosphere = settings.getAtmosphere().clone();
            DirectionalLight sun = settings.getResolvedSunLight();
            if (sun != null) {
                effectiveAtmosphere.setSunDirection(sun.getDirection().negate());
                ColorRGBA color = sun.getColor();
                effectiveAtmosphere.setSunColor(new Vector3f(color.r, color.g, color.b));
                effectiveAtmosphere.setSunIntensity(sun.getIntensity());
            }
            effectiveRevision = revision;
        }
        return effectiveAtmosphere;
    }

    private TextureCubeMap assembleCube() {
        long revision = settings.getTextureRevision();
        if (assembledCube != null && assembledRevision == revision) {
            return assembledCube;
        }
        Texture[] faces = {settings.getPositiveX(), settings.getNegativeX(),
                settings.getPositiveY(), settings.getNegativeY(), settings.getPositiveZ(), settings.getNegativeZ()};
        ArrayList<ByteBuffer> data = new ArrayList<>();
        Image first = null;
        for (Texture texture : faces) {
            if (texture == null || texture.getImage() == null) {
                fallbackReason = "Six-face sky needs all six images; using Color until the source is complete.";
                return null;
            }
            Image image = texture.getImage();
            if (image.getWidth() != image.getHeight()) {
                fallbackReason = "Sky cubemap faces must be square; using Color.";
                return null;
            }
            if (first == null) {
                first = image;
            } else if (first.getWidth() != image.getWidth() || first.getFormat() != image.getFormat()
                    || first.getColorSpace() != image.getColorSpace()
                    || !Arrays.equals(first.getMipMapSizes(), image.getMipMapSizes())) {
                fallbackReason = "Sky cubemap faces require identical size, format, color space and mip layout; using Color.";
                return null;
            }
            if (image.getData().isEmpty() || image.getData(0) == null
                    || first.getData(0).capacity() != image.getData(0).capacity()) {
                fallbackReason = "Sky cubemap faces require matching readable CPU images; using Color.";
                return null;
            }
            data.add(image.getData(0));
        }
        if (assembledCube != null) {
            assembledCube.getImage().dispose();
        }
        Image image = new Image(first.getFormat(), first.getWidth(), first.getHeight(), 0, data, first.getColorSpace());
        image.setMipMapSizes(first.getMipMapSizes());
        assembledCube = new TextureCubeMap(image);
        assembledCube.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        assembledCube.setMagFilter(Texture.MagFilter.Bilinear);
        assembledCube.setWrap(Texture.WrapMode.EdgeClamp);
        assembledRevision = revision;
        return assembledCube;
    }

    public Material getSkyMaterial() {
        applySettings();
        return material;
    }

    static void bindAtmosphere(Material target, AtmosphereSettings air) {
        target.setFloat("PlanetRadius", air.getPlanetRadius());
        target.setFloat("AtmosphereHeight", air.getAtmosphereHeight());
        target.setVector3("RayleighScattering", air.getRayleighScattering());
        target.setVector3("OzoneAbsorption", air.getOzoneAbsorption());
        target.setVector3("GroundAlbedo", air.getGroundAlbedo());
        target.setVector3("SunDirection", air.getSunDirection().normalize());
        target.setVector3("SunColor", air.getSunColor());
        target.setFloat("RayleighScaleHeight", air.getRayleighScaleHeight());
        target.setFloat("MieScaleHeight", air.getMieScaleHeight());
        target.setFloat("MieScattering", air.getMieScattering());
        target.setFloat("MieAbsorption", air.getMieAbsorption());
        target.setFloat("OzoneCenterHeight", air.getOzoneCenterHeight());
        target.setFloat("OzoneWidth", air.getOzoneWidth());
        target.setFloat("SunIntensity", air.getSunIntensity());
        target.setFloat("SunAngularRadius", air.getSunAngularRadius());
        target.setFloat("MieG", air.getMieG());
        target.setFloat("Turbidity", air.getTurbidity());
        target.setFloat("Rayleigh", air.getRayleigh());
        target.setFloat("MieCoefficient", air.getMieCoefficient());
        target.setInt("ScatteringSamples", air.getScatteringSamples());
    }

    @Override
    public void cloneFields(Cloner cloner, Object original) {
        super.cloneFields(cloner, original);
        settings = cloner.clone(settings);
        material = null;
        assembledCube = null;
        assembledRevision = Long.MIN_VALUE;
        effectiveAtmosphere = null;
        effectiveRevision = Long.MIN_VALUE;
        appliedRevision = Long.MIN_VALUE;
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        super.write(exporter);
        exporter.getCapsule(this).write(settings, "settings", null);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        super.read(importer);
        settings = (SkySettings) importer.getCapsule(this).readSavable("settings", new SkySettings());
        assets = importer.getAssetManager();
        appliedRevision = Long.MIN_VALUE;
    }
}
