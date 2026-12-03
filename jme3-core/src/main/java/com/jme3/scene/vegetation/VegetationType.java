package com.jme3.scene.vegetation;

import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.export.Savable;
import java.io.IOException;
import java.util.UUID;

/**
 * Immutable vegetation brush/type asset, independent of terrain and world cells.
 * Density is instances per square world unit; spacing is horizontal center spacing
 * within this type. Height/slope tests use the hit surface in world coordinates.
 * A nonempty surface tag requires matching {@code jme.vegetation.surface} user data
 * on the hit geometry or one of its ancestors. Empty tags allow any surface.
 * <pre>{@code
 * // 第一步：为普通 J3O 模型定义类型；默认同时允许地形与普通网格表面。
 * VegetationType grass = VegetationType.defaults("Grass", "Models/Grass.j3o");
 * // 第二步：编辑时用 withSettings 创建同一稳定 ID 的新配置。
 * VegetationType edited = grass.withSettings(.5f, .8f, .7f, 1.3f,
 *         0, 45, -1000, 1000, true, true, true, "ground");
 * // 第三步：在工作线程保存到专用类型文件；运行时集合内也保存配置快照。
 * BinaryExporter.getInstance().save(edited, typeFile);
 * // 第四步：工作线程用独立 BinaryImporter 严格读取，而不是按模型打开。
 * BinaryImporter reader = new BinaryImporter();
 * reader.setFailOnReadError(true);
 * VegetationType restored = (VegetationType) reader.load(typeFile);
 * }</pre>
 * Models must use materials supporting ordinary instancing. Type assets do not
 * contain model geometry, physics bodies or shader state. Defaults: density.1,
 * spacing1, uniform scale[.8,1.2], slope[0,45], height[-1e6,1e6], align to surface.
 */
public final class VegetationType implements Savable {
    public static final String SURFACE_TAG = "jme.vegetation.surface";
    private String id;
    private String name;
    private String model;
    private float density;
    private float minimumSpacing;
    private float minimumScale;
    private float maximumScale;
    private float minimumSlope;
    private float maximumSlope;
    private float minimumHeight;
    private float maximumHeight;
    private boolean alignToNormal;
    private boolean terrainSurfaces;
    private boolean meshSurfaces;
    private String surfaceTag;
    private boolean collisionEnabled;

    /** Serialization only. */
    public VegetationType() {
    }

    private VegetationType(String id, String name, String model, float density, float spacing,
            float minScale, float maxScale, float minSlope, float maxSlope, float minHeight,
            float maxHeight, boolean align, boolean terrain, boolean meshes, String tag) {
        this.id = id;
        this.name = name;
        this.model = model;
        this.density = density;
        minimumSpacing = spacing;
        minimumScale = minScale;
        maximumScale = maxScale;
        minimumSlope = minSlope;
        maximumSlope = maxSlope;
        minimumHeight = minHeight;
        maximumHeight = maxHeight;
        alignToNormal = align;
        terrainSurfaces = terrain;
        meshSurfaces = meshes;
        surfaceTag = tag;
        validate();
    }

    public static VegetationType defaults(String name, String model) {
        return new VegetationType(UUID.randomUUID().toString(), name, model, .1f, 1, .8f, 1.2f,
                0, 45, -1_000_000, 1_000_000, true, true, true, "");
    }

    /** Returns a revised configuration with the same stable type ID, name and model. */
    public VegetationType withSettings(float density, float spacing, float minScale, float maxScale,
            float minSlope, float maxSlope, float minHeight, float maxHeight, boolean align,
            boolean terrain, boolean meshes, String tag) {
        VegetationType result = new VegetationType(id, name, model, density, spacing, minScale, maxScale,
                minSlope, maxSlope, minHeight, maxHeight, align, terrain, meshes, tag);
        result.collisionEnabled = collisionEnabled;
        return result;
    }

    /** Renames the display label while retaining stable identity, model and brush settings. */
    public VegetationType withName(String name) {
        VegetationType result = new VegetationType(id, name, model, density, minimumSpacing, minimumScale, maximumScale,
                minimumSlope, maximumSlope, minimumHeight, maximumHeight, alignToNormal, terrainSurfaces, meshSurfaces, surfaceTag);
        result.collisionEnabled = collisionEnabled;
        return result;
    }

