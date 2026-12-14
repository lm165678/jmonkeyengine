/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.texture;

import com.jme3.app.SimpleApplication;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.material.TechniqueDef;
import com.jme3.math.Vector3f;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.filters.CartoonEdgeFilter;
import com.jme3.post.filters.FXAAFilter;
import com.jme3.post.ssao.SSAOFilter;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;

/**
 * Windowed GL 4.3 or Vulkan test of FilterPostProcessor.setUseDeferredNormals.
 * Requires five floating-point attachments. Esc exits. The verification run
 * switches between ordinary normals, shared decode and unsupported surfaces.
 * No normal maps are used so both paths should agree on these flat panels.
 * With customNormals the left panel uses writeGBufferWorldNormal and the
 * right uses the GBufferWorldNormal fragment terminal. Both use a material-
 * owned lighting decoder with an automatic ID. Magenta indicates invalid
 * normal length or a clobbered material channel.
 * Run on the examples classpath with desktop natives available.
 * <pre>{@code
 * java -Dverify=true jme3test.texture.TestDeferredNormals
 * java -Dverify=true -Dvulkan=true -Dpath=TiledDeferredGPU jme3test.texture.TestDeferredNormals
 * java -Dverify=true -Dpath=Forward jme3test.texture.TestDeferredNormals
 * java -Dverify=true -DcustomNormals=true jme3test.texture.TestDeferredNormals
 * java -Dverify=true -DcustomNormals=true -Dvulkan=true -Dpath=TiledDeferredGPU jme3test.texture.TestDeferredNormals
 * }</pre>
 */
public final class TestDeferredNormals extends SimpleApplication {
    private static final boolean VERIFY = Boolean.getBoolean("verify");
    private static final boolean CUSTOM = Boolean.getBoolean("customNormals");
    private static final int WIDTH = 1600;
    private static final int HEIGHT = 900;
    private final RenderPath path = RenderPath.valueOf(System.getProperty("path", "Deferred"));
    private FilterPostProcessor filters;
    private Geometry right;
    private Material original;
    private ByteBuffer expected;
    private int frame;

    public static void main(String[] args) {
        TestDeferredNormals app = new TestDeferredNormals();
        AppSettings settings = new AppSettings(true);
        settings.setResolution(WIDTH, HEIGHT);
        settings.setWindowSize(WIDTH, HEIGHT);
        settings.setFullscreen(false);
        settings.setAudioRenderer(null);
        settings.setGpuSceneEnabled(Boolean.getBoolean("gpuScene"));
        settings.setRenderer(Boolean.getBoolean("vulkan") ? "Vulkan-1.0" : AppSettings.LWJGL_OPENGL43);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start();
    }

    @Override
    public void simpleInitApp() {
        // 第一步：同一批绘制同时包含两种法线布局。
        viewPort.setRenderPath(path);
        setDisplayFps(false);
        setDisplayStatView(false);
        flyCam.setEnabled(!VERIFY);
        cam.setLocation(new Vector3f(0, 0, 5));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        if (CUSTOM) {
            // 第一步：普通 FS 导入 CustomGBuffer.glsllib，在写完五组数据后写世界法线。
            // 节点版只需给 GBufferWorldNormal 的 worldNormal 和 gbuffer1W 接线。
            // 两份 J3MD 都声明 GBufferNormal WorldSpace，完整定义见 Materials/Tiled。
            panel(-2, "Materials/Tiled/WorldNormal.j3md", 0.4f);
            right = panel(0, "Materials/Tiled/WorldNormalNodes.j3md", -0.5f);
        } else {
            panel(-2, "Common/MatDefs/Light/Lighting.j3md", 0.4f);
            right = panel(0, "Common/MatDefs/Light/PBRLighting.j3md", -0.5f);
        }
        original = right.getMaterial();
        rootNode.addLight(new DirectionalLight(new Vector3f(0, 0, -1)));

        // 第二步：SSAO 和描边共用法线，FXAA 只读取颜色。先保留一份默认画面。
        filters = new FilterPostProcessor(assetManager);
        filters.addFilter(new SSAOFilter());
        filters.addFilter(new CartoonEdgeFilter());
        filters.addFilter(new FXAAFilter());
        filters.setUseDeferredNormals(!VERIFY);
        viewPort.addProcessor(filters);
    }

    private Geometry panel(float x, String definition, float angle) {
        Geometry geometry = new Geometry(definition, new Quad(2, 2));
        geometry.setMaterial(new Material(assetManager, definition));
        geometry.setLocalTranslation(x, -1, 0);
        geometry.rotate(0, angle, 0);
        rootNode.attachChild(geometry);
        return geometry;
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (!VERIFY) {
            return;
        }
        var passes = filters.getFrameGraph().getExecutedPasses();
        boolean decode = filters.isUseDeferredNormals() && right.getMaterial() == original
                && path != RenderPath.Forward;
        long conversions = passes.stream().filter(p -> p.endsWith("/DecodeNormals")).count();
        long draws = passes.stream().filter(p -> p.endsWith(TechniqueDef.PRE_NORMAL_PASS + "/Prepare")).count();
        if (conversions != (decode ? 1 : 0) || draws != (decode ? 0 : 1)) {
            throw new AssertionError("Unexpected normal sources in frame " + frame + " " + passes);
        }
        if (frame == 4 || frame == 10) {
            ByteBuffer image = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
            renderer.readFrameBufferWithFormat(renderer.getCurrentFrameBuffer(), image, Image.Format.RGBA8);
            if (CUSTOM && path != RenderPath.Forward) {
                int left = (HEIGHT / 2 * WIDTH + WIDTH / 2 - 100) * 4;
                int rightPixel = left + 200 * 4;
                if ((image.get(left + 1) & 255) < 16 || (image.get(rightPixel + 1) & 255) < 16
                        || (image.get(left) & 255) <= (image.get(rightPixel) & 255) + 10) {
                    throw new AssertionError("Invalid normal direction or gbuffer1.w");
                }
            }
            if (expected == null) {
                expected = image;
            } else {
                int maximum = 0;
                for (int i = 0; i < image.capacity(); i++) {
                    maximum = Math.max(maximum, Math.abs((expected.get(i) & 255) - (image.get(i) & 255)));
                }
                System.out.println("NORMAL_MAX_DELTA=" + maximum);
                if (maximum > 2) {
                    throw new AssertionError("Flat panel mismatch " + maximum);
                }
            }
        }
        // 第三步：在帧边界切换，加入无法解码的模型时自动退回几何法线。
        if (frame == 4) {
            filters.setUseDeferredNormals(true);
        } else if (frame == 10) {
            // CustomLambert uses gbuffer3 for normals and leaves gbuffer1 for ambient color.
            String incompatible = CUSTOM ? "Materials/Tiled/CustomLambert.j3md"
                    : "Common/MatDefs/Misc/Unshaded.j3md";
            right.setMaterial(new Material(assetManager, incompatible));
        } else if (frame == 14) {
            right.setMaterial(original);
        } else if (frame == 18) {
            filters.setUseDeferredNormals(false);
        } else if (frame == 22) {
            System.out.println("NORMAL_PASS " + path);
            stop();
        }
        frame++;
    }

    @Override
    public void handleError(String message, Throwable failure) {
        if (!VERIFY) {
            super.handleError(message, failure);
            return;
        }
        System.err.println(message);
        if (failure != null) {
            failure.printStackTrace();
        }
        System.exit(2);
    }
}
