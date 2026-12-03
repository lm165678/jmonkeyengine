package com.jme3.foliage;

import com.jme3.app.Application;
import com.jme3.app.state.BaseAppState;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Configures shared wind; animation uses existing global Time/Tpf bindings.
 * 第一步：FoliageWindState wind = new FoliageWindState(); stateManager.attach(wind);
 * 第二步：wind.add(material); wind.setWind(new Vector3f(1, 0, 0), 0.1f, 1f, 0.35f);
 * 第三步：暂停调用 setEnabled(false)，移除材质调用 remove(material)。
 * Current/previous time use the renderer clock, so GPU Scene need not rebuild
 * material batches each frame. Disabled state freezes animation;
 * re-enabling resumes the clock from the frozen pose. Detaching stops updates and
 * retains the last material values; remove/reset explicitly to restore rest pose.
 * Call all methods on the application update thread. Register the actual shared
 * material used by an instance collection, not a detached copy.
 * Distance fading is optional: set FoliageFadeStart/End below their disabled
 * defaults to update FoliageFadeCamera from this application's main camera.
 * This optional per-material camera update can invalidate GPU Scene batches;
 * leave fading disabled when stable batching is more important than distance fade.
 */
public final class FoliageWindState extends BaseAppState {
    private final Set<Material> materials = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Vector3f direction = new Vector3f(1, 0, 0);
    private float strength;
    private float speed = 1f;
    private float gust = 0.35f;
    private float time;
    private float offset;

    public void add(Material material) {
        if (material.getMaterialDef().getMaterialParam("FoliageTime") == null) {
            throw new IllegalArgumentException("Expected a foliage material");
        }
        materials.add(material);
        configure(material);
        material.setFloat("FoliageTime", time);
        material.setFloat("FoliagePreviousTime", time);
        material.setBoolean("FoliageManualTime", !isEnabled());
        material.setFloat("FoliageTimeOffset", offset);
    }

    public void remove(Material material) {
        if (materials.remove(material)) {
            material.setFloat("FoliageTime", time);
            material.setFloat("FoliagePreviousTime", time);
            material.setBoolean("FoliageManualTime", true);
        }
    }

    public void setWind(Vector3f value, float amplitude, float frequency, float gustStrength) {
        if (value == null || !Float.isFinite(value.x) || !Float.isFinite(value.y)
                || !Float.isFinite(value.z) || !Float.isFinite(amplitude) || amplitude < 0f
                || !Float.isFinite(frequency) || frequency < 0f
                || !Float.isFinite(gustStrength) || gustStrength < 0f) {
            throw new IllegalArgumentException("Wind values must be finite and nonnegative");
        }
        direction.set(value);
        strength = amplitude;
        speed = frequency;
        gust = gustStrength;
        for (Material material : materials) {
            configure(material);
        }
    }

    private void configure(Material material) {
        material.setVector3("WindDirection", direction.clone());
        material.setFloat("WindStrength", strength);
        material.setFloat("WindSpeed", speed);
        material.setFloat("WindGust", gust);
    }

    @Override
    public void update(float tpf) {
        time = getApplication().getTimer().getTimeInSeconds() - offset;
        for (Material material : materials) {
            float start = (Float) material.getParamValue("FoliageFadeStart");
            if (start < 100000f) {
                Vector3f camera = getApplication().getCamera().getLocation();
                if (!camera.equals(material.getParamValue("FoliageFadeCamera"))) {
                    material.setVector3("FoliageFadeCamera", camera.clone());
                }
            }
        }
    }

    @Override
    protected void initialize(Application application) {
    }

    @Override
    protected void cleanup(Application application) {
        materials.clear();
    }

    @Override
    protected void onEnable() {
        offset = getApplication().getTimer().getTimeInSeconds() - time;
        for (Material material : materials) {
            material.setFloat("FoliageTimeOffset", offset);
            material.setBoolean("FoliageManualTime", false);
        }
    }

    @Override
    protected void onDisable() {
        for (Material material : materials) {
            material.setFloat("FoliageTime", time);
            material.setFloat("FoliagePreviousTime", time);
            material.setBoolean("FoliageManualTime", true);
        }
    }
}
