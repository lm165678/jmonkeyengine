package com.jme3.commonmats.fur;

import com.jme3.app.SimpleApplication;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.ActionListener;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.deferred.SdfGiLighting;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Standalone OpenGL 4.3 comparison. Run gradlew -I jme3-common-mats/include.gradle :jme3-common-mats:furDemo.
 * WASD and mouse move the camera. F toggles fins, G toggles a synthetic
 * green RayFlux field, Space toggles the coat, Esc exits.
 * Run gradlew -I jme3-common-mats/include.gradle :jme3-common-mats:furSmoke for offscreen pixel comparisons.
 * The field tests receiver shading independently of the GI producer.
 * <pre>{@code
 * // 第一步：用 FurControl.DEFINITION 加载 PBR 毛发材质。
 * // 第二步：设置 FurLength 和 FurDensity，绑定 FurControl。
 * // 第三步：实际游戏由 RayFlux 处理器提供光场，无需安装测试纹理。
 * }</pre>
 */
public final class FurDemo extends SimpleApplication {
    private static final RenderPath[] PATHS = {RenderPath.Forward, RenderPath.Deferred,
        RenderPath.TiledDeferredCPU, RenderPath.TiledDeferredGPU};
    private final FurControl fur = new FurControl(24);
    private boolean verify;
    private SdfGiLighting field;
    private int frame;
    private int basePixels;
    private byte[] support;
    private FurComparison comparison;
    private byte[] shells;
    private byte[] coat;

    public static void main(String[] args) {
        FurDemo app = new FurDemo();
        app.verify = Arrays.asList(args).contains("--verify");
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setResolution(app.verify ? 448 : 1280, app.verify ? 416 : 720);
        settings.setAudioRenderer(null);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(app.verify ? JmeContext.Type.OffscreenSurface : JmeContext.Type.Display);
    }

    private static Texture2D constant(int size, float r, float g, float b, float a) {
        ByteBuffer pixels = BufferUtils.createByteBuffer(size * size * 16);
        for (int i = 0; i < size * size; i++) {
            pixels.putFloat(r).putFloat(g).putFloat(b).putFloat(a);
        }
        pixels.flip();
        Texture2D map = new Texture2D(size, size, Image.Format.RGBA32F);
        map.getImage().setData(pixels);
        map.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        return map;
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        viewPort.setBackgroundColor(ColorRGBA.Black);
        cam.setLocation(new Vector3f(0, 0, 3.6f));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        Material material = new Material(assetManager, FurControl.DEFINITION);
        material.setColor("BaseColor", new ColorRGBA(0.64f, 0.33f, 0.14f, 1f));
        material.setFloat("FurDensity", 216f);
        material.setFloat("FurThickness", 0.39f);
        material.setFloat("FurLength", 0.145f);
        material.setVector3("FurDirection", new Vector3f(0.35f, 0f, 0.95f));
        Geometry ball = new Geometry("Fur", new Sphere(32, 48, 1f));
        ball.rotate(com.jme3.math.FastMath.HALF_PI, 0f, 0f);
        ball.setMaterial(material);
        ball.addControl(fur);
        rootNode.attachChild(ball);
        rootNode.addLight(new DirectionalLight(new Vector3f(0.4f, -0.6f, -1f).normalizeLocal(),
                new ColorRGBA(6f, 6f, 6f, 1f)));
        rootNode.addLight(new DirectionalLight(new Vector3f(-1f, 0.2f, 0.1f).normalizeLocal(),
                new ColorRGBA(4f, 5f, 6f, 1f)));
        if (verify) {
            material.setTexture("FurNoise", constant(4, 0.9f, 1f, 0f, 1f));
            material.setTexture("BaseColorMap", constant(4, 1f, 1f, 1f, 1f));
            material.setFloat("AlphaDiscardThreshold", 0.5f);
            for (String pass : new String[]{"SceneDepth", "PreShadow", "PreNormalPass",
                    "SurfaceCapture", "Voxelization", "Default"}) {
                material.selectTechnique(pass, renderManager);
                material.preload(renderManager, ball);
            }
            material.clearParam("FurNoise");
            material.clearParam("BaseColorMap");
            material.clearParam("AlphaDiscardThreshold");
        }
        field = new SdfGiLighting(constant(512, 0f, 0.35f, 0f, 0f),
                constant(512, 10f, 101f, 0f, 0f), constant(64, 0f, 0f, 0f, 1f),
                new Vector3f[]{new Vector3f(-8, -8, -8)}, 1f, 2f, 0.2f, 0);
        if (!verify) {
            inputManager.addMapping("Fins", new KeyTrigger(KeyInput.KEY_F));
            inputManager.addMapping("Field", new KeyTrigger(KeyInput.KEY_G));
            inputManager.addMapping("Coat", new KeyTrigger(KeyInput.KEY_SPACE));
            inputManager.addListener((ActionListener) (name, pressed, tpf) -> {
                if (pressed) {
                    if ("Fins".equals(name)) {
                        fur.setFinsEnabled(!fur.isFinsEnabled());
                    } else if ("Coat".equals(name)) {
                        fur.setEnabled(!fur.isEnabled());
                    } else {
                        viewPort.setSdfGiLighting(viewPort.getSdfGiLighting() == null ? field : null);
                    }
                }
            }, "Fins", "Field", "Coat");
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (verify && frame % 4 == 0 && frame < PATHS.length * 16) {
            int phase = frame / 4 % 4;
            renderManager.setRenderPath(PATHS[frame / 16]);
            fur.setEnabled(phase != 0);
            fur.setFinsEnabled(phase >= 2);
            viewPort.setSdfGiLighting(phase == 3 ? field : null);
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (!verify || ++frame % 4 != 0) {
            return;
        }
        ByteBuffer buffer = BufferUtils.createByteBuffer(cam.getWidth() * cam.getHeight() * 4);
        renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), buffer, Image.Format.RGBA8);
        byte[] pixels = new byte[buffer.capacity()];
        buffer.rewind();
        buffer.get(pixels);
        int phase = (frame - 1) / 4 % 4;
        int lit = 0;
        int changed = 0;
        for (int i = 0; i < pixels.length; i += 4) {
            if ((pixels[i] & 255) > 8) {
                lit++;
            }
            if (phase == 2 && pixels[i] != shells[i]) {
                changed++;
            }
            if (phase == 3 && (support[i] & 255) <= 8 && (coat[i] & 255) > 8
                    && (pixels[i + 1] & 255) > (coat[i + 1] & 255) + 5) {
                changed++;
            }
        }
        if (frame <= 16) {
            if (phase == 0) {
                comparison = new FurComparison(cam, 4, "fur-comparison.png");
            }
            comparison.append(ByteBuffer.wrap(pixels));
        }
        System.out.println("FUR_CHECK " + PATHS[(frame - 1) / 16] + " phase=" + phase
                + " lit=" + lit + " changed=" + changed);
        if (phase == 0) {
            basePixels = lit;
            support = pixels;
        } else if (phase == 1) {
            shells = pixels;
        } else if (phase == 2) {
            coat = pixels;
        }
        if (lit < 500 || (phase == 1 && lit < basePixels + 100)
                || (phase == 2 && changed < 10) || (phase == 3 && changed < 500)) {
            throw new AssertionError("Fur coverage or GI response missing");
        }
        if (frame == PATHS.length * 16) {
            System.out.println("FUR_RAYFLUX_PASS");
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
