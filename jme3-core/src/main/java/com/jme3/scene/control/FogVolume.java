package com.jme3.scene.control;

import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.util.clone.Cloner;
import java.io.IOException;
import java.util.Objects;

/**
 * Adds participating media within the attached spatial's transformed unit box
 * or ellipsoid. Scale sets half extents, and rotation applies to the whole volume.
 * Overlapping volumes add extinction and scattering. No geometry is required.
 * Make changes on the application thread. A disabled control contributes no fog.
 * <pre>{@code
 * // 第一步：开启场景 WorldSettings 的体积雾。可把全局密度设为 0。
 * settings.setVolumetricFogEnabled(true);
 * // 第二步：添加局部雾体积，节点缩放表示各轴半径。
 * Node mist = new Node("Under the bridge");
 * mist.setLocalTranslation(0f, 0.6f, 0f);
 * mist.setLocalScale(5f, 0.8f, 3f);
 * FogVolume volume = new FogVolume();
 * volume.setShape(FogVolume.Shape.Ellipsoid);
 * volume.setDensity(0.12f);
 * mist.addControl(volume);
 * rootNode.attachChild(mist);
 * // 第三步：保存场景即可持久化，禁用组件可暂时移除局部雾。
 * volume.setEnabled(false);
 * }</pre>
 */
public final class FogVolume extends AbstractControl {
    /** Local-space support of the fog. */
    public enum Shape {
        Box,
        Ellipsoid
    }

    private Shape shape = Shape.Box;
    private float density = 0.08f;
    private float edgeFade = 0.2f;
    private ColorRGBA color = ColorRGBA.White.clone();

    /** @return the volume shape, default Box */
    public Shape getShape() {
        return shape;
    }

    /** @param shape the local shape to transform with the spatial */
    public void setShape(Shape shape) {
        this.shape = Objects.requireNonNull(shape);
    }

    /** @return peak extinction in inverse world units, default 0.08 */
    public float getDensity() {
        return density;
    }

    /** @param density finite nonnegative peak extinction in inverse world units */
    public void setDensity(float density) {
        if (!Float.isFinite(density) || density < 0f) {
            throw new IllegalArgumentException("Fog volume density must be finite and nonnegative");
        }
        this.density = density;
    }

    /** @return the width of the edge transition as a fraction of the radius, default 0.2 */
    public float getEdgeFade() {
        return edgeFade;
    }

    /** @param fraction width of the edge transition, between 0 and 1 */
    public void setEdgeFade(float fraction) {
        edgeFade = unit(fraction);
    }

    /** @return a copy of the linear scattering albedo, default white */
    public ColorRGBA getColor() {
        return getColor(new ColorRGBA());
    }

    /** @param store destination color
     *  @return the destination with the linear scattering albedo */
    public ColorRGBA getColor(ColorRGBA store) {
        return store.set(color);
    }

    /** @param color linear scattering albedo with RGB channels between 0 and 1 */
    public void setColor(ColorRGBA color) {
        this.color.set(unit(color.r), unit(color.g), unit(color.b), 1f);
    }

    private static float unit(float value) {
        if (!Float.isFinite(value) || value < 0f || value > 1f) {
            throw new IllegalArgumentException("Fog volume value must be between zero and one");
        }
        return value;
    }

    @Override
    protected void controlUpdate(float tpf) {
    }

    @Override
    protected void controlRender(RenderManager renderManager, ViewPort viewPort) {
    }

    @Override
    public void cloneFields(Cloner cloner, Object original) {
        super.cloneFields(cloner, original);
        color = cloner.clone(color);
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        super.write(exporter);
        var out = exporter.getCapsule(this);
        out.write(shape, "shape", Shape.Box);
        out.write(density, "density", 0.08f);
        out.write(edgeFade, "edgeFade", 0.2f);
        out.write(color, "color", ColorRGBA.White);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        super.read(importer);
        var in = importer.getCapsule(this);
        try {
            setShape(in.readEnum("shape", Shape.class, Shape.Box));
            setDensity(in.readFloat("density", 0.08f));
            setEdgeFade(in.readFloat("edgeFade", 0.2f));
            setColor((ColorRGBA) in.readSavable("color", ColorRGBA.White));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid fog volume", invalid);
        }
    }
}
