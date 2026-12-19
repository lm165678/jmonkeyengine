package com.jme3.renderer;

import com.jme3.asset.AssetManager;
import com.jme3.environment.baker.IBLGLEnvBakerLight;
import com.jme3.environment.sky.SkyControl;
import com.jme3.environment.sky.SkySettings;
import com.jme3.environment.util.EnvMapUtils;
import com.jme3.light.EnvironmentLight;
import com.jme3.material.Material;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.jme3.renderer.framegraph.PackedBufferData;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.TextureCubeMap;
import com.jme3.util.BufferUtils;
import com.jme3.util.SkyFactory;
import java.nio.ByteBuffer;

/** Render-thread state for one linked sun. Never expose a partially filtered map. */
final class LiveSkyLighting {
    private static final int BYTES = 9 * 16;
    final ViewPort owner;
    final SkySettings source;
    final int size;
    final Quaternion rotation = new Quaternion();
    boolean requested;
    boolean settled;
    boolean due;
    private long lastUpdate;
    private final Vector3f lastSun = new Vector3f();
    private final Quaternion lastRotation = new Quaternion();
    private boolean observed;
    private long revision;
    private boolean refining;
    private boolean refineCycle;
    private long snapshotRevision;
    private boolean filtered;
    private boolean projected;
    private static final String[] SUN_INPUTS = {"SunDirection", "SunColor", "SunIntensity",
        "Rayleigh", "MieG", "MieCoefficient", "Turbidity"};

    private final RenderManager manager;
    private final EnvironmentLight light;
    private final Geometry background;
    private final Slice[] slots;
    private final Material project;
    private final BufferObject results = PackedBufferData.create(0);
    private final ByteBuffer bytes = BufferUtils.createByteBuffer(BYTES);
    private BufferReadback pending;
    private BufferReadback reusable;
    private int unchangedFrames;
    private Vector3f[] coefficients;
    private TextureCubeMap complete;
    private int work;
    private int mip;

    LiveSkyLighting(RenderManager manager, AssetManager assets, EnvironmentLight light, int size, ViewPort owner) {
        this.owner = owner;
        this.manager = manager;
        this.light = light;
        this.size = size;
        source = light.getEffectiveSource();
        background = (Geometry) SkyFactory.createSky(assets, source, false);
        slots = new Slice[]{new Slice(manager, assets, size), new Slice(manager, assets, size)};
        project = new Material(assets, "Common/IBLSphH/LiveSky.j3md");
        PackedBufferData.set(results, new float[BYTES / 4]);
        project.setShaderStorageBufferObject("Coefficients", results);
    }

    void observe() {
        long current = source.getRevision();
        boolean stable = observed && revision == current;
        if (!stable) {
            settled = false;
            filtered = false;
            projected = false;
        }
        // A sun animated every other frame should not trigger full-cost GGX.
        unchangedFrames = stable ? Math.min(3, unchangedFrames + 1) : 0;
        refining = unchangedFrames == 3;
        // Coalesce sub-texel steps at high frame rates only. Never throttle
        // the visible sky, large turns, first update, or stationary refinement.
        long now = System.nanoTime();
        Vector3f sun = source.getResolvedSunLight().getDirection();
        // At the center of a 90-degree face a texel spans about 2/size radians.
        float threshold = Math.min(0.008f, 1f / size);
        due = !settled && (!observed || stable || now - lastUpdate >= 8_000_000L
                || sun.distanceSquared(lastSun) >= threshold * threshold
                || !source.getRotation().equals(lastRotation));
        if (due) {
            lastUpdate = now;
            lastSun.set(sun);
            lastRotation.set(source.getRotation());
        }
        observed = true;
        revision = current;
    }

    private void bindSky(Material material, boolean physical) {
        project.setBoolean("Physical", physical);
        project.setFloat("Intensity", source.getIntensity());
        if (physical) {
            project.setTexture("SkyView", material.getTextureParam("SkyView").getTextureValue());
        } else {
            for (String name : SUN_INPUTS) {
                var param = material.getParam(name);
                project.setParam(name, param.getVarType(), param.getValue());
            }
        }
    }

