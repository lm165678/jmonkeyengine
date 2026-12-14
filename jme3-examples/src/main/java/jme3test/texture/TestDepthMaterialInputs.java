package jme3test.texture;

import com.jme3.app.SimpleApplication;
import com.jme3.asset.AssetManager;
import com.jme3.material.MatParamOverride;
import com.jme3.material.Material;
import com.jme3.material.Materials;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.DepthPrePassMode;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.VarType;
import com.jme3.system.AppSettings;
import com.jme3.system.NanoTimer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;

/**
 * Windowed depth regression for sampled coverage and animated vertex offsets.
 * This scene uses ordinary textures. WindCutout demonstrates a custom
 * color shader with early tests and a matching depth-only technique.
 * <pre>{@code
 * // 第一步：只在颜色技术中绑定 SCENE_DEPTH_EQUAL 并导入 SceneDepthTests.glsllib。
 * // 第二步：渲染线程上启用预绘制。无需挂载虚拟纹理。
 * viewPort.setDepthPrePassMode(DepthPrePassMode.OpaqueAndMasked);
 * // 第三步：恢复视口默认设置。硬件不支持强制提前测试时仍使用等深度比较。
 * viewPort.setDepthPrePassMode(null);
 * }</pre>
 * Requires desktop OpenGL 4.3 or Vulkan. Esc exits. Verification compares the
 * actual color buffer with and without prepass at identical animation times.
 * Run on the examples classpath with the desktop native libraries available.
 * <pre>{@code
 * java -Dverify=true jme3test.texture.TestDepthMaterialInputs
 * java -Dverify=true -Dvulkan=true -Djme.vulkan.preparedDrawDiagnostics=true jme3test.texture.TestDepthMaterialInputs
 * java -Dverify=true -Dvulkan=true -Dpath=TiledDeferredGPU jme3test.texture.TestDepthMaterialInputs
 * }</pre>
 * Vulkan can reuse tracked depth material inputs by default. Set
 * -Djme.vulkan.reuseDepthInputs=false before device creation to compare
 * with automatic-only depth reuse. Remove the override to restore it.
 * Untracked resources still render using ordinary material preparation.
 */
public final class TestDepthMaterialInputs extends SimpleApplication {
    private static final boolean VERIFY = Boolean.getBoolean("verify");
    private static final int WIDTH = 1600;
    private static final int HEIGHT = 900;
    private int frame;
    private ByteBuffer expected;
    private ByteBuffer actual;
    private Node grid;
    private final MatParamOverride cutoff = new MatParamOverride(VarType.Float, "AlphaDiscardThreshold", 0.9f);

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setResolution(WIDTH, HEIGHT);
        settings.setWindowSize(WIDTH, HEIGHT);
        settings.setFullscreen(false);
        settings.setGpuSceneEnabled(false);
        settings.setAudioRenderer(null);
        settings.setRenderer(Boolean.getBoolean("vulkan") ? "Vulkan-1.0" : AppSettings.LWJGL_OPENGL43);
        TestDepthMaterialInputs app = new TestDepthMaterialInputs();
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start();
    }

    private static Texture2D mask(boolean reverse) {
        ByteBuffer data = BufferUtils.createByteBuffer(8);
        data.putInt(reverse ? -1 : 0xffffff80);
        data.putInt(reverse ? 0xffffff80 : -1);
        data.flip();
        Texture2D mask = new Texture2D(new Image(Image.Format.RGBA8, 2, 1, data, ColorSpace.sRGB));
        mask.setMagFilter(Texture.MagFilter.Nearest);
        mask.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        return mask;
    }

    /** Create a grid shared by this check and the windowed timing tool. */
    public static Node createGrid(AssetManager assets) {
        // 第一步：普通材质与自定义位移材质交替绘制，同一着色器绑定不同纹理。
        Material first = new Material(assets, Materials.UNSHADED);
        first.setTexture("ColorMap", mask(false));
        first.setFloat("AlphaDiscardThreshold", 0.75f);
        first.setColor("Color", ColorRGBA.Red.clone());
        Material second = first.clone();
        second.setTexture("ColorMap", mask(true));
        second.setColor("Color", ColorRGBA.Blue.clone());
        Material moving = new Material(assets, "MatDefs/Depth/WindCutout.j3md");
        moving.setOpaqueMasked(true);
        moving.setFloat("Wind", 0.04f);
        Material[] variants = {first, moving, second};
        Quad quad = new Quad(0.17f, 0.17f);
        Node scene = new Node("Depth inputs");
        for (int i = 0; i < 32 * 18; ++i) {
            Geometry tile = new Geometry("Tile" + i, quad);
            tile.setMaterial(variants[i % variants.length]);
            tile.setLocalTranslation((i % 32 - 16) * 0.22f, (i / 32 - 9) * 0.22f, 0);
            scene.attachChild(tile);
        }
        return scene;
    }

    @Override
    public void simpleInitApp() {
        // 第二步：在渲染线程启用预绘制。验证时逐组固定时间并改变输入。
        setDisplayFps(false);
        setDisplayStatView(false);
        cam.setLocation(new Vector3f(0, 0, 6));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        grid = createGrid(assetManager);
        rootNode.attachChild(grid);
        viewPort.setRenderPath(RenderPath.valueOf(System.getProperty("path", "Forward")));
        viewPort.setDepthPrePassMode(DepthPrePassMode.OpaqueAndMasked);
        if (VERIFY) {
            expected = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
            actual = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
            renderManager.setTimer(new NanoTimer() {
                @Override
                public float getTimeInSeconds() {
                    return (frame / 6) * 0.19f;
                }
            });
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (!VERIFY || frame % 6 != 0) {
            return;
        }
        int phase = frame / 6;
        Geometry first = (Geometry) grid.getChild(0);
        Material material = first.getMaterial();
        if (phase == 1) {
            material.setFloat("AlphaDiscardThreshold", 0.25f);
        } else if (phase == 2) {
            material.setFloat("AlphaDiscardThreshold", 0.75f);
            material.setTexture("ColorMap", mask(true));
        } else if (phase == 3) {
            grid.addMatParamOverride(cutoff);
            ((Geometry) grid.getChild(1)).getMaterial().setFloat("Wind", -0.07f);
        } else if (phase == 4) {
            cutoff.setValue(0.25f);
            grid.move(0.02f, 0, 0);
        } else if (phase == 5) {
            grid.removeMatParamOverride(cutoff);
            first.setMaterial(((Geometry) grid.getChild(2)).getMaterial());
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (!VERIFY) {
            return;
        }
        // 第三步：预绘制首帧和复用帧与同一时间的普通绘制对照，最后恢复自动策略。
        int step = frame % 6;
        if (step == 1 || step == 2 || step == 5) {
            ByteBuffer target = step == 1 ? expected : actual;
            target.clear();
            renderer.readFrameBufferWithFormat(renderer.getCurrentFrameBuffer(), target, Image.Format.RGBA8);
            target.clear();
            if (step != 1 && !expected.equals(actual)) {
                throw new AssertionError("Depth coverage mismatch at frame " + frame);
            }
        }
        frame++;
        if (frame == 36) {
            viewPort.setDepthPrePassMode(null);
            System.out.println("DEPTH_INPUTS_PASS");
            stop();
        } else {
            viewPort.setDepthPrePassMode(frame % 6 < 2
                    ? DepthPrePassMode.Disabled : DepthPrePassMode.OpaqueAndMasked);
        }
    }
}
