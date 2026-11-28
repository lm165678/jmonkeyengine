/* Copyright (c) 2026 jMonkeyEngine. All rights reserved. */
package com.jme3.environment.sky;

import com.jme3.export.InputCapsule;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.export.OutputCapsule;
import com.jme3.export.Savable;
import com.jme3.math.FastMath;
import com.jme3.math.Vector3f;
import com.jme3.util.clone.Cloner;
import com.jme3.util.clone.JmeCloneable;
import java.io.IOException;
import java.util.Objects;

/**
 * Scene-owned linear HDR sky configuration. Atmosphere distances use kilometres;
 * scattering and absorption coefficients use inverse kilometres. Defaults describe Earth.
 * SunDirection points towards the sun in a Y-up world. SunAngularRadius is in radians.
 * MieG is the Henyey-Greenstein asymmetry. GroundAlbedo and SunColor are linear RGB.
 * Mutate on the application update thread. Mutable getter values participate in
 * revision tracking. Creating a sky never creates a light.
 * <pre>{@code
 * // 第一步：创建设置，默认纯色，物理参数默认为地球。
 * SkySettings settings = new SkySettings();
 * // 第二步：选择解析天空，无需额外 LUT。
 * settings.setMode(SkySettings.Mode.Procedural);
 * settings.setSunMode(SkySettings.SunMode.Manual);
 * settings.getAtmosphere().setSunDirection(new Vector3f(1, 0.2f, 0));
 * // 第三步：选择物理天空，缺少 GL3/FP16 时回退解析模式。
 * settings.setMode(SkySettings.Mode.PhysicalAtmosphere);
 * // 第四步：恢复纯色，释放物理天空视口资源。
 * settings.setMode(SkySettings.Mode.SolidColor);
 * }</pre>
 */
public class AtmosphereSettings implements Savable, JmeCloneable, Cloneable {
    private float planetRadius = 6360f;
    private float atmosphereHeight = 100f;
    private float rayleighScaleHeight = 8f;
    private float mieScaleHeight = 1.2f;
    private float mieScattering = 0.003996f;
    private float mieAbsorption = 0.000444f;
    private float ozoneCenterHeight = 25f;
    private float ozoneWidth = 15f;
    private float sunIntensity = 20f;
    private float sunAngularRadius = 0.004675f;
    private float mieG = 0.8f;
    private float turbidity = 2f;
    private float rayleigh = 1f;
    private float mieCoefficient = 0.005f;
    private float worldUnitsPerKilometer = 1000f;
    private float aerialPerspectiveDistance = 96f;
    private int transmittanceWidth = 256;
    private int transmittanceHeight = 64;
    private int multiScatteringSize = 32;
    private int skyViewWidth = 192;
    private int skyViewHeight = 108;
    private int aerialPerspectiveSize = 32;
    private int transmittanceSamples = 40;
    private int scatteringSamples = 24;
    private int multiScatteringSamples = 16;
    private Vector3f rayleighScattering = new Vector3f(0.005802f, 0.013558f, 0.0331f);
    private Vector3f ozoneAbsorption = new Vector3f(0.000650f, 0.001881f, 0.000085f);
    private Vector3f groundAlbedo = new Vector3f(0.3f, 0.3f, 0.3f);
    private Vector3f sunDirection = new Vector3f(0.2f, 0.8f, 0.3f).normalizeLocal();
    private Vector3f sunColor = new Vector3f(1, 1, 1);
    public float getPlanetRadius() {
        return planetRadius;
    }

    public void setPlanetRadius(float value) {
        if (!(Float.isFinite(value) && (value > 0))) {
            throw new IllegalArgumentException("Invalid planetRadius");
        }
        planetRadius = value;
    }

    public float getAtmosphereHeight() {
        return atmosphereHeight;
    }

    public void setAtmosphereHeight(float value) {
        if (!(Float.isFinite(value) && (value > 0))) {
            throw new IllegalArgumentException("Invalid atmosphereHeight");
        }
        atmosphereHeight = value;
    }

