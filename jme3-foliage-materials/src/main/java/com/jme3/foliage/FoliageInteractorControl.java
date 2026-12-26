package com.jme3.foliage;

import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.control.AbstractControl;
import java.io.IOException;

/**
 * Contact sphere at the world origin of an actor or joint attachment.
 * Only radius and strength are authored data. The field owns motion history.
 * <pre>{@code
 * // 第一步：把交互球挂在脚部挂点上，半径使用世界单位。
 * FoliageInteractorControl foot = new FoliageInteractorControl();
 * foot.setRadius(0.28f);
 * footNode.addControl(foot);
 * // 第二步：在更新线程挂载 FoliageInteractionState。运行中增删后调用 refresh()。
 * stateManager.attach(new FoliageInteractionState());
 * // 第三步：临时关闭时保留配置，草会自然回弹。
 * foot.setEnabled(false);
 * }</pre>
 */
public final class FoliageInteractorControl extends AbstractControl {
    private float radius = 0.55f;
    private float strength = 1f;

    public float getRadius() {
        return radius;
    }

    /** Positive finite world-space radius. Defaults to 0.55. */
    public void setRadius(float value) {
        if (!Float.isFinite(value) || value <= 0f) {
            throw new IllegalArgumentException("Expected positive radius");
        }
        radius = value;
    }

    public float getStrength() {
        return strength;
    }

    /** Contact weight from zero to one. Defaults to one. */
    public void setStrength(float value) {
        if (!(value >= 0f && value <= 1f)) {
            throw new IllegalArgumentException("Strength must be in [0, 1]");
        }
        strength = value;
    }

    @Override
    protected void controlUpdate(float tpf) {
        // The state samples all attachments after world transforms are final.
    }

    @Override
    protected void controlRender(RenderManager rm, ViewPort vp) {
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        super.write(exporter);
        var out = exporter.getCapsule(this);
        out.write(radius, "radius", 0.55f);
        out.write(strength, "strength", 1f);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        super.read(importer);
        var in = importer.getCapsule(this);
        setRadius(in.readFloat("radius", 0.55f));
        setStrength(in.readFloat("strength", 1f));
    }
}
