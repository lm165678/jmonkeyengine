package com.jme3.commonmats.fur;

import com.jme3.anim.AnimClip;
import com.jme3.anim.AnimComposer;
import com.jme3.anim.Armature;
import com.jme3.anim.Joint;
import com.jme3.anim.SkinningControl;
import com.jme3.anim.TransformTrack;
import com.jme3.app.SimpleApplication;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.ActionListener;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.Arrays;

/**
 * Run gradlew -I jme3-common-mats/include.gradle :jme3-common-mats:furSkinDemo on desktop OpenGL 4.3.
 * H switches SkinningControl between hardware and software. F toggles fins,
 * Space toggles FurControl, Esc exits. No external character files required.
 * Run gradlew -I jme3-common-mats/include.gradle :jme3-common-mats:furSkinSmoke for the offscreen comparison.
 */
public final class FurSkinDemo extends SimpleApplication {
    private static final RenderPath[] PATHS = {RenderPath.Forward, RenderPath.Deferred,
        RenderPath.TiledDeferredCPU, RenderPath.TiledDeferredGPU};
    private static final int STEPS = 7;
    private final FurControl fur = new FurControl(24);
    private SkinningControl skin;
    private AnimComposer composer;
    private boolean verify;
    private int frame;
    private byte[] previous;
    private FurComparison comparison;

    public static void main(String[] args) {
        FurSkinDemo app = new FurSkinDemo();
        app.verify = Arrays.asList(args).contains("--verify");
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setResolution(app.verify ? 384 : 960, app.verify ? 384 : 720);
        settings.setAudioRenderer(null);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(app.verify ? JmeContext.Type.OffscreenSurface : JmeContext.Type.Display);
    }

    static Node tail() {
        // 第一步：示例生成一条有三节骨骼的尾巴。导入的角色直接复用原有骨架。
        Joint root = new Joint("Root");
        Joint mid = new Joint("Mid");
        Joint tip = new Joint("Tip");
        root.addChild(mid);
        mid.addChild(tip);
        mid.setLocalTranslation(new Vector3f(0, -0.38f, 0));
        tip.setLocalTranslation(new Vector3f(0, 0.7f, 0));
        Armature rig = new Armature(new Joint[]{root, mid, tip});
        rig.saveBindPose();
        rig.saveInitialPose();

        Mesh mesh = new Sphere(48, 32, 1f);
        FloatBuffer positions = mesh.getFloatBuffer(Type.Position);
        FloatBuffer normals = mesh.getFloatBuffer(Type.Normal);
        int count = mesh.getVertexCount();
        byte[] indices = new byte[count * 4];
        float[] weights = new float[count * 4];
        for (int i = 0; i < count; i++) {
            int p = 3 * i;
            float x = positions.get(p);
            float y = positions.get(p + 2);
            float z = -positions.get(p + 1);
            positions.put(p, 0.32f * x);
            positions.put(p + 1, y);
            positions.put(p + 2, 0.32f * z);
            normals.put(p, x);
            normals.put(p + 1, y * 0.32f);
            normals.put(p + 2, z);
            int first = y < 0 ? 0 : 1;
            float w = FastMath.clamp((y - (first == 0 ? -0.38f : 0.32f)) * 2f + 0.5f, 0f, 1f);
            indices[i * 4] = (byte) (w == 1f ? first + 1 : first);
            indices[i * 4 + 1] = (byte) (first + 1);
            weights[i * 4] = w == 1f ? 1f : 1f - w;
            weights[i * 4 + 1] = w == 1f ? 0f : w;
        }
        mesh.setBuffer(Type.BoneIndex, 4, indices);
        mesh.setBuffer(Type.BoneWeight, 4, weights);
        mesh.setMaxNumWeights(2);
        mesh.generateBindPose();
        mesh.updateBound();
        Node model = new Node("Tail");
        model.attachChild(new Geometry("Coat", mesh));
        AnimComposer animation = new AnimComposer();
        AnimClip clip = new AnimClip("Swing");
        clip.setTracks(new TransformTrack[]{swing(mid, 0.5f), swing(tip, 0.48f)});
        animation.addAnimClip(clip);
        model.addControl(animation);
        model.addControl(new SkinningControl(rig));
        return model;
    }

    private static TransformTrack swing(Joint joint, float angle) {
        Quaternion[] rotations = new Quaternion[17];
        float[] times = new float[rotations.length];
        for (int i = 0; i < times.length; i++) {
            times[i] = i / 8f;
            float turn = -angle * FastMath.sin(times[i] * FastMath.PI);
            rotations[i] = new Quaternion().fromAngleAxis(turn, Vector3f.UNIT_Z);
        }
        return new TransformTrack(joint, times, null, rotations, null);
    }