    public float getRayleighScaleHeight() {
        return rayleighScaleHeight;
    }

    public void setRayleighScaleHeight(float value) {
        if (!(Float.isFinite(value) && (value > 0))) {
            throw new IllegalArgumentException("Invalid rayleighScaleHeight");
        }
        rayleighScaleHeight = value;
    }

    public float getMieScaleHeight() {
        return mieScaleHeight;
    }

    public void setMieScaleHeight(float value) {
        if (!(Float.isFinite(value) && (value > 0))) {
            throw new IllegalArgumentException("Invalid mieScaleHeight");
        }
        mieScaleHeight = value;
    }

    public float getMieScattering() {
        return mieScattering;
    }

    public void setMieScattering(float value) {
        if (!(Float.isFinite(value) && (value >= 0))) {
            throw new IllegalArgumentException("Invalid mieScattering");
        }
        mieScattering = value;
    }

    public float getMieAbsorption() {
        return mieAbsorption;
    }

    public void setMieAbsorption(float value) {
        if (!(Float.isFinite(value) && (value >= 0))) {
            throw new IllegalArgumentException("Invalid mieAbsorption");
        }
        mieAbsorption = value;
    }

    public float getOzoneCenterHeight() {
        return ozoneCenterHeight;
    }

    public void setOzoneCenterHeight(float value) {
        if (!(Float.isFinite(value) && (value >= 0))) {
            throw new IllegalArgumentException("Invalid ozoneCenterHeight");
        }
        ozoneCenterHeight = value;
    }

    public float getOzoneWidth() {
        return ozoneWidth;
    }

    public void setOzoneWidth(float value) {
        if (!(Float.isFinite(value) && (value > 0))) {
            throw new IllegalArgumentException("Invalid ozoneWidth");
        }
        ozoneWidth = value;
    }

    public float getSunIntensity() {
        return sunIntensity;
    }

    public void setSunIntensity(float value) {
        if (!(Float.isFinite(value) && (value >= 0))) {
            throw new IllegalArgumentException("Invalid sunIntensity");
        }
        sunIntensity = value;
    }

    public float getSunAngularRadius() {
        return sunAngularRadius;
    }

    public void setSunAngularRadius(float value) {
        if (!(Float.isFinite(value) && value > 0 && value < 0.1f)) {
            throw new IllegalArgumentException("Invalid sunAngularRadius");
        }
        sunAngularRadius = value;
    }

    public float getMieG() {
        return mieG;
    }

    public void setMieG(float value) {
        if (!(Float.isFinite(value) && (value > -0.999f && value < 0.999f))) {
            throw new IllegalArgumentException("Invalid mieG");
        }
        mieG = value;
    }

    public float getTurbidity() {
        return turbidity;
    }

    public void setTurbidity(float value) {
        if (!(Float.isFinite(value) && (value >= 0))) {
            throw new IllegalArgumentException("Invalid turbidity");
        }
        turbidity = value;
    }

    public float getRayleigh() {
        return rayleigh;
    }

    public void setRayleigh(float value) {
        if (!(Float.isFinite(value) && (value >= 0))) {
            throw new IllegalArgumentException("Invalid rayleigh");
        }
        rayleigh = value;
    }

    public float getMieCoefficient() {
        return mieCoefficient;
    }

    public void setMieCoefficient(float value) {
        if (!(Float.isFinite(value) && (value >= 0))) {
            throw new IllegalArgumentException("Invalid mieCoefficient");
        }
        mieCoefficient = value;
    }

    public float getWorldUnitsPerKilometer() {
        return worldUnitsPerKilometer;
    }

    public void setWorldUnitsPerKilometer(float value) {
        if (!(Float.isFinite(value) && (value > 0))) {
            throw new IllegalArgumentException("Invalid worldUnitsPerKilometer");
        }
        worldUnitsPerKilometer = value;
    }

