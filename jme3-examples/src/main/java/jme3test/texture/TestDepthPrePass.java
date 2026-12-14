package jme3test.texture;

import com.jme3.app.SimpleApplication;
import com.jme3.light.LightList;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.material.TechniqueDef;
import com.jme3.math.ColorRGBA;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.filters.CartoonEdgeFilter;
import com.jme3.post.filters.FXAAFilter;
import com.jme3.post.ssao.SSAOFilter;
import com.jme3.renderer.DepthPrePassMode;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;

/**
 * Five viewport depth policies with a resident alpha cutout, an animated
 * procedural mask, foliage and a translucent overlay. The custom WindCutout
 * definition declares SceneDepth with exactly the same world-position offset
 * and coverage as its default technique. No material registration is needed.
 * Requires desktop GL 4.3 or Vulkan. The sample cycles automatically,
 * Esc exits. OccludersOnly requires GPU Scene and does no work in this CPU
 * queue test. Run from the examples runtime classpath:
 * <pre>{@code
 * java -Dverify=true jme3test.texture.TestDepthPrePass
 * java -Dverify=true -Dvulkan=true -Dpath=TiledDeferredGPU jme3test.texture.TestDepthPrePass
 * java -Dverify=true -Dpost=true jme3test.texture.TestDepthPrePass
 * }</pre>
 * Vulkan reuses the prepared SceneDepth submission when reflection finds
 * only automatic inputs. It also tracks sampled material inputs for standard
 * depth draws. Camera, time and indirect commands stay live. Unsupported
 * inputs keep their normal material preparation. This optimization
 * requires no change to materials or to the global retained geometry option.
 * Choose the JVM options before startup. The example changes viewport modes
 * on the render thread. Omit the override on the next run to restore reuse.
 * <pre>{@code
 * // 第一步：统计符合条件的深度提交和复用次数，退出时查看 DEPTH_DRAWS。
 * java -Dverify=true -Dvulkan=true -Djme.vulkan.preparedDrawDiagnostics=true jme3test.texture.TestDepthPrePass
 * // 第二步：保留相同预绘制模式，单独关闭这项优化进行对照。
 * java -Dverify=true -Dvulkan=true -Djme.vulkan.reuseDepth=false jme3test.texture.TestDepthPrePass
 * }</pre>
 * The verification run checks which draws use depth equality and that
 * transparent geometry never enters the prepass. See ViewPort.setDepthPrePassMode.
 */
public final class TestDepthPrePass extends SimpleApplication {
    private static final DepthPrePassMode[] MODES = DepthPrePassMode.values();
    private int frame;
    private int pre;
    private int reused;
    private FilterPostProcessor filters;
    private SSAOFilter ao;
    private CartoonEdgeFilter edge;

    public static void main(String[] args) {
        TestDepthPrePass app = new TestDepthPrePass();
        AppSettings settings = new AppSettings(true);
        settings.setResolution(1600, 900);
        settings.setWindowSize(1600, 900);
        settings.setFullscreen(false);
        settings.setGpuSceneEnabled(false);
        settings.setAudioRenderer(null);
        settings.setRenderer(Boolean.getBoolean("vulkan") ? "Vulkan-1.0" : AppSettings.LWJGL_OPENGL43);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start();
    }

    @Override
    public void handleError(String message, Throwable failure) {
        if (!Boolean.getBoolean("verify")) {
            super.handleError(message, failure);
            return;
        }
        System.err.println(message);
        if (failure != null) {
            failure.printStackTrace();
        }
        System.exit(2);
    }

    @Override
    public void simpleInitApp() {
        // 第一步：选择渲染路径，使用前后重叠的普通、裁剪和混合材质。
        viewPort.setRenderPath(RenderPath.valueOf(System.getProperty("path", "Forward")));
        cam.setLocation(new com.jme3.math.Vector3f(0, 0, 5));
        cam.lookAt(com.jme3.math.Vector3f.ZERO, com.jme3.math.Vector3f.UNIT_Y);
        layer(0, ColorRGBA.Blue, false);
        layer(1, ColorRGBA.Green, false);
        layer(2, new ColorRGBA(1, 0, 0, .35f), true);
        // 自定义顶点偏移与裁剪由材质的 SceneDepth 技术负责，分类不依赖文件名。
        Material wind = tracked("MatDefs/Depth/WindCutout.j3md", 3, false);
        wind.setOpaqueMasked(true);
        strip(3, wind);
        Material leaves = tracked("Common/MatDefs/Foliage/FoliagePBRLighting.j3md", 4, false);
        leaves.setFloat("WindStrength", 0.1f);
        leaves.setFloat("AlphaDiscardThreshold", 0.4f);
        strip(4, leaves);
        strip(5, tracked("Common/MatDefs/Light/Lighting.j3md", 5, false));
        strip(6, tracked("Common/MatDefs/Light/PBRLighting.j3md", 6, false));
        rootNode.addLight(new com.jme3.light.DirectionalLight(new com.jme3.math.Vector3f(0, 0, -1)));
        if (Boolean.getBoolean("post")) {
            // 同尺寸的 SSAO 与描边共享法线，FXAA 只读取颜色。
            filters = new FilterPostProcessor(assetManager);
            ao = new SSAOFilter();
            edge = new CartoonEdgeFilter();
            filters.addFilter(ao);
            filters.addFilter(edge);
            filters.addFilter(new FXAAFilter());
            viewPort.addProcessor(filters);
        }
    }