    @Override
    public void simpleInitApp() {
        Node model = tail();
        skin = model.getControl(SkinningControl.class);
        // 第二步：只替换要长毛的 Geometry 的材质并挂载控制器。
        Geometry coat = (Geometry) model.getChild("Coat");
        Material material = new Material(assetManager, FurControl.DEFINITION);
        material.setColor("BaseColor", new ColorRGBA(0.7f, 0.35f, 0.15f, 1f));
        material.setFloat("FurDensity", 115f);
        material.setFloat("FurLength", 0.16f);
        material.setVector3("FurDirection", new Vector3f(0f, -0.6f, 0f));
        coat.setMaterial(material);
        coat.addControl(fur);
        rootNode.attachChild(model);
        // 第三步：播放骨骼动画。测试模式下固定采样时间以便比较两种蒙皮。
        composer = model.getControl(AnimComposer.class);
        composer.setCurrentAction("Swing");
        rootNode.addLight(new DirectionalLight(new Vector3f(0.5f, -0.5f, -1f).normalizeLocal(),
                new ColorRGBA(6f, 6f, 6f, 1f)));
        rootNode.addLight(new DirectionalLight(new Vector3f(-1f, 0.1f, 0f).normalizeLocal(),
                new ColorRGBA(3f, 4f, 5f, 1f)));
        setDisplayFps(false);
        setDisplayStatView(false);
        viewPort.setBackgroundColor(ColorRGBA.Black);
        cam.setLocation(new Vector3f(0, 0, 3.6f));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        if (verify) {
            composer.setGlobalSpeed(0f);
            comparison = new FurComparison(cam, 3, "fur-skin.png");
        } else {
            inputManager.addMapping("Hardware", new KeyTrigger(KeyInput.KEY_H));
            inputManager.addMapping("Fins", new KeyTrigger(KeyInput.KEY_F));
            inputManager.addMapping("Coat", new KeyTrigger(KeyInput.KEY_SPACE));
            inputManager.addListener((ActionListener) (name, pressed, tpf) -> {
                if (!pressed) {
                    return;
                }
                if ("Hardware".equals(name)) {
                    skin.setHardwareSkinningPreferred(!skin.isHardwareSkinningUsed());
                } else if ("Fins".equals(name)) {
                    fur.setFinsEnabled(!fur.isFinsEnabled());
                } else {
                    fur.setEnabled(!fur.isEnabled());
                }
            }, "Hardware", "Fins", "Coat");
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (verify && frame < PATHS.length * STEPS * 4) {
            int step = frame / 4 % STEPS;
            if (frame % 4 == 0) {
                renderManager.setRenderPath(PATHS[frame / 4 / STEPS]);
                skin.setHardwareSkinningPreferred(step != 2 && step != 3);
                fur.setEnabled(step != 5);
                fur.setFinsEnabled(step != 0);
                fur.setLayers(step == 6 ? 12 : 24);
            }
            composer.setTime(step < 3 ? 0.5 : 1.5);
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (!verify || ++frame % 4 != 0) {
            return;
        }
        int step = (frame - 1) / 4 % STEPS;
        int path = (frame - 1) / 4 / STEPS;
        ByteBuffer pixels = BufferUtils.createByteBuffer(cam.getWidth() * cam.getHeight() * 4);
        renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), pixels, Image.Format.RGBA8);
        if (path == 0 && (step == 1 || step == 2 || step == 4)) {
            comparison.append(pixels);
        }
        int lit = 0;
        int changed = 0;
        int sumX = 0;
        for (int i = 0; i < pixels.capacity(); i += 4) {
            if ((pixels.get(i) & 255) > 12) {
                lit++;
                sumX += i / 4 % cam.getWidth();
            }
            if (previous != null && Math.abs((pixels.get(i) & 255) - (previous[i] & 255)) > 12) {
                changed++;
            }
        }
        float x = (float) sumX / Math.max(lit, 1) - cam.getWidth() / 2f;
        System.out.println("FUR_SKIN " + PATHS[path] + " step=" + step + " hw=" + skin.isHardwareSkinningUsed()
                + " lit=" + lit + " center=" + x + " changed=" + changed);
        if (lit < 500 || (step < 3 ? x < 10 : x > -10)
                || skin.isHardwareSkinningUsed() != (step != 2 && step != 3)
                || ((step == 2 || step == 4) && changed > lit / 50)
                || ((step == 1 || step == 5 || step == 6) && changed < 100)) {
            throw new AssertionError("Unexpected skinned coat or fin coverage");
        }
        previous = new byte[pixels.capacity()];
        pixels.rewind();
        pixels.get(previous);
        if (frame == PATHS.length * STEPS * 4) {
            System.out.println("FUR_SKIN_PASS");
            stop();
        }
    }

    @Override
    public void handleError(String message, Throwable error) {
        if (verify) {
            error.printStackTrace();
            System.exit(1);
        }
        super.handleError(message, error);
    }
}
