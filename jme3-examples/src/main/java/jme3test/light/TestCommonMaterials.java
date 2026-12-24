package jme3test.light;

import com.jme3.app.SimpleApplication;
import com.jme3.commonmats.CommonMaterials;
import com.jme3.light.DirectionalLight;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Compare matte and polished metal under the same light using desktop OpenGL 4.3.
 * Run jme3test.light.TestCommonMaterials, move with WASD and mouse, exit with Esc.
 * No external assets are needed. For an offscreen check of both spheres run
 * {@code gradlew :jme3-examples:runExamples -Pexample=jme3test.light.TestCommonMaterials --args=--verify}.
 * <pre>{@code
 * // 第一步：项目添加 jme3-common-mats，在 simpleInitApp 中加载预设。
 * Material matte = assetManager.loadMaterial(CommonMaterials.MATTE);
 * // 第二步：将预设绑定到带法线的网格，并向场景添加光源。
 * geometry.setMaterial(matte);
 * rootNode.addLight(new DirectionalLight(new Vector3f(0, -1, -1).normalizeLocal()));
 * // 第三步：在应用线程切换预设，恢复时重新设置 matte。
 * geometry.setMaterial(assetManager.loadMaterial(CommonMaterials.POLISHED_METAL));
 * }</pre>
 */
public final class TestCommonMaterials extends SimpleApplication {
    private boolean verify;
    private int frames;

    public static void main(String[] args) {
        TestCommonMaterials app = new TestCommonMaterials();
        app.verify = Arrays.asList(args).contains("--verify");
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setResolution(app.verify ? 320 : 1280, app.verify ? 180 : 720);
        settings.setAudioRenderer(null);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(app.verify ? JmeContext.Type.OffscreenSurface : JmeContext.Type.Display);
    }

    @Override
    public void simpleInitApp() {
        setDisplayStatView(false);
        setDisplayFps(false);
        viewPort.setBackgroundColor(ColorRGBA.Black);
        cam.setLocation(new Vector3f(0, 0, 4));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        rootNode.addLight(new DirectionalLight(new Vector3f(0.3f, -0.5f, -1f).normalizeLocal()));
        Sphere mesh = new Sphere(48, 64, 0.8f);
        addSample(mesh, CommonMaterials.MATTE, -1f);
        addSample(mesh, CommonMaterials.POLISHED_METAL, 1f);
    }

    private void addSample(Sphere mesh, String preset, float x) {
        Geometry geometry = new Geometry(preset, mesh);
        geometry.setMaterial(assetManager.loadMaterial(preset));
        geometry.setLocalTranslation(x, 0, 0);
        rootNode.attachChild(geometry);
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (!verify || ++frames != 5) {
            return;
        }
        int width = cam.getWidth();
        ByteBuffer pixels = BufferUtils.createByteBuffer(width * cam.getHeight() * 4);
        renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), pixels, Image.Format.RGBA8);
        int[] lit = new int[2];
        for (int i = 0; i < pixels.capacity(); i += 4) {
            if ((pixels.get(i) & 255) > 20) {
                int x = (i / 4) % width;
                lit[x < width / 2 ? 0 : 1]++;
            }
        }
        if (lit[0] < 20 || lit[1] < 20) {
            throw new IllegalStateException("Missing material preview " + Arrays.toString(lit));
        }
        System.out.println("COMMON_MATERIALS_PASS " + Arrays.toString(lit));
        stop();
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
