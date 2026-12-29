package jme3test.light;

import com.jme3.app.SimpleApplication;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.ActionListener;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.light.PointLight;
import com.jme3.light.SpotLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.queue.RenderQueue.ShadowMode;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.shadow.ShadowManager;
import com.jme3.shadow.TiledShadowDebug;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Run jme3test.light.TestTiledShadows on desktop GL 4.3 or use --vulkan.
 * Press T to toggle ShadowManager.setTileBasedShadowsEnabled on the main
 * view, R to follow Render/project.properties again and M to inspect the
 * lower-left atlas independently. P switches between tetrahedral points
 * with Depth16 and cube faces with Depth32F via setTiledShadowQuality.
 * Requires sampleable depth. The tiled mode defaults off. Its single-tile
 * points require compute, SSBO vertex reads and indexed multi-draw indirect.
 * Unsupported batches retain the six point cameras.
 * Run gradlew :jme3-examples:tiledShadowSmoke for an offscreen comparison
 * on four paths, or pass --verify --vulkan to this entry point.
 */
public final class TestTiledShadows extends SimpleApplication {
    private static final RenderPath[] PATHS = {RenderPath.Forward, RenderPath.Deferred,
        RenderPath.TiledDeferredCPU, RenderPath.TiledDeferredGPU};
    private final PointLight point = new PointLight(new Vector3f(2, 4, -2), ColorRGBA.White.mult(22), 16);
    private final SpotLight spot = new SpotLight();
    private ShadowManager shadows;
    private TiledShadowDebug debug;
    private boolean verify;
    private boolean compact = true;
    private int frame;
    private byte[] reference;

