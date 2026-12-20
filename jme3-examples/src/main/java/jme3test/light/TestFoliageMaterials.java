package jme3test.light;

import com.jme3.app.SimpleApplication;
import com.jme3.foliage.FoliageMaterials;
import com.jme3.foliage.FoliageWindState;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.material.TechniqueDef;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Optional, material-owned foliage shaders. Defaults to desktop OpenGL 4.3.
 * Pass {@code --vulkan} to use the Vulkan backend instead. GPU tiled mode
 * requires compute shaders and storage buffers.
 * 第一步：添加 jme3-foliage-materials 依赖，以 FoliageMaterials.create 创建叶片、草或树皮材质。
 * 第二步：设置 BaseColorMap、AlphaDiscardThreshold、WindHeight，给实际网格预留风动包围范围。
 * Z-up 导入模型还需 WindHeightAxis=UNIT_Z；WindHeight/RootHeight 使用网格本地单位。
 * 第三步：向 FoliageWindState 注册共享材质，用全局渲染时钟驱动所有实例。
 * 第四步：静态接收物可使用烘焙 Lightmap，动态接收物可绑定 GiProbeData。
 * 第五步：启用 RayFlux 时，未被上述数据覆盖的叶片自动接收视口的场。风动不会改变已烘焙的静止姿态。
 * <pre>{@code
 * // 在渲染线程临时使用已更新的 SdfGiLighting field，纹理由生产者持有。
 * var previous = viewPort.getSdfGiLighting();
 * viewPort.setSdfGiLighting(field);
 * // 验证后恢复原绑定。默认没有绑定时，材质使用原有光照。
 * viewPort.setSdfGiLighting(previous);
 * }</pre>
 * Run: gradlew :jme3-examples:runExamples -Pexample=jme3test.light.TestFoliageMaterials
 * Verification: same command with {@code --args=--verify} for OpenGL.
 * Use {@code gradlew :jme3-examples:foliageVulkanSmoke} for Vulkan so the
 * optional backend is on the classpath. No external model is required.
 * Interactive controls: ordinary fly camera; the sample shows one shared wind state.
 * Verification checks visible output on Forward/Deferred/CPU/GPU tiled paths and
 * exits nonzero on shader/lighting failure. It does not replace scene-specific GI,
 * temporal reconstruction, alpha-mask or performance acceptance.
 */
public final class TestFoliageMaterials extends SimpleApplication {
    private final boolean verify;
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(320 * 192 * 4);
    private int frame;
    private boolean usedGBuffer;

    public TestFoliageMaterials() {
        this(false);
    }

    private TestFoliageMaterials(boolean verify) {
        this.verify = verify;
    }