    boolean update(Geometry physical) {
        Renderer renderer = manager.getRenderer();
        Camera camera = manager.getCurrentCamera();
        FrameBuffer previous = renderer.getCurrentFrameBuffer();
        try {
            if (physical == null) {
                background.getControl(SkyControl.class).applySettings();
            } else {
                background.setMaterial(physical.getMaterial());
            }

            // Project diffuse from the analytic function or physical sky-view LUT.
            // Back pressure skips obsolete samples instead of draining the GPU queue.
            if (poll() && !projected) {
                bindSky(background.getMaterial(), physical != null);
                project.dispatchCompute(manager, 1, 1, 1);
                renderer.memoryBarrier(0x2200);
                try {
                    if (reusable != null && reusable.resubmit()) {
                        pending = reusable;
                    } else {
                        if (reusable != null) {
                            reusable.close();
                        }
                        pending = renderer.requestBufferReadback(results, 0, BYTES);
                    }
                    reusable = null;
                } catch (UnsupportedOperationException unsupported) {
                    return false;
                }
                projected = true;
            }
            if (!filtered) {
                Slice target = slots[work];
                if (mip == 0) {
                    // Never restart mid-cycle. Intermittent animation must also publish maps.
                    snapshotRevision = revision;
                    refineCycle = refining;
                    background.getMaterial().setBoolean("ExcludeSunDisk", true);
                    background.setLocalRotation(rotation);
                    background.updateGeometricState();
                    target.capture(background);
                    renderer.setFrameBuffer(previous);
                }
                target.filter(mip++, refineCycle);
                if (mip == target.getSpecularIBL().getImage().getMipMapSizes().length) {
                    complete = target.getSpecularIBL();
                    work = 1 - work;
                    mip = 0;
                    filtered = refineCycle && revision == snapshotRevision;
                }
            }
            settled = filtered && projected && pending == null;
            light.setLiveSky(complete, coefficients, settled);
            return true;
        } finally {
            renderer.setFrameBuffer(previous);
            if (camera != null) {
                manager.setCamera(camera, false);
            }
        }
    }

    private boolean poll() {
        if (pending == null) {
            return true;
        }
        if (!pending.isReady()) {
            return false;
        }
        pending.read(bytes);
        reusable = pending;
        pending = null;
        Vector3f[] values = new Vector3f[9];
        for (int i = 0; i < values.length; i++) {
            int offset = i * 16;
            values[i] = new Vector3f(bytes.getFloat(offset), bytes.getFloat(offset + 4), bytes.getFloat(offset + 8));
        }
        EnvMapUtils.prepareShCoefs(values);
        coefficients = values;
        return true;
    }

    void close() {
        light.setLiveSky(null, null, false);
        if (pending != null) {
            pending.close();
        }
        if (reusable != null) {
            reusable.close();
        }
        results.dispose();
        for (Slice slot : slots) {
            slot.clean();
            slot.getEnvMap().getImage().dispose();
            slot.getSpecularIBL().getImage().dispose();
        }
    }

    private static final class Slice extends IBLGLEnvBakerLight {
        private final Geometry box = new Geometry("Live sky filter", new Box(1, 1, 1));

        Slice(RenderManager manager, AssetManager assets, int size) {
            super(manager, assets, Image.Format.RGBA16F, Image.Format.Depth, size, size);
            Material material = new Material(assets, "Common/IBL/IBLKernels.j3md");
            material.setBoolean("UseSpecularIBL", true);
            material.setBoolean("LiveSky", true);
            material.setTexture("EnvMap", envMap);
            box.setMaterial(material);
            box.updateGeometricState();
        }

        void capture(Geometry sky) {
            FrameBuffer[] faces = getEnvBakers();
            Renderer renderer = renderManager.getRenderer();
            for (int i = 0; i < faces.length; i++) {
                FrameBuffer face = faces[i];
                renderManager.setCamera(updateAndGetInternalCamera(i, face.getWidth(), face.getHeight(),
                        Vector3f.ZERO, 0.1f, 1000f), false);
                renderer.setFrameBuffer(face);
                renderer.clearBuffers(false, true, false);
                renderManager.renderGeometry(sky);
            }
            envMap.getImage().clearUpdateNeeded();
        }

        void filter(int mip, boolean refining) {
            box.getMaterial().setBoolean("LiveSky", !refining || mip == 0);
            bakeSpecularIBL(mip, roughnessFromMip(mip), box.getMaterial(), box);
        }
    }
}
