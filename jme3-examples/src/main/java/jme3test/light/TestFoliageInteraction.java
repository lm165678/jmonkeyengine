package jme3test.light;

import com.jme3.app.SimpleApplication;
import com.jme3.foliage.FoliageInteractionState;
import com.jme3.foliage.FoliageInteractorControl;
import com.jme3.foliage.FoliageMaterials;
import com.jme3.light.DirectionalLight;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Sweeps a contact sphere across stationary grass cards. Requires desktop GL 4.3
 * or Vulkan compute. Fly camera controls, automatic motion, no model assets.
 * Run with gradlew :jme3-examples:runExamples -Pexample=jme3test.light.TestFoliageInteraction
 * or verify with gradlew :jme3-examples:foliageInteractionSmoke (Vulkan).
 * Pass --verify for offscreen GL. Verifies compression and recovery by readback.
 * 第一步：给植被设置 FoliageInteraction，顶点权重沿用风摆，底部固定。
 * 第二步：给脚部节点添加 FoliageInteractorControl，让状态在几何更新后读取世界坐标。
 * 第三步：挂载一个 FoliageInteractionState，每帧在 GPU 写入接触和回弹，保留上一帧供速度计算。
 * 第四步：禁用交互球观察恢复，卸载状态后材质继续正常风摆。
 */
public final class TestFoliageInteraction extends SimpleApplication {
    private final Node foot = new Node("Foot");
    private final FoliageInteractorControl source = new FoliageInteractorControl();
    private final FoliageInteractionState field = new FoliageInteractionState();
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(320 * 192 * 4);
    private boolean verify;
    private float time;
    private int frame;
    private com.jme3.material.Material grass;
    private Object initialMap;
    private int initial;
    private int bent;

    public static void main(String[] args) {
        var app = new TestFoliageInteraction();
        app.verify = Arrays.asList(args).contains("--verify");
        var settings = new AppSettings(true);
        settings.setRenderer(Arrays.asList(args).contains("--vulkan")
                ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL43);
        settings.setResolution(app.verify ? 320 : 1280, app.verify ? 192 : 720);
        settings.setAudioRenderer(null);
        settings.setVSync(false);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(app.verify ? JmeContext.Type.OffscreenSurface : JmeContext.Type.Display);
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        cam.setLocation(new Vector3f(0, 0.35f, 2));
        cam.lookAt(new Vector3f(0, 0.35f, 0), Vector3f.UNIT_Y);
        var sun = new DirectionalLight();
        sun.setDirection(new Vector3f(0, -1, -1).normalizeLocal());
        rootNode.addLight(sun);
        grass = FoliageMaterials.create(assetManager, FoliageMaterials.Kind.GRASS);
        grass.setColor("BaseColor", ColorRGBA.Green);
        grass.setBoolean("FoliageInteraction", true);
        grass.setFloat("InteractionPress", 0.5f);
        grass.setFloat("InteractionBend", 0.08f);
        for (int i = -12; i <= 12; i++) {
            var blade = new Geometry("Blade", new Quad(0.06f, 0.7f));
            blade.setLocalTranslation(i * 0.08f, 0, 0);
            blade.setMaterial(grass);
            rootNode.attachChild(blade);
        }
        foot.addControl(source);
        rootNode.attachChild(foot);
        stateManager.attach(field);
    }

    @Override
    public void simpleUpdate(float tpf) {
        time += tpf;
        if (!verify) {
            foot.setLocalTranslation(1.2f * (float) Math.sin(time * 2), 0.25f, 0);
            return;
        }
        frame++;
        int step = frame % 40;
        renderManager.setRenderPath(frame <= 40 ? RenderPath.Forward : RenderPath.TiledDeferredGPU);
        source.setEnabled(step >= 10 && step < 20);
        foot.setLocalTranslation(0, 0.25f, 0);
        field.update(1f / 15f);
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (!verify) {
            return;
        }
        Object binding = grass.getParamValue("FoliageContactMap");
        if (frame == 1) {
            initialMap = binding;
        }
        if (binding == null || initialMap != binding) {
            throw new AssertionError("Contact field was not bound consistently");
        }
        int step = frame % 40;
        if (step != 9 && step != 19 && step != 0) {
            return;
        }
        pixels.clear();
        renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), pixels, Image.Format.RGBA8);
        int visible = 0;
        for (int i = 0; i < pixels.capacity(); i += 4) {
            if ((pixels.get(i + 1) & 255) > (pixels.get(i) & 255) + 10) {
                visible++;
            }
        }
        if (step == 9) {
            initial = visible;
        } else if (step == 19) {
            bent = visible;
        } else {
            System.out.println(manager.getRenderPath() + " grass pixels " + initial + "/" + bent + "/" + visible);
            if (initial < 200 || bent >= initial * 0.96 || bent == 0 || Math.abs(visible - initial) > initial * 0.03) {
                throw new AssertionError("Contact or recovery failed");
            }
            if (frame == 80) {
                field.setEnabled(false);
                if (grass.getParam("FoliageContactMap") != null) {
                    throw new AssertionError("Stale contact texture");
                }
                System.out.println("FOLIAGE_INTERACTION_PASS");
                stop();
            }
        }
    }

    @Override
    public void handleError(String message, Throwable error) {
        if (verify) {
            error.printStackTrace();
            System.exit(2);
        }
        super.handleError(message, error);
    }
}
