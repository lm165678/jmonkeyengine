/* Copyright (c) 2026 jMonkeyEngine. All rights reserved. */
package com.jme3.environment.sky;

import com.jme3.export.InputCapsule;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.export.OutputCapsule;
import com.jme3.export.Savable;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Quaternion;
import com.jme3.light.DirectionalLight;
import com.jme3.light.Light;
import com.jme3.light.LightList;
import com.jme3.scene.Spatial;
import com.jme3.texture.Texture;
import com.jme3.util.clone.Cloner;
import com.jme3.util.clone.JmeCloneable;
import java.io.IOException;
import java.util.Objects;
import com.jme3.texture.Image;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.Arrays;
import java.lang.ref.WeakReference;
import java.lang.ref.ReferenceQueue;

/**
 * Scene-owned linear HDR sky configuration. Atmosphere distances use kilometres;
 * scattering and absorption coefficients use inverse kilometres. Defaults describe Earth.
 * Mutate on the application update thread. Mutable getter values participate in
 * revision tracking. Creating a sky never creates a light.
 * Automatic sun binding defaults to the first enabled DirectionalLight inherited
 * by the sky Geometry. Manual uses the atmosphere's authored sun. DirectionalLight
 * mode selects SunLight explicitly within the same scope. Bound direction, RGB and
 * intensity remain live even when scene geometry is static; no authoring values
 * are overwritten. Rotation affects texture sampling or the derived sun direction.
 * <pre>{@code
 * // 第一步：创建设置，默认纯色，物理参数默认为地球。
 * SkySettings settings = new SkySettings();
 * // 第二步：选择解析天空，无需额外 LUT。
 * settings.setMode(SkySettings.Mode.Procedural);
 * // 默认跟随场景平行光；如需只编辑天空太阳，先切换为 Manual。
 * settings.setSunMode(SkySettings.SunMode.Manual);
 * settings.getAtmosphere().setSunDirection(new Vector3f(1, 0.2f, 0));
 * // 第三步：选择物理天空，缺少 GL3/FP16 时回退解析模式。
 * settings.setMode(SkySettings.Mode.PhysicalAtmosphere);
 * // 第四步：恢复纯色，释放物理天空视口资源。
 * settings.setMode(SkySettings.Mode.SolidColor);
 * }</pre>
 */
public class SkySettings implements Savable, JmeCloneable, Cloneable {
    // Image.hashCode walks pixels and is mutable; weak identity keys avoid both
    // that per-frame cost and retaining images after their source is released.
    private static final ReferenceQueue<Image> IMAGE_QUEUE = new ReferenceQueue<>();
    private static final Map<ImageReference, ImageSignature> IMAGE_SIGNATURES = new HashMap<>();

    private static final class ImageReference extends WeakReference<Image> {
        private final int hash;

        ImageReference(Image image) {
            super(image, IMAGE_QUEUE);
            hash = System.identityHashCode(image);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object object) {
            if (this == object) {
                return true;
            }
            return object instanceof ImageReference && get() != null && get() == ((ImageReference) object).get();
        }
    }
    private static final class ImageSignature {
        long signature;
        volatile boolean dirty;
        WeakReference<ByteBuffer> data;
    }

    public enum Mode {
        SolidColor,
        Texture,
        Procedural,
        PhysicalAtmosphere
    }
    public enum TextureMode {
        Hdri,
        CubeMap,
        SixFaces
    }

    /** Automatic resolves an enabled directional light in the sky's inherited light list. */
    public enum SunMode {
        Automatic,
        DirectionalLight,
        Manual
    }

    private SunMode sunMode = SunMode.Automatic;
    private DirectionalLight sunLight;
    private DirectionalLight resolvedSunLight;
    private boolean sunResolved;
    private Mode mode = Mode.SolidColor;
    private TextureMode textureMode = TextureMode.Hdri;
    private ColorRGBA color = new ColorRGBA(0.1f, 0.15f, 0.25f, 1);
    private Quaternion rotation = new Quaternion();
    private float intensity = 1f;
    private AtmosphereSettings atmosphere = new AtmosphereSettings();
    private String lutAssetPath = null;
    private Texture texture = null;
    private Texture positiveX = null;
    private Texture negativeX = null;
    private Texture positiveY = null;
    private Texture negativeY = null;
    private Texture positiveZ = null;
    private Texture negativeZ = null;
    public Mode getMode() {
        return mode;
    }

    public SunMode getSunMode() {
        return sunMode;
    }

