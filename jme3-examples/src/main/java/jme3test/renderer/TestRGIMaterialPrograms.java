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
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.material.Technique;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.rgi.*;
import com.jme3.scene.Geometry;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.Shader;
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
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Compares unchanged Unshaded.j3md shader programs against normal OpenGL Material
 * draws. Entry: main, no controls; requires OpenGL 4.3 plus optional Vulkan 1.0.
 * The ordinary Material path supplies the loaded sources/defines and reference
 * pixels. The isolated Vulkan device consumes those same sources and immutable
 * numerical/texture bindings. It then renders the same Geometry/Material directly
 * through Vulkan's ordinary Renderer adapter, including six successive frames
 * with transform, color, shared Image and vertex-buffer updates, four queued
 * updates of one texture checked against a CPU quadrant oracle, then 144 texture
 * format/filter/color-space/mip cases. No asset file or shader expression is rewritten.
 *
 * <pre>{@code
 * // 第一步：用 examples runtimeClasspath 运行本例，不启动 SDK。
 * java -cp <examples-runtime-classpath> jme3test.renderer.TestRGIMaterialPrograms --verify
 * // 第二步：普通 Material/J3MD 在 OpenGL 绘制两份不同颜色和变换的 Geometry。
 * // 第三步：将同一已加载程序送入 Vulkan RGI，后端生成所需声明和数值缓冲。
 * // 第四步：在一个 pass 绑定两份参数，读取 RGBA 与普通 Material 结果逐字节比较。
 * // 第五步：调用 VulkanDrv.RGICreateRenderer，使用普通 RenderManager 再绘制同一 Geometry。
 * // 第六步：连续修改变换、颜色、纹理和顶点，逐帧对照两个后端并 postFrame。
 * // 第七步：验证六种字节格式、全部 minFilter、sRGB 和预生成/自动 mip 链。
 * // 第八步：保持全部依赖存活，GPU 完成后关闭独立 Vulkan 设备。
 * }</pre>
 *
 * <p>Output: build/rgi-material-programs, override -Drgi.material.output=PATH.
 * Full verification currently reports 24 automatic sRGB mip-generation mismatches.
 * To run the remaining 120 cases while that defect is explicitly deferred, pass
 * -Drgi.material.deferSrgbGeneration=true; the result reports the omitted count.
 * The default is false and retains the strict full comparison.</p>
 * <p>rgi.material.defaultAnisotropy (default 1) and rgi.material.textureAnisotropy
 * (default 0, inherit) exercise global and per-texture filtering in the texture
 * matrix. Unsupported devices keep filtering at1; use the queried capability
 * and limit in applications. Restore the renderer default after custom draws.</p>
 * <p>rgi.material.stretchUV=true uses a 16:1 UV scale ratio to stress anisotropic
 * minification; default false preserves the original texture matrix.</p>
 * <p>rgi.material.diagnosticMipColors=true isolates one supplied linear RGBA8
 * trilinear case, replacing each mip with a distinct constant intensity to
 * expose LOD selection. This is diagnostic only and cannot pass the full matrix.</p>
 * <p>
 * This verifies both explicit programs and initial ordinary asset import. It
 * does not claim a complete Vulkan Renderer/Material asset bridge, other shading
 * models, FrameGraph, depth, presentation or FPS
 * acceptance. Production applications continue using Material and Geometry.</p>
 */
public final class TestRGIMaterialPrograms extends SimpleApplication {
    private static final int WIDTH = 160;
    private static final int HEIGHT = 112;

