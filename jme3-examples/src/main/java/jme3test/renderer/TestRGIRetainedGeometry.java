/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.material.MatParamOverride;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.scene.Geometry;
import com.jme3.scene.VertexBuffer;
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
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Early retained-geometry cache mutation regression. Entry: main; no controls.
 * Requires desktop OpenGL4.3 and Vulkan with the examples/Vulkan runtime classpath.
 * Uses existing Unshaded.j3md, different materials sharing a shader, and 48
 * byte-exact frames covering moving views/objects, edits, overrides and resource
 * replacement, unrelated texture uploads and deletion of a referenced image.
 * A vertex edit plus three material edits before consumption rebuild one Draw
 * record once; the next unchanged frame reuses it. Setters never rebuild draws.
 * Run separately with recordingThreads=0 and =2. This tests
 * correctness, not performance. TestRGIRetainedLighting covers complete
 * lighting sequences and their dynamic lighting dependencies.
 * Set {@code -Drgi.retained.baseMesh=true} to exercise standard Mesh structural
 * notifications with the same geometry; the default Box inherits the tracked
 * accessors. Set {@code -Drgi.retained.cachePressure=true} to also draw 1100
 * distinct meshes, evict input lookup entries and verify retained ownership,
 * replacement and exact OpenGL pixels. There are no interactive controls.
 * The sampled-binding check alternates two visibly different textures, then
 * streams additional bindings. Complete default draws retain up to four sampled
 * variants per program/target/ordinal under the existing global cache budget.
 * Switching back reuses a variant; numeric/define and resource edits still invalidate.
 *
 * <pre>{@code
 * // 第一步：在创建设备前开启实验路径，默认关闭；它不依赖 RGIThread。
 * System.setProperty("jme.vulkan.retainedGeometry", "true");
 * // 可选：检查布局时使用只读视图，保留布局版本跟踪；旧可变接口仍兼容。
 * material.selectTechnique("Default", renderManager);
 * var definition = material.getActiveTechnique().getDef();
 * var stages = definition.getShaderProgramNamesView();
 * var bindings = definition.getWorldBindingsView();
 * // 第二步：仍通过普通 Material 和 RenderManager 提交，自动更新矩阵及失效记录。
 * material.setColor("Color", ColorRGBA.Red);
 * renderManager.renderGeometry(geometry);
 * // 第三步：执行逐帧对照。--ordinary 禁用早期缓存，用于额外检查回退路径。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIRetainedGeometry
 * // 第四步：实际应用下次启动删除该属性恢复默认；资源按 GPU 完成状态退休。
 * }</pre>
 * <p>All mutation and preparation stay on the rendering owner thread. The cache
 * currently accepts standard direct Geometry/Material/DefaultTechniqueDefLogic
 * with tracked numeric and sampled inputs. Lighting also supports complete
 * sequences; custom callbacks require an explicit TechniqueDrawCache contract.
 * Shader nodes, storage writes and GPU Scene keep ordinary preparation. Raw-buffer
 * material parameters also fall back. The optional preparedDraws setting enables
 * the separate late cache; retainedGeometry implies that cache. Output defaults
 * to build/rgi-retained-mutations; override with rgi.retained.output.</p>
 */
