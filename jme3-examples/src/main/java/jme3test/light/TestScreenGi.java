package jme3test.light;

import com.jme3.app.SimpleApplication;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.*;
import com.jme3.post.FilterPostProcessor;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.deferred.SSGIFilter;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.texture.FrameBuffer;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;

/**
 * Uses a 0.53 degree directional source. Add -Dssgi.normalVariance=true to
 * exercise normal variance compensation with a synthetic mean length.
 * Run jme3test.light.TestScreenGi on GL 4.3 with eight MRTs. The camera
 * stays fixed and SSGIFilter cycles automatically, no input required.
 * This test opts into SSR Hi-Z. Set -Djme.hiz.fragment=true for fragment reduction
 * or -Dssgi.linear=true to disable Hi-Z. Deferred GI uses compute independently.
 * Force its raster fallback with -Djme.ssgi.fragment=true. Both temporal
 * switches and graph membership are checked with another filter still active.
 * The combined stage uses full resolution, other stages use half resolution.
 * Add -Dssgi.forward=true for the Forward material history path or
 * -Dssgi.mixed=true for a Forward floor under deferred lighting.
 * Verify with gradlew :jme3-examples:screenGiSmoke
 * or java -cp &lt;examples-runtime-classpath&gt; jme3test.light.TestScreenGi.
 */
public final class TestScreenGi extends SimpleApplication {
    private final SSGIFilter gi = new SSGIFilter();
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(320 * 180 * 4);
    private final long[] red = new long[8];
    private FrameBuffer target;
    private int frame;