    /**
     * Changes the collision policy for future brush strokes, not existing placements.
     * Disabled by default, including legacy assets. Physics registration follows the
     * ordinary Bullet scene lifecycle described in VegetationCollisionNode.
     * <pre>{@code
     * // 第一步：添加模型时，为之后刷出的实例启用独立静态碰撞。
     * VegetationType trees = VegetationType.defaults("Trees", "Models/Tree.j3o")
     *         .withCollisionEnabled(true);
     * // 第二步：编辑器保存类型并刷实例，运行时注册整个场景到物理空间。
     * // 第三步：关闭只影响后续笔画，不删除旧实例的碰撞数据。
     * }</pre>
     * @param enabled whether new placements include collision proxies
     * @return revised immutable configuration
     */
    public VegetationType withCollisionEnabled(boolean enabled) {
        VegetationType result = withName(name);
        result.collisionEnabled = enabled;
        return result;
    }

    /** @return whether newly painted instances include independent static collisions */
    public boolean isCollisionEnabled() {
        return collisionEnabled;
    }

    private void validate() {
        if (id == null || id.isBlank() || name == null || name.isBlank() || name.length() > 256
                || model == null || !model.toLowerCase(java.util.Locale.ROOT).endsWith(".j3o")
                || model.startsWith("/") || model.contains("..") || model.contains(":") || model.contains("\\")
                || surfaceTag == null || surfaceTag.length() > 256 || !Float.isFinite(density) || density <= 0 || density > 1000
                || !Float.isFinite(minimumSpacing) || minimumSpacing < .01f || minimumSpacing > 100_000
                || !Float.isFinite(minimumScale) || !Float.isFinite(maximumScale) || minimumScale <= 0 || maximumScale < minimumScale || maximumScale > 100_000
                || !Float.isFinite(minimumSlope) || !Float.isFinite(maximumSlope) || minimumSlope < 0 || maximumSlope > 90 || maximumSlope < minimumSlope
                || !Float.isFinite(minimumHeight) || !Float.isFinite(maximumHeight) || maximumHeight < minimumHeight
                || !terrainSurfaces && !meshSurfaces) {
            throw new IllegalArgumentException("Invalid vegetation type settings");
        }
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getModel() {
        return model;
    }

    public float getDensity() {
        return density;
    }

    public float getMinimumSpacing() {
        return minimumSpacing;
    }

    public float getMinimumScale() {
        return minimumScale;
    }

    public float getMaximumScale() {
        return maximumScale;
    }

    public float getMinimumSlope() {
        return minimumSlope;
    }

    public float getMaximumSlope() {
        return maximumSlope;
    }

    public float getMinimumHeight() {
        return minimumHeight;
    }

    public float getMaximumHeight() {
        return maximumHeight;
    }

    public boolean isAlignToNormal() {
        return alignToNormal;
    }

    public boolean isTerrainSurfaces() {
        return terrainSurfaces;
    }

    public boolean isMeshSurfaces() {
        return meshSurfaces;
    }

    public String getSurfaceTag() {
        return surfaceTag;
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        validate();
        var capsule = exporter.getCapsule(this);
        capsule.write(id, "id", null);
        capsule.write(name, "name", null);
        capsule.write(model, "model", null);
        capsule.write(density, "density", .1f);
        capsule.write(minimumSpacing, "spacing", 1);
        capsule.write(minimumScale, "minScale", .8f);
        capsule.write(maximumScale, "maxScale", 1.2f);
        capsule.write(minimumSlope, "minSlope", 0);
        capsule.write(maximumSlope, "maxSlope", 45);
        capsule.write(minimumHeight, "minHeight", -1_000_000);
        capsule.write(maximumHeight, "maxHeight", 1_000_000);
        capsule.write(alignToNormal, "align", true);
        capsule.write(terrainSurfaces, "terrain", true);
        capsule.write(meshSurfaces, "meshes", true);
        capsule.write(surfaceTag, "surfaceTag", "");
        capsule.write(collisionEnabled, "collisionEnabled", false);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        var capsule = importer.getCapsule(this);
        id = capsule.readString("id", null);
        name = capsule.readString("name", null);
        model = capsule.readString("model", null);
        density = capsule.readFloat("density", .1f);
        minimumSpacing = capsule.readFloat("spacing", 1);
        minimumScale = capsule.readFloat("minScale", .8f);
        maximumScale = capsule.readFloat("maxScale", 1.2f);
        minimumSlope = capsule.readFloat("minSlope", 0);
        maximumSlope = capsule.readFloat("maxSlope", 45);
        minimumHeight = capsule.readFloat("minHeight", -1_000_000);
        maximumHeight = capsule.readFloat("maxHeight", 1_000_000);
        alignToNormal = capsule.readBoolean("align", true);
        terrainSurfaces = capsule.readBoolean("terrain", true);
        meshSurfaces = capsule.readBoolean("meshes", true);
        surfaceTag = capsule.readString("surfaceTag", "");
        collisionEnabled = capsule.readBoolean("collisionEnabled", false);
        try {
            validate();
        } catch (IllegalArgumentException failure) {
            throw new IOException("Invalid vegetation type", failure);
        }
    }
}