    private void strip(int index, Material material) {
        Geometry geometry = new Geometry("Strip" + index, new Quad(0.35f, 1.5f));
        com.jme3.util.mikktspace.MikktspaceTangentGenerator.generate(geometry);
        geometry.setMaterial(material);
        geometry.setLocalTranslation((index - 5) * 0.6f, -0.75f, 1f);
        rootNode.attachChild(geometry);
    }

    private Material tracked(String definition, int index, boolean blended) {
        return new Material(assetManager, definition) {
            @Override
            public void render(Geometry geometry, LightList lights, RenderManager rm) {
                RenderState state = rm.getForcedRenderState();
                if (TechniqueDef.SCENE_DEPTH.equals(rm.getForcedTechnique())) {
                    if (blended || state.isColorWrite() || !state.isDepthWrite()) {
                        throw new AssertionError("Invalid depth draw");
                    }
                    pre |= 1 << index;
                } else if (state != null && state.getDepthFunc() == RenderState.TestFunction.Equal) {
                    if (blended || state.isDepthWrite()) {
                        throw new AssertionError("Invalid read-only depth");
                    }
                    reused |= 1 << index;
                }
                super.render(geometry, lights, rm);
            }
        };
    }

    private void layer(int index, ColorRGBA color, boolean blended) {
        Material material = tracked("Common/MatDefs/Misc/Unshaded.j3md", index, blended);
        material.setColor("Color", color);
        Geometry quad = new Geometry("Layer" + index, new Quad(3, 2));
        if (index != 0) {
            // 第二步：设置裁剪阈值与分类。启用混合后不再参与深度预绘制。
            material.setFloat("AlphaDiscardThreshold", .25f);
            material.setOpaqueMasked(blended ? Boolean.TRUE : null);
            ByteBuffer data = BufferUtils.createByteBuffer(8);
            data.putInt(-1).putInt(0).flip();
            Texture2D texture = new Texture2D(new Image(Image.Format.RGBA8, 2, 1, data,
                    com.jme3.texture.image.ColorSpace.sRGB));
            texture.setMagFilter(Texture.MagFilter.Nearest);
            material.setTexture("ColorMap", texture);
        }
        if (blended) {
            material.getAdditionalRenderState().setBlendMode(RenderState.BlendMode.Alpha);
            quad.setQueueBucket(RenderQueue.Bucket.Transparent);
        }
        quad.setMaterial(material);
        quad.setLocalTranslation(-1.5f + index * .2f, -1, index * .3f);
        rootNode.attachChild(quad);
    }

    @Override
    public void simpleUpdate(float tpf) {
        // 第三步：在帧边界切换，传入 null 恢复自动策略。
        int duration = Boolean.getBoolean("verify") ? 8 : 180;
        if (frame > 0 && Boolean.getBoolean("verify")) {
            DepthPrePassMode mode = viewPort.getDepthPrePassMode();
            if (filters != null) {
                long normalDraws = filters.getFrameGraph().getExecutedPasses().stream()
                        .filter(name -> name.endsWith(TechniqueDef.PRE_NORMAL_PASS + "/Prepare")).count();
                if (normalDraws != (ao.isApproximateNormals() && !edge.isEnabled() ? 0 : 1)
                        || filters.getDepthTexture() == null) {
                    throw new AssertionError("Unexpected shared normals/depth " + normalDraws);
                }
                ao.setApproximateNormals(frame % 4 >= 2);
                edge.setEnabled(frame % 2 == 0);
            }
            int solid = 1 | (1 << 5) | (1 << 6);
            int masked = (1 << 1) | (1 << 3) | (1 << 4);
            int expected = mode == DepthPrePassMode.OpaqueOnly ? solid
                    : mode == DepthPrePassMode.MaskedOnly ? masked
                    : mode == DepthPrePassMode.OpaqueAndMasked ? solid | masked : 0;
            if (pre != expected || reused != expected) {
                throw new AssertionError(mode + " depth=" + pre + " reused=" + reused);
            }
            if (frame == MODES.length * duration) {
                System.out.println("Verified five depth modes");
                viewPort.setDepthPrePassMode(null);
                stop();
                return;
            }
        }
        pre = 0;
        reused = 0;
        viewPort.setDepthPrePassMode(MODES[frame / duration % MODES.length]);
        frame++;
    }
}