    public float getAerialPerspectiveDistance() {
        return aerialPerspectiveDistance;
    }

    public void setAerialPerspectiveDistance(float value) {
        if (!(Float.isFinite(value) && (value > 0))) {
            throw new IllegalArgumentException("Invalid aerialPerspectiveDistance");
        }
        aerialPerspectiveDistance = value;
    }

    public int getTransmittanceWidth() {
        return transmittanceWidth;
    }

    public void setTransmittanceWidth(int value) {
        if (!(value >= 2 && value <= 2048)) {
            throw new IllegalArgumentException("Invalid transmittanceWidth");
        }
        transmittanceWidth = value;
    }

    public int getTransmittanceHeight() {
        return transmittanceHeight;
    }

    public void setTransmittanceHeight(int value) {
        if (!(value >= 2 && value <= 2048)) {
            throw new IllegalArgumentException("Invalid transmittanceHeight");
        }
        transmittanceHeight = value;
    }

    public int getMultiScatteringSize() {
        return multiScatteringSize;
    }

    public void setMultiScatteringSize(int value) {
        if (!(value >= 2 && value <= 2048)) {
            throw new IllegalArgumentException("Invalid multiScatteringSize");
        }
        multiScatteringSize = value;
    }

    public int getSkyViewWidth() {
        return skyViewWidth;
    }

    public void setSkyViewWidth(int value) {
        if (!(value >= 2 && value <= 2048)) {
            throw new IllegalArgumentException("Invalid skyViewWidth");
        }
        skyViewWidth = value;
    }

    public int getSkyViewHeight() {
        return skyViewHeight;
    }

    public void setSkyViewHeight(int value) {
        if (!(value >= 2 && value <= 2048)) {
            throw new IllegalArgumentException("Invalid skyViewHeight");
        }
        skyViewHeight = value;
    }

    public int getAerialPerspectiveSize() {
        return aerialPerspectiveSize;
    }

    public void setAerialPerspectiveSize(int value) {
        if (!(value >= 2 && value <= 64)) {
            throw new IllegalArgumentException("Invalid aerialPerspectiveSize");
        }
        aerialPerspectiveSize = value;
    }

    public int getTransmittanceSamples() {
        return transmittanceSamples;
    }

    public void setTransmittanceSamples(int value) {
        if (!(value >= 2 && value <= 128)) {
            throw new IllegalArgumentException("Invalid transmittanceSamples");
        }
        transmittanceSamples = value;
    }

    public int getScatteringSamples() {
        return scatteringSamples;
    }

    public void setScatteringSamples(int value) {
        if (!(value >= 2 && value <= 128)) {
            throw new IllegalArgumentException("Invalid scatteringSamples");
        }
        scatteringSamples = value;
    }

    public int getMultiScatteringSamples() {
        return multiScatteringSamples;
    }

    public void setMultiScatteringSamples(int value) {
        if (!(value >= 2 && value <= 128)) {
            throw new IllegalArgumentException("Invalid multiScatteringSamples");
        }
        multiScatteringSamples = value;
    }

    public Vector3f getRayleighScattering() {
        return rayleighScattering;
    }

    public void setRayleighScattering(Vector3f value) {
        if (!(Vector3f.isValidVector(value) && value.x >= 0 && value.y >= 0 && value.z >= 0)) {
            throw new IllegalArgumentException("Invalid rayleighScattering");
        }
        Objects.requireNonNull(value, "rayleighScattering");
        rayleighScattering = value.clone();
    }

    public Vector3f getOzoneAbsorption() {
        return ozoneAbsorption;
    }

    public void setOzoneAbsorption(Vector3f value) {
        if (!(Vector3f.isValidVector(value) && value.x >= 0 && value.y >= 0 && value.z >= 0)) {
            throw new IllegalArgumentException("Invalid ozoneAbsorption");
        }
        Objects.requireNonNull(value, "ozoneAbsorption");
        ozoneAbsorption = value.clone();
    }

    public Vector3f getGroundAlbedo() {
        return groundAlbedo;
    }

