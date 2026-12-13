/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.material.MatParamOverride;
import com.jme3.material.TechniqueDef;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.shader.VarType;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Complete draw-sequence cache regression using unchanged Lighting/PBRLighting.
 * Requires OpenGL4.3, Vulkan and the examples runtime classpath. Main has no
 * controls. Two materials share each program while matrices/lights change;
 * edits, textures, overrides, shader variants and multiple light batches must
 * produce identical GL/VK frames. Preparation remains on the owner thread.
 * Each frame recreates equal material parameter bindings in reverse order to
 * exercise scoped restore/rebind without suppressing actual value changes.
 * Each edited frame is rendered twice to verify complete sequence reuse as well
 * as dependency invalidation, including callbacks producing multiple light draws.
 * Select Lighting's mode with rgi.retainedLighting.lightMode=SinglePass,
 * MultiPass or StaticPass (default SinglePass); PBR keeps its built-in mode.
 * The diagnostic saves all frames before reporting any GL/VK mismatch. Compare
 * vk-* captures with an --ordinary run to distinguish cache regressions from
 * pre-existing backend differences. Small GL/VK differences are still failures.
 * Set rgi.retainedLighting.environment=true to include mutable sky SH, reflection
 * probe position/readiness and environment-image replacement in the same suite.
 * For actual worker dispatch in this small fixture, use recordingBatchDraws=1;
 * the recording counters are printed and dispatch is asserted in that mode.
 * <pre>{@code
 * // 第一步：运行真实材质的离屏对照，不构建或启动 SDK。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIRetainedLighting
 * // 第二步：分别加 -Djme.vulkan.recordingThreads=0 和 =2 验证串行及并行。
 * // 第三步：加 --ordinary 禁用早期缓存，核验原路径；输出目录可单独指定。
 * java -Drgi.retainedLighting.output=build/retained-lighting-ordinary -cp <runtime-classpath> jme3test.renderer.TestRGIRetainedLighting --ordinary
 * // 第四步：普通应用只需启动前启用 jme.vulkan.retainedGeometry，继续使用 Material。
 * // 第五步：将该属性设 false 并重建设备恢复普通准备；关闭时等待在途资源完成。
 * }</pre>
 */