    public static void main(String[] args) {
        TestTiledShadows app = new TestTiledShadows();
        app.verify = Arrays.asList(args).contains("--verify");
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(Arrays.asList(args).contains("--vulkan")
                ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setGpuSceneEnabled(true);
        settings.setResolution(800, 450);
        app.setShowSettings(false);
        app.setSettings(settings);
        app.start(app.verify ? JmeContext.Type.OffscreenSurface : JmeContext.Type.Display);
    }

    @Override
    public void simpleInitApp() {
        setDisplayStatView(false);
        setDisplayFps(false);
        cam.setLocation(new Vector3f(5, 5, -9));
        cam.lookAt(new Vector3f(0, .65f, 0), Vector3f.UNIT_Y);
        renderManager.setRenderPath(RenderPath.TiledDeferredGPU);
        // 第一步：让场景和局部光源参与阴影计算，保留各灯自己的分辨率上限。
        rootNode.setShadowMode(ShadowMode.CastAndReceive);
        point.setCastShadow(true);
        spot.setPosition(new Vector3f(-2, 6, -2));
        spot.setDirection(spot.getPosition().negate().normalizeLocal());
        spot.setColor(ColorRGBA.White.mult(42));
        spot.setSpotRange(20);
        spot.setSpotInnerAngle(.42f);
        spot.setSpotOuterAngle(.89f);
        spot.setCastShadow(true);
        rootNode.addLight(point);
        rootNode.addLight(spot);
        Material material = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
        material.setFloat("Metallic", 0f);
        material.setFloat("Roughness", .78f);
        for (int i = -1; i < 15; i++) {
            Geometry box = new Geometry("caster", i < 0 ? new Box(10, .1f, 10) : new Box(.43f, .7f, .43f));
            box.setMaterial(material);
            if (i < 0) {
                box.setLocalTranslation(0, -.1f, 0);
            } else {
                box.setLocalTranslation((i % 5 - 2) * 1.95f, .7f, (i / 5 - 1) * 2.1f);
            }
            rootNode.attachChild(box);
        }
        // 第二步：取得主视口管理器。默认跟随 assets/Render/project.properties 的 tileBasedShadows。
        shadows = renderManager.getShadowManager(viewPort);
        if (!verify) {
            // 第三步：T 临时切换，R 恢复项目值，不改灯光配置。
            inputManager.addMapping("Toggle atlas", new KeyTrigger(KeyInput.KEY_T));
            inputManager.addMapping("Project shadows", new KeyTrigger(KeyInput.KEY_R));
            // 第四步：在渲染线程切换投影及深度格式。M 查看图集，R 恢复项目开关与默认质量。
            inputManager.addMapping("Projection", new KeyTrigger(KeyInput.KEY_P));
            inputManager.addListener((ActionListener) (name, pressed, tpf) -> {
                if (pressed) {
                    if ("Project shadows".equals(name)) {
                        compact = true;
                        shadows.setTiledShadowQuality(true, true);
                        shadows.clearTileBasedShadowsOverride();
                    } else if ("Projection".equals(name)) {
                        compact = !compact;
                        shadows.setTiledShadowQuality(compact, compact);
                    } else {
                        shadows.setTileBasedShadowsEnabled(!shadows.isTileBasedShadowsEnabled());
                    }
                }
            }, "Toggle atlas", "Project shadows", "Projection");
            inputManager.addMapping("Preview atlas", new KeyTrigger(KeyInput.KEY_M));
            inputManager.addListener((ActionListener) (name, pressed, tpf) -> {
                if (pressed) {
                    setPreview(debug == null);
                }
            }, "Preview atlas");
        }
    }

    private void setPreview(boolean visible) {
        // 第四步：仅在检查图集时添加 GUI 处理器，移除后不再执行调试 Pass。
        if (visible && debug == null) {
            debug = new TiledShadowDebug(assetManager, viewPort);
            guiViewPort.addProcessor(debug);
        } else if (!visible && debug != null) {
            guiViewPort.removeProcessor(debug);
            debug = null;
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (!verify) {
            return;
        }
        int phase = frame % 12;
        if (phase == 0) {
            renderManager.setRenderPath(PATHS[frame / 12]);
        }
        shadows.setTileBasedShadowsEnabled(phase >= 2 && phase < 8);
        // Compare the same cube projections first, then change both the
        // projection and the resolution and finally restore the original.
        shadows.setTiledShadowQuality(phase >= 4, phase >= 4);
        setPreview(phase == 6 || phase == 7);
        point.getShadowSettings().setMapSize(phase == 4 || phase == 5 ? 256 : 512);
        shadows.setEnabled(phase < 10);
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (!verify) {
            return;
        }
        int phase = frame % 12;
        if (shadows.isTileBasedShadowsActive() != shadows.isTileBasedShadowsEnabled()) {
            throw new AssertionError("Unexpected fallback at " + frame + ": " + shadows.getFallbackReason());
        }
        if (phase % 2 == 1) {
            ByteBuffer image = BufferUtils.createByteBuffer(cam.getWidth() * cam.getHeight() * 4);
            renderer.readFrameBufferWithFormat(null, image, Image.Format.RGBA8);
            image.clear();
            if (phase == 1) {
                reference = new byte[image.remaining()];
                image.get(reference);
            } else {
                int changed = 0;
                for (int i = 0; i < reference.length; i += 4) {
                    for (int channel = i; channel < i + 3; channel++) {
                        int error = Math.abs((image.get(channel) & 255) - (reference[channel] & 255));
                        if (error > (phase == 9 ? 0 : 2)) {
                            changed++;
                            break;
                        }
                    }
                }
                System.out.println(PATHS[frame / 12] + " phase=" + phase + " changed=" + changed
                        + " crossLight=" + shadows.usedCrossLightDraw()
                        + " tetrahedral=" + shadows.usesTetrahedralShadows());
                boolean failed = (phase == 3 && changed > 36)
                        || (phase == 5 && (!shadows.usesTetrahedralShadows() || changed == 0))
                        || (phase != 5 && phase != 7 && shadows.usesTetrahedralShadows())
                        || (phase == 7 && changed < 5000)
                        || (phase == 9 && changed != 0)
                        || (phase == 11 && changed < 100);
                if (failed) {
                    throw new AssertionError("Shadow comparison failed at frame " + frame);
                }
            }
        }
        if (++frame == PATHS.length * 12) {
            System.out.println("Tiled shadow verification passed");
            stop();
        }
    }

    @Override
    public void handleError(String message, Throwable error) {
        if (verify) {
            error.printStackTrace();
            System.exit(1);
        } else {
            super.handleError(message, error);
        }
    }
}