    public static void main(String[] args) {
        TestRGIMaterialPrograms app = new TestRGIMaterialPrograms();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setResolution(WIDTH, HEIGHT);
        settings.setVSync(false);
        settings.setGraphicsDebug(Boolean.getBoolean("rgi.debug"));
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        RGIInterface vulkan = null;
        FrameBuffer referenceTarget = null;
        try {
            getSceneServices().setEnabled(false);
            vulkan = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
            Texture2D referenceColor = new Texture2D(WIDTH, HEIGHT, Image.Format.RGBA8);
            referenceTarget = new FrameBuffer(WIDTH, HEIGHT, 1);
            referenceTarget.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(referenceColor));
            Camera camera = new Camera(WIDTH, HEIGHT);
            camera.setParallelProjection(true);
            camera.setFrustum(.1f, 10, -1, 1, 1, -1);
            camera.setLocation(new Vector3f(0, 0, 3));
            camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
            renderManager.setCamera(camera, false);
            Texture2D texture = new Texture2D(new Image(Image.Format.RGBA8, 2, 2, texels(), ColorSpace.Linear));
            texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
            texture.setMagFilter(Texture.MagFilter.Nearest);
            Geometry[] geometry = new Geometry[2];
            ColorRGBA[] colors = {new ColorRGBA(1, .5f, .25f, 1), new ColorRGBA(.25f, .5f, 1, 1)};
            Matrix4f[] transforms = new Matrix4f[2];
            Shader source = null;
            renderer.setFrameBuffer(referenceTarget);
            renderer.setViewPort(0, 0, WIDTH, HEIGHT);
            renderer.clearClipRect();
            renderer.setBackgroundColor(ColorRGBA.Black);
            renderer.clearBuffers(true, false, false);
            for (int i = 0; i < geometry.length; i++) {
                Geometry quad = new Geometry("Material shader reference " + i, new Quad(1, 1));
                quad.setLocalScale(.65f, 1.2f, 1);
                quad.setLocalTranslation(i == 0 ? -.8f : .15f, -.6f, 0);
                Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
                material.setColor("Color", colors[i]);
                material.setTexture("ColorMap", texture);
                material.getAdditionalRenderState().setDepthTest(false);
                material.getAdditionalRenderState().setDepthWrite(false);
                material.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
                quad.setMaterial(material);
                quad.updateGeometricState();
                geometry[i] = quad;
                renderManager.renderGeometry(quad);
                Technique technique = material.getActiveTechnique();
                source = technique.getDef().getShader(assetManager, renderer.getCaps(), technique.getDynamicDefines());
                transforms[i] = ((Matrix4f) source.getUniform("g_WorldViewProjectionMatrix").getValue()).clone();
            }
            ByteBuffer reference = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
            renderer.readFrameBufferWithFormat(referenceTarget, reference, Image.Format.RGBA8);
            reference.clear();
            byte[] expected = new byte[reference.remaining()];
            reference.get(expected);
            int[] coverage = new int[2];
            for (int y = 0; y < HEIGHT; y++) {
                for (int x = 0; x < WIDTH; x++) {
                    int pixel = (y * WIDTH + x) * 4;
                    if (expected[pixel] != 0 || expected[pixel + 1] != 0 || expected[pixel + 2] != 0) {
                        coverage[x < WIDTH / 2 ? 0 : 1]++;
                    }
                }
            }
            if (coverage[0] < 500 || coverage[1] < 500) {
                throw new AssertionError("Ordinary Material reference lacks both colored quads");
            }
            List<RGIShaderProgram.Stage> stages = new ArrayList<>();
            for (Shader.ShaderSource stage : source.getSources()) {
                stages.add(new RGIShaderProgram.Stage(stage.getType(), stage.getLanguage(), stage.getSource(), stage.getDefines()));
            }
            RGIShaderProgram program = vulkan.RGICreateShaderProgram(
                    new RGIShaderProgram.Descriptor(stages.toArray(new RGIShaderProgram.Stage[0])));
            RGITexture sampled = vulkan.RGICreateTextureResource(new RGITexture.Descriptor(2, 2), texels());
            ByteBuffer vertices = BufferUtils.createByteBuffer(120).order(ByteOrder.nativeOrder());
            for (float value : new float[]{0, 0, 0, 0, 0, 1, 0, 0, 1, 0, 1, 1, 0, 1, 1,
                0, 0, 0, 0, 0, 1, 1, 0, 1, 1, 0, 1, 0, 0, 1}) {
                vertices.putFloat(value);
            }
            vertices.flip();
            RGIBuffer vertex = vulkan.RGICreateBufferResource(new RGIBuffer.Descriptor(120, RGIBuffer.Descriptor.Usage.VERTEX), vertices);
            RGIVertexLayout layout = new RGIVertexLayout(
                    new RGIVertexLayout.Attribute(0, 0, VertexBuffer.Type.Position, VertexBuffer.Format.Float, 3, 20, 0, 0, false),
                    new RGIVertexLayout.Attribute(1, 0, VertexBuffer.Type.TexCoord, VertexBuffer.Format.Float, 2, 20, 12, 0, false));
            RGIVertexInput input = vulkan.RGICreateVertexInput(new RGIVertexInput.Descriptor(null, null, 0,
                    new RGIVertexInput.Attribute(vertex, VertexBuffer.Type.Position, VertexBuffer.Format.Float, 3, 20, 0, 0, false),
                    new RGIVertexInput.Attribute(vertex, VertexBuffer.Type.TexCoord, VertexBuffer.Format.Float, 2, 20, 12, 0, false)));
            RenderState state = new RenderState();
            state.setDepthTest(false);
            state.setDepthWrite(false);
            state.setFaceCullMode(RenderState.FaceCullMode.Off);
            RGIGraphicsPipeline pipeline = vulkan.RGICreateGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(
                    program, layout, state, RGIGraphicsPipeline.Topology.TRIANGLES, 0,
                    new Image.Format[]{Image.Format.RGBA8}, null, 1));
            RGIShaderBindings[] bindings = new RGIShaderBindings[2];
            for (int i = 0; i < bindings.length; i++) {
                bindings[i] = vulkan.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(program,
                        new RGIShaderBindings.Value("g_WorldViewProjectionMatrix", VarType.Matrix4, transforms[i]),
                        new RGIShaderBindings.Value("m_Color", VarType.Vector4, colors[i]),
                        new RGIShaderBindings.Value("m_ColorMap", VarType.Texture2D, sampled),
                        new RGIShaderBindings.Value("m_LightMap", VarType.Texture2D, sampled)));
            }
            RGIRenderTarget target = vulkan.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(WIDTH, HEIGHT));
            vulkan.RGIBeginResourcePass(target, 0, 0, 0, 1);
            RGICommandContext commands = vulkan.RGIGetCommandContext();
            commands.RGISetGraphicsPipeline(pipeline);
            commands.RGISetVertexInput(input);
            for (RGIShaderBindings binding : bindings) {
                commands.RGISetShaderBindings(binding);
                commands.RGIDrawPrimitive(0, 6, 1);
            }
            vulkan.RGIEndResourcePass();
            vulkan.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
            ByteBuffer readback = BufferUtils.createByteBuffer(expected.length);
            vulkan.RGIReadRenderTargetResource(target, readback);
            byte[] actual = new byte[readback.remaining()];
            readback.get(actual);
            Path output = Path.of(System.getProperty("rgi.material.output", "build/rgi-material-programs"));
            Files.createDirectories(output);
            Files.write(output.resolve("opengl-material.rgba"), expected);
            Files.write(output.resolve("vulkan-program.rgba"), actual);
            if (!Arrays.equals(expected, actual)) {
                int mismatches = 0;
                for (int i = 0; i < expected.length; i++) {
                    if (expected[i] != actual[i]) {
                        mismatches++;
                    }
                }
                throw new AssertionError("Existing Material shader differs in " + mismatches + " bytes");
            }
            System.out.println("RGI_MATERIAL_PROGRAM_PIXELS_OK bytes=" + actual.length + " draws=2");
            // 第五步：普通 Material/Geometry 直接通过 Vulkan Renderer 提交，不手工复制顶点或参数。
            com.jme3.renderer.Renderer imported = (com.jme3.renderer.Renderer) vulkan.getClass()
                    .getMethod("RGICreateRenderer").invoke(vulkan);
            com.jme3.renderer.RenderManager importedManager = new com.jme3.renderer.RenderManager(imported);
            FrameBuffer importedTarget = new FrameBuffer(WIDTH, HEIGHT, 1);
            importedTarget.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(new Texture2D(WIDTH, HEIGHT, Image.Format.RGBA8)));
            imported.setFrameBuffer(importedTarget);
            importedManager.setCamera(camera, false);
            imported.setBackgroundColor(ColorRGBA.Black);
            imported.clearBuffers(true, false, false);
            for (Geometry item : geometry) {
                importedManager.renderGeometry(item);
            }
            ByteBuffer importedReadback = BufferUtils.createByteBuffer(expected.length);
            imported.readFrameBufferWithFormat(importedTarget, importedReadback, Image.Format.RGBA8);
            byte[] importedPixels = new byte[importedReadback.remaining()];
            importedReadback.get(importedPixels);
            Files.write(output.resolve("vulkan-material.rgba"), importedPixels);
            if (!Arrays.equals(expected, importedPixels)) {
                int mismatches = 0;
                for (int i = 0; i < expected.length; i++) {
                    if (expected[i] != importedPixels[i]) {
                        mismatches++;
                    }
                }
                throw new AssertionError("Ordinary Vulkan Material differs in " + mismatches + " bytes");
            }
            imported.postFrame();
            System.out.println("RGI_MATERIAL_ADAPTER_PIXELS_OK bytes=" + importedPixels.length + " draws=2");
            for (int frame = 0; frame < 6; frame++) {
                geometry[0].setLocalTranslation(-.8f + frame * .06f, -.6f, 0);
                geometry[0].getMaterial().setColor("Color", new ColorRGBA(1, .25f + frame * .125f, .5f, 1));
                if (frame == 1) {
                    // 两个后端共用 Image；GL 清掉 dirty 标志后 Vulkan 仍须识别内容版本变化。
                    texture.getImage().getData(0).put(0, (byte) 64);
                    texture.getImage().setUpdateNeeded();
                }
                if (frame == 2) {
                    com.jme3.scene.VertexBuffer position = geometry[1].getMesh().getBuffer(VertexBuffer.Type.Position);
                    java.nio.FloatBuffer data = (java.nio.FloatBuffer) position.getData();
                    data.put(0, .125f);
                    position.updateData(data);
                }
                for (Geometry item : geometry) {
                    item.updateGeometricState();
                }
                renderer.setFrameBuffer(referenceTarget);
                renderManager.setCamera(camera, false);
                renderer.setViewPort(0, 0, WIDTH, HEIGHT);
                renderer.clearClipRect();
                renderer.setBackgroundColor(ColorRGBA.Black);
                renderer.clearBuffers(true, false, false);
                frameClip(renderer, frame);
                for (Geometry item : geometry) {
                    renderManager.renderGeometry(item);
                }
                ByteBuffer frameReference = BufferUtils.createByteBuffer(expected.length);
                renderer.readFrameBufferWithFormat(referenceTarget, frameReference, Image.Format.RGBA8);
                byte[] referencePixels = new byte[frameReference.remaining()];
                frameReference.get(referencePixels);
                imported.setFrameBuffer(importedTarget);
                importedManager.setCamera(camera, false);
                imported.clearClipRect();
                imported.setBackgroundColor(ColorRGBA.Black);
                imported.clearBuffers(true, false, false);
                frameClip(imported, frame);
                for (Geometry item : geometry) {
                    importedManager.renderGeometry(item);
                }
                ByteBuffer frameActual = BufferUtils.createByteBuffer(expected.length);
                imported.readFrameBufferWithFormat(importedTarget, frameActual, Image.Format.RGBA8);
                byte[] actualPixels = new byte[frameActual.remaining()];
                frameActual.get(actualPixels);
                Files.write(output.resolve("opengl-frame-" + frame + ".rgba"), referencePixels);
                Files.write(output.resolve("vulkan-frame-" + frame + ".rgba"), actualPixels);
                if (!Arrays.equals(referencePixels, actualPixels)) {
                    throw new AssertionError("Material resource/parameter update differs in frame " + frame);
                }
                imported.postFrame();
            }
            System.out.println("RGI_MATERIAL_ADAPTER_UPDATES_OK frames=6 transforms=6 textureUpdates=1 vertexUpdates=1 scissorCases=2");
            verifyQueuedTextureUpdates(imported, importedManager, importedTarget, referenceTarget, camera, output);
            verifyTextures(imported, importedManager, importedTarget, referenceTarget, camera, geometry, output);
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        } finally {
            if (vulkan != null) {
                vulkan.RGICloseResourceCommands();
            }
            renderer.setFrameBuffer(null);
            if (referenceTarget != null) {
                renderer.deleteFrameBuffer(referenceTarget);
            }
            stop();
        }
    }

    /** Four updates and draws share one submission; each quadrant must retain its own version. */
    private void verifyQueuedTextureUpdates(Renderer imported, RenderManager importedManager,
            FrameBuffer importedTarget, FrameBuffer referenceTarget, Camera camera, Path output) throws Exception {
        int[][] colors = {{255, 0, 0}, {0, 255, 0}, {0, 0, 255}, {255, 255, 255}};
        for (int backend = 0; backend < 2; backend++) {
            Renderer selected = backend == 0 ? renderer : imported;
            RenderManager manager = backend == 0 ? renderManager : importedManager;
            FrameBuffer target = backend == 0 ? referenceTarget : importedTarget;
            ByteBuffer bytes = BufferUtils.createByteBuffer(4);
            Texture2D texture = new Texture2D(new Image(Image.Format.RGBA8, 1, 1, bytes, ColorSpace.Linear));
            texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
            texture.setMagFilter(Texture.MagFilter.Nearest);
            Geometry quad = new Geometry("Ordered texture updates", new Quad(1, 1));
            Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
            material.setTexture("ColorMap", texture);
            material.getAdditionalRenderState().setDepthTest(false);
            material.getAdditionalRenderState().setDepthWrite(false);
            material.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
            quad.setMaterial(material);
            manager.setCamera(camera, false);
            selected.setFrameBuffer(target);
            selected.setViewPort(0, 0, WIDTH, HEIGHT);
            selected.clearClipRect();
            selected.setBackgroundColor(ColorRGBA.Black);
            selected.clearBuffers(true, false, false);
            for (int draw = 0; draw < 4; draw++) {
                bytes.put(0, (byte) colors[draw][0]);
                bytes.put(1, (byte) colors[draw][1]);
                bytes.put(2, (byte) colors[draw][2]);
                bytes.put(3, (byte) 255);
                texture.getImage().setUpdateNeeded();
                quad.setLocalTranslation(draw % 2 - 1, draw / 2 - 1, 0);
                quad.updateGeometricState();
                manager.renderGeometry(quad);
            }
            // Staging must own the uploaded bytes before the caller reuses its buffer.
            bytes.putInt(0, 0);
            selected.deleteImage(texture.getImage());
            ByteBuffer pixels = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
            selected.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA8);
            byte[] result = new byte[pixels.remaining()];
            pixels.get(result);
            String name = backend == 0 ? "opengl" : "vulkan";
            Files.write(output.resolve(name + "-queued-texture-updates.rgba"), result);
            for (int y = 0; y < HEIGHT; y++) {
                for (int x = 0; x < WIDTH; x++) {
                    int quadrant = (y >= HEIGHT / 2 ? 2 : 0) + (x >= WIDTH / 2 ? 1 : 0);
                    int pixel = (y * WIDTH + x) * 4;
                    for (int channel = 0; channel < 4; channel++) {
                        int expected = channel == 3 ? 255 : colors[quadrant][channel];
                        if ((result[pixel + channel] & 255) != expected) {
                            throw new AssertionError(name + " queued texture update lost draw " + quadrant);
                        }
                    }
                }
            }
            selected.postFrame();
        }
        System.out.println("RGI_QUEUED_TEXTURE_UPDATES_OK draws=4 cpuOracle=true deletedBeforeSubmit=true");
    }

    private static void frameClip(com.jme3.renderer.Renderer renderer, int frame) {
        if (frame == 3) {
            renderer.setClipRect(WIDTH / 4, HEIGHT / 4, WIDTH / 2, HEIGHT / 2);
        } else if (frame == 4) {
            renderer.setClipRect(-20, -20, 10, 10);
            renderer.setBackgroundColor(ColorRGBA.Magenta);
            renderer.clearBuffers(true, false, false);
        }
    }

    private void verifyTextures(com.jme3.renderer.Renderer imported, com.jme3.renderer.RenderManager importedManager,
            FrameBuffer importedTarget, FrameBuffer referenceTarget, Camera camera, Geometry[] geometry, Path output) throws Exception {
        int referenceDefault = renderer.getDefaultAnisotropicFilter();
        int importedDefault = imported.getDefaultAnisotropicFilter();
        int requestedDefault = Integer.getInteger("rgi.material.defaultAnisotropy", 1);
        renderer.setDefaultAnisotropicFilter(requestedDefault);
        imported.setDefaultAnisotropicFilter(requestedDefault);
        if (renderer.getDefaultAnisotropicFilter() != requestedDefault || imported.getDefaultAnisotropicFilter() != requestedDefault) {
            throw new AssertionError("Anisotropic filtering default was not retained");
        }
        for (Geometry item : geometry) {
            com.jme3.scene.VertexBuffer uv = item.getMesh().getBuffer(VertexBuffer.Type.TexCoord);
            java.nio.FloatBuffer values = (java.nio.FloatBuffer) uv.getData();
            for (int i = 0; i < values.limit(); i++) {
                float scale = Boolean.getBoolean("rgi.material.stretchUV") ? (i % 2 == 0 ? 64 : 4) : 16;
                values.put(i, values.get(i) * scale);
            }
            uv.updateData(values);
        }
        int cases = 0;
        int failures = 0;
        int deferred = 0;
        boolean diagnosticMipColors = Boolean.getBoolean("rgi.material.diagnosticMipColors");
        for (boolean suppliedMips : new boolean[]{false, true}) {
            for (Image.Format format : new Image.Format[]{Image.Format.RGBA8, Image.Format.RGB8, Image.Format.BGR8,
                Image.Format.ABGR8, Image.Format.ARGB8, Image.Format.BGRA8}) {
                for (Texture.MinFilter filter : Texture.MinFilter.values()) {
                    for (boolean srgb : new boolean[]{false, true}) {
                        if (diagnosticMipColors && (!suppliedMips || srgb || format != Image.Format.RGBA8
                                || filter != Texture.MinFilter.Trilinear)) {
                            continue;
                        }
                        if (Boolean.getBoolean("rgi.material.deferSrgbGeneration") && !suppliedMips
                                && srgb && filter.usesMipMapLevels()) {
                            deferred++;
                            continue;
                        }
                        int components = format == Image.Format.RGB8 || format == Image.Format.BGR8 ? 3 : 4;
                        ByteBuffer data = BufferUtils.createByteBuffer(64 * 64 * components);
                        for (int y = 0; y < 64; y++) {
                            for (int x = 0; x < 64; x++) {
                                byte r = (byte) (x * 17 + y * 3);
                                byte g = (byte) (x * 5 + y * 7);
                                byte b = (byte) (x * 11 + y * 13);
                                switch (format) {
                                    case RGB8:
                                        data.put(r).put(g).put(b);
                                        break;
                                    case BGR8:
                                        data.put(b).put(g).put(r);
                                        break;
                                    case ABGR8:
                                        data.put((byte) 255).put(b).put(g).put(r);
                                        break;
                                    case ARGB8:
                                        data.put((byte) 255).put(r).put(g).put(b);
                                        break;
                                    case BGRA8:
                                        data.put(b).put(g).put(r).put((byte) 255);
                                        break;
                                    default:
                                        data.put(r).put(g).put(b).put((byte) 255);
                                }
                            }
                        }
                        data.flip();
                        Image image = new Image(format, 64, 64, data, ColorSpace.sRGB);
                        if (suppliedMips) {
                            com.jme3.util.MipMapGenerator.generateMipMaps(image, srgb, false);
                            if (diagnosticMipColors) {
                                ByteBuffer levels = image.getData(0);
                                int offset = 0;
                                for (int level = 0; level < image.getMipMapSizes().length; level++) {
                                    int end = offset + image.getMipMapSizes()[level];
                                    while (offset < end) {
                                        levels.put(offset++, (byte) (level * 32));
                                        levels.put(offset++, (byte) 0);
                                        levels.put(offset++, (byte) 0);
                                        levels.put(offset++, (byte) 255);
                                    }
                                }
                            }
                        }
                        Texture2D texture = new Texture2D(image);
                        texture.setMinFilter(filter);
                        texture.setMagFilter(Texture.MagFilter.Bilinear);
                        texture.setWrap(Texture.WrapMode.Repeat);
                        texture.setAnisotropicFilter(Integer.getInteger("rgi.material.textureAnisotropy", 0));
                        for (Geometry item : geometry) {
                            item.getMaterial().setTexture("ColorMap", texture);
                        }
                        renderer.setLinearizeSrgbImages(srgb);
                        imported.setLinearizeSrgbImages(srgb);
                        byte[] expected = renderMaterialFrame(renderer, renderManager, referenceTarget, camera, geometry);
                        if (!suppliedMips && format == Image.Format.RGBA8 && filter == Texture.MinFilter.NearestNearestMipMap && srgb) {
                            dumpGeneratedMips(texture, output);
                        }
                        byte[] actual = renderMaterialFrame(imported, importedManager, importedTarget, camera, geometry);
                        String name = "texture-" + format + "-" + filter + "-" + srgb + (suppliedMips ? "-supplied" : "");
                        Files.write(output.resolve("opengl-" + name + ".rgba"), expected);
                        Files.write(output.resolve("vulkan-" + name + ".rgba"), actual);
                        if (!Arrays.equals(expected, actual)) {
                            int different = 0;
                            for (int i = 0; i < expected.length; i++) {
                                if (expected[i] != actual[i]) {
                                    different++;
                                }
                            }
                            System.err.println("Material texture case differs: " + name + " bytes=" + different);
                            failures++;
                        }
                        imported.postFrame();
                        cases++;
                    }
                }
            }
        }
        renderer.setLinearizeSrgbImages(false);
        imported.setLinearizeSrgbImages(false);
        renderer.setDefaultAnisotropicFilter(referenceDefault);
        imported.setDefaultAnisotropicFilter(importedDefault);
        if (failures != 0) {
            throw new AssertionError("Material texture mismatches: " + failures + "/" + cases);
        }
        System.out.println("RGI_MATERIAL_TEXTURES_OK cases=" + cases + " deferredSrgbGeneration=" + deferred
                + " diagnosticMipColors=" + diagnosticMipColors);
    }

    private static byte[] renderMaterialFrame(com.jme3.renderer.Renderer renderer, com.jme3.renderer.RenderManager manager,
            FrameBuffer target, Camera camera, Geometry[] geometry) {
        renderer.setFrameBuffer(target);
        manager.setCamera(camera, false);
        renderer.setViewPort(0, 0, WIDTH, HEIGHT);
        renderer.clearClipRect();
        renderer.setBackgroundColor(ColorRGBA.Black);
        renderer.clearBuffers(true, false, false);
        for (Geometry item : geometry) {
            manager.renderGeometry(item);
        }
        ByteBuffer data = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        renderer.readFrameBufferWithFormat(target, data, Image.Format.RGBA8);
        byte[] pixels = new byte[data.remaining()];
        data.get(pixels);
        return pixels;
    }

    private static void dumpGeneratedMips(Texture texture, Path output) throws Exception {
        Class<?> gl = Class.forName("org.lwjgl.opengl.GL11");
        int previous = (Integer) gl.getMethod("glGetInteger", int.class).invoke(null, 0x8069);
        gl.getMethod("glBindTexture", int.class, int.class).invoke(null, 0x0DE1, texture.getImage().getId());
        try {
            for (int level = 0; level < 7; level++) {
                int size = Math.max(1, 64 >> level);
                ByteBuffer data = BufferUtils.createByteBuffer(size * size * 4);
                gl.getMethod("glGetTexImage", int.class, int.class, int.class, int.class, ByteBuffer.class)
                        .invoke(null, 0x0DE1, level, 0x1908, 0x1401, data);
                byte[] bytes = new byte[data.remaining()];
                data.get(bytes);
                Files.write(output.resolve("opengl-generated-mip-" + level + ".rgba"), bytes);
            }
        } finally {
            gl.getMethod("glBindTexture", int.class, int.class).invoke(null, 0x0DE1, previous);
        }
    }

    private static ByteBuffer texels() {
        ByteBuffer bytes = BufferUtils.createByteBuffer(16);
        bytes.put(new byte[]{-1, 0, 0, -1, 0, -1, 0, -1, 0, 0, -1, -1, -1, -1, -1, -1}).flip();
        return bytes;
    }
}
