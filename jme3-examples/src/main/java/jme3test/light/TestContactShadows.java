package jme3test.light;

import com.jme3.app.SimpleApplication;
import com.jme3.light.DirectionalLight;
import com.jme3.light.Light;
import com.jme3.light.PointLight;
import com.jme3.light.SpotLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.post.FilterPostProcessor;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.deferred.ScreenSpaceShadowFilter;
import com.jme3.renderer.queue.RenderQueue.ShadowMode;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;

/**
 * Run jme3test.light.TestContactShadows on desktop GL 4.3. No input required.
 * gradlew :jme3-examples:contactShadowSmoke verifies the FPP gate and
 * Light.setContactShadows on three independent RGB lights with SSGI off.
 * Add -Dssgi.forward=true for Forward depth history or -Dssgi.mixed=true for a Forward floor.
 * Add -Dssgi.contactHistory=true to also verify contact rays using the
 * half-float SSGI depth history, with its color contribution disabled.
 * Use -Dssgi.vulkan=true with the Vulkan runtime to repeat on Vulkan.
 */
public final class TestContactShadows extends SimpleApplication {
    private final ScreenSpaceShadowFilter shadows = new ScreenSpaceShadowFilter();
    private final Light[] lights = {new DirectionalLight(), new PointLight(), new SpotLight()};
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(320 * 180 * 4);
    private final long[] baseline = new long[3];
    private FrameBuffer target;
    private int frame;

    public static void main(String[] args) {
        TestContactShadows app = new TestContactShadows();
        AppSettings settings = new AppSettings(true);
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
        cam.setLocation(new Vector3f(0, 3, 4));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        cam.setFrustumPerspective(50, 320f / 180, 0.1f, 50);
        target = new FrameBuffer(320, 180, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
        viewPort.setOutputFrameBuffer(target);
        viewPort.setRenderPath(Boolean.getBoolean("ssgi.forward") ? RenderPath.Forward : RenderPath.TiledDeferredGPU);

        // 第一步：在可接收阴影的地面上放一个小方块。
        Material material = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
        material.setFloat("Metallic", 0f);
        material.setFloat("Roughness", 0.9f);
        Geometry floor = new Geometry("floor", new Box(4, 0.1f, 4));
        floor.setLocalTranslation(0, -0.1f, 0);
        if (Boolean.getBoolean("ssgi.mixed")) {
            // 地板留在不透明队列，用非默认深度比较触发逐物体 Forward 回退。
            material.getAdditionalRenderState().setDepthFunc(com.jme3.material.RenderState.TestFunction.Less);
        }
        floor.setMaterial(material);
        floor.setShadowMode(ShadowMode.Receive);
        rootNode.attachChild(floor);
        Geometry block = new Geometry("block", new Box(0.3f, 0.35f, 0.4f));
        block.setLocalTranslation(0, 0.35f, 0);
        Material caster = material.clone();
        caster.getAdditionalRenderState().setDepthFunc(com.jme3.material.RenderState.TestFunction.LessOrEqual);
        block.setMaterial(caster);
        rootNode.attachChild(block);

        // 第二步：三盏灯分别写入红绿蓝，独立验证遮挡。
        Vector3f source = new Vector3f(-2, 1.5f, 0);
        ((DirectionalLight) lights[0]).setDirection(source.negate().normalizeLocal());
        ((PointLight) lights[1]).setPosition(source);
        ((PointLight) lights[1]).setRadius(10);
        SpotLight spot = (SpotLight) lights[2];
        spot.setPosition(source);
        spot.setDirection(source.negate().normalizeLocal());
        spot.setSpotRange(10);
        spot.setSpotOuterAngle(0.7f);
        lights[0].setColor(ColorRGBA.Red);
        lights[1].setColor(ColorRGBA.Green.mult(6));
        lights[2].setColor(ColorRGBA.Blue.mult(6));
        for (Light light : lights) {
            light.setCastShadow(false);
            rootNode.addLight(light);
        }
        FilterPostProcessor fpp = new FilterPostProcessor(assetManager);
        if (Boolean.getBoolean("ssgi.contactHistory")) {
            // 第一步：启用 SSGI 历史深度，但把反射强度设为零以独立检查接触阴影。
            com.jme3.renderer.deferred.SSGIFilter history = new com.jme3.renderer.deferred.SSGIFilter();
            history.setDiffuseGI(false);
            history.setSpecularGI(true);
            history.setIntensity(0f);
            fpp.addFilter(history);
        }
        fpp.addFilter(shadows);
        if (viewPort.getRenderPath() == RenderPath.Forward || Boolean.getBoolean("ssgi.mixed")) {
            // 保持相同的颜色缓冲格式，避免把切换 FPP 造成的量化差异算作逐灯串色。
            fpp.addFilter(new com.jme3.post.FrameGraphFilter("KeepFormat") {
                @Override
                protected void initFilter(com.jme3.asset.AssetManager assets, com.jme3.renderer.RenderManager rm,
                        com.jme3.renderer.ViewPort view, int width, int height) {
                }

                @Override
                protected com.jme3.renderer.framegraph.ResourceHandle<com.jme3.renderer.framegraph.RenderTarget> build(
                        com.jme3.post.FilterGraphContext context,
                        com.jme3.renderer.framegraph.ResourceHandle<com.jme3.renderer.framegraph.RenderTarget> input) {
                    return input;
                }
            });
        }
        viewPort.addProcessor(fpp);
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (++frame % 5 != 0) {
            return;
        }
        int stage = frame / 5 - 1;
        String graph = renderManager.getViewPortFrameGraph(viewPort).describe();
        boolean ssgiHistory = Boolean.getBoolean("ssgi.contactHistory");
        boolean forwardDepth = (viewPort.getRenderPath() == RenderPath.Forward || Boolean.getBoolean("ssgi.mixed"))
                && stage > 0 && stage < 4 && !ssgiHistory;
        if (graph.contains("Screen Space Shadow") != forwardDepth || graph.contains("SSGI") != ssgiHistory) {
            throw new AssertionError("Unexpected shadow graph at stage " + stage + "\n" + graph);
        }
        pixels.clear();
        renderer.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA8);
        for (int c = 0; c < lights.length; c++) {
            long sum = 0;
            for (int i = c; i < pixels.capacity(); i += 4) {
                sum += pixels.get(i) & 255;
            }
            if (stage == 0) {
                baseline[c] = sum;
            } else if (stage == c + 1 ? sum >= baseline[c] : sum != baseline[c]) {
                throw new AssertionError("Stage " + stage + " channel " + c + " " + sum + "/" + baseline[c]);
            }
        }
        // 第三步：逐灯切换，最后保留灯光设置并关闭 FPP 总开关。
        if (stage == 4) {
            System.out.println("CONTACT_SHADOW_PASS");
            stop();
            return;
        }
        for (int i = 0; i < lights.length; i++) {
            lights[i].setContactShadows(stage == i || stage == 3);
        }
        shadows.setEnabled(stage != 3);
    }

    @Override
    public void handleError(String message, Throwable error) {
        error.printStackTrace();
        System.exit(1);
    }
}