    public void setSunMode(SunMode mode) {
        sunMode = Objects.requireNonNull(mode);
        resolvedSunLight = null;
        sunResolved = false;
    }

    public DirectionalLight getSunLight() {
        return sunLight;
    }

    public void setSunLight(DirectionalLight light) {
        sunLight = light;
        resolvedSunLight = null;
        sunResolved = false;
    }

    /** Current selected source, retained for parentless capture copies and J3O loading. */
    public DirectionalLight getResolvedSunLight() {
        DirectionalLight light = resolvedSunLight;
        if (!sunResolved && light == null && sunMode == SunMode.DirectionalLight) {
            light = sunLight;
        }
        return sunMode != SunMode.Manual && light != null && light.isEnabled() ? light : null;
    }

    void resolveSunLight(DirectionalLight light) {
        resolvedSunLight = light;
        sunResolved = true;
    }

    /**
     * Resolves a sun from an already maintained inherited light list without
     * traversing the scene. Scene services use this for custom capture sources
     * that have no visible SkyControl. Manual keeps authored atmosphere values.
     * Call on the update/render thread before cloning settings for a capture.
     * <pre>{@code
     * // 第一步：自定义环境源复用所属节点的已维护灯列表，不扫描场景树。
     * customSource.resolveSunFrom(owner.getWorldLightList());
     * // 第二步：克隆后交给私有捕获；已解析太阳保留，原始大气参数不变。
     * SkySettings captureSettings = customSource.clone();
     * Spatial background = SkyFactory.createSky(assetManager, captureSettings, false);
     * }</pre>
     */
    public void resolveSunFrom(LightList scope) {
        DirectionalLight selected = null;
        if (sunMode != SunMode.Manual && scope != null) {
            for (Light light : scope) {
                if (light instanceof DirectionalLight && light.isEnabled()
                        && (sunMode == SunMode.Automatic || light == sunLight)) {
                    selected = (DirectionalLight) light;
                    break;
                }
            }
        }
        resolveSunLight(selected);
    }

    /**
     * Resolves a custom capture source from its owning scene node. The inherited
     * list is authoritative; the local list also covers initial root setup before
     * geometric-state propagation. No scene traversal or temporary attachment occurs.
     * See {@link #resolveSunFrom(LightList)} for capture-cloning usage.
     */
    public void resolveSunFor(Spatial owner) {
        if (owner == null) {
            resolveSunFrom(null);
            return;
        }
        resolveSunFrom(owner.getWorldLightList());
        if (getResolvedSunLight() == null) {
            resolveSunFrom(owner.getLocalLightList());
        }
    }

    public void setMode(Mode value) {
        Objects.requireNonNull(value, "mode");
        mode = value;
    }

    public TextureMode getTextureMode() {
        return textureMode;
    }

    public void setTextureMode(TextureMode value) {
        Objects.requireNonNull(value, "textureMode");
        textureMode = value;
    }

    public ColorRGBA getColor() {
        return color;
    }

    public void setColor(ColorRGBA value) {
        Objects.requireNonNull(value, "color");
        if (!Float.isFinite(value.r) || !Float.isFinite(value.g) || !Float.isFinite(value.b) || !Float.isFinite(value.a)) {
            throw new IllegalArgumentException("Sky color must be finite");
        }
        color = value.clone();
    }

    /** Texture sampling rotation; atmosphere modes rotate the authored sun inversely. */
    public Quaternion getRotation() {
        return rotation;
    }

    public void setRotation(Quaternion value) {
        Objects.requireNonNull(value, "rotation");
        if (!Quaternion.isValidQuaternion(value) || !Float.isFinite(value.norm()) || value.norm() <= 0) {
            throw new IllegalArgumentException("Sky rotation must be finite and nonzero");
        }
        rotation = value.clone();
        if (Math.abs(rotation.norm() - 1f) > 0.000001f) {
            rotation.normalizeLocal();
        }
    }

    public float getIntensity() {
        return intensity;
    }

    public void setIntensity(float value) {
        if (!(Float.isFinite(value) && (value >= 0))) {
            throw new IllegalArgumentException("Invalid intensity");
        }
        intensity = value;
    }

    public AtmosphereSettings getAtmosphere() {
        return atmosphere;
    }

    public void setAtmosphere(AtmosphereSettings value) {
        Objects.requireNonNull(value, "atmosphere");
        atmosphere = value;
    }

    public String getLutAssetPath() {
        return lutAssetPath;
    }

