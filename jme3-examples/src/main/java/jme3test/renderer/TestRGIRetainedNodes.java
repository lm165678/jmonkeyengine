/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.light.Light;
import com.jme3.light.SpotLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Complete retained draw regression for generated Unshaded/Lighting nodes.
 * Requires OpenGL4.3, Vulkan and the examples runtime classpath. Runs headlessly,
 * without input controls, and saves every GL/VK frame before reporting differences.
 * Uses unchanged .j3md assets and normal Material APIs. Camera, material values,
 * texture variants and lights change; every frame is repeated to verify reuse.
 * Ordinary shader selection still runs before replaying a generated shader's draws.
 * No special application registration is required for built-in node techniques.
 * rgi.retainedNodes.models selects comma-separated model names. PBRLighting nodes
 * can be diagnosed separately, but currently fail ordinary GL shader compilation
 * (missing Math_saturate); this test does not change that asset's shader logic.
 * rgi.retainedNodes.spotLights=true uses valid spot-cone inputs for a separate
 * comparison; default false keeps directional lights and any existing differences.
 *
 * <pre>{@code
 * // 第一步：在创建设备前开启早期缓存；正常加载节点材质即可。
 * System.setProperty("jme.vulkan.retainedGeometry", "true");
 * Material material = new Material(assetManager, "Common/MatDefs/Misc/UnshadedNodes.j3md");
 * // 第二步：仍在渲染资源归属线程上修改材质，变化后自动重建对应记录。
 * material.setColor("Color", ColorRGBA.Red);
 * // 第三步：将 retainedGeometry/preparedDraws 设 false 并重建设备恢复普通路径。
 * // 自动验证：分别运行普通、缓存串行、缓存并行，比较输出目录中 vk-* 文件。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIRetainedNodes --ordinary
 * java -Djme.vulkan.recordingThreads=0 -cp <runtime-classpath> jme3test.renderer.TestRGIRetainedNodes
 * java -Djme.vulkan.recordingThreads=2 -Djme.vulkan.recordingBatchDraws=1 -cp <runtime-classpath> jme3test.renderer.TestRGIRetainedNodes
 * // 输出目录：-Drgi.retainedNodes.output=build/retained-nodes-variant
 * }</pre>
 */