    public void setGroundAlbedo(Vector3f value) {
        if (!(Vector3f.isValidVector(value) && value.x >= 0 && value.y >= 0 && value.z >= 0)) {
            throw new IllegalArgumentException("Invalid groundAlbedo");
        }
        Objects.requireNonNull(value, "groundAlbedo");
        groundAlbedo = value.clone();
    }

    public Vector3f getSunDirection() {
        return sunDirection;
    }

    /** Sun elevation above the horizon, in degrees. */
    public float getSunElevationDegrees() {
        return FastMath.asin(sunDirection.normalize().y) * FastMath.RAD_TO_DEG;
    }

    public void setSunElevationDegrees(float degrees) {
        setSunAnglesDegrees(getSunAzimuthDegrees(), degrees);
    }

    /** Sun azimuth in degrees; zero points along +X, positive angles turn towards +Z. */
    public float getSunAzimuthDegrees() {
        return FastMath.atan2(sunDirection.z, sunDirection.x) * FastMath.RAD_TO_DEG;
    }

    public void setSunAzimuthDegrees(float degrees) {
        setSunAnglesDegrees(degrees, getSunElevationDegrees());
    }

    public void setSunAnglesDegrees(float azimuth, float elevation) {
        if (!Float.isFinite(azimuth) || !Float.isFinite(elevation) || elevation < -90 || elevation > 90) {
            throw new IllegalArgumentException("Sun angles must be finite and elevation within [-90,90]");
        }
        float a = azimuth * FastMath.DEG_TO_RAD;
        float e = elevation * FastMath.DEG_TO_RAD;
        setSunDirection(new Vector3f(FastMath.cos(a) * FastMath.cos(e), FastMath.sin(e),
                FastMath.sin(a) * FastMath.cos(e)));
    }

    public void setSunDirection(Vector3f value) {
        if (!(Vector3f.isValidVector(value) && value.lengthSquared() > 0)) {
            throw new IllegalArgumentException("Invalid sunDirection");
        }
        Objects.requireNonNull(value, "sunDirection");
        sunDirection = value.clone();
        if (Math.abs(sunDirection.lengthSquared() - 1f) > 0.000001f) {
            sunDirection.normalizeLocal();
        }
    }

    public Vector3f getSunColor() {
        return sunColor;
    }

    public void setSunColor(Vector3f value) {
        if (!(Vector3f.isValidVector(value) && value.x >= 0 && value.y >= 0 && value.z >= 0)) {
            throw new IllegalArgumentException("Invalid sunColor");
        }
        Objects.requireNonNull(value, "sunColor");
        sunColor = value.clone();
    }

    /** Optical signature excludes sun and camera state. */
    public long getOpticalRevision() {
        long hash = 0xcbf29ce484222325L;
        hash = (hash ^ Float.floatToIntBits(planetRadius)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(atmosphereHeight)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(rayleighScaleHeight)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(mieScaleHeight)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(mieScattering)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(mieAbsorption)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(ozoneCenterHeight)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(ozoneWidth)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(mieG)) * 0x100000001b3L;
        hash = (hash ^ transmittanceWidth) * 0x100000001b3L;
        hash = (hash ^ transmittanceHeight) * 0x100000001b3L;
        hash = (hash ^ multiScatteringSize) * 0x100000001b3L;
        hash = (hash ^ transmittanceSamples) * 0x100000001b3L;
        hash = (hash ^ multiScatteringSamples) * 0x100000001b3L;
        hash = (hash ^ scatteringSamples) * 0x100000001b3L;
        hash = (hash ^ Objects.hashCode(rayleighScattering)) * 0x100000001b3L;
        hash = (hash ^ Objects.hashCode(ozoneAbsorption)) * 0x100000001b3L;
        hash = (hash ^ Objects.hashCode(groundAlbedo)) * 0x100000001b3L;
        return hash;
    }