    public void setLutAssetPath(String value) {
        lutAssetPath = value;
    }

    public Texture getTexture() {
        return texture;
    }

    public void setTexture(Texture value) {
        texture = value;
    }

    public Texture getPositiveX() {
        return positiveX;
    }

    public void setPositiveX(Texture value) {
        positiveX = value;
    }

    public Texture getNegativeX() {
        return negativeX;
    }

    public void setNegativeX(Texture value) {
        negativeX = value;
    }

    public Texture getPositiveY() {
        return positiveY;
    }

    public void setPositiveY(Texture value) {
        positiveY = value;
    }

    public Texture getNegativeY() {
        return negativeY;
    }

    public void setNegativeY(Texture value) {
        negativeY = value;
    }

    public Texture getPositiveZ() {
        return positiveZ;
    }

    public void setPositiveZ(Texture value) {
        positiveZ = value;
    }

    public Texture getNegativeZ() {
        return negativeZ;
    }

    public void setNegativeZ(Texture value) {
        negativeZ = value;
    }

    public long getRevision() {
        long hash = 0xcbf29ce484222325L;
        hash = (hash ^ mode.ordinal()) * 0x100000001b3L;
        hash = (hash ^ textureMode.ordinal()) * 0x100000001b3L;
        hash = (hash ^ Objects.hashCode(color)) * 0x100000001b3L;
        hash = (hash ^ Objects.hashCode(rotation)) * 0x100000001b3L;
        hash = (hash ^ Float.floatToIntBits(intensity)) * 0x100000001b3L;
        hash = (hash ^ atmosphere.getRevision()) * 0x100000001b3L;
        hash = (hash ^ Objects.hashCode(lutAssetPath)) * 0x100000001b3L;
        hash = (hash ^ getTextureRevision()) * 0x100000001b3L;
        hash = (hash ^ sunMode.ordinal()) * 0x100000001b3L;
        DirectionalLight sun = mode == Mode.Procedural || mode == Mode.PhysicalAtmosphere ? getResolvedSunLight() : null;
        if (sun != null) {
            hash = (hash ^ sun.getDirection().hashCode()) * 0x100000001b3L;
            hash = (hash ^ sun.getColor().hashCode()) * 0x100000001b3L;
            hash = (hash ^ Float.floatToIntBits(sun.getIntensity())) * 0x100000001b3L;
        }
        return hash;
    }

    /** Stable source signature used to avoid rebuilding six-face cubes for unrelated edits. */
    public long getTextureRevision() {
        long hash = 0xcbf29ce484222325L;
        hash = (hash ^ textureSignature(texture)) * 0x100000001b3L;
        hash = (hash ^ textureSignature(positiveX)) * 0x100000001b3L;
        hash = (hash ^ textureSignature(negativeX)) * 0x100000001b3L;
        hash = (hash ^ textureSignature(positiveY)) * 0x100000001b3L;
        hash = (hash ^ textureSignature(negativeY)) * 0x100000001b3L;
        hash = (hash ^ textureSignature(positiveZ)) * 0x100000001b3L;
        hash = (hash ^ textureSignature(negativeZ)) * 0x100000001b3L;
        return hash;
    }

    private static long textureSignature(Texture source) {
        if (source == null) {
            return 0;
        }
        long hash = source.getKey() == null ? 0 : source.getKey().toString().hashCode();
        hash = hash * 31 + source.getType().ordinal();
        hash = hash * 31 + source.getMinFilter().ordinal();
        hash = hash * 31 + source.getMagFilter().ordinal();
        hash = hash * 31 + source.getAnisotropicFilter();
        hash = hash * 31 + source.getWrap(Texture.WrapAxis.S).ordinal();
        hash = hash * 31 + source.getWrap(Texture.WrapAxis.T).ordinal();
        Image image = source.getImage();
        if (image == null) {
            return hash;
        }
        hash = hash * 31 + image.getWidth();
        hash = hash * 31 + image.getHeight();
        hash = hash * 31 + image.getDepth();
        hash = hash * 31 + Arrays.hashCode(image.getMipMapSizes());
        hash = hash * 31 + image.getFormat().ordinal();
        hash = hash * 31 + (image.getColorSpace() == null ? 0 : image.getColorSpace().ordinal() + 1);
        ImageReference reference = new ImageReference(image);
        ImageSignature cached;
        synchronized (IMAGE_SIGNATURES) {
            ImageReference expired;
            while ((expired = (ImageReference) IMAGE_QUEUE.poll()) != null) {
                IMAGE_SIGNATURES.remove(expired);
            }
            cached = IMAGE_SIGNATURES.get(reference);
        }
        ByteBuffer data = image.getData().isEmpty() ? null : image.getData(0);
        if (cached == null || cached.data.get() != data || image.isUpdateNeeded() && !cached.dirty) {
            cached = new ImageSignature();
            cached.signature = 0xcbf29ce484222325L;
            for (ByteBuffer buffer : image.getData()) {
                if (buffer != null) {
                    ByteBuffer payload = buffer.duplicate();
                    payload.clear();
                    while (payload.hasRemaining()) {
                        cached.signature = (cached.signature ^ (payload.get() & 255)) * 0x100000001b3L;
                    }
                }
            }
            cached.data = new WeakReference<>(data);
            synchronized (IMAGE_SIGNATURES) {
                IMAGE_SIGNATURES.put(reference, cached);
            }
        }
        cached.dirty = image.isUpdateNeeded();
        return hash * 31 + cached.signature;
    }

