package com.jme3.foliage;

import com.jme3.app.SimpleApplication;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.filters.TemporalAAFilter;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;

/** Verifies actual wind velocity on both base-pass and independent velocity paths. */
public final class FoliageMotionAcceptance extends SimpleApplication {
    private Material material;
    private TemporalAAFilter temporal;
    private int frame;
    private Geometry card;
    private final boolean legacy = Boolean.getBoolean("foliage.motion.legacy");

    public static void main(String[] args) {
        FoliageMotionAcceptance app = new FoliageMotionAcceptance();
        AppSettings settings = new AppSettings(true);
        settings.setResolution(128, 128);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setVSync(false);
        settings.setFrameRate(60);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void handleError(String message, Throwable error) {
        error.printStackTrace();
        System.exit(2);
    }

    @Override
    public void simpleInitApp() {
        renderManager.setGpuSceneEnabled(Boolean.getBoolean("foliage.motion.gpu"));
        setDisplayFps(false);
        setDisplayStatView(false);
        cam.setLocation(new Vector3f(0, 0, 4));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        material = legacy ? new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md")
                : FoliageMaterials.create(assetManager, FoliageMaterials.Kind.GRASS);
        material.setColor("BaseColor", ColorRGBA.Green);
        if (!legacy) {
            material.setFloat("WindStrength", 0.3f);
            material.setBoolean("FoliageManualTime", !Boolean.getBoolean("foliage.motion.gpu"));
        }
        Geometry geometry = new Geometry("card", new Quad(2, 2));
        geometry.setLocalTranslation(-1, -1, 0);
        geometry.setMaterial(material);
        card = geometry;
        rootNode.attachChild(geometry);
        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(Vector3f.UNIT_Z.negate());
        rootNode.addLight(sun);
        FilterPostProcessor processor = new FilterPostProcessor(assetManager);
        processor.setFrameBufferFormat(Image.Format.RGBA16F);
        temporal = new TemporalAAFilter();
        temporal.setBasePassOutputsVelocity(!Boolean.getBoolean("foliage.motion.separate"));
        processor.addFilter(temporal);
        viewPort.addProcessor(processor);
    }

    @Override
    public void simpleUpdate(float tpf) {
        float time = Math.min(frame, 64) * 0.03f;
        if (legacy) {
            card.setLocalTranslation(-1 + (float) Math.sin(time) * 0.3f, -1, 0);
        } else if (!Boolean.getBoolean("foliage.motion.gpu")) {
            material.setFloat("FoliageTime", time);
            material.setFloat("FoliagePreviousTime", Math.min(Math.max(0, frame - 1), 64) * 0.03f);
        }
        if (!legacy && Boolean.getBoolean("foliage.motion.gpu") && frame == 64) {
            float frozen = getTimer().getTimeInSeconds();
            material.setBoolean("FoliageManualTime", true);
            material.setFloat("FoliageTime", frozen);
            material.setFloat("FoliagePreviousTime", frozen);
        }
        if (frame == 32) {
            temporal.setBasePassOutputsVelocity(false);
        }
    }

    @Override
    public void simpleRender(com.jme3.renderer.RenderManager manager) {
        frame++;
        if (frame != 30 && frame != 62 && frame != 82) {
            return;
        }
        ByteBuffer data = BufferUtils.createByteBuffer(128 * 128 * 16);
        int boundTexture = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_TEXTURE_BINDING_2D);
        org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D,
                viewPort.getTemporalScene().getVelocity().getImage().getId());
        org.lwjgl.opengl.GL11.glGetTexImage(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0,
                org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_FLOAT, data);
        org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, boundTexture);
        double energy = 0;
        int valid = 0;
        for (int i = 0; i < data.capacity(); i += 16) {
            if (data.getFloat(i + 12) > 0.5f) {
                valid++;
                energy += Math.abs(data.getFloat(i)) + Math.abs(data.getFloat(i + 4));
            }
        }
        if (valid < 100 || (frame < 82 ? energy < 0.1 : energy > 0.001)) {
            throw new AssertionError("Wind velocity frame=" + frame + " valid=" + valid + " energy=" + energy);
        }
        System.out.println("FOLIAGE_MOTION_PASS frame=" + frame + " valid=" + valid + " energy=" + energy);
        if (frame == 82) {
            stop();
        }
    }
}