    public long getRevision() {
        long hash = 0xcbf29ce484222325L;
        hash = (hash ^ Float.floatToIntBits(planetRadius)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(atmosphereHeight)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(rayleighScaleHeight)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(mieScaleHeight)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(mieScattering)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(mieAbsorption)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(ozoneCenterHeight)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(ozoneWidth)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(sunIntensity)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(sunAngularRadius)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(mieG)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(turbidity)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(rayleigh)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(mieCoefficient)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(worldUnitsPerKilometer)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(aerialPerspectiveDistance)) * 0x100000001b3L;
        hash = (hash ^ transmittanceWidth) * 0x100000001b3L;
        hash = (hash ^ transmittanceHeight) * 0x100000001b3L;
        hash = (hash ^ multiScatteringSize) * 0x100000001b3L;
        hash = (hash ^ skyViewWidth) * 0x100000001b3L;
        hash = (hash ^ skyViewHeight) * 0x100000001b3L;
        hash = (hash ^ aerialPerspectiveSize) * 0x100000001b3L;
        hash = (hash ^ transmittanceSamples) * 0x100000001b3L;
        hash = (hash ^ scatteringSamples) * 0x100000001b3L;
        hash = (hash ^ multiScatteringSamples) * 0x100000001b3L;
        hash = (hash ^ Objects.hashCode(rayleighScattering)) * 0x100000001b3L;
        hash = (hash ^ Objects.hashCode(ozoneAbsorption)) * 0x100000001b3L;
        hash = (hash ^ Objects.hashCode(groundAlbedo)) * 0x100000001b3L;
        hash = (hash ^ Objects.hashCode(sunDirection)) * 0x100000001b3L;
        hash = (hash ^ Objects.hashCode(sunColor)) * 0x100000001b3L;
        return hash;
    }

    @Override
    public AtmosphereSettings clone() {
        return new Cloner().clone(this);
    }

    @Override
    public Object jmeClone() {
        try {
            return super.clone();
        } catch (CloneNotSupportedException exception) {
            throw new AssertionError(exception);
        }
    }