public final class TestRGIRetainedGeometry extends SimpleApplication {
    public static void main(String[] args) {
        System.setProperty("jme.vulkan.retainedGeometry", Boolean.toString(!Arrays.asList(args).contains("--ordinary")));
        System.setProperty("jme.vulkan.preparedDrawDiagnostics", "true");
        TestRGIRetainedGeometry app = new TestRGIRetainedGeometry();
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
        FrameBuffer reference = null;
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
            reference = TestRGILightingMaterials.target();
            FrameBuffer destination = TestRGILightingMaterials.target();
            Geometry[] geometry = new Geometry[2];
            Material[] materials = new Material[2];
            for (int i = 0; i < geometry.length; i++) {
                geometry[i] = new Geometry("retained-" + i, testMesh(.4f, .4f, .4f));
                geometry[i].setLocalTranslation(i == 0 ? -.4f : .45f, 0, i == 0 ? .2f : -.4f);
                materials[i] = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
                materials[i].setColor("Color", i == 0 ? ColorRGBA.Red.clone() : ColorRGBA.Blue.clone());
                geometry[i].setMaterial(materials[i]);
            }
            ByteBuffer pixels = BufferUtils.createByteBuffer(new byte[]{64, (byte) 200, (byte) 255, (byte) 255});
            Image image = new Image(Image.Format.RGBA8, 1, 1, pixels, ColorSpace.Linear);
            Texture2D texture = new Texture2D(image);
            texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
            ByteBuffer streamingPixels = BufferUtils.createByteBuffer(new byte[]{80, 90, 100, (byte) 255});
            Texture2D streamingTexture = new Texture2D(new Image(Image.Format.RGBA8, 1, 1,
                    streamingPixels, ColorSpace.Linear));
            streamingTexture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
            Geometry streaming = new Geometry("unrelated-upload", testMesh(.1f, .1f, .1f));
            streaming.setLocalTranslation(1, .6f, 0);
            Material streamingMaterial = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
            streamingMaterial.setTexture("ColorMap", streamingTexture);
            streaming.setMaterial(streamingMaterial);
            streaming.updateGeometricState();
            MatParamOverride override = new MatParamOverride(VarType.Vector4, "Color", ColorRGBA.Green.clone());
            Path output = Path.of(System.getProperty("rgi.retained.output", "build/rgi-retained-mutations"));
            Files.createDirectories(output);
            for (int frame = 0; frame < 48; frame++) {
                long capturesBeforeEdits = retainedCounter(device, "retainedGeometryCaptures");
                if (frame >= 3 && frame < 8) {
                    camera.setLocation(camera.getLocation().add(.01f, 0, 0));
                    geometry[0].move(.01f, .01f, 0);
                }
                if (frame == 8) {
                    materials[0].setColor("Color", new ColorRGBA(.7f, .6f, .2f, 1));
                }
                if (frame == 10) {
                    ((ColorRGBA) materials[0].getParamValue("Color")).set(.2f, .7f, .6f, 1);
                    // Explicit publication replaces silent mutable-value polling.
                    materials[0].getParam("Color").markValueUpdated();
                }
                if (frame == 12) {
                    materials[0].getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
                    materials[0].setTexture("ColorMap", texture);
                    materials[1].setTexture("ColorMap", texture);
                }
                if (frame == 14) {
                    pixels.put(0, (byte) 240);
                    image.setUpdateNeeded();
                }
                if (frame == 16) {
                    texture.setMagFilter(Texture.MagFilter.Nearest);
                    texture.setWrap(Texture.WrapMode.Repeat);
                    texture.setImage(new Image(Image.Format.RGBA8, 1, 1,
                            BufferUtils.createByteBuffer(new byte[]{(byte) 180, 90, 50, (byte) 255}), ColorSpace.Linear));
                }
                if (frame == 18) {
                    VertexBuffer position = geometry[0].getMesh().getBuffer(VertexBuffer.Type.Position);
                    FloatBuffer values = (FloatBuffer) position.getData();
                    values.put(0, values.get(0) + .1f);
                    position.setUpdateNeeded();
                    // 第一项网格修改与三个材质修改合并到下一次 Draw 消费。
                    materials[0].setColor("Color", new ColorRGBA(.8f, .3f, .6f, 1));
                    materials[0].setFloat("AlphaDiscardThreshold", .01f);
                    materials[0].setTexture("ColorMap", texture.clone());
                }
                if (frame == 20) {
                    geometry[0].setMesh(testMesh(.35f, .45f, .4f));
                    geometry[0].setLocalScale(-1, 1, 1);
                }
                if (frame == 22) {
                    geometry[0].addMatParamOverride(override);
                }
                if (frame == 24) {
                    override.setEnabled(false);
                }
                if (frame == 26) {
                    renderManager.setForcedMaterial(materials[1]);
                    manager.setForcedMaterial(materials[1]);
                }
                if (frame == 28) {
                    renderManager.setForcedMaterial(null);
                    manager.setForcedMaterial(null);
                    RenderState forced = new RenderState();
                    forced.setColorWrite(false);
                    renderManager.setForcedRenderState(forced);
                    manager.setForcedRenderState(forced);
                }
                if (frame == 30) {
                    renderManager.setForcedRenderState(null);
                    manager.setForcedRenderState(null);
                    renderer.deleteFrameBuffer(reference);
                    backend.deleteFrameBuffer(destination);
                    reference = TestRGILightingMaterials.target();
                    destination = TestRGILightingMaterials.target();
                }
                if (frame == 32) {
                    materials[0].getParam("Color").setValue(new ColorRGBA(.4f, .8f, .2f, 1));
                }
                if (frame == 34) {
                    materials[0].clearParam("ColorMap");
                    materials[1].clearParam("ColorMap");
                }
                if (frame == 36) {
                    geometry[0].setMaterial(materials[1]);
                }
                if (frame == 38) {
                    materials[1].setTexture("ColorMap", texture);
                    geometry = new Geometry[]{geometry[0], geometry[1], streaming};
                }
                if (frame >= 38) {
                    streamingPixels.put(0, (byte) (frame * 4));
                    streamingTexture.getImage().setUpdateNeeded();
                }
                if (frame == 42) {
                    // Unrelated native storage retirement must not invalidate the
                    // two stable cached vertex inputs in this scene.
                    VertexBuffer unrelated = new VertexBuffer(VertexBuffer.Type.Position);
                    unrelated.setupData(VertexBuffer.Usage.Static, 3, VertexBuffer.Format.Float,
                            BufferUtils.createFloatBuffer(new float[] {0, 0, 0}));
                    backend.updateBufferData(unrelated);
                    backend.deleteBuffer(unrelated);
                }
                if (frame == 44) {
                    backend.deleteImage(texture.getImage());
                }
                if (frame == 45) {
                    backend.deleteBuffer(geometry[0].getMesh().getBuffer(VertexBuffer.Type.Position));
                }
                if (retainedCounter(device, "retainedGeometryCaptures") != capturesBeforeEdits) {
                    throw new AssertionError("A setter rebuilt a draw before consumption");
                }
                for (Geometry item : geometry) {
                    item.updateGeometricState();
                }
                byte[] expected = TestRGILightingMaterials.draw(renderer, renderManager, reference, camera, geometry);
                long hitsBefore = retainedHits(device);
                byte[] actual = TestRGILightingMaterials.draw(backend, manager, destination, camera, geometry);
                if (Boolean.getBoolean("jme.vulkan.retainedGeometry") && (frame == 18 || frame == 19)) {
                    long rebuilt = retainedCounter(device, "retainedGeometryCaptures") - capturesBeforeEdits;
                    long expectedRebuilds = frame == 18 ? 1 : 0;
                    if (rebuilt != expectedRebuilds) {
                        throw new AssertionError("Combined edits rebuilt " + rebuilt
                                + " records; expected " + expectedRebuilds + " at frame " + frame);
                    }
                }
                if (Boolean.getBoolean("jme.vulkan.retainedGeometry") && frame >= 41 && frame != 44 && frame != 45
                        && retainedHits(device) - hitsBefore < 2) {
                    throw new AssertionError("Unrelated uploads invalidated stable draws at frame " + frame);
                }
                Files.write(output.resolve("opengl-" + frame + ".rgba"), expected);
                Files.write(output.resolve("vulkan-" + frame + ".rgba"), actual);
                if (!Arrays.equals(expected, actual)) {
                    throw new AssertionError("Retained geometry mismatch at frame " + frame);
                }
                if (frame == 0) {
                    int colored = 0;
                    for (int i = 0; i < expected.length; i += 4) {
                        if (expected[i] != 0 || expected[i + 1] != 0 || expected[i + 2] != 0) {
                            colored++;
                        }
                    }
                    if (colored < 500) {
                        throw new AssertionError("Insufficient visible geometry");
                    }
                }
                backend.postFrame();
            }
            System.out.println("RGI_RETAINED_GEOMETRY_OK frames=48");
            checkSampledVariants(device, backend, manager, reference, destination, camera, output);
            if (Boolean.getBoolean("rgi.retained.cachePressure")) {
                checkCachePressure(device, backend, manager, reference, destination, camera, output);
            }
        } catch (Throwable problem) {
            failure = problem;
        } finally {
            if (device != null) {
                device.RGICloseResourceCommands();
            }
            renderer.setFrameBuffer(null);
            if (reference != null) {
                renderer.deleteFrameBuffer(reference);
            }
        }
        if (failure != null) {
            failure.printStackTrace();
            System.exit(1);
        }
        stop();
    }

    private static com.jme3.scene.Mesh testMesh(float x, float y, float z) {
        Box shape = new Box(x, y, z);
        if (!Boolean.getBoolean("rgi.retained.baseMesh")) {
            return shape;
        }
        com.jme3.scene.Mesh mesh = new com.jme3.scene.Mesh();
        for (VertexBuffer buffer : shape.getBufferList().getArray()) {
            mesh.setBuffer(buffer);
        }
        mesh.updateBound();
        return mesh;
    }

    private void checkSampledVariants(RGIInterface device, Renderer backend, RenderManager manager,
            FrameBuffer reference, FrameBuffer destination, Camera camera, Path output) throws Exception {
        // 第一步：普通材质绑定两张不同纹理，不调用任何后端缓存 API。
        Geometry geometry = new Geometry("sampled-variants", testMesh(.5f, .5f, .5f));
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        geometry.setMaterial(material);
        geometry.updateGeometricState();
        Texture2D[] textures = new Texture2D[18];
        for (int i = 0; i < textures.length; i++) {
            ByteBuffer bytes = BufferUtils.createByteBuffer(new byte[] {
                (byte) (20 + i * 11), (byte) (220 - i * 9), (byte) (i * 13), (byte) 255});
            textures[i] = new Texture2D(new Image(Image.Format.RGBA8, 1, 1, bytes, ColorSpace.Linear));
            textures[i].setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        }
        camera.setLocation(new Vector3f(0, .4f, 3));
        camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        Geometry[] items = {geometry};
        int originalRecords = retainedRecordCount(device);
        for (int frame = 0; frame < 40; frame++) {
            // 第二步：切回已缓存纹理，随后持续引入新绑定，验证有界替换。
            material.setTexture("ColorMap", textures[frame < 24 ? frame % 2 : frame - 22]);
            long before = retainedCounter(device, "retainedGeometryCaptures");
            byte[] expected = TestRGILightingMaterials.draw(renderer, renderManager, reference, camera, items);
            byte[] actual = TestRGILightingMaterials.draw(backend, manager, destination, camera, items);
            Files.write(output.resolve("sampled-opengl-" + frame + ".rgba"), expected);
            Files.write(output.resolve("sampled-vulkan-" + frame + ".rgba"), actual);
            if (!Arrays.equals(expected, actual)) {
                throw new AssertionError("Sampled variant pixels differ at frame " + frame);
            }
            if (Boolean.getBoolean("jme.vulkan.retainedGeometry")) {
                long captures = retainedCounter(device, "retainedGeometryCaptures") - before;
                int wanted = frame < 2 || frame >= 24 ? 1 : 0;
                if (captures != wanted) {
                    throw new AssertionError("Sampled variant rebuilt " + captures + " records at frame " + frame);
                }
                if (retainedRecordCount(device) > originalRecords + 4) {
                    throw new AssertionError("Sampled variants exceeded their per-draw budget");
                }
            }
            backend.postFrame();
        }
        // 第三步：以上自动对照包含像素和捕获次数，不能用稳定画面掩盖旧绑定。
        System.out.println("RGI_SAMPLED_VARIANTS_OK frames=40 alternatingRebuilds=2");
    }

    private void checkCachePressure(RGIInterface device, Renderer backend, RenderManager manager,
            FrameBuffer reference, FrameBuffer destination, Camera camera, Path output) throws Exception {
        Geometry[] items = new Geometry[1100];
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", ColorRGBA.Green.clone());
        for (int i = 0; i < items.length; i++) {
            Geometry item = new Geometry("pressure-" + i, testMesh(.012f, .012f, .012f));
            item.setLocalTranslation((i % 44 - 22) * .035f, (i / 44 - 12) * .035f, 0);
            item.setMaterial(material);
            item.updateGeometricState();
            items[i] = item;
        }
        for (int frame = 0; frame < 6; frame++) {
            long captures = retainedCounter(device, "retainedGeometryCaptures");
            if (frame == 2) {
                // The oldest input has left the lookup, but its Draw still owns
                // a storage subscription and must observe native replacement.
                backend.deleteBuffer(items[0].getMesh().getBuffer(VertexBuffer.Type.Position));
            }
            if (frame == 4) {
                material.setColor("Color", ColorRGBA.Red.clone());
                material.setColor("Color", ColorRGBA.Blue.clone());
                material.setColor("Color", ColorRGBA.Yellow.clone());
                for (Geometry item : items) {
                    VertexBuffer position = item.getMesh().getBuffer(VertexBuffer.Type.Position);
                    FloatBuffer values = (FloatBuffer) position.getData();
                    values.put(0, values.get(0) + .002f);
                    position.setUpdateNeeded();
                }
            }
            if (retainedCounter(device, "retainedGeometryCaptures") != captures) {
                throw new AssertionError("Batch mutations rebuilt a Draw before consumption");
            }
            long hits = retainedHits(device);
            byte[] expected = TestRGILightingMaterials.draw(renderer, renderManager, reference, camera, items);
            byte[] actual = TestRGILightingMaterials.draw(backend, manager, destination, camera, items);
            Files.write(output.resolve("pressure-opengl-" + frame + ".rgba"), expected);
            Files.write(output.resolve("pressure-vulkan-" + frame + ".rgba"), actual);
            if (!Arrays.equals(expected, actual)) {
                throw new AssertionError("Input cache pressure pixel mismatch at frame " + frame);
            }
            if (frame > 0 && Boolean.getBoolean("jme.vulkan.retainedGeometry")) {
                long rebuilt = retainedCounter(device, "retainedGeometryCaptures") - captures;
                int expectedRebuilds = frame == 4 ? items.length : frame == 2 ? 1 : 0;
                if (rebuilt != expectedRebuilds || retainedHits(device) - hits != items.length - expectedRebuilds) {
                    throw new AssertionError("Input eviction lost retained ownership: frame=" + frame
                            + " rebuilt=" + rebuilt + " hits=" + (retainedHits(device) - hits));
                }
            }
            backend.postFrame();
        }
        System.out.println("RGI_RETAINED_INPUT_PRESSURE_OK meshes=1100 frames=6 massRebuilds=1100");
    }

    private static long retainedHits(RGIInterface device) throws ReflectiveOperationException {
        return retainedCounter(device, "retainedGeometryHits");
    }

    private static int retainedRecordCount(RGIInterface device) throws ReflectiveOperationException {
        java.lang.reflect.Field field = device.getClass().getDeclaredField("legacyAdapter");
        field.setAccessible(true);
        Object adapter = field.get(device);
        field = adapter.getClass().getDeclaredField("preparedDraws");
        field.setAccessible(true);
        Object cache = field.get(adapter);
        java.lang.reflect.Method size = cache.getClass().getDeclaredMethod("size");
        size.setAccessible(true);
        return (Integer) size.invoke(cache);
    }

    private static long retainedCounter(RGIInterface device, String name) throws ReflectiveOperationException {
        // Diagnostic access only; production callers use the ordinary Renderer API.
        java.lang.reflect.Field adapterField = device.getClass().getDeclaredField("legacyAdapter");
        adapterField.setAccessible(true);
        Object adapter = adapterField.get(device);
        java.lang.reflect.Field counter = adapter.getClass().getDeclaredField(name);
        counter.setAccessible(true);
        return counter.getLong(adapter);
    }
}
