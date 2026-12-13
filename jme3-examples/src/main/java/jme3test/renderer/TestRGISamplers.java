/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors may
 *   be used to endorse or promote products derived from this software without
 *   specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Caps;
import com.jme3.renderer.opengl.OpenGLDrv;
import com.jme3.renderer.rgi.*;
import com.jme3.scene.Geometry;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.Shader.ShaderType;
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
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * Native verification of independent samplers for one single-mip RGBA8 texture.
 * Entry: main, no interactive controls. Requires desktop OpenGL 4.3 or Vulkan 1.0.
 * Vulkan generates uniform/interface declarations at compile time from the same
 * fixture; shader calculations remain unchanged. The inline
 * GLSL is a dedicated low-level test fixture; ordinary applications still use
 * Material/J3MD, and no existing shader asset is changed.
 *
 * <pre>{@code
 * // 第一步：用 examples runtimeClasspath 运行；失败退出码为 1。
 * java -cp <examples-runtime-classpath> jme3test.renderer.TestRGISamplers --verify
 * java -Drgi.sampler.output=build/rgi-samplers-vulkan -cp <examples-runtime-classpath> jme3test.renderer.TestRGISamplers --vulkan
 * // 第二步：同一 texture 创建 nearest/linear 与 clamp/repeat/mirrored-repeat sampler。
 * // SampledTextureBinding 保存 texture + sampler，不修改原图像的采样状态。
 * // 第三步：直接 A/B/A 绘制与 RGICommandList 回放逐字节比较。
 * // 第四步：录制后请求销毁 texture 和 sampler，已录制内容仍必须完成。
 * // 第五步：在显式资源关闭前后，用同一普通纹理 Material 验证采样状态恢复。
 * }</pre>
 *
 * <p>Output defaults to build/rgi-samplers; override -Drgi.sampler.output=PATH.
 * Fixed 160x112 RGBA files and SHA-256 values permit external comparison. The
 * test also requires changes in pixels when filtering/addressing changes, so a
 * backend that ignores sampler objects cannot pass on identical blank images.
 * It tests owner-thread creation/replay and resource retention, not complete
 * legacy capture, other texture dimensions, mip filtering or FPS. OpenGL also
 * tests retention and Material restoration. Vulkan recorded replay uses explicit
 * caller-owned lifetime and keeps dependencies alive through completion.</p>
 */
public final class TestRGISamplers extends SimpleApplication {
    private static final int WIDTH = 160;
    private static final int HEIGHT = 112;
    private static final String VERTEX =
            "layout(location=0) in vec2 inPosition;\n"
            + "layout(location=1) in vec2 inTexCoord;\n"
            + "uniform vec2 u_Offset;\n"
            + "out vec2 uv;\n"
            + "void main() { uv = inTexCoord; gl_Position = vec4(inPosition + u_Offset, 0.0, 1.0); }\n";
    private static final String FRAGMENT =
            "uniform sampler2D u_Texture;\n"
            + "in vec2 uv;\n"
            + "layout(location=0) out vec4 result;\n"
            + "void main() { result = texture(u_Texture, uv); }\n";
    private static final String TWO_SAMPLERS =
            "uniform sampler2D u_First;\n"
            + "uniform sampler2D u_Second;\n"
            + "in vec2 uv;\n"
            + "layout(location=0) out vec4 result;\n"
            + "void main() { vec4 first = texture(u_First, uv); vec4 second = texture(u_Second, uv);\n"
            + "result = uv.x < 0.5 ? first : second; }\n";

