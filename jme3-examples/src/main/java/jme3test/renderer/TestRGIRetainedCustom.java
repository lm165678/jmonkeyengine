/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.light.LightList;
import com.jme3.material.Material;
import com.jme3.material.TechniqueDef;
import com.jme3.material.logic.DefaultTechniqueDefLogic;
import com.jme3.material.logic.TechniqueDrawCache;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import java.util.Arrays;

/**
 * Custom Java callback dependency and complete multi-draw replay regression.
 * Requires OpenGL4.3/Vulkan and the examples runtime classpath. Runs headlessly
 * without input controls, compares every readback and exits on any mismatch.
 * It uses ordinary .j3md Materials; the custom logic changes a color from external
 * state and emits two draws. No shader source modifications are needed.
 *
 * <pre>{@code
 * // 第一步：启用缓存，创建普通 Material；保持渲染资源归属线程不变。
 * System.setProperty("jme.vulkan.retainedGeometry", "true");
 * Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
 * material.selectTechnique("Default", renderManager);
 * // 第二步：注册自定义逻辑依赖；外部输入变化时递增版本。
 * long[] revision = {0};
 * material.getActiveTechnique().getDef().setDrawCachePolicy(
 *         TechniqueDrawCache.byRevision(() -> revision[0]));
 * // 第三步：正常渲染，矩阵由引擎更新；不要在回调中改写自动矩阵或场景状态。
 * renderManager.renderGeometry(geometry);
 * // 第四步：取消策略可恢复回调逐次执行；策略不序列化，加载后需重新注册。
 * material.getActiveTechnique().getDef().setDrawCachePolicy(null);
 * // 自动验证：java -cp <runtime-classpath> jme3test.renderer.TestRGIRetainedCustom
 * // 串行/工作线程配置分别加 -Djme.vulkan.recordingThreads=0 / =2。
 * }</pre>
 */
public final class TestRGIRetainedCustom extends SimpleApplication {
    public static void main(String[] args) {
        System.setProperty("jme.vulkan.retainedGeometry", "true");
        System.setProperty("jme.vulkan.preparedDrawDiagnostics", "true");
        TestRGIRetainedCustom app = new TestRGIRetainedCustom();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setResolution(160, 112);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        RGIInterface device = null;
        Throwable failure = null;
        try {
            getSceneServices().setEnabled(false);
            device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
            Renderer backend = (Renderer) device.getClass().getMethod("RGICreateRenderer").invoke(device);
            // Match texture interpretation and SRGB compile defines with the host.
            backend.setLinearizeSrgbImages(renderer.isLinearizeSrgbImages());
            RenderManager manager = new RenderManager(backend);
            Camera camera = new Camera(160, 112);
            camera.setFrustumPerspective(50, 160f / 112, .1f, 20);
            camera.setLocation(new Vector3f(0, .4f, 3));
            camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
            FrameBuffer reference = TestRGILightingMaterials.target();
            FrameBuffer target = TestRGILightingMaterials.target();
            Geometry geometry = new Geometry("Custom cached draws", new Box(.4f, .4f, .4f));
            Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
            material.setColor("Color", ColorRGBA.White.clone());
            geometry.setMaterial(material);
            material.selectTechnique("Default", manager);
            TechniqueDef definition = material.getActiveTechnique().getDef();
            long[] revision = {0};
            int[] calls = {0};
            ColorRGBA external = new ColorRGBA(.7f, .2f, .1f, 1);
            definition.setLogic(new DefaultTechniqueDefLogic(definition) {
                @Override
                public void render(RenderManager rm, Shader shader, Geometry source, LightList lights,
                        Material.BindUnits units) {
                    calls[0]++;
                    shader.getUniform("m_Color").setValue(VarType.Vector4, external);
                    super.render(rm, shader, source, lights, units);
                    super.render(rm, shader, source, lights, units);
                }
            });
            TechniqueDrawCache policy = TechniqueDrawCache.byRevision(() -> revision[0]);
            definition.setDrawCachePolicy(policy);
            int skipped = 0;
            for (int frame = 0; frame < 24; frame++) {
                if (frame == 4 || frame == 12) {
                    external.set(frame == 4 ? ColorRGBA.Green : ColorRGBA.Blue);
                    revision[0]++;
                }
                if (frame == 8) {
                    material.setColor("Color", ColorRGBA.Yellow.clone());
                }
                if (frame == 16 || frame == 20) {
                    definition.setDrawCachePolicy(frame == 16 ? null : policy);
                }
                geometry.setLocalTranslation(.01f * frame, 0, 0);
                geometry.updateGeometricState();
                byte[] expected = TestRGILightingMaterials.draw(renderer, renderManager, reference, camera,
                        new Geometry[]{geometry});
                byte[] actual = TestRGILightingMaterials.draw(backend, manager, target, camera, new Geometry[]{geometry});
                int before = calls[0];
                byte[] repeated = TestRGILightingMaterials.draw(backend, manager, target, camera, new Geometry[]{geometry});
                boolean hit = before == calls[0];
                if (hit != (definition.getDrawCachePolicy() != null)) {
                    throw new AssertionError("Unexpected callback reuse at frame " + frame + ": " + hit);
                }
                skipped += hit ? 1 : 0;
                if (!Arrays.equals(expected, actual) || !Arrays.equals(actual, repeated)) {
                    throw new AssertionError("Custom draw sequence mismatch at frame " + frame);
                }
                backend.postFrame();
            }
            backend.setFrameBuffer(null);
            backend.deleteFrameBuffer(target);
            renderer.setFrameBuffer(null);
            renderer.deleteFrameBuffer(reference);
            System.out.println("RGI_RETAINED_CUSTOM_OK frames=24 cachedCallbacks=" + skipped);
        } catch (Throwable problem) {
            failure = problem;
        } finally {
            if (device != null) {
                device.RGICloseResourceCommands();
            }
        }
        if (failure != null) {
            failure.printStackTrace();
            System.exit(1);
        }
        stop();
    }
}
