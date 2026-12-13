/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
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
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Offscreen comparison of existing Lighting/PBRLighting materials on ordinary
 * geometry. Requires desktop OpenGL 4.3, Vulkan and the optional Vulkan module
 * on the runtime classpath. No input controls or SDK build are involved.
 * Fixed perspective camera, two overlapping boxes, depth, changing transforms
 * and directional light are compared byte-for-byte, followed by matrix instance
 * updates, all six cube faces and six array layers with generated linear mips.
 * Existing Sky.j3md and the original UnshadedArray.j3md exercise those textures.
 * Four additional frames write, sample and rewrite an RGBA8 framebuffer texture.
 * Floating textures cover eight formats and three mip modes. Volume textures
 * cover R wrapping, filtering, packed subregion uploads and later mip creation.
 * Existing ExtractRGB.j3md writes four mixed float attachments; each attachment
 * and the depth texture is sampled independently after repeated renders.
 * Shared framebuffer images retain writes and survive framebuffer deletion.
 * Existing PostShadow.j3md compares software/hardware depth sampling with four
 * filters and moving occluders; every reference must have lit and shadowed pixels.
 * RenderManager automatically queries Renderer.getShaderUniformBindings before
 * updating world/camera parameters. Vulkan may filter unused automatic uniforms
 * after compilation; first draws and source changes use all bindings. These
 * changing-transform/light comparisons exercise that selection without modifying
 * shared Shader metadata or adding application-side configuration.
 * Existing Integration.j3md also writes RGBA16F volumes through ordinary image
 * bindings, alternating initialized storage and GPU-only storage without CPU data,
 * before the existing volume thumbnail material samples them.
 * Failures retain both images.
 * This is a material correctness test, not a complete scene/FPS acceptance run.
 *
 * <pre>{@code
 * // 第一步：用引擎 examples 与 Vulkan 模块的 runtimeClasspath 启动离屏验证。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGILightingMaterials --verify
 * // 第二步：普通 Material 使用原有 J3MD，Geometry 仍由 RenderManager 提交。
 * // 第三步：独立 VulkanDrv.RGICreateRenderer 处理同一场景资源与变换。
 * // 第四步：每帧读取两个 RGBA8+Depth32F 目标，保存并逐字节比较。
 * // 第五步：用 InstancedNode.instance()、updateInstances(camera) 验证矩阵属性更新。
 * // 第六步：TextureCubeMap 的六面按 +X,-X,+Y,-Y,+Z,-Z 上传，TextureArray 按层上传。
 * //         现有 Sky 与 UnshadedArray 材质直接绑定这些 Texture，不改 shader。
 * // 第七步：渲染到 Texture2D 后切换目标，再用普通 Material 采样该纹理。
 * // 第八步：用 updateTexture3DRegion 更新非 mipmapped R32F 体积；上传不改变 buffer 边界。
 * //         常规应用同时维护 CPU 副本供上下文恢复。本测试故意保留旧 CPU 数据，
 * //         并用另一份完整 CPU 参考体积核验局部更新及后续开启 mip 的 GPU 内容。
 * // 第九步：多个 FrameBuffer 可以引用同一 Texture2D；删除 FrameBuffer 不删除该纹理。
 * //         深度比较沿用 texture.setShadowCompareMode(LessOrEqual)，普通深度读取设为 Off。
 * //         PostShadow 的 HardwareShadows 与纹理比较模式必须匹配；切换后重新绑定材质。
 * // 第十步：计算图像使用 material.setParam(name, VarType.Image3D, new TextureImage(volume))。
 * //         dispatchCompute 后用 RGIBarrier.SAMPLED_TEXTURE 发布，再交给普通纹理材质采样。
 * // 第十一步：GPU 完成后清理设备。输出目录可用 -Drgi.lighting.output=PATH 修改。
 * }</pre>
 */
public final class TestRGILightingMaterials extends SimpleApplication {
    private static final int WIDTH = 160;
    private static final int HEIGHT = 112;