    private final Path output = Path.of(System.getProperty("rgi.sampler.output", "build/rgi-samplers"));
    private FrameBuffer legacyTarget;
    private Texture2D legacyColor;
    private Texture2D legacyTexture;
    private Geometry legacyQuad;
    private Camera legacyCamera;
    private byte[] legacyReference;

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--vulkan")) {
            RGIInterface device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv")
                    .getConstructor().newInstance();
            try {
                TestRGISamplers diagnostic = new TestRGISamplers();
                Files.createDirectories(diagnostic.output);
                diagnostic.verify(device, false);
                System.out.println("RGI_SAMPLERS_PASS backend=vulkan width=" + WIDTH + " height=" + HEIGHT);
            } finally {
                device.RGICloseResourceCommands();
            }
            return;
        }
        TestRGISamplers app = new TestRGISamplers();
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
        Throwable failure = null;
        try {
            getSceneServices().setEnabled(false);
            setDisplayFps(false);
            setDisplayStatView(false);
            flyCam.setEnabled(false);
            if (!(renderer instanceof RGIRenderer)
                    || !(((RGIRenderer) renderer).getRGI() instanceof OpenGLDrv)
                    || !renderer.getCaps().contains(Caps.OpenGL43)) {
                throw new UnsupportedOperationException("This diagnostic requires desktop OpenGL 4.3");
            }
            Files.createDirectories(output);
            initializeLegacy();
            legacyReference = legacyFrame();
            write("legacy-before", legacyReference);
            verify(((RGIRenderer) renderer).getRGI(), true);
            verifyLegacy("legacy-after-close");
        } catch (Throwable problem) {
            failure = problem;
        } finally {
            try {
                cleanupLegacy();
            } catch (Throwable cleanupFailure) {
                if (failure == null) {
                    failure = cleanupFailure;
                } else {
                    failure.addSuppressed(cleanupFailure);
                }
            }
        }
        if (failure != null) {
            handleError("RGI sampler verification failed", failure);
        } else {
            System.out.println("RGI_SAMPLERS_PASS width=" + WIDTH + " height=" + HEIGHT);
            stop();
        }
    }

    @Override
    public void handleError(String message, Throwable failure) {
        System.err.println(message);
        if (failure != null) {
            failure.printStackTrace();
        }
        System.exit(1);
    }

    private void verify(RGIInterface device, boolean retained) throws Exception {
        if (!device.RGISupportsResourceCommands()) {
            throw new UnsupportedOperationException("Explicit resource commands unavailable");
        }
        RGICommandList list = null;
        try {
            RGITexture texture = device.RGICreateTextureResource(new RGITexture.Descriptor(2, 2), texels());
            RGISampler nearestClamp = sampler(device, RGISampler.Filter.NEAREST, RGISampler.Wrap.CLAMP_TO_EDGE);
            RGISampler linearClamp = sampler(device, RGISampler.Filter.LINEAR, RGISampler.Wrap.CLAMP_TO_EDGE);
            RGISampler nearestRepeat = sampler(device, RGISampler.Filter.NEAREST, RGISampler.Wrap.REPEAT);
            RGISampler linearRepeat = sampler(device, RGISampler.Filter.LINEAR, RGISampler.Wrap.REPEAT);
            RGISampler nearestMirror = sampler(device, RGISampler.Filter.NEAREST, RGISampler.Wrap.MIRRORED_REPEAT);
            RGIShaderProgram program = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                    new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", VERTEX, ""),
                    new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430", FRAGMENT, "")));
            RGISampler[] modes = {nearestClamp, linearClamp, nearestRepeat, linearRepeat, nearestMirror};
            RGIShaderBindings[][] pairs = new RGIShaderBindings[modes.length][2];
            for (int i = 0; i < modes.length; i++) {
                pairs[i][0] = bindings(device, program, texture, modes[i], -.42f);
                pairs[i][1] = bindings(device, program, texture, modes[i], .42f);
            }
            ByteBuffer vertices = BufferUtils.createByteBuffer(64).order(ByteOrder.nativeOrder());
            for (float value : new float[]{-.28f, -.75f, -.25f, -.25f, .28f, -.75f, 1.25f, -.25f,
                .28f, .75f, 1.25f, 1.25f, -.28f, .75f, -.25f, 1.25f}) {
                vertices.putFloat(value);
            }
            vertices.flip();
            ByteBuffer indices = BufferUtils.createByteBuffer(24).order(ByteOrder.nativeOrder());
            for (int value : new int[]{0, 1, 2, 2, 3, 0}) {
                indices.putInt(value);
            }
            indices.flip();
            RGIBuffer vertex = device.RGICreateBufferResource(new RGIBuffer.Descriptor(64,
                    RGIBuffer.Descriptor.Usage.VERTEX), vertices);
            RGIBuffer index = device.RGICreateBufferResource(new RGIBuffer.Descriptor(24,
                    RGIBuffer.Descriptor.Usage.INDEX), indices);
            RGIVertexLayout layout = new RGIVertexLayout(
                    new RGIVertexLayout.Attribute(0, 0, VertexBuffer.Type.Position,
                            VertexBuffer.Format.Float, 2, 16, 0, 0, false),
                    new RGIVertexLayout.Attribute(1, 0, VertexBuffer.Type.TexCoord,
                            VertexBuffer.Format.Float, 2, 16, 8, 0, false));
            RGIVertexInput input = device.RGICreateVertexInput(new RGIVertexInput.Descriptor(index, RGIIndexType.UINT32, 0,
                    new RGIVertexInput.Attribute(vertex, VertexBuffer.Type.Position,
                            VertexBuffer.Format.Float, 2, 16, 0, 0, false),
                    new RGIVertexInput.Attribute(vertex, VertexBuffer.Type.TexCoord,
                            VertexBuffer.Format.Float, 2, 16, 8, 0, false)));
            RenderState state = new RenderState();
            state.setDepthTest(false);
            state.setDepthWrite(false);
            state.setFaceCullMode(RenderState.FaceCullMode.Off);
            RGIGraphicsPipeline pipeline = device.RGICreateGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(
                    program, layout, state, RGIGraphicsPipeline.Topology.TRIANGLES, 0,
                    new Image.Format[]{Image.Format.RGBA8}, null, 1));
            RGIRenderTarget target = device.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(WIDTH, HEIGHT));
            String[] names = {"nearest-clamp", "linear-clamp", "nearest-repeat", "linear-repeat", "nearest-mirror"};
            byte[][] controls = new byte[modes.length][];
            for (int i = 0; i < modes.length; i++) {
                draw(device, device.RGIGetCommandContext(), target, pipeline, input, pairs[i][0], pairs[i][1]);
                controls[i] = read(device, target);
                requireCoverage(controls[i]);
                write(names[i], controls[i]);
            }
            requireDifferent("nearest/linear", controls[0], controls[1]);
            requireDifferent("clamp/repeat", controls[0], controls[2]);
            requireDifferent("repeat/mirrored-repeat", controls[2], controls[4]);
            // 同一次 Draw 同时采样同一纹理的两种状态，不能用修改 texture 参数来冒充独立 sampler。
            RGIShaderProgram simultaneous = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                    new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", VERTEX, ""),
                    new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430", TWO_SAMPLERS, "")));
            RGIGraphicsPipeline simultaneousPipeline = device.RGICreateGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(
                    simultaneous, layout, state, RGIGraphicsPipeline.Topology.TRIANGLES, 0,
                    new Image.Format[]{Image.Format.RGBA8}, null, 1));
            RGIShaderBindings simultaneousLeft = twoSamplers(device, simultaneous, texture, nearestClamp, linearRepeat, -.42f);
            RGIShaderBindings simultaneousRight = twoSamplers(device, simultaneous, texture, nearestClamp, linearRepeat, .42f);
            draw(device, device.RGIGetCommandContext(), target, simultaneousPipeline, input,
                    simultaneousLeft, simultaneousRight);
            byte[] expectedSimultaneous = controls[0].clone();
            for (int y = 0; y < HEIGHT; y++) {
                for (int x = 0; x < WIDTH; x++) {
                    float clipX = (x + .5f) * 2 / WIDTH - 1;
                    float center = clipX < 0 ? -.42f : .42f;
                    if (clipX >= center) {
                        int start = (y * WIDTH + x) * 4;
                        System.arraycopy(controls[3], start, expectedSimultaneous, start, 4);
                    }
                }
            }
            byte[] sampledSimultaneously = read(device, target);
            requireEqual("same texture with two simultaneous samplers", expectedSimultaneous, sampledSimultaneously);
            write("simultaneous-two-samplers", sampledSimultaneously);
            RGIShaderBindings a = pairs[0][0];
            RGIShaderBindings b = pairs[3][1];
            draw(device, device.RGIGetCommandContext(), target, pipeline, input, a, b);
            byte[] direct = read(device, target);
            requireCoverage(direct);
            byte[] expectedComposite = controls[0].clone();
            for (int y = 0; y < HEIGHT; y++) {
                int start = (y * WIDTH + WIDTH / 2) * 4;
                System.arraycopy(controls[3], start, expectedComposite, start, WIDTH / 2 * 4);
            }
            requireEqual("A/B/A restores A after B", expectedComposite, direct);
            write("direct-aba", direct);
            if (retained) {
                verifyLegacy("legacy-after-direct");
            }
            list = new RGICommandList(retained ? device.RGIGetResourceRetention() : RGIResourceRetention.callerOwned());
            record(list, target, pipeline, input, a, b);
            list.executeResources(device);
            byte[] replay = read(device, target);
            requireEqual("recorded A/B/A", direct, replay);
            write("replay-aba", replay);
            if (retained) {
                verifyLegacy("legacy-after-replay");
                record(list, target, pipeline, input, a, b);
                device.RGIDestroyResource(nearestClamp);
                device.RGIDestroyResource(linearRepeat);
                device.RGIDestroyResource(texture);
                list.executeResources(device);
                byte[] retired = read(device, target);
                requireEqual("retained samplers/texture after destruction requests", direct, retired);
                write("retired-replay", retired);
                verifyLegacy("legacy-after-retired-replay");
            }
            device.RGIWaitResourceCommands();
        } finally {
            if (list != null) {
                list.discard();
            }
            device.RGICloseResourceCommands();
        }
    }

    private static RGISampler sampler(RGIInterface device, RGISampler.Filter filter, RGISampler.Wrap wrap) {
        return device.RGICreateSamplerResource(new RGISampler.Descriptor(filter, filter, wrap, wrap));
    }

    private static RGIShaderBindings bindings(RGIInterface device, RGIShaderProgram program,
            RGITexture texture, RGISampler sampler, float offset) {
        return device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(program,
                new RGIShaderBindings.Value[]{new RGIShaderBindings.Value("u_Offset", VarType.Vector2, new Vector2f(offset, 0))},
                new RGIShaderBindings.BufferBinding[0], new RGIShaderBindings.SampledTextureBinding[]{
                    new RGIShaderBindings.SampledTextureBinding("u_Texture", texture, sampler)}));
    }

    private static RGIShaderBindings twoSamplers(RGIInterface device, RGIShaderProgram program,
            RGITexture texture, RGISampler first, RGISampler second, float offset) {
        return device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(program,
                new RGIShaderBindings.Value[]{new RGIShaderBindings.Value("u_Offset", VarType.Vector2, new Vector2f(offset, 0))},
                new RGIShaderBindings.BufferBinding[0], new RGIShaderBindings.SampledTextureBinding[]{
                    new RGIShaderBindings.SampledTextureBinding("u_First", texture, first),
                    new RGIShaderBindings.SampledTextureBinding("u_Second", texture, second)}));
    }

    private static void draw(RGICommands commands, RGICommandContext context, RGIRenderTarget target,
            RGIGraphicsPipeline pipeline, RGIVertexInput input, RGIShaderBindings a, RGIShaderBindings b) {
        commands.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
        commands.RGIBeginResourcePass(target, 0, 0, 0, 1);
        context.RGISetGraphicsPipeline(pipeline);
        context.RGISetVertexInput(input);
        context.RGISetShaderBindings(a);
        context.RGIDrawIndexedPrimitive(0, 6, 0, 1, 0, 4);
        context.RGISetShaderBindings(b);
        context.RGIDrawIndexedPrimitive(0, 6, 0, 1, 0, 4);
        context.RGISetShaderBindings(a);
        context.RGIDrawIndexedPrimitive(0, 6, 0, 1, 0, 4);
        commands.RGIEndResourcePass();
        commands.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
        commands.RGISubmitResourceCommands();
    }

    private static void record(RGICommandList list, RGIRenderTarget target, RGIGraphicsPipeline pipeline,
            RGIVertexInput input, RGIShaderBindings a, RGIShaderBindings b) {
        list.begin();
        draw(list, list, target, pipeline, input, a, b);
        list.seal();
    }

    private static ByteBuffer texels() {
        ByteBuffer data = BufferUtils.createByteBuffer(16);
        data.put(new byte[]{(byte) 255, 0, 0, (byte) 255, 0, (byte) 255, 0, (byte) 255,
            0, 0, (byte) 255, (byte) 255, (byte) 255, (byte) 255, (byte) 255, (byte) 255});
        return data.flip();
    }

    private static byte[] read(RGICommands device, RGIRenderTarget target) {
        ByteBuffer pixels = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        device.RGIReadRenderTargetResource(target, pixels);
        byte[] result = new byte[pixels.remaining()];
        pixels.get(result);
        return result;
    }

    private static void requireCoverage(byte[] pixels) {
        int colored = 0;
        for (int i = 0; i < pixels.length; i += 4) {
            if (pixels[i] != 0 || pixels[i + 1] != 0 || pixels[i + 2] != 0) {
                colored++;
            }
            if ((pixels[i + 3] & 255) != 255) {
                throw new AssertionError("Unexpected alpha in sampler diagnostic");
            }
        }
        if (colored < 1000) {
            throw new AssertionError("Sampler verification rendered insufficient colored coverage");
        }
    }

    private static void requireEqual(String stage, byte[] expected, byte[] actual) {
        if (!Arrays.equals(expected, actual)) {
            throw new AssertionError(stage + " changed RGBA pixels");
        }
    }

    private static void requireDifferent(String stage, byte[] first, byte[] second) {
        int differences = 0;
        for (int i = 0; i < first.length; i++) {
            if (first[i] != second[i]) {
                differences++;
            }
        }
        if (differences < 100) {
            throw new AssertionError(stage + " did not change sufficient pixels: " + differences);
        }
    }

    private void write(String name, byte[] pixels) throws Exception {
        Files.write(output.resolve(name + ".rgba"), pixels);
        StringBuilder digest = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(pixels)) {
            digest.append(String.format("%02x", value & 255));
        }
        System.out.println("RGI_SAMPLER_PIXELS stage=" + name + " width=" + WIDTH + " height=" + HEIGHT
                + " bytes=" + pixels.length + " sha256=" + digest);
    }

    private void initializeLegacy() {
        legacyColor = new Texture2D(WIDTH, HEIGHT, Image.Format.RGBA8);
        legacyTarget = new FrameBuffer(WIDTH, HEIGHT, 1);
        legacyTarget.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(legacyColor));
        legacyTexture = new Texture2D(new Image(Image.Format.RGBA8, 2, 2, texels(), ColorSpace.Linear));
        legacyTexture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        legacyTexture.setMagFilter(Texture.MagFilter.Nearest);
        legacyTexture.setWrap(Texture.WrapMode.Repeat);
        legacyCamera = new Camera(WIDTH, HEIGHT);
        legacyCamera.setParallelProjection(true);
        legacyCamera.setFrustum(.1f, 10, -1, 1, 1, -1);
        legacyCamera.setLocation(new Vector3f(0, 0, 3));
        legacyCamera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        Quad mesh = new Quad(1.5f, 1.5f);
        mesh.scaleTextureCoordinates(new Vector2f(2.5f, 2.5f));
        legacyQuad = new Geometry("Unchanged textured Material restoration fixture", mesh);
        legacyQuad.setLocalTranslation(-.75f, -.75f, 0);
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setTexture("ColorMap", legacyTexture);
        material.setColor("Color", ColorRGBA.White);
        legacyQuad.setMaterial(material);
        legacyQuad.updateGeometricState();
    }

    private byte[] legacyFrame() {
        renderer.setFrameBuffer(legacyTarget);
        renderer.setViewPort(0, 0, WIDTH, HEIGHT);
        renderer.clearClipRect();
        renderer.setBackgroundColor(ColorRGBA.Black);
        renderer.clearBuffers(true, false, false);
        renderManager.setCamera(legacyCamera, false);
        renderManager.renderGeometry(legacyQuad);
        ByteBuffer pixels = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        renderer.readFrameBufferWithFormat(legacyTarget, pixels, Image.Format.RGBA8);
        byte[] result = new byte[pixels.capacity()];
        pixels.clear();
        pixels.get(result);
        requireCoverage(result);
        return result;
    }

    private void verifyLegacy(String stage) throws Exception {
        byte[] actual = legacyFrame();
        requireEqual(stage, legacyReference, actual);
        write(stage, actual);
    }

    private void cleanupLegacy() {
        if (renderer == null) {
            return;
        }
        renderer.setFrameBuffer(null);
        renderManager.setCamera(cam, false);
        if (legacyTarget != null) {
            renderer.deleteFrameBuffer(legacyTarget);
        }
        if (legacyColor != null) {
            renderer.deleteImage(legacyColor.getImage());
        }
        if (legacyTexture != null) {
            renderer.deleteImage(legacyTexture.getImage());
        }
        if (legacyQuad != null) {
            for (VertexBuffer buffer : legacyQuad.getMesh().getBufferList().getArray()) {
                renderer.deleteBuffer(buffer);
            }
        }
    }
}