    public static void main(String[] args) {
        var app = new TestScreenGi();
        var settings = new AppSettings(true);
        settings.setRenderer(Boolean.getBoolean("ssgi.vulkan") ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL43);
        settings.setResolution(320, 180);
        settings.setAudioRenderer(null);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        cam.setLocation(new Vector3f(0, 2.6f, 5));
        cam.lookAt(new Vector3f(0, 0.5f, 0), Vector3f.UNIT_Y);
        cam.setFrustumPerspective(55, 320f / 180, 0.1f, 100);
        // 第一步：创建灰色接收面和红色反射源。
        var floor = new Geometry("Floor", new Box(6, 0.1f, 6));
        floor.setLocalTranslation(0, -0.1f, 0);
        var material = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
        material.setColor("BaseColor", new ColorRGBA(0.55f, 0.55f, 0.55f, 1));
        material.setFloat("Roughness", 0.12f);
        material.setFloat("Metallic", 0.45f);
        if (Boolean.getBoolean("ssgi.mixed")) {
            // 地板留在不透明队列，用非默认深度比较触发逐物体 Forward 回退。
            material.getAdditionalRenderState().setDepthFunc(com.jme3.material.RenderState.TestFunction.Less);
        }
        if (Boolean.getBoolean("ssgi.normalVariance")) {
            // 第一步：模拟 SDK 导入不透明法线贴图生成的平均长度，实际 DDS 自动识别。
            var data = com.jme3.util.BufferUtils.createByteBuffer(4);
            data.put((byte) 128).put((byte) 128).put((byte) 255).put((byte) 254).flip();
            var image = new com.jme3.texture.Image(com.jme3.texture.Image.Format.RGBA8, 1, 1,
                    data, com.jme3.texture.image.ColorSpace.Linear);
            image.setNormalVariance(true);
            // 第二步：绑定法线并开启补偿。关闭 UseSpecularAA 可恢复普通材质。
            com.jme3.util.TangentBinormalGenerator.generate(floor.getMesh());
            material.setTexture("NormalMap", new com.jme3.texture.Texture2D(image));
            material.setBoolean("UseSpecularAA", true);
        }
        floor.setMaterial(material);
        rootNode.attachChild(floor);
        var box = new Geometry("Red wall", new Box(1, 1, 0.4f));
        box.setLocalTranslation(0, 1, 0);
        var paint = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        paint.setBoolean("UseMaterialColors", true);
        paint.setColor("Diffuse", ColorRGBA.Red);
        box.setMaterial(paint);
        rootNode.attachChild(box);
        // 第一步：创建方向光。第二步：设置完整角直径，零恢复原高光。
        var sun = new DirectionalLight(new Vector3f(0, -1, -1).normalizeLocal());
        sun.setSourceAngle(0.53f);
        rootNode.addLight(sun);
        // 第二步：单采样延迟视口加入统一的 SSGI 后处理。
        target = new FrameBuffer(320, 180, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
        viewPort.setOutputFrameBuffer(target);
        viewPort.setRenderPath(Boolean.getBoolean("ssgi.forward") ? RenderPath.Forward : RenderPath.TiledDeferredGPU);
        var fpp = new FilterPostProcessor(assetManager);
        fpp.setFrameBufferFormat(Image.Format.RGBA16F);
        // 第三步：测试中从历史深度计算 Hi-Z，关闭后保留普通追踪。
        gi.setHiZEnabled(!Boolean.getBoolean("ssgi.linear"));
        gi.setEnabled(false);
        fpp.addFilter(gi);
        // 保留后续滤镜，检查关闭的前置效果不会注册空节点。
        var shadows = new com.jme3.renderer.deferred.ScreenSpaceShadowFilter();
        shadows.setEnabled(false);
        fpp.addFilter(shadows);
        fpp.addFilter(new com.jme3.post.filters.FXAAFilter());
        viewPort.addProcessor(fpp);
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (++frame % 8 != 0) {
            return;
        }
        // 第四步：对比关闭、仅漫反射、仅反射、同时开启、恢复关闭。
        int stage = frame / 8 - 1;
        String graph = renderManager.getViewPortFrameGraph(viewPort).describe();
        boolean diffuse = stage == 1 || stage == 3;
        boolean reflections = stage == 2 || stage == 3 || stage == 6;
        boolean deferred = viewPort.getRenderPath() != RenderPath.Forward;
        boolean forward = !deferred || Boolean.getBoolean("ssgi.mixed");
        int denoise = gi.getDiffuseDenoisePasses();
        if (graph.contains("ForwardGather") != (forward && diffuse)
                || graph.contains("ForwardDenoise2") != (forward && diffuse && denoise >= 3)
                || graph.contains("SSGI/Trace") != (deferred && reflections)
                || graph.contains("SSGI/Gather") != (deferred && diffuse)
                || graph.contains("SSGI/Denoise") != (deferred && diffuse && denoise > 0)
                || graph.contains("SSGI/Denoise2") != (deferred && diffuse && denoise == 3)
                || graph.contains("SSGI") != (diffuse || reflections)
                || graph.contains("Screen Space Shadow")) {
            throw new AssertionError("Unexpected graph at stage " + stage + "\n" + graph);
        }
        pixels.clear();
        renderer.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA8);
        for (int i = 0; i < 320 * 75; i++) {
            red[stage] += (pixels.get(i * 4) & 255) - (pixels.get(i * 4 + 1) & 255);
        }
        System.out.println("Screen GI " + stage + " red=" + red[stage]);
        if (stage == 7) {
            if (red[1] <= red[0] || red[2] <= red[0] || red[3] <= red[0] || red[4] != red[0]
                    || red[5] != red[0] || red[6] <= red[0] || red[7] != red[0]) {
                throw new AssertionError(java.util.Arrays.toString(red));
            }
            stop();
            return;
        }
        // 第五步：两项都关闭，再单独开启反射历史，最后关闭总开关。
        // 在启用两种效果之前切换分辨率，检查旧的历史缓冲是否已失效。
        gi.setHalfResolution(stage != 2);
        gi.setDiffuseDenoisePasses(stage == 0 ? 0 : 3);
        gi.setDiffuseGI(stage == 0 || stage == 2);
        gi.setSpecularGI(stage == 1 || stage == 2 || stage == 5);
        // 第六步：分别验证漫反射和镜面反射的历史，禁用时释放对应缓冲。
        gi.setTemporalDiffuse(stage == 2);
        gi.setTemporalReflections(stage == 5);
        gi.setEnabled(stage != 3 && stage != 6);
    }

    @Override
    public void handleError(String message, Throwable error) {
        error.printStackTrace();
        System.exit(1);
    }
}