    @Override
    public SkySettings clone() {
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
        sunLight = cloner.clone(sunLight);
        resolvedSunLight = cloner.clone(resolvedSunLight);
        color = cloner.clone(color);
        rotation = cloner.clone(rotation);
        atmosphere = cloner.clone(atmosphere);
        texture = cloner.clone(texture);
        positiveX = cloner.clone(positiveX);
        negativeX = cloner.clone(negativeX);
        positiveY = cloner.clone(positiveY);
        negativeY = cloner.clone(negativeY);
        positiveZ = cloner.clone(positiveZ);
        negativeZ = cloner.clone(negativeZ);
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        OutputCapsule capsule = exporter.getCapsule(this);
        capsule.write(sunMode, "sunMode", SunMode.Automatic);
        capsule.write(sunLight, "sunLight", null);
        capsule.write(resolvedSunLight, "resolvedSunLight", null);
        capsule.write(sunResolved, "sunResolved", false);
        capsule.write(mode, "mode", Mode.SolidColor);
        capsule.write(textureMode, "textureMode", TextureMode.Hdri);
        capsule.write(color, "color", new ColorRGBA(0.1f, 0.15f, 0.25f, 1));
        capsule.write(rotation, "rotation", new Quaternion());
        capsule.write(intensity, "intensity", 1f);
        capsule.write(atmosphere, "atmosphere", null);
        capsule.write(lutAssetPath, "lutAssetPath", null);
        capsule.write(texture, "texture", null);
        capsule.write(positiveX, "positiveX", null);
        capsule.write(negativeX, "negativeX", null);
        capsule.write(positiveY, "positiveY", null);
        capsule.write(negativeY, "negativeY", null);
        capsule.write(positiveZ, "positiveZ", null);
        capsule.write(negativeZ, "negativeZ", null);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        InputCapsule capsule = importer.getCapsule(this);
        sunMode = capsule.readEnum("sunMode", SunMode.class, SunMode.Automatic);
        sunLight = (DirectionalLight) capsule.readSavable("sunLight", null);
        resolvedSunLight = (DirectionalLight) capsule.readSavable("resolvedSunLight", null);
        sunResolved = capsule.readBoolean("sunResolved", false);
        setMode(capsule.readEnum("mode", Mode.class, Mode.SolidColor));
        setTextureMode(capsule.readEnum("textureMode", TextureMode.class, TextureMode.Hdri));
        setColor((ColorRGBA) capsule.readSavable("color", new ColorRGBA(0.1f, 0.15f, 0.25f, 1)));
        setRotation((Quaternion) capsule.readSavable("rotation", new Quaternion()));
        setIntensity(capsule.readFloat("intensity", 1f));
        setAtmosphere((AtmosphereSettings) capsule.readSavable("atmosphere", new AtmosphereSettings()));
        setLutAssetPath(capsule.readString("lutAssetPath", null));
        setTexture((Texture) capsule.readSavable("texture", null));
        setPositiveX((Texture) capsule.readSavable("positiveX", null));
        setNegativeX((Texture) capsule.readSavable("negativeX", null));
        setPositiveY((Texture) capsule.readSavable("positiveY", null));
        setNegativeY((Texture) capsule.readSavable("negativeY", null));
        setPositiveZ((Texture) capsule.readSavable("positiveZ", null));
        setNegativeZ((Texture) capsule.readSavable("negativeZ", null));
    }
}
