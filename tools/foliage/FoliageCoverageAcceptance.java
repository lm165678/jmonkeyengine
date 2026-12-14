package com.jme3.foliage;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.material.TechniqueDef;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.Arrays;

/** Compares actual cutout coverage of front/back shadow, normal and glow passes. */
public final class FoliageCoverageAcceptance extends SimpleApplication {
    private static final String[] PASSES = {"PreShadow", TechniqueDef.PRE_NORMAL_PASS, "Glow"};
    private final FloatBuffer depth = BufferUtils.createFloatBuffer(128 * 128);
    private FrameBuffer target;
    private Node pivot;
    private Material material;
    private boolean[] reference;
    private boolean[] staticBack;
    private int frame;

    public static void main(String[] args) {
        FoliageCoverageAcceptance app = new FoliageCoverageAcceptance();
        AppSettings settings = new AppSettings(true);
        settings.setResolution(128, 128);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setVSync(false);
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
        setDisplayFps(false);
        setDisplayStatView(false);
        renderManager.setGpuSceneEnabled(false);
        target = new FrameBuffer(128, 128, 1);
        target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        viewPort.setOutputFrameBuffer(target);
        cam.setLocation(new Vector3f(0, 0, 4));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        material = FoliageMaterials.create(assetManager, FoliageMaterials.Kind.LEAF);
        material.setColor("Emissive", ColorRGBA.White);
        ByteBuffer image = BufferUtils.createByteBuffer(4 * 4 * 4);
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                image.put((byte) 255).put((byte) 255).put((byte) 255)
                        .put((byte) (x < 2 ? 0 : 255));
            }
        }
        image.flip();
        material.setTexture("BaseColorMap", new Texture2D(new Image(Image.Format.RGBA8, 4, 4, image, ColorSpace.sRGB)));
        Geometry geometry = new Geometry("cutout", new Quad(2, 2));
        if (Boolean.getBoolean("foliage.coverage.small")) {
            FloatBuffer positions = geometry.getMesh().getFloatBuffer(com.jme3.scene.VertexBuffer.Type.Position);
            for (int i = 0; i < positions.limit(); i++) {
                positions.put(i, positions.get(i) * 10000f);
            }
            geometry.getMesh().getBuffer(com.jme3.scene.VertexBuffer.Type.Position).setUpdateNeeded();
            geometry.updateModelBound();
            geometry.setLocalScale(0.0001f);
            material.setFloat("WindHeight", 20000f);
        }
        geometry.setLocalTranslation(-1, -1, 0);
        geometry.setMaterial(material);
        pivot = new Node("orientation");
        pivot.attachChild(geometry);
        rootNode.attachChild(pivot);
    }

    @Override
    public void simpleUpdate(float tpf) {
        int stage = frame / 8;
        renderManager.setForcedTechnique(PASSES[stage % 3]);
        pivot.setLocalRotation(new com.jme3.math.Quaternion().fromAngleAxis(stage >= 3 ? FastMath.PI : 0, Vector3f.UNIT_Y));
        int regime = stage / 3;
        material.setVector3("FoliageFadeCamera", cam.getLocation());
        material.setFloat("FoliageFadeStart", regime == 2 ? 1f : regime == 3 ? 3f : 100000f);
        material.setFloat("FoliageFadeEnd", regime == 2 ? 2f : regime == 3 ? 6f : 100001f);
        material.setBoolean("FoliageManualTime", true);
        material.setFloat("FoliageTime", 0.7f);
        material.setFloat("WindStrength", regime == 4 ? 0.3f : 0f);
    }

    @Override
    public void simpleRender(com.jme3.renderer.RenderManager manager) {
        if (++frame % 8 != 0) {
            return;
        }
        renderer.setFrameBuffer(target);
        depth.clear();
        // The real shadow technique disables color writes. Compare depth coverage,
        // without changing its render state just for the test.
        org.lwjgl.opengl.GL11.glReadPixels(0, 0, 128, 128, org.lwjgl.opengl.GL11.GL_DEPTH_COMPONENT,
                org.lwjgl.opengl.GL11.GL_FLOAT, depth);
        boolean[] coverage = new boolean[128 * 128];
        int count = 0;
        for (int i = 0; i < coverage.length; i++) {
            coverage[i] = depth.get(i) < 0.999f;
            if (coverage[i]) {
                count++;
            }
        }
        int stage = frame / 8 - 1;
        if (stage / 3 == 2 ? count != 0 : count < 100 || count > 5000) {
            throw new AssertionError("Missing/uncut coverage " + stage + " pixels=" + count);
        }
        if (stage == 3) {
            staticBack = coverage;
        }
        if (stage == 12 && Arrays.equals(staticBack, coverage)) {
            throw new AssertionError("Wind did not change coverage");
        }
        if (stage % 3 == 0) {
            reference = coverage;
        } else if (!Arrays.equals(reference, coverage)) {
            throw new AssertionError("Auxiliary cutout mismatch stage=" + stage);
        }
        System.out.println("FOLIAGE_COVERAGE_PASS " + stage + " pixels=" + count);
        if (stage == 14) {
            stop();
        }
    }
}