public final class TestRGIRetainedLighting extends SimpleApplication {
    public static void main(String[] args) {
        System.setProperty("jme.vulkan.retainedGeometry", Boolean.toString(!Arrays.asList(args).contains("--ordinary")));
        System.setProperty("jme.vulkan.preparedDrawDiagnostics", "true");
        TestRGIRetainedLighting app = new TestRGIRetainedLighting();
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
            manager.setPreferredLightMode(TechniqueDef.LightMode.SinglePass);
            renderManager.setPreferredLightMode(TechniqueDef.LightMode.SinglePass);
            Camera camera = new Camera(160, 112);
            camera.setFrustumPerspective(50, 160f / 112, .1f, 20);
            FrameBuffer reference = TestRGILightingMaterials.target();
            FrameBuffer target = TestRGILightingMaterials.target();
            Path output = Path.of(System.getProperty("rgi.retainedLighting.output", "build/rgi-retained-lighting"));
            Files.createDirectories(output);
            int mismatchedFrames = 0;
            for (String model : new String[]{"Lighting", "PBRLighting"}) {
                long initialHits = materialHits(device);
                long initialSequenceHits = sequenceHits(device);
                boolean pbr = model.equals("PBRLighting");
                TechniqueDef.LightMode lightMode = pbr ? TechniqueDef.LightMode.SinglePass
                        : TechniqueDef.LightMode.valueOf(System.getProperty("rgi.retainedLighting.lightMode", "SinglePass"));
                manager.setPreferredLightMode(lightMode);
                renderManager.setPreferredLightMode(lightMode);
                String colorName = pbr ? "BaseColor" : "Diffuse";
                String mapName = pbr ? "BaseColorMap" : "DiffuseMap";
                Geometry[] objects = new Geometry[2];
                DirectionalLight sun = new DirectionalLight(new Vector3f(-1, -2, -3).normalizeLocal(), ColorRGBA.White);
                DirectionalLight extra = new DirectionalLight(new Vector3f(1, -1, -2).normalizeLocal(), new ColorRGBA(.2f, .3f, .4f, 1));
                com.jme3.light.EnvironmentLight sky = new com.jme3.light.EnvironmentLight();
                Vector3f[] coefficients = new Vector3f[9];
                for (int i = 0; i < coefficients.length; i++) {
                    coefficients[i] = new Vector3f(i == 0 ? .2f : 0, i == 0 ? .3f : 0, i == 0 ? .4f : 0);
                }
                sky.setShCoeffs(coefficients);
                sky.setPrefilteredMap(environmentMap(90));
                sky.setNbMipMaps(1);
                sky.setReady(true);
                com.jme3.light.LightProbe probe = new com.jme3.light.LightProbe();
                probe.setPrefilteredMap(environmentMap(140));
                probe.setNbMipMaps(1);
                probe.setReady(true);
                probe.getArea().setRadius(10);
                for (int i = 0; i < objects.length; i++) {
                    objects[i] = new Geometry(model + i, new Box(.4f, .4f, .4f));
                    objects[i].setLocalTranslation(i == 0 ? -.4f : .45f, 0, i == 0 ? .2f : -.4f);
                    Material material = new Material(assetManager, "Common/MatDefs/Light/" + model + ".j3md");
                    material.setColor(colorName, i == 0 ? ColorRGBA.Red.clone() : ColorRGBA.Blue.clone());
                    if (pbr) {
                        material.setFloat("Roughness", .65f);
                        material.setFloat("Metallic", .1f);
                    } else {
                        material.setBoolean("UseMaterialColors", true);
                        material.setColor("Ambient", ColorRGBA.White);
                        material.setColor("Specular", ColorRGBA.White);
                        material.setFloat("Shininess", 16);
                    }
                    objects[i].setMaterial(material);
                    objects[i].addLight(sun);
                    objects[i].addLight(new AmbientLight(new ColorRGBA(.1f, .1f, .1f, 1)));
                    if (Boolean.getBoolean("rgi.retainedLighting.environment")) {
                        objects[i].addLight(sky);
                        objects[i].addLight(probe);
                    }
                }
                Material edited = objects[0].getMaterial();
                ByteBuffer data = BufferUtils.createByteBuffer(new byte[]{100, (byte) 200, (byte) 255, (byte) 255});
                Texture2D texture = new Texture2D(new Image(Image.Format.RGBA8, 1, 1, data, ColorSpace.Linear));
                texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
                MatParamOverride override = new MatParamOverride(VarType.Vector4, colorName, ColorRGBA.Green.clone());
                for (int frame = 0; frame < 36; frame++) {
                    if (frame == 3) {
                        coefficients[0].x = .6f;
                    }
                    if (frame == 5) {
                        sky.setIntensity(.4f);
                    }
                    if (frame == 7) {
                        probe.setPosition(new Vector3f(.2f, .1f, 0));
                    }
                    if (frame == 9) {
                        sky.getPrefilteredEnvMap().setMagFilter(Texture.MagFilter.Nearest);
                    }
                    if (frame == 11) {
                        sky.setPrefilteredMap(environmentMap(180));
                    }
                    if (frame == 13 || frame == 15) {
                        probe.setReady(frame == 15);
                    }
                    if (frame == 17 || frame == 19) {
                        sky.setDiffuseEnabled(frame == 19);
                    }
                    if (frame == 21 || frame == 23) {
                        sky.setReady(frame == 23);
                    }
                    camera.setLocation(new Vector3f(.03f * frame, .4f, 3));
                    camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
                    objects[0].rotate(0, .03f, 0);
                    sun.setDirection(new Vector3f(-1 + frame * .025f, -2, -3).normalizeLocal());
                    if (frame == 6) {
                        edited.setColor(colorName, new ColorRGBA(.5f, .8f, .2f, 1));
                    }
                    if (frame == 8) {
                        ((ColorRGBA) edited.getParamValue(colorName)).set(.8f, .2f, .4f, 1);
                        // Explicit publication replaces silent mutable-value polling.
                        edited.getParam(colorName).markValueUpdated();
                    }
                    if (frame == 10) {
                        edited.setTexture(mapName, texture);
                    }
                    if (frame == 12) {
                        texture.setMagFilter(Texture.MagFilter.Nearest);
                    }
                    if (frame == 14) {
                        data.put(0, (byte) 240);
                        texture.getImage().setUpdateNeeded();
                    }
                    if (frame == 16) {
                        backend.deleteImage(texture.getImage());
                    }
                    if (frame == 18) {
                        objects[0].addMatParamOverride(override);
                    }
                    if (frame == 20) {
                        override.setEnabled(false);
                    }
                    if (frame == 22) {
                        edited.clearParam(mapName);
                    }
                    if (frame == 24 || frame == 28) {
                        for (Geometry item : objects) {
                            item.addLight(extra);
                        }
                    }
                    if (frame == 26) {
                        for (Geometry item : objects) {
                            item.removeLight(extra);
                        }
                    }
                    manager.setSinglePassLightBatchSize(frame >= 28 ? 1 : 4);
                    renderManager.setSinglePassLightBatchSize(frame >= 28 ? 1 : 4);
                    for (Geometry item : objects) {
                        rebindMaterialInputs(item.getMaterial());
                        item.updateGeometricState();
                    }
                    byte[] expected = TestRGILightingMaterials.draw(renderer, renderManager, reference, camera, objects);
                    byte[] actual = TestRGILightingMaterials.draw(backend, manager, target, camera, objects);
                    byte[] repeated = TestRGILightingMaterials.draw(backend, manager, target, camera, objects);
                    if (!Arrays.equals(actual, repeated)) {
                        throw new AssertionError(model + " sequence replay changed frame " + frame);
                    }
                    Files.write(output.resolve("gl-" + model + "-" + frame + ".rgba"), expected);
                    Files.write(output.resolve("vk-" + model + "-" + frame + ".rgba"), actual);
                    if (!Arrays.equals(expected, actual)) {
                        int differing = 0;
                        int maximum = 0;
                        for (int i = 0; i < actual.length; i++) {
                            int delta = Math.abs(Byte.toUnsignedInt(expected[i]) - Byte.toUnsignedInt(actual[i]));
                            if (delta != 0) {
                                differing++;
                                maximum = Math.max(maximum, delta);
                            }
                        }
                        System.out.println("RGI_RETAINED_LIGHTING_DIFFERENCE model=" + model + " frame=" + frame
                                + " bytes=" + differing + " max=" + maximum);
                        mismatchedFrames++;
                    }
                    backend.postFrame();
                }
                long hits = materialHits(device) - initialHits;
                if (Boolean.getBoolean("jme.vulkan.retainedGeometry") && hits < 20) {
                    throw new AssertionError(model + " material cache was not exercised: " + hits);
                }
                System.out.println("RGI_RETAINED_MATERIAL model=" + model + " mode=" + lightMode + " hits=" + hits);
                long sequences = sequenceHits(device) - initialSequenceHits;
                if (Boolean.getBoolean("jme.vulkan.retainedGeometry") && sequences < 20) {
                    throw new AssertionError(model + " complete sequence cache was not exercised: " + sequences);
                }
                System.out.println("RGI_RETAINED_SEQUENCE model=" + model + " hits=" + sequences);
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
            if (mismatchedFrames != 0) {
                throw new AssertionError("GL/VK mismatched frames=" + mismatchedFrames + "; all captures retained");
            }
            System.out.println("RGI_RETAINED_LIGHTING_OK frames=72");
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

    private static void rebindMaterialInputs(Material material) {
        com.jme3.material.MatParam[] parameters = material.getParams()
                .toArray(new com.jme3.material.MatParam[0]);
        for (com.jme3.material.MatParam parameter : parameters) {
            material.clearParam(parameter.getName());
        }
        for (int i = parameters.length - 1; i >= 0; i--) {
            com.jme3.material.MatParam parameter = parameters[i];
            material.setParam(parameter.getName(), parameter.getVarType(), parameter.getValue());
        }
    }

    private static com.jme3.texture.TextureCubeMap environmentMap(int brightness) {
        java.util.ArrayList<ByteBuffer> faces = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            faces.add(BufferUtils.createByteBuffer(new byte[]{(byte) brightness, 80, 120, (byte) 255}));
        }
        com.jme3.texture.TextureCubeMap map = new com.jme3.texture.TextureCubeMap(
                new Image(Image.Format.RGBA8, 1, 1, 0, faces, ColorSpace.Linear));
        map.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        return map;
    }

    private static long materialHits(RGIInterface device) throws ReflectiveOperationException {
        return cacheCounter(device, "retainedMaterialHits");
    }

    private static long sequenceHits(RGIInterface device) throws ReflectiveOperationException {
        return cacheCounter(device, "retainedSequenceHits");
    }

    private static long cacheCounter(RGIInterface device, String name) throws ReflectiveOperationException {
        // Diagnostic access only; production callers use ordinary Material APIs.
        java.lang.reflect.Field field = device.getClass().getDeclaredField("legacyAdapter");
        field.setAccessible(true);
        Object adapter = field.get(device);
        field = adapter.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getLong(adapter);
    }
}