public final class TestRGIRetainedNodes extends SimpleApplication {
    public static void main(String[] args) {
        System.setProperty("jme.vulkan.retainedGeometry", Boolean.toString(!Arrays.asList(args).contains("--ordinary")));
        System.setProperty("jme.vulkan.preparedDrawDiagnostics", "true");
        TestRGIRetainedNodes app = new TestRGIRetainedNodes();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setResolution(160, 112);
        settings.setVSync(false);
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
            FrameBuffer reference = TestRGILightingMaterials.target();
            FrameBuffer target = TestRGILightingMaterials.target();
            Path output = Path.of(System.getProperty("rgi.retainedNodes.output", "build/rgi-retained-nodes"));
            Files.createDirectories(output);
            int mismatches = 0;
            String[] models = System.getProperty("rgi.retainedNodes.models", "Unshaded,Lighting").split(",");
            for (String model : models) {
                long initialHits = sequenceHits(device);
                Geometry geometry = new Geometry(model, new Box(.4f, .4f, .4f));
                Material material = new Material(assetManager, "Common/MatDefs/Misc/" + model + "Nodes.j3md");
                String colorName = model.equals("Unshaded") ? "Color" : model.equals("Lighting") ? "Diffuse" : "BaseColor";
                material.setColor(colorName, new ColorRGBA(.7f, .2f, .1f, 1));
                geometry.setMaterial(material);
                Light sun = light(new Vector3f(-1, -2, -3).normalizeLocal(), ColorRGBA.White);
                Light second = light(new Vector3f(1, -1, -2).normalizeLocal(), new ColorRGBA(.2f, .3f, .4f, 1));
                geometry.addLight(sun);
                geometry.addLight(new AmbientLight(new ColorRGBA(.1f, .1f, .1f, 1)));
                Texture2D texture = new Texture2D(new Image(Image.Format.RGBA8, 1, 1,
                        BufferUtils.createByteBuffer(new byte[]{80, (byte) 180, (byte) 230, (byte) 255}), ColorSpace.Linear));
                for (int frame = 0; frame < 24; frame++) {
                    camera.setLocation(new Vector3f(.02f * frame, .4f, 3));
                    camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
                    geometry.rotate(0, .03f, 0);
                    if (frame == 4) {
                        ((ColorRGBA) material.getParamValue(colorName)).set(.2f, .6f, .3f, 1);
                        // Explicit publication replaces silent mutable-value polling.
                        material.getParam(colorName).markValueUpdated();
                    }
                    if (frame == 8) {
                        geometry.addLight(second);
                        if (model.equals("Unshaded")) {
                            material.setTexture("ColorMap", texture);
                        }
                    }
                    if (frame == 12) {
                        Vector3f direction = new Vector3f(1, -2, -3).normalizeLocal();
                        if (sun instanceof SpotLight) {
                            ((SpotLight) sun).setDirection(direction);
                        } else {
                            ((DirectionalLight) sun).setDirection(direction);
                        }
                    }
                    if (frame == 16) {
                        geometry.removeLight(second);
                        if (model.equals("Unshaded")) {
                            material.clearParam("ColorMap");
                        }
                    }
                    if (frame == 20) {
                        material.setColor(colorName, new ColorRGBA(.2f, .3f, .9f, 1));
                    }
                    geometry.updateGeometricState();
                    Geometry[] objects = {geometry};
                    byte[] expected = TestRGILightingMaterials.draw(renderer, renderManager, reference, camera, objects);
                    byte[] actual = TestRGILightingMaterials.draw(backend, manager, target, camera, objects);
                    byte[] repeated = TestRGILightingMaterials.draw(backend, manager, target, camera, objects);
                    Files.write(output.resolve("gl-" + model + "-" + frame + ".rgba"), expected);
                    Files.write(output.resolve("vk-" + model + "-" + frame + ".rgba"), actual);
                    if (!Arrays.equals(actual, repeated)) {
                        throw new AssertionError("Node draw replay differs: " + model + " frame=" + frame);
                    }
                    if (!Arrays.equals(expected, actual)) {
                        mismatches++;
                    }
                    backend.postFrame();
                }
                long hits = sequenceHits(device) - initialHits;
                if (Boolean.getBoolean("jme.vulkan.retainedGeometry") && hits < 24) {
                    throw new AssertionError(model + " complete sequence not exercised: " + hits);
                }
                System.out.println("RGI_RETAINED_NODES model=" + model + " hits=" + hits);
            }
            backend.setFrameBuffer(null);
            backend.deleteFrameBuffer(target);
            renderer.setFrameBuffer(null);
            renderer.deleteFrameBuffer(reference);
            long[] recording = (long[]) device.getClass().getMethod("RGIGetRecordingStatistics").invoke(device);
            System.out.println("RETAINED_RECORDING " + Arrays.toString(recording));
            if (Integer.getInteger("jme.vulkan.recordingThreads", 2) > 0
                    && Integer.getInteger("jme.vulkan.recordingBatchDraws", 512) == 1 && recording[0] == 0) {
                throw new AssertionError("Expected actual worker recording");
            }
            if (mismatches != 0) {
                throw new AssertionError("GL/VK mismatched frames=" + mismatches + "; all captures retained");
            }
            System.out.println("RGI_RETAINED_NODES_OK frames=" + (24 * models.length));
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

    private static long sequenceHits(RGIInterface device) throws ReflectiveOperationException {
        java.lang.reflect.Field field = device.getClass().getDeclaredField("legacyAdapter");
        field.setAccessible(true);
        Object adapter = field.get(device);
        field = adapter.getClass().getDeclaredField("retainedSequenceHits");
        field.setAccessible(true);
        return field.getLong(adapter);
    }

    private static Light light(Vector3f direction, ColorRGBA color) {
        if (!Boolean.getBoolean("rgi.retainedNodes.spotLights")) {
            return new DirectionalLight(direction, color);
        }
        SpotLight light = new SpotLight();
        light.setColor(color);
        light.setDirection(direction);
        light.setPosition(direction.mult(-3));
        light.setSpotInnerAngle(.35f);
        light.setSpotOuterAngle(.8f);
        light.setSpotRange(10);
        return light;
    }

}