    public static void main(String[] args) {
        boolean verify = Arrays.asList(args).contains("--verify");
        boolean vulkan = Arrays.asList(args).contains("--vulkan");
        TestFoliageMaterials application = new TestFoliageMaterials(verify);
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(vulkan ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL43);
        settings.setResolution(verify ? 320 : 1280, verify ? 192 : 720);
        settings.setAudioRenderer(null);
        settings.setVSync(false);
        application.setSettings(settings);
        application.setShowSettings(false);
        if (verify) {
            Thread timeout = new Thread(() -> {
                try {
                    Thread.sleep(90000);
                    System.err.println("Foliage verification timed out");
                    System.exit(2);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }, "foliage-verification-timeout");
            timeout.setDaemon(true);
            timeout.start();
        }
        application.start(verify ? JmeContext.Type.OffscreenSurface : JmeContext.Type.Display);
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        cam.setLocation(new Vector3f(0, 1, 4));
        cam.lookAt(new Vector3f(0, 1, 0), Vector3f.UNIT_Y);
        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-0.2f, -0.5f, -1).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(2f));
        if (verify) {
            // Exercise the packed light source size used by the shared PBR helper.
            sun.setSourceAngle(0.53f);
        }
        rootNode.addLight(sun);
        viewPort.setGBufferObserver((batch, target) -> usedGBuffer = true);
        FoliageWindState wind = new FoliageWindState();
        stateManager.attach(wind);
        wind.setWind(Vector3f.UNIT_X, 0.1f, 1f, 0.35f);
        int index = 0;
        for (FoliageMaterials.Kind kind : FoliageMaterials.Kind.values()) {
            Material material = FoliageMaterials.create(assetManager, kind);
            material.setColor("BaseColor", new ColorRGBA(0.2f, 0.7f, 0.1f, 1));
            material.setFloat("WindHeight", 2f);
            Geometry geometry = new Geometry(kind.name(), new Quad(0.8f, 2));
            if (kind == FoliageMaterials.Kind.LEAF) {
                // Large source coordinates and a small Z-up import transform.
                var positions = geometry.getMesh().getFloatBuffer(com.jme3.scene.VertexBuffer.Type.Position);
                var normals = geometry.getMesh().getFloatBuffer(com.jme3.scene.VertexBuffer.Type.Normal);
                for (int i = 0; i < positions.limit(); i += 3) {
                    float height = positions.get(i + 1) * 10000f;
                    positions.put(i, positions.get(i) * 10000f);
                    positions.put(i + 1, 0f);
                    positions.put(i + 2, height);
                    normals.put(i, 0f);
                    normals.put(i + 1, -1f);
                    normals.put(i + 2, 0f);
                }
                geometry.getMesh().getBuffer(com.jme3.scene.VertexBuffer.Type.Position).setUpdateNeeded();
                geometry.getMesh().getBuffer(com.jme3.scene.VertexBuffer.Type.Normal).setUpdateNeeded();
                geometry.updateModelBound();
                geometry.setLocalScale(0.0001f);
                geometry.setLocalRotation(new com.jme3.math.Quaternion().fromAngleAxis(
                        -com.jme3.math.FastMath.HALF_PI, Vector3f.UNIT_X));
                material.setVector3("WindHeightAxis", Vector3f.UNIT_Z.clone());
                material.setFloat("WindHeight", 20000f);
            }
            geometry.setLocalTranslation(-1.3f + index++ * 0.9f, 0, 0);
            geometry.setMaterial(material);
            geometry.setCullHint(com.jme3.scene.Spatial.CullHint.Never);
            rootNode.attachChild(geometry);
            wind.add(material);
            if (verify) {
                material.setTexture("BaseColorMap", assetManager.loadTexture("Textures/Foliage/White.png"));
                material.setInt("FilterMode", 1);
                material.setFloat("ShadowMapSize", 512);
                material.setFloat("PCFEdge", 1f);
                for (String technique : new String[]{"PreShadow", "PostShadow", TechniqueDef.PRE_NORMAL_PASS, "Glow", "SurfaceCapture", "DeformationVelocity"}) {
                    material.selectTechnique(technique, renderManager);
                    material.preload(renderManager, geometry);
                    System.out.println("FOLIAGE_TECHNIQUE_PASS " + kind + " " + technique);
                }
                material.selectTechnique("Default", renderManager);
            }
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (verify && frame % 12 == 0) {
            RenderPath[] paths = {RenderPath.Forward, RenderPath.Deferred,
                RenderPath.TiledDeferredCPU, RenderPath.TiledDeferredGPU};
            renderManager.setRenderPath(paths[Math.min(frame / 12, 3)]);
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

    @Override
    public void simpleRender(com.jme3.renderer.RenderManager manager) {
        if (!verify || ++frame % 12 != 0) {
            return;
        }
        pixels.clear();
        renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), pixels, Image.Format.RGBA8);
        int colored = 0;
        for (int p = 0; p < pixels.capacity(); p += 4) {
            if ((pixels.get(p + 1) & 255) > 20) {
                colored++;
            }
        }
        if (colored < 200) {
            throw new AssertionError("Foliage output missing: " + colored);
        }
        if (frame > 12 && !usedGBuffer) {
            throw new AssertionError("Foliage did not use deferred GBuffer");
        }
        System.out.println("FOLIAGE_RENDER_PATH_PASS " + (frame / 12 - 1) + " pixels=" + colored);
        if (frame == 48) {
            stop();
        }
    }
}