    public static void main(String[] args) {
        TestRGILightingMaterials app = new TestRGILightingMaterials();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setResolution(WIDTH, HEIGHT);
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
            Camera camera = new Camera(WIDTH, HEIGHT);
            camera.setFrustumPerspective(50, (float) WIDTH / HEIGHT, .1f, 20);
            camera.setLocation(new Vector3f(0, .4f, 3));
            camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
            reference = target();
            FrameBuffer destination = target();
            Path output = Path.of(System.getProperty("rgi.lighting.output", "build/rgi-lighting-materials"));
            Files.createDirectories(output);
            int cases = 0;
            for (String model : new String[]{"Lighting", "PBRLighting"}) {
                Geometry[] geometry = new Geometry[2];
                DirectionalLight sunlight = new DirectionalLight(new Vector3f(-1, -2, -3).normalizeLocal(), ColorRGBA.White);
                for (int i = 0; i < geometry.length; i++) {
                    Geometry box = new Geometry(model + i, new Box(.5f, .5f, .5f));
                    box.setLocalTranslation(i == 0 ? -.25f : .45f, 0, i == 0 ? .2f : -.4f);
                    Material material = new Material(assetManager, "Common/MatDefs/Light/" + model + ".j3md");
                    if (model.equals("Lighting")) {
                        material.setBoolean("UseMaterialColors", true);
                        material.setColor("Diffuse", i == 0 ? ColorRGBA.Red : ColorRGBA.Blue);
                        material.setColor("Ambient", ColorRGBA.White);
                        material.setColor("Specular", ColorRGBA.White);
                        material.setFloat("Shininess", 16);
                    } else {
                        material.setColor("BaseColor", i == 0 ? ColorRGBA.Red : ColorRGBA.Blue);
                        material.setFloat("Roughness", .65f);
                        material.setFloat("Metallic", .1f);
                    }
                    box.setMaterial(material);
                    box.addLight(sunlight);
                    box.addLight(new AmbientLight(new ColorRGBA(.1f, .1f, .1f, 1)));
                    geometry[i] = box;
                }
                for (int frame = 0; frame < 4; frame++) {
                    sunlight.setDirection(new Vector3f(-1 + frame * .5f, -2, -3).normalizeLocal());
                    geometry[0].rotate(0, .2f, .1f);
                    for (Geometry item : geometry) {
                        item.updateGeometricState();
                    }
                    byte[] expected = draw(renderer, renderManager, reference, camera, geometry);
                    byte[] actual = draw(backend, manager, destination, camera, geometry);
                    String name = model + "-" + frame;
                    Files.write(output.resolve("opengl-" + name + ".rgba"), expected);
                    Files.write(output.resolve("vulkan-" + name + ".rgba"), actual);
                    int coverage = 0;
                    for (int i = 0; i < expected.length; i += 4) {
                        if (expected[i] != 0 || expected[i + 1] != 0 || expected[i + 2] != 0) {
                            coverage++;
                        }
                    }
                    if (coverage < 500) {
                        throw new AssertionError("Insufficient material coverage: " + name);
                    }
                    if (!Arrays.equals(expected, actual)) {
                        int different = 0;
                        int maximum = 0;
                        for (int i = 0; i < expected.length; i++) {
                            int delta = Math.abs(Byte.toUnsignedInt(expected[i]) - Byte.toUnsignedInt(actual[i]));
                            different += delta == 0 ? 0 : 1;
                            maximum = Math.max(maximum, delta);
                        }
                        throw new AssertionError(name + " differs: bytes=" + different + " maximum=" + maximum);
                    }
                    backend.postFrame();
                    cases++;
                }
                System.out.println("RGI_LIGHTING_MODEL_OK model=" + model + " frames=4");
                com.jme3.scene.instancing.InstancedNode instances = new com.jme3.scene.instancing.InstancedNode(model);
                Material shared = geometry[0].getMaterial();
                shared.setBoolean("UseInstancing", true);
                geometry[1].setMaterial(shared);
                geometry[1].setMesh(geometry[0].getMesh());
                for (Geometry item : geometry) {
                    instances.attachChild(item);
                }
                instances.addLight(sunlight);
                instances.addLight(new AmbientLight(new ColorRGBA(.1f, .1f, .1f, 1)));
                instances.instance();
                instances.updateGeometricState();
                com.jme3.scene.instancing.InstancedGeometry batch = instances.getInstanceBatch(geometry[0]);
                if (batch == null || batch.getNumInstances() != 2) {
                    throw new AssertionError("Expected one native instance group for both boxes");
                }
                for (int frame = 0; frame < 4; frame++) {
                    geometry[1].move(-.06f, .04f, .02f);
                    geometry[0].rotate(.1f, .1f, 0);
                    instances.updateGeometricState();
                    batch.updateInstances(camera);
                    byte[] expected = draw(renderer, renderManager, reference, camera, new Geometry[]{batch});
                    byte[] actual = draw(backend, manager, destination, camera, new Geometry[]{batch});
                    String name = model + "-instanced-" + frame;
                    Files.write(output.resolve("opengl-" + name + ".rgba"), expected);
                    Files.write(output.resolve("vulkan-" + name + ".rgba"), actual);
                    if (!Arrays.equals(expected, actual) || batch.getNumVisibleInstances() != 2) {
                        throw new AssertionError("Instance transform mismatch or missing instances: " + name);
                    }
                    backend.postFrame();
                    cases++;
                }
                System.out.println("RGI_LIGHTING_INSTANCES_OK model=" + model + " frames=4 instances=2");
            }
            System.out.println("RGI_LIGHTING_MATERIALS_OK cases=" + cases);
            verifyLayeredTextures(backend, manager, reference, destination, camera, output);
            verifyRenderToTexture(backend, manager, reference, destination, camera, output);
            verifyFloatTextures(backend, manager, reference, destination, camera, output);
            verifyVolumeTextures(backend, manager, reference, destination, camera, output);
            verifyVolumeUpdates(backend, manager, reference, destination, camera, output);
            verifyPlanarUpdates(backend, manager, reference, destination, camera, output);
            verifyMultipleTargets(backend, manager, reference, destination, camera, output);
            verifyAttachmentReplacement(backend, manager, reference, destination, camera, output);
            verifySharedTargets(backend, manager, reference, destination, camera, output);
            verifyShadowSampling(backend, manager, reference, destination, camera, output);
            verifyStorageVolumes(backend, manager, reference, destination, camera, output);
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

    private void verifyLayeredTextures(Renderer backend, RenderManager manager, FrameBuffer reference,
            FrameBuffer destination, Camera camera, Path output) throws Exception {
        java.util.ArrayList<ByteBuffer> faces = new java.util.ArrayList<>();
        java.util.List<Image> layers = new java.util.ArrayList<>();
        for (int face = 0; face < 6; face++) {
            ByteBuffer data = BufferUtils.createByteBuffer(16 * 16 * 4);
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    data.put((byte) (32 + face * 30)).put((byte) (32 + x * 12)).put((byte) (32 + y * 12)).put((byte) 255);
                }
            }
            data.flip();
            faces.add(data);
            layers.add(new Image(Image.Format.RGBA8, 16, 16, data, com.jme3.texture.image.ColorSpace.Linear));
        }
        com.jme3.texture.TextureCubeMap cube = new com.jme3.texture.TextureCubeMap(
                new Image(Image.Format.RGBA8, 16, 16, 0, faces, com.jme3.texture.image.ColorSpace.Linear));
        cube.setMinFilter(com.jme3.texture.Texture.MinFilter.NearestNoMipMaps);
        cube.setMagFilter(com.jme3.texture.Texture.MagFilter.Nearest);
        Material skyMaterial = new Material(assetManager, "Common/MatDefs/Misc/Sky.j3md");
        skyMaterial.setTexture("Texture", cube);
        skyMaterial.setVector3("NormalScale", Vector3f.UNIT_XYZ);
        Geometry sky = new Geometry("Cube texture reference", new com.jme3.scene.shape.Sphere(10, 10, 10, false, true));
        sky.setMaterial(skyMaterial);
        sky.updateGeometricState();
        camera.setLocation(Vector3f.ZERO);
        Vector3f[] directions = {Vector3f.UNIT_X, Vector3f.UNIT_X.negate(), Vector3f.UNIT_Y,
            Vector3f.UNIT_Y.negate(), Vector3f.UNIT_Z, Vector3f.UNIT_Z.negate()};
        renderer.setDepthRange(1, 1);
        backend.setDepthRange(1, 1);
        for (int face = 0; face < directions.length; face++) {
            camera.lookAtDirection(directions[face], face == 2 || face == 3 ? Vector3f.UNIT_Z : Vector3f.UNIT_Y);
            compareLayered(backend, manager, reference, destination, camera, new Geometry[]{sky}, output, "cube-" + face);
        }
        renderer.setDepthRange(0, 1);
        backend.setDepthRange(0, 1);
        camera.setLocation(new Vector3f(0, 0, 3));
        camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        com.jme3.texture.TextureArray array = new com.jme3.texture.TextureArray(layers);
        array.setMinFilter(com.jme3.texture.Texture.MinFilter.Trilinear);
        array.setMagFilter(com.jme3.texture.Texture.MagFilter.Bilinear);
        Material arrayMaterial = new Material(assetManager, "jme3test/texture/UnshadedArray.j3md");
        arrayMaterial.setTexture("ColorMap", array);
        com.jme3.scene.Mesh mesh = new com.jme3.scene.shape.Quad(2, 2);
        Geometry quad = new Geometry("Array texture reference", mesh);
        quad.setLocalTranslation(-1, -1, 0);
        quad.setMaterial(arrayMaterial);
        for (int layer = 0; layer < layers.size(); layer++) {
            mesh.clearBuffer(com.jme3.scene.VertexBuffer.Type.TexCoord);
            mesh.setBuffer(com.jme3.scene.VertexBuffer.Type.TexCoord, 3,
                    new float[]{0, 0, layer, 16, 0, layer, 16, 16, layer, 0, 16, layer});
            quad.updateGeometricState();
            compareLayered(backend, manager, reference, destination, camera, new Geometry[]{quad}, output, "array-" + layer);
        }
        System.out.println("RGI_LAYERED_TEXTURES_OK cubeFaces=6 arrayLayers=6");
    }

    private byte[] compareLayered(Renderer backend, RenderManager manager, FrameBuffer reference,
            FrameBuffer destination, Camera camera, Geometry[] geometry, Path output, String name) throws Exception {
        byte[] expected = draw(renderer, renderManager, reference, camera, geometry);
        byte[] actual = draw(backend, manager, destination, camera, geometry);
        Files.write(output.resolve("opengl-" + name + ".rgba"), expected);
        Files.write(output.resolve("vulkan-" + name + ".rgba"), actual);
        int coverage = 0;
        for (int i = 0; i < expected.length; i += 4) {
            if (expected[i] != 0 || expected[i + 1] != 0 || expected[i + 2] != 0) {
                coverage++;
            }
        }
        if (coverage < 500 || !Arrays.equals(expected, actual)) {
            throw new AssertionError("Layered texture coverage/pixel mismatch: " + name);
        }
        backend.postFrame();
        return expected;
    }

    private void verifyRenderToTexture(Renderer backend, RenderManager manager, FrameBuffer reference,
            FrameBuffer destination, Camera camera, Path output) throws Exception {
        com.jme3.texture.Texture2D color = new com.jme3.texture.Texture2D(WIDTH, HEIGHT, Image.Format.RGBA8);
        color.setMinFilter(com.jme3.texture.Texture.MinFilter.BilinearNoMipMaps);
        color.setMagFilter(com.jme3.texture.Texture.MagFilter.Bilinear);
        FrameBuffer intermediate = new FrameBuffer(WIDTH, HEIGHT, 1);
        intermediate.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(color));
        camera.setParallelProjection(true);
        camera.setFrustum(.1f, 10, -1, 1, 1, -1);
        Geometry source = new Geometry("Intermediate color", new com.jme3.scene.shape.Quad(2, 2));
        source.setLocalTranslation(-1, -1, 0);
        Material sourceMaterial = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        source.setMaterial(sourceMaterial);
        source.updateGeometricState();
        Geometry screen = source.clone(false);
        Material screenMaterial = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        screenMaterial.setTexture("ColorMap", color);
        screenMaterial.setColor("Color", new ColorRGBA(.5f, 1, .75f, 1));
        screen.setMaterial(screenMaterial);
        screen.updateGeometricState();
        byte[] previous = null;
        for (int frame = 0; frame < 4; frame++) {
            sourceMaterial.setColor("Color", new ColorRGBA(.2f + frame * .2f, .8f - frame * .1f, .6f, 1));
            draw(renderer, renderManager, intermediate, camera, new Geometry[]{source});
            byte[] expected = draw(renderer, renderManager, reference, camera, new Geometry[]{screen});
            draw(backend, manager, intermediate, camera, new Geometry[]{source});
            byte[] actual = draw(backend, manager, destination, camera, new Geometry[]{screen});
            Files.write(output.resolve("opengl-render-texture-" + frame + ".rgba"), expected);
            Files.write(output.resolve("vulkan-render-texture-" + frame + ".rgba"), actual);
            if (!Arrays.equals(expected, actual) || previous != null && Arrays.equals(previous, actual)) {
                throw new AssertionError("Render-texture content/transition mismatch in frame " + frame);
            }
            previous = actual;
            backend.postFrame();
        }
        renderer.deleteFrameBuffer(intermediate);
        System.out.println("RGI_RENDER_TEXTURE_OK frames=4");
    }

    static FrameBuffer target() {
        FrameBuffer target = new FrameBuffer(WIDTH, HEIGHT, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth32F));
        return target;
    }

    private void verifyFloatTextures(Renderer backend, RenderManager manager, FrameBuffer reference,
            FrameBuffer destination, Camera camera, Path output) throws Exception {
        Image.Format[] formats = {Image.Format.R16F, Image.Format.RG16F, Image.Format.RGB16F, Image.Format.RGBA16F,
            Image.Format.R32F, Image.Format.RG32F, Image.Format.RGB32F, Image.Format.RGBA32F};
        Geometry quad = new Geometry("Floating texture", new com.jme3.scene.shape.Quad(2, 2));
        quad.setLocalTranslation(-1, -1, 0);
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        quad.setMaterial(material);
        for (Image.Format format : formats) {
            boolean half = format.name().endsWith("16F");
            int componentBytes = half ? 2 : 4;
            int components = format.getBitsPerPixel() / (componentBytes * 8);
            for (int mode = 0; mode < 3; mode++) {
                boolean supplied = mode == 1;
                int[] mipSizes = supplied ? new int[5] : new int[1];
                int size = 0;
                for (int mip = 0; mip < mipSizes.length; mip++) {
                    mipSizes[mip] = Math.max(1, 16 >> mip) * Math.max(1, 8 >> mip) * components * componentBytes;
                    size += mipSizes[mip];
                }
                ByteBuffer data = BufferUtils.createByteBuffer(size);
                for (int mip = 0; mip < mipSizes.length; mip++) {
                    for (int y = 0; y < Math.max(1, 8 >> mip); y++) {
                        for (int x = 0; x < Math.max(1, 16 >> mip); x++) {
                            for (int c = 0; c < components; c++) {
                                float value = c == 3 ? 1 : .25f * ((x + y + c + mip) % 8 - 1);
                                if (half) {
                                    data.putShort(com.jme3.math.FastMath.convertFloatToHalf(value));
                                } else {
                                    data.putFloat(value);
                                }
                            }
                        }
                    }
                }
                data.flip();
                Image image = new Image(format, 16, 8, data, com.jme3.texture.image.ColorSpace.Linear);
                if (supplied) {
                    image.setMipMapSizes(mipSizes);
                }
                com.jme3.texture.Texture2D texture = new com.jme3.texture.Texture2D(image);
                texture.setMinFilter(mode == 0 ? com.jme3.texture.Texture.MinFilter.NearestNoMipMaps
                        : com.jme3.texture.Texture.MinFilter.Trilinear);
                texture.setMagFilter(com.jme3.texture.Texture.MagFilter.Nearest);
                texture.setWrap(com.jme3.texture.Texture.WrapMode.Repeat);
                material.setTexture("ColorMap", texture);
                float uv = mode == 0 ? 1 : 16;
                quad.getMesh().setBuffer(com.jme3.scene.VertexBuffer.Type.TexCoord, 2,
                        new float[]{0, 0, uv, 0, uv, uv, 0, uv});
                quad.updateGeometricState();
                compareLayered(backend, manager, reference, destination, camera, new Geometry[]{quad}, output,
                        "float-" + format + "-" + mode);
            }
        }
        System.out.println("RGI_FLOAT_TEXTURES_OK formats=8 modes=3 cases=24");
    }

    static byte[] draw(Renderer renderer, RenderManager manager, FrameBuffer target,
            Camera camera, Geometry[] geometry) {
        render(renderer, manager, target, camera, geometry);
        ByteBuffer data = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        renderer.readFrameBufferWithFormat(target, data, Image.Format.RGBA8);
        byte[] result = new byte[data.remaining()];
        data.get(result);
        return result;
    }

    private static void render(Renderer renderer, RenderManager manager, FrameBuffer target,
            Camera camera, Geometry[] geometry) {
        renderer.setFrameBuffer(target);
        manager.setCamera(camera, false);
        renderer.setViewPort(0, 0, target.getWidth(), target.getHeight());
        renderer.clearClipRect();
        renderer.setBackgroundColor(ColorRGBA.Black);
        renderer.clearBuffers(true, true, false);
        for (Geometry item : geometry) {
            manager.renderGeometry(item);
        }
    }

    private void verifyMultipleTargets(Renderer backend, RenderManager manager, FrameBuffer reference,
            FrameBuffer destination, Camera camera, Path output) throws Exception {
        Image.Format[] formats = {Image.Format.R16F, Image.Format.R32F, Image.Format.R16F,
            Image.Format.RGBA16F, Image.Format.Depth32F};
        com.jme3.texture.Texture2D[] attachments = new com.jme3.texture.Texture2D[formats.length];
        FrameBuffer intermediate = new FrameBuffer(WIDTH, HEIGHT, 1);
        for (int i = 0; i < formats.length; i++) {
            attachments[i] = new com.jme3.texture.Texture2D(WIDTH, HEIGHT, formats[i]);
            attachments[i].setMinFilter(com.jme3.texture.Texture.MinFilter.NearestNoMipMaps);
            attachments[i].setMagFilter(com.jme3.texture.Texture.MagFilter.Nearest);
            if (i == formats.length - 1) {
                intermediate.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(attachments[i]));
            } else {
                intermediate.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(attachments[i]));
            }
        }
        intermediate.setMultiTarget(true);
        Geometry source = new Geometry("Mixed float MRT", new com.jme3.scene.shape.Quad(2, 2));
        Material writer = new Material(assetManager, "TestMRT/MatDefs/ExtractRGB.j3md");
        source.setMaterial(writer);
        Geometry screen = source.clone(false);
        screen.setLocalTranslation(-1, -1, 0);
        screen.updateGeometricState();
        Material reader = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        reader.setColor("Color", new ColorRGBA(.25f, .25f, .25f, 1));
        screen.setMaterial(reader);
        for (int frame = 0; frame < 3; frame++) {
            writer.setColor("Albedo", new ColorRGBA(1 + frame * .5f, .5f + frame * .25f, 2 - frame * .25f, 1));
            source.setLocalTranslation(-1, -1, frame * -.5f);
            source.updateGeometricState();
            render(renderer, renderManager, intermediate, camera, new Geometry[]{source});
            render(backend, manager, intermediate, camera, new Geometry[]{source});
            for (int attachment = 0; attachment < attachments.length; attachment++) {
                reader.setTexture("ColorMap", attachments[attachment]);
                compareLayered(backend, manager, reference, destination, camera, new Geometry[]{screen}, output,
                        "mrt-" + frame + "-" + attachment);
            }
        }
        renderer.deleteFrameBuffer(intermediate);
        backend.deleteFrameBuffer(intermediate);
        backend.postFrame();
        System.out.println("RGI_MULTIPLE_TARGETS_OK color=4 depth=1 frames=3 cases=15");
    }

    private void verifyAttachmentReplacement(Renderer backend, RenderManager manager, FrameBuffer reference,
            FrameBuffer destination, Camera camera, Path output) throws Exception {
        Image.Format[] formats = {Image.Format.RGBA8, Image.Format.R16F, Image.Format.RG16F, Image.Format.RGBA16F,
            Image.Format.R32F, Image.Format.RG32F, Image.Format.RGBA32F, Image.Format.RGB111110F, Image.Format.Depth32F};
        Geometry source = new Geometry("Attachment replacement", new com.jme3.scene.shape.Quad(2, 2));
        source.setLocalTranslation(-1, -1, 0);
        source.updateGeometricState();
        Material writer = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        source.setMaterial(writer);
        Geometry screen = source.clone(false);
        Material reader = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        reader.setColor("Color", new ColorRGBA(.25f, .25f, .25f, 1));
        screen.setMaterial(reader);
        screen.updateGeometricState();
        for (Image.Format format : formats) {
            FrameBuffer intermediate = new FrameBuffer(48, 32, 1);
            for (int replacement = 0; replacement < 2; replacement++) {
                com.jme3.texture.Texture2D texture = new com.jme3.texture.Texture2D(48, 32, format);
                texture.setMinFilter(com.jme3.texture.Texture.MinFilter.NearestNoMipMaps);
                texture.setMagFilter(com.jme3.texture.Texture.MagFilter.Nearest);
                if (format == Image.Format.Depth32F) {
                    intermediate.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(texture));
                } else {
                    intermediate.clearColorTargets();
                    intermediate.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(texture));
                }
                writer.setColor("Color", new ColorRGBA(.5f + replacement, .75f + replacement, .25f, 1));
                source.setLocalTranslation(-1, -1, -replacement);
                source.updateGeometricState();
                render(renderer, renderManager, intermediate, camera, new Geometry[]{source});
                render(backend, manager, intermediate, camera, new Geometry[]{source});
                reader.setTexture("ColorMap", texture);
                compareLayered(backend, manager, reference, destination, camera, new Geometry[]{screen}, output,
                        "attachment-" + format + "-" + replacement);
            }
            renderer.deleteFrameBuffer(intermediate);
            backend.deleteFrameBuffer(intermediate);
            backend.postFrame();
        }
        System.out.println("RGI_ATTACHMENT_REPLACEMENT_OK formats=9 replacements=2 cases=18");
    }

    private void verifySharedTargets(Renderer backend, RenderManager manager, FrameBuffer reference,
            FrameBuffer destination, Camera camera, Path output) throws Exception {
        com.jme3.texture.Texture2D texture = new com.jme3.texture.Texture2D(64, 32, Image.Format.RGBA16F);
        texture.setMinFilter(com.jme3.texture.Texture.MinFilter.Trilinear);
        texture.setMagFilter(com.jme3.texture.Texture.MagFilter.Nearest);
        texture.setWrap(com.jme3.texture.Texture.WrapMode.Repeat);
        FrameBuffer first = new FrameBuffer(64, 32, 1);
        FrameBuffer second = new FrameBuffer(64, 32, 1);
        first.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(texture));
        second.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(texture));
        Geometry source = new Geometry("Shared framebuffer writer", new com.jme3.scene.shape.Quad(2, 2));
        source.setLocalTranslation(-1, -1, 0);
        source.updateGeometricState();
        Material writer = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        source.setMaterial(writer);
        Geometry screen = source.clone(false);
        screen.setMesh(new com.jme3.scene.shape.Quad(2, 2));
        Material reader = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        reader.setTexture("ColorMap", texture);
        screen.setMaterial(reader);
        for (int frame = 0; frame < 3; frame++) {
            writer.setColor("Color", new ColorRGBA(.25f + frame * .25f, .25f, .5f, 1));
            render(renderer, renderManager, first, camera, new Geometry[]{source});
            render(backend, manager, first, camera, new Geometry[]{source});
            writer.setColor("Color", new ColorRGBA(.75f, .5f, .25f + frame * .25f, 1));
            Renderer[] renderers = {renderer, backend};
            RenderManager[] managers = {renderManager, manager};
            for (int i = 0; i < renderers.length; i++) {
                renderers[i].setFrameBuffer(second);
                managers[i].setCamera(camera, false);
                renderers[i].setViewPort(0, 0, 64, 32);
                renderers[i].setClipRect(32, 0, 32, 32);
                managers[i].renderGeometry(source);
                renderers[i].clearClipRect();
            }
            for (int filter = 0; filter < 2; filter++) {
                float uv = filter == 0 ? 1 : 32;
                screen.getMesh().setBuffer(com.jme3.scene.VertexBuffer.Type.TexCoord, 2,
                        new float[]{0, 0, uv, 0, uv, uv, 0, uv});
                screen.updateGeometricState();
                compareLayered(backend, manager, reference, destination, camera, new Geometry[]{screen}, output,
                        "shared-target-" + frame + "-" + filter);
            }
        }
        renderer.deleteFrameBuffer(first);
        backend.deleteFrameBuffer(first);
        renderer.deleteFrameBuffer(second);
        backend.deleteFrameBuffer(second);
        backend.postFrame();
        compareLayered(backend, manager, reference, destination, camera, new Geometry[]{screen}, output,
                "shared-target-survives-framebuffer-deletion");
        renderer.deleteImage(texture.getImage());
        backend.deleteImage(texture.getImage());
        backend.postFrame();
        System.out.println("RGI_SHARED_TARGETS_OK frames=3 filters=2 lifetime=1 cases=7");
    }

    private void verifyShadowSampling(Renderer backend, RenderManager manager, FrameBuffer reference,
            FrameBuffer destination, Camera camera, Path output) throws Exception {
        com.jme3.texture.Texture2D depth = new com.jme3.texture.Texture2D(64, 64, Image.Format.Depth32F);
        depth.setMinFilter(com.jme3.texture.Texture.MinFilter.NearestNoMipMaps);
        depth.setMagFilter(com.jme3.texture.Texture.MagFilter.Nearest);
        FrameBuffer shadowMap = new FrameBuffer(64, 64, 1);
        shadowMap.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(depth));
        Material white = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        white.setColor("Color", ColorRGBA.White);
        Geometry blocker = new Geometry("Shadow blocker", new com.jme3.scene.shape.Quad(1, 2));
        blocker.setMaterial(white);
        Geometry receiver = new Geometry("Shadow receiver", new com.jme3.scene.shape.Quad(2, 2));
        receiver.setLocalTranslation(-1, -1, 0);
        receiver.setMaterial(white);
        receiver.updateGeometricState();
        Geometry shadow = receiver.clone(false);
        Material shading = new Material(assetManager, "Common/MatDefs/Shadow/PostShadow.j3md");
        shading.setBoolean("BackfaceShadows", true);
        shading.setFloat("ShadowIntensity", .75f);
        shading.setFloat("ShadowMapSize", 64);
        shading.setFloat("PCFEdge", 1);
        shading.setVector4("Splits", new com.jme3.math.Vector4f(100, 200, 300, 400));
        shading.setVector3("LightDir", new Vector3f(0, 0, -1));
        for (int i = 0; i < 4; i++) {
            shading.setTexture("ShadowMap" + i, depth);
            shading.setMatrix4("LightViewProjectionMatrix" + i, camera.getViewProjectionMatrix().clone());
        }
        shadow.setMaterial(shading);
        shadow.updateGeometricState();
        int cases = 0;
        for (boolean hardware : new boolean[]{false, true}) {
            shading.setBoolean("HardwareShadows", hardware);
            depth.setShadowCompareMode(hardware ? com.jme3.texture.Texture.ShadowCompareMode.LessOrEqual
                    : com.jme3.texture.Texture.ShadowCompareMode.Off);
            for (int filter : new int[]{10, 1, 3, 5}) {
                shading.setInt("FilterMode", filter);
                boolean linear = hardware && filter != 10;
                depth.setMinFilter(linear ? com.jme3.texture.Texture.MinFilter.BilinearNoMipMaps
                        : com.jme3.texture.Texture.MinFilter.NearestNoMipMaps);
                depth.setMagFilter(linear ? com.jme3.texture.Texture.MagFilter.Bilinear
                        : com.jme3.texture.Texture.MagFilter.Nearest);
                for (int frame = 0; frame < 2; frame++) {
                    blocker.setLocalTranslation(-1 + frame * .25f, -1, 1);
                    blocker.updateGeometricState();
                    render(renderer, renderManager, shadowMap, camera, new Geometry[]{blocker});
                    render(backend, manager, shadowMap, camera, new Geometry[]{blocker});
                    byte[] pixels = compareLayered(backend, manager, reference, destination, camera,
                            new Geometry[]{receiver, shadow}, output, "shadow-" + hardware + "-" + filter + "-" + frame);
                    int dark = 0;
                    int lit = 0;
                    for (int i = 0; i < pixels.length; i += 4) {
                        int value = Byte.toUnsignedInt(pixels[i]);
                        dark += value < 128 ? 1 : 0;
                        lit += value > 240 ? 1 : 0;
                    }
                    if (dark < 500 || lit < 500) {
                        throw new AssertionError("Shadow comparison did not produce both occluded and lit receivers");
                    }
                    cases++;
                }
            }
        }
        renderer.deleteFrameBuffer(shadowMap);
        backend.deleteFrameBuffer(shadowMap);
        renderer.deleteImage(depth.getImage());
        backend.deleteImage(depth.getImage());
        backend.postFrame();
        System.out.println("RGI_SHADOW_SAMPLING_OK hardware=2 filters=4 frames=2 cases=" + cases);
    }

    private void verifyStorageVolumes(Renderer backend, RenderManager manager, FrameBuffer reference,
            FrameBuffer destination, Camera camera, Path output) throws Exception {
        Material compute = new Material(assetManager, "Common/MatDefs/VolumetricFog/Integration.j3md");
        compute.setVector3("Grid", new Vector3f(16, 16, 8));
        compute.setVector2("DepthRange", new com.jme3.math.Vector2f(.5f, 2.5f));
        compute.setBoolean("Parallel", true);
        compute.setMatrix4("InvViewProjection", new com.jme3.math.Matrix4f());
        compute.setVector4("ViewDepth", new com.jme3.math.Vector4f(0, 0, 1, 0));
        compute.setVector3("CameraPosition", Vector3f.ZERO);
        Material thumbnail = new Material(assetManager, "jme3test/texture/tex3DThumb.j3md");
        thumbnail.setInt("Rows", 4);
        thumbnail.setFloat("InvDepth", .125f);
        Geometry quad = new Geometry("Computed volume", new com.jme3.scene.shape.Quad(2, 2));
        quad.setLocalTranslation(-1, -1, 0);
        quad.setMaterial(thumbnail);
        quad.updateGeometricState();
        byte[] previous = null;
        for (int frame = 0; frame < 4; frame++) {
            ByteBuffer input = BufferUtils.createByteBuffer(16 * 16 * 8 * 8);
            for (int z = 0; z < 8; z++) {
                for (int y = 0; y < 16; y++) {
                    for (int x = 0; x < 16; x++) {
                        input.putShort(com.jme3.math.FastMath.convertFloatToHalf((x % 4 + 1 + frame) / 32f));
                        input.putShort(com.jme3.math.FastMath.convertFloatToHalf((y % 4 + 1) / 32f));
                        input.putShort(com.jme3.math.FastMath.convertFloatToHalf((z + 1) / 32f));
                        input.putShort(com.jme3.math.FastMath.convertFloatToHalf(frame % 2 == 0 ? 0 : .25f));
                    }
                }
            }
            input.flip();
            Image inputImage = new Image(Image.Format.RGBA16F, 16, 16, 8,
                    new java.util.ArrayList<>(java.util.Collections.singletonList(input)), com.jme3.texture.image.ColorSpace.Linear);
            Image outputImage = new Image(Image.Format.RGBA16F, 16, 16, 8,
                    new java.util.ArrayList<>(java.util.Collections.singletonList(
                            frame % 2 == 0 ? null : BufferUtils.createByteBuffer(input.remaining()))),
                    com.jme3.texture.image.ColorSpace.Linear);
            com.jme3.texture.Texture3D source = new com.jme3.texture.Texture3D(inputImage);
            com.jme3.texture.Texture3D result = new com.jme3.texture.Texture3D(outputImage);
            source.setMinFilter(com.jme3.texture.Texture.MinFilter.NearestNoMipMaps);
            result.setMinFilter(com.jme3.texture.Texture.MinFilter.NearestNoMipMaps);
            result.setMagFilter(com.jme3.texture.Texture.MagFilter.Nearest);
            compute.setTexture("InjectionVolume", source);
            compute.setParam("IntegratedImage", com.jme3.shader.VarType.Image3D,
                    new com.jme3.texture.TextureImage(result, com.jme3.texture.TextureImage.Access.WriteOnly));
            compute.dispatchCompute(renderManager, 2, 2, 1);
            renderer.resourceBarrier(com.jme3.renderer.rgi.RGIBarrier.SAMPLED_TEXTURE);
            compute.dispatchCompute(manager, 2, 2, 1);
            backend.resourceBarrier(com.jme3.renderer.rgi.RGIBarrier.SAMPLED_TEXTURE);
            thumbnail.setTexture("Texture", result);
            byte[] pixels = compareLayered(backend, manager, reference, destination, camera,
                    new Geometry[]{quad}, output, "storage-volume-" + frame);
            if (previous != null && Arrays.equals(previous, pixels)) {
                throw new AssertionError("Computed volume did not change after input update");
            }
            previous = pixels;
            renderer.deleteImage(inputImage);
            renderer.deleteImage(outputImage);
            backend.deleteImage(inputImage);
            backend.deleteImage(outputImage);
        }
        System.out.println("RGI_STORAGE_VOLUMES_OK frames=4 existingMaterial=Integration rgba16f=true emptyStorageCases=2");
    }

    private void verifyVolumeTextures(Renderer backend, RenderManager manager, FrameBuffer reference,
            FrameBuffer destination, Camera camera, Path output) throws Exception {
        Geometry quad = new Geometry("Volume texture", new com.jme3.scene.shape.Quad(2, 2));
        quad.setLocalTranslation(-1, -1, 0);
        Material material = new Material(assetManager, "jme3test/texture/tex3DThumb.j3md");
        material.setInt("Rows", 4);
        material.setFloat("InvDepth", .125f);
        quad.setMaterial(material);
        for (Image.Format format : new Image.Format[]{Image.Format.RGBA8, Image.Format.R32F}) {
            ByteBuffer data = BufferUtils.createByteBuffer(32 * 16 * 8 * 4);
            for (int z = 0; z < 8; z++) {
                for (int y = 0; y < 16; y++) {
                    for (int x = 0; x < 32; x++) {
                        if (format == Image.Format.R32F) {
                            data.putFloat(.125f * ((x + y + z) % 8));
                        } else {
                            data.put((byte) (32 + z * 24)).put((byte) (32 + y * 12)).put((byte) (32 + x * 6)).put((byte) 255);
                        }
                    }
                }
            }
            data.flip();
            Image image = new Image(format, 32, 16, 8,
                    new java.util.ArrayList<>(java.util.Collections.singletonList(data)), com.jme3.texture.image.ColorSpace.Linear);
            com.jme3.texture.Texture3D texture = new com.jme3.texture.Texture3D(image);
            material.setTexture("Texture", texture);
            for (com.jme3.texture.Texture.WrapMode wrap : new com.jme3.texture.Texture.WrapMode[]{
                com.jme3.texture.Texture.WrapMode.EdgeClamp, com.jme3.texture.Texture.WrapMode.Repeat,
                com.jme3.texture.Texture.WrapMode.MirroredRepeat}) {
                texture.setWrap(com.jme3.texture.Texture.WrapAxis.R, wrap);
                for (int mode = 0; mode < 3; mode++) {
                    texture.setMinFilter(mode == 2 ? com.jme3.texture.Texture.MinFilter.Trilinear
                            : mode == 1 ? com.jme3.texture.Texture.MinFilter.BilinearNoMipMaps
                            : com.jme3.texture.Texture.MinFilter.NearestNoMipMaps);
                    texture.setMagFilter(mode == 0 ? com.jme3.texture.Texture.MagFilter.Nearest : com.jme3.texture.Texture.MagFilter.Bilinear);
                    float uv = mode == 2 ? 32 : 4;
                    quad.getMesh().setBuffer(com.jme3.scene.VertexBuffer.Type.TexCoord, 2, new float[]{0, 0, uv, 0, uv, uv, 0, uv});
                    quad.updateGeometricState();
                    compareLayered(backend, manager, reference, destination, camera, new Geometry[]{quad}, output,
                            "volume-" + format + "-" + wrap + "-" + mode);
                }
            }
        }
        System.out.println("RGI_VOLUME_TEXTURES_OK formats=2 wrapR=3 filters=3 cases=18");
    }

    private void verifyVolumeUpdates(Renderer backend, RenderManager manager, FrameBuffer reference,
            FrameBuffer destination, Camera camera, Path output) throws Exception {
        ByteBuffer initial = BufferUtils.createByteBuffer(32 * 16 * 8 * 4);
        while (initial.hasRemaining()) {
            initial.putFloat(.25f);
        }
        initial.flip();
        ByteBuffer expectedData = BufferUtils.createByteBuffer(initial.remaining());
        expectedData.put(initial.duplicate()).flip();
        com.jme3.texture.Texture3D volume = volume(initial);
        long revision = volume.getImage().getContentRevision();
        Geometry quad = new Geometry("Volume region updates", new com.jme3.scene.shape.Quad(2, 2));
        quad.setLocalTranslation(-1, -1, 0);
        Material material = new Material(assetManager, "jme3test/texture/tex3DThumb.j3md");
        material.setInt("Rows", 4);
        material.setFloat("InvDepth", .125f);
        quad.setMaterial(material);
        int[][] regions = {{3, 2, 1, 11, 7, 3}, {21, 9, 5, 11, 7, 3}, {0, 0, 0, 7, 5, 2}};
        byte[] previous = null;
        for (int frame = 0; frame < 5; frame++) {
            if (frame > 0 && frame <= regions.length) {
                int[] region = regions[frame - 1];
                int bytes = region[3] * region[4] * region[5] * 4;
                ByteBuffer block = BufferUtils.createByteBuffer(bytes + 16);
                block.position(8);
                float value = frame == 2 ? .5f : .75f;
                for (int z = region[2]; z < region[2] + region[5]; z++) {
                    for (int y = region[1]; y < region[1] + region[4]; y++) {
                        for (int x = region[0]; x < region[0] + region[3]; x++) {
                            block.putFloat(value);
                            expectedData.putFloat(((z * 16 + y) * 32 + x) * 4, value);
                        }
                    }
                }
                block.limit(8 + bytes).position(8);
                backend.updateTexture3DRegion(volume, region[0], region[1], region[2], region[3], region[4], region[5], block);
                if (block.position() != 8 || block.limit() != 8 + bytes
                        || volume.getImage().getContentRevision() != revision || initial.getFloat(0) != .25f) {
                    throw new AssertionError("Region upload modified caller-owned state");
                }
            }
            com.jme3.texture.Texture3D expectedVolume = volume(expectedData.duplicate());
            float uv = frame == 4 ? 32 : 4;
            if (frame == 4) {
                expectedVolume.setMinFilter(com.jme3.texture.Texture.MinFilter.Trilinear);
                volume.setMinFilter(com.jme3.texture.Texture.MinFilter.Trilinear);
            }
            quad.getMesh().setBuffer(com.jme3.scene.VertexBuffer.Type.TexCoord, 2,
                    new float[]{0, 0, uv, 0, uv, uv, 0, uv});
            quad.updateGeometricState();
            material.setTexture("Texture", expectedVolume);
            byte[] expected = draw(renderer, renderManager, reference, camera, new Geometry[]{quad});
            material.setTexture("Texture", volume);
            byte[] actual = draw(backend, manager, destination, camera, new Geometry[]{quad});
            Files.write(output.resolve("opengl-volume-update-" + frame + ".rgba"), expected);
            Files.write(output.resolve("vulkan-volume-update-" + frame + ".rgba"), actual);
            if (!Arrays.equals(expected, actual) || previous != null && Arrays.equals(previous, actual)) {
                throw new AssertionError("Volume region/mip preservation mismatch: " + frame);
            }
            previous = actual;
            backend.postFrame();
            renderer.deleteImage(expectedVolume.getImage());
        }
        System.out.println("RGI_VOLUME_UPDATES_OK cases=5 regions=3 lateMip=1");
    }

    private static com.jme3.texture.Texture3D volume(ByteBuffer data) {
        Image image = new Image(Image.Format.R32F, 32, 16, 8,
                new java.util.ArrayList<>(java.util.Collections.singletonList(data)), com.jme3.texture.image.ColorSpace.Linear);
        com.jme3.texture.Texture3D texture = new com.jme3.texture.Texture3D(image);
        texture.setMinFilter(com.jme3.texture.Texture.MinFilter.NearestNoMipMaps);
        texture.setMagFilter(com.jme3.texture.Texture.MagFilter.Nearest);
        texture.setWrap(com.jme3.texture.Texture.WrapMode.Repeat);
        return texture;
    }

    private void verifyPlanarUpdates(Renderer backend, RenderManager manager, FrameBuffer reference,
            FrameBuffer destination, Camera camera, Path output) throws Exception {
        Image.Format[] formats = {Image.Format.RGBA8, Image.Format.RGB8, Image.Format.BGR8,
            Image.Format.ABGR8, Image.Format.ARGB8, Image.Format.BGRA8, Image.Format.R32F, Image.Format.RGBA16F};
        Geometry quad = new Geometry("Planar region updates", new com.jme3.scene.shape.Quad(2, 2));
        quad.setLocalTranslation(-1, -1, 0);
        quad.updateGeometricState();
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        quad.setMaterial(material);
        for (Image.Format format : formats) {
            int texelBytes = format.getBitsPerPixel() / 8;
            Image initial = planarImage(format, 64, 32, false);
            Image source = planarImage(format, 9, 7, true);
            ByteBuffer expectedData = BufferUtils.createByteBuffer(initial.getData(0).remaining());
            expectedData.put(initial.getData(0).duplicate()).flip();
            com.jme3.texture.Texture2D texture = planarTexture(initial);
            long sourceRevision = source.getContentRevision();
            long destinationRevision = initial.getContentRevision();
            for (int frame = 0; frame < 2; frame++) {
                int x = frame == 0 ? 3 : 29;
                int y = frame == 0 ? 2 : 19;
                int sourceX = frame == 0 ? 2 : 0;
                int sourceY = frame == 0 ? 1 : 0;
                int width = frame == 0 ? 5 : 9;
                int height = frame == 0 ? 4 : 7;
                if (frame == 0) {
                    renderer.modifyTexture(texture, source, x, y, sourceX, sourceY, width, height);
                    backend.modifyTexture(texture, source, x, y, sourceX, sourceY, width, height);
                } else {
                    renderer.modifyTexture(texture, source, x, y);
                    backend.modifyTexture(texture, source, x, y);
                }
                for (int row = 0; row < height; row++) {
                    for (int column = 0; column < width * texelBytes; column++) {
                        expectedData.put(((y + row) * 64 + x) * texelBytes + column,
                                source.getData(0).get(((sourceY + row) * 9 + sourceX) * texelBytes + column));
                    }
                }
                Image expectedImage = new Image(format, 64, 32, expectedData.duplicate(), com.jme3.texture.image.ColorSpace.Linear);
                material.setTexture("ColorMap", planarTexture(expectedImage));
                byte[] expected = draw(renderer, renderManager, reference, camera, new Geometry[]{quad});
                material.setTexture("ColorMap", texture);
                byte[] glUpdated = draw(renderer, renderManager, reference, camera, new Geometry[]{quad});
                byte[] actual = draw(backend, manager, destination, camera, new Geometry[]{quad});
                String name = "planar-update-" + format + "-" + frame;
                Files.write(output.resolve("opengl-" + name + ".rgba"), expected);
                Files.write(output.resolve("vulkan-" + name + ".rgba"), actual);
                if (!Arrays.equals(expected, actual) || !Arrays.equals(expected, glUpdated)) {
                    throw new AssertionError("Planar region update mismatch: " + name);
                }
                if (source.getContentRevision() != sourceRevision || initial.getContentRevision() != destinationRevision) {
                    throw new AssertionError("Planar upload changed CPU image revisions");
                }
                backend.postFrame();
                renderer.deleteImage(expectedImage);
            }
        }
        System.out.println("RGI_PLANAR_UPDATES_OK formats=8 cases=16");
    }

    private static com.jme3.texture.Texture2D planarTexture(Image image) {
        com.jme3.texture.Texture2D texture = new com.jme3.texture.Texture2D(image);
        texture.setMinFilter(com.jme3.texture.Texture.MinFilter.NearestNoMipMaps);
        texture.setMagFilter(com.jme3.texture.Texture.MagFilter.Nearest);
        return texture;
    }

    private static Image planarImage(Image.Format format, int width, int height, boolean varied) {
        ByteBuffer data = BufferUtils.createByteBuffer(width * height * format.getBitsPerPixel() / 8);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (format == Image.Format.R32F) {
                    data.putFloat(varied ? .125f * (1 + (x + y) % 5) : .25f);
                } else if (format == Image.Format.RGBA16F) {
                    for (int c = 0; c < 4; c++) {
                        data.putShort(com.jme3.math.FastMath.convertFloatToHalf(c == 3 ? 1
                                : varied ? .125f * (1 + (x + y + c) % 5) : .25f));
                    }
                } else {
                    int r = varied ? 32 + x * 16 : 32;
                    int g = varied ? 64 + y * 16 : 32;
                    int b = varied ? 128 : 32;
                    int[] channels;
                    switch (format) {
                        case RGB8:
                            channels = new int[]{r, g, b};
                            break;
                        case BGR8:
                            channels = new int[]{b, g, r};
                            break;
                        case ABGR8:
                            channels = new int[]{255, b, g, r};
                            break;
                        case ARGB8:
                            channels = new int[]{255, r, g, b};
                            break;
                        case BGRA8:
                            channels = new int[]{b, g, r, 255};
                            break;
                        default:
                            channels = new int[]{r, g, b, 255};
                            break;
                    }
                    for (int value : channels) {
                        data.put((byte) value);
                    }
                }
            }
        }
        data.flip();
        return new Image(format, width, height, data, com.jme3.texture.image.ColorSpace.Linear);
    }
}