    @Override
    public void cloneFields(Cloner cloner, Object original) {
        rayleighScattering = cloner.clone(rayleighScattering);
        ozoneAbsorption = cloner.clone(ozoneAbsorption);
        groundAlbedo = cloner.clone(groundAlbedo);
        sunDirection = cloner.clone(sunDirection);
        sunColor = cloner.clone(sunColor);
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        OutputCapsule capsule = exporter.getCapsule(this);
        capsule.write(planetRadius, "planetRadius", 6360f);
        capsule.write(atmosphereHeight, "atmosphereHeight", 100f);
        capsule.write(rayleighScaleHeight, "rayleighScaleHeight", 8f);
        capsule.write(mieScaleHeight, "mieScaleHeight", 1.2f);
        capsule.write(mieScattering, "mieScattering", 0.003996f);
        capsule.write(mieAbsorption, "mieAbsorption", 0.000444f);
        capsule.write(ozoneCenterHeight, "ozoneCenterHeight", 25f);
        capsule.write(ozoneWidth, "ozoneWidth", 15f);
        capsule.write(sunIntensity, "sunIntensity", 20f);
        capsule.write(sunAngularRadius, "sunAngularRadius", 0.004675f);
        capsule.write(mieG, "mieG", 0.8f);
        capsule.write(turbidity, "turbidity", 2f);
        capsule.write(rayleigh, "rayleigh", 1f);
        capsule.write(mieCoefficient, "mieCoefficient", 0.005f);
        capsule.write(worldUnitsPerKilometer, "worldUnitsPerKilometer", 1000f);
        capsule.write(aerialPerspectiveDistance, "aerialPerspectiveDistance", 96f);
        capsule.write(transmittanceWidth, "transmittanceWidth", 256);
        capsule.write(transmittanceHeight, "transmittanceHeight", 64);
        capsule.write(multiScatteringSize, "multiScatteringSize", 32);
        capsule.write(skyViewWidth, "skyViewWidth", 192);
        capsule.write(skyViewHeight, "skyViewHeight", 108);
        capsule.write(aerialPerspectiveSize, "aerialPerspectiveSize", 32);
        capsule.write(transmittanceSamples, "transmittanceSamples", 40);
        capsule.write(scatteringSamples, "scatteringSamples", 24);
        capsule.write(multiScatteringSamples, "multiScatteringSamples", 16);
        capsule.write(rayleighScattering, "rayleighScattering", new Vector3f(0.005802f, 0.013558f, 0.0331f));
        capsule.write(ozoneAbsorption, "ozoneAbsorption", new Vector3f(0.000650f, 0.001881f, 0.000085f));
        capsule.write(groundAlbedo, "groundAlbedo", new Vector3f(0.3f, 0.3f, 0.3f));
        capsule.write(sunDirection, "sunDirection", new Vector3f(0.2f, 0.8f, 0.3f).normalizeLocal());
        capsule.write(sunColor, "sunColor", new Vector3f(1, 1, 1));
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        InputCapsule capsule = importer.getCapsule(this);
        setPlanetRadius(capsule.readFloat("planetRadius", 6360f));
        setAtmosphereHeight(capsule.readFloat("atmosphereHeight", 100f));
        setRayleighScaleHeight(capsule.readFloat("rayleighScaleHeight", 8f));
        setMieScaleHeight(capsule.readFloat("mieScaleHeight", 1.2f));
        setMieScattering(capsule.readFloat("mieScattering", 0.003996f));
        setMieAbsorption(capsule.readFloat("mieAbsorption", 0.000444f));
        setOzoneCenterHeight(capsule.readFloat("ozoneCenterHeight", 25f));
        setOzoneWidth(capsule.readFloat("ozoneWidth", 15f));
        setSunIntensity(capsule.readFloat("sunIntensity", 20f));
        setSunAngularRadius(capsule.readFloat("sunAngularRadius", 0.004675f));
        setMieG(capsule.readFloat("mieG", 0.8f));
        setTurbidity(capsule.readFloat("turbidity", 2f));
        setRayleigh(capsule.readFloat("rayleigh", 1f));
        setMieCoefficient(capsule.readFloat("mieCoefficient", 0.005f));
        setWorldUnitsPerKilometer(capsule.readFloat("worldUnitsPerKilometer", 1000f));
        setAerialPerspectiveDistance(capsule.readFloat("aerialPerspectiveDistance", 96f));
        setTransmittanceWidth(capsule.readInt("transmittanceWidth", 256));
        setTransmittanceHeight(capsule.readInt("transmittanceHeight", 64));
        setMultiScatteringSize(capsule.readInt("multiScatteringSize", 32));
        setSkyViewWidth(capsule.readInt("skyViewWidth", 192));
        setSkyViewHeight(capsule.readInt("skyViewHeight", 108));
        setAerialPerspectiveSize(capsule.readInt("aerialPerspectiveSize", 32));
        setTransmittanceSamples(capsule.readInt("transmittanceSamples", 40));
        setScatteringSamples(capsule.readInt("scatteringSamples", 24));
        setMultiScatteringSamples(capsule.readInt("multiScatteringSamples", 16));
        setRayleighScattering((Vector3f) capsule.readSavable("rayleighScattering", new Vector3f(0.005802f, 0.013558f, 0.0331f)));
        setOzoneAbsorption((Vector3f) capsule.readSavable("ozoneAbsorption", new Vector3f(0.000650f, 0.001881f, 0.000085f)));
        setGroundAlbedo((Vector3f) capsule.readSavable("groundAlbedo", new Vector3f(0.3f, 0.3f, 0.3f)));
        setSunDirection((Vector3f) capsule.readSavable("sunDirection", new Vector3f(0.2f, 0.8f, 0.3f).normalizeLocal()));
        setSunColor((Vector3f) capsule.readSavable("sunColor", new Vector3f(1, 1, 1)));
    }
}
