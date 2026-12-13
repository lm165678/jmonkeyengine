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
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Caps;
import com.jme3.renderer.opengl.OpenGLDrv;
import com.jme3.renderer.rgi.*;
import com.jme3.renderer.rgi.RGIShaderBindings.BufferBinding;
import com.jme3.scene.Geometry;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * Native verification of explicit UBO/SSBO byte ranges, command-list retention and
 * restoration to a normal Material. Entry: main, no interactive controls. Requires
 * desktop OpenGL 4.3 or the optional Vulkan 1.0 resource backend. The inline
 * GLSL below is a dedicated low-level test fixture, not an application-facing
 * material API or a modification of existing shader assets.
 * Add -Drgi.debug=true to enable native OpenGL error checks (default off).
 *
 * <pre>{@code
 * // 第一步：用 examples runtimeClasspath 运行本例；失败退出码为 1。
 * java -cp <examples-runtime-classpath> jme3test.renderer.TestRGIBufferBindings --verify
 * java -cp <examples-runtime-classpath> jme3test.renderer.TestRGIBufferBindings --vulkan
 * // 第二步：示例查询设备对齐要求，在非零 offset 写入 A/B 两组 std140/std430 数据。
 * // 第三步：BufferBinding 固定块名、binding point、buffer 和 byteOffset/byteSize。
 * // 直接绘制 A/B/A，再用 RGICommandList(device.RGIGetResourceRetention()) 录制回放。
 * // 第四步：录制后请求销毁 buffer，验证延迟销毁后的回放仍与直接路径逐字节相同。
 * // 最后返回同一普通 Material/Geometry/FrameBuffer，再次逐字节比较。
 * }</pre>
 *
 * <p>Output defaults to build/rgi-buffer-bindings; override with
 * -Drgi.buffer.output=PATH. The fixed 160x112 RGBA files and SHA-256 values permit
 * external comparison. The test rejects missing blocks, duplicate binding points,
 * undersized/out-of-bounds and misaligned ranges, and mutation of a retained
 * buffer on OpenGL. Vulkan verifies direct and unretained recorded ranges, keeping
 * resources alive explicitly; its retention provider is not implemented yet.
 * It checks creation/query/replay on the native owner thread; it does not
 * claim a threaded application loop, writable-SSBO barrier coverage, full Vulkan
 * support or FPS acceptance. Buffer contents remain versioned caller data; range
 * capture does not copy their contents. Applications still use Material/J3MD.</p>
 */
public final class TestRGIBufferBindings extends SimpleApplication {
    private static final int WIDTH = 160;
    private static final int HEIGHT = 112;
    private static final String VERTEX =
            "layout(location=0) in vec2 inPosition;\n"
            + "layout(std140, binding=3) uniform TransformBlock { vec4 displacement; };\n"
            + "void main() { gl_Position = vec4(inPosition + displacement.xy, 0.0, 1.0); }\n";
    private static final String FRAGMENT =
            "layout(std430, binding=5) readonly buffer TintBlock { vec4 tint; };\n"
            + "layout(location=0) out vec4 result;\n"
            + "void main() { result = tint; }\n";

    private final Path output = Path.of(System.getProperty("rgi.buffer.output", "build/rgi-buffer-bindings"));
    private FrameBuffer legacyTarget;
    private Texture2D legacyColor;
    private Geometry legacyQuad;
    private Camera legacyCamera;

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--vulkan")) {
            RGIInterface driver = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv")
                    .getConstructor().newInstance();
            try {
                TestRGIBufferBindings diagnostic = new TestRGIBufferBindings();
                Files.createDirectories(diagnostic.output);
                diagnostic.verifyRanges(driver, false);
                System.out.println("RGI_BUFFER_BINDINGS_PASS backend=vulkan width=" + WIDTH + " height=" + HEIGHT);
            } finally {
                driver.RGICloseResourceCommands();
            }
            return;
        }
        TestRGIBufferBindings app = new TestRGIBufferBindings();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setGraphicsDebug(Boolean.getBoolean("rgi.debug"));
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
            byte[] before = legacyFrame();
            write("legacy-before", before);
            OpenGLDrv driver = (OpenGLDrv) ((RGIRenderer) renderer).getRGI();
            verifyRanges(driver, true);
            byte[] after = legacyFrame();
            requireEqual("ordinary Material restoration", before, after);
            write("legacy-after", after);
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
            handleError("RGI buffer-range verification failed", failure);
        } else {
            System.out.println("RGI_BUFFER_BINDINGS_PASS width=" + WIDTH + " height=" + HEIGHT);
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

    private void verifyRanges(RGIInterface driver, boolean retained) throws Exception {
        if (!driver.RGISupportsResourceCommands()) {
            throw new UnsupportedOperationException("Explicit resource commands unavailable");
        }
        RGICommandList list = null;
        try {
            long uniformAlignment = driver.RGIGetBufferOffsetAlignment(RGIBuffer.Descriptor.Usage.UNIFORM);
            long storageAlignment = driver.RGIGetBufferOffsetAlignment(RGIBuffer.Descriptor.Usage.STORAGE);
            int uniformStride = alignedVec4(uniformAlignment);
            int storageStride = alignedVec4(storageAlignment);
            ByteBuffer transforms = twoVec4s(uniformStride, -.5f, 0, 0, 0, .5f, 0, 0, 0);
            ByteBuffer colors = twoVec4s(storageStride, 1, 0, 0, 1, 0, 0, 1, 1);
            RGIBuffer uniform = driver.RGICreateBufferResource(new RGIBuffer.Descriptor(
                    transforms.remaining(), RGIBuffer.Descriptor.Usage.UNIFORM), transforms);
            RGIBuffer storage = driver.RGICreateBufferResource(new RGIBuffer.Descriptor(
                    colors.remaining(), RGIBuffer.Descriptor.Usage.STORAGE), colors);
            if (transforms.position() != 0 || colors.position() != 0) {
                throw new AssertionError("Creation changed upload buffer positions");
            }
            RGIShaderProgram program = driver.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                    new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", VERTEX, ""),
                    new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430", FRAGMENT, "")));
            BufferBinding uniformA = uniform(uniform, uniformStride, 16);
            BufferBinding uniformB = uniform(uniform, 2L * uniformStride, 16);
            BufferBinding storageA = storage(storage, storageStride, 16);
            BufferBinding storageB = storage(storage, 2L * storageStride, 16);
            expectInvalid(() -> bindings(driver, program, uniformA));
            expectInvalid(() -> bindings(driver, program));
            expectInvalid(() -> bindings(driver, program, uniform(uniform, uniformStride, 8), storageA));
            expectInvalid(() -> bindings(driver, program,
                    uniform(uniform, transforms.capacity(), 16), storageA));
            expectInvalid(() -> bindings(driver, program, uniformA,
                    storage(storage, colors.capacity(), 16)));
            expectInvalid(() -> bindings(driver, program, uniformA, uniformA, storageA));
            if (uniformAlignment > 1) {
                expectInvalid(() -> bindings(driver, program, uniform(uniform, uniformStride + 1L, 16), storageA));
            }
            if (storageAlignment > 1) {
                expectInvalid(() -> bindings(driver, program, uniformA, storage(storage, storageStride + 1L, 16)));
            }
            RGIShaderBindings a = bindings(driver, program, uniformA, storageA);
            RGIShaderBindings b = bindings(driver, program, uniformB, storageB);
            ByteBuffer triangle = BufferUtils.createByteBuffer(24).order(ByteOrder.nativeOrder());
            for (float value : new float[]{-.22f, -.5f, .22f, -.5f, 0, .5f}) {
                triangle.putFloat(value);
            }
            triangle.flip();
            RGIBuffer vertex = driver.RGICreateBufferResource(new RGIBuffer.Descriptor(
                    triangle.remaining(), RGIBuffer.Descriptor.Usage.VERTEX), triangle);
            RGIVertexLayout layout = new RGIVertexLayout(new RGIVertexLayout.Attribute(
                    0, 0, VertexBuffer.Type.Position, VertexBuffer.Format.Float, 2, 8, 0, 0, false));
            RGIVertexInput input = driver.RGICreateVertexInput(new RGIVertexInput.Descriptor(null, null, 0,
                    new RGIVertexInput.Attribute(vertex, VertexBuffer.Type.Position,
                            VertexBuffer.Format.Float, 2, 8, 0, 0, false)));
            RenderState state = new RenderState();
            state.setDepthTest(false);
            state.setDepthWrite(false);
            state.setFaceCullMode(RenderState.FaceCullMode.Off);
            RGIGraphicsPipeline pipeline = driver.RGICreateGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(
                    program, layout, state, RGIGraphicsPipeline.Topology.TRIANGLES, 0,
                    new Image.Format[]{Image.Format.RGBA8}, null, 1));
            RGIRenderTarget target = driver.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(WIDTH, HEIGHT));
            draw(driver, driver.RGIGetCommandContext(), target, pipeline, input, a, b);
            byte[] direct = read(driver, target);
            checkTriangles(direct);
            write("direct", direct);
            list = new RGICommandList(retained ? driver.RGIGetResourceRetention() : RGIResourceRetention.callerOwned());
            record(list, target, pipeline, input, a, b);
            ByteBuffer replacement = BufferUtils.createByteBuffer(16);
            if (retained) {
                expectHeld(() -> driver.RGIUpdateBufferResource(uniform, uniformStride, replacement));
            }
            list.executeResources(driver);
            byte[] replay = read(driver, target);
            requireEqual("recorded A/B/A", direct, replay);
            write("replay", replay);
            if (retained) {
                // 第五步：在 list 持有依赖后请求销毁，已录制内容必须完成。
                record(list, target, pipeline, input, a, b);
                driver.RGIDestroyResource(uniform);
                driver.RGIDestroyResource(storage);
                list.executeResources(driver);
                byte[] retired = read(driver, target);
                requireEqual("retained buffers after destruction requests", direct, retired);
                write("retired-replay", retired);
            } else {
                // Vulkan 尚未提供 CPU retention；显式完成前保持所有依赖存活。
                driver.RGIWaitResourceCommands();
                driver.RGIDestroyResource(a);
                driver.RGIDestroyResource(b);
                driver.RGIDestroyResource(uniform);
                driver.RGIDestroyResource(storage);
            }
            driver.RGIWaitResourceCommands();
            System.out.println("RGI_BUFFER_RANGES_OK uniformOffset=" + uniformStride
                    + " storageOffset=" + storageStride + " reflectedVec4Bytes=16");
        } finally {
            if (list != null) {
                list.discard();
            }
            driver.RGICloseResourceCommands();
        }
    }

    private static int alignedVec4(long alignment) {
        long stride = ((16L + alignment - 1) / alignment) * alignment;
        if (stride > (Integer.MAX_VALUE - 16L) / 2) {
            throw new IllegalStateException("Unsupported test buffer alignment: " + alignment);
        }
        return (int) stride;
    }

    private static ByteBuffer twoVec4s(int stride, float... values) {
        ByteBuffer data = BufferUtils.createByteBuffer(stride * 2 + 16).order(ByteOrder.nativeOrder());
        for (int i = 0; i < 8; i++) {
            data.putFloat(stride * (1 + i / 4) + (i % 4) * 4, values[i]);
        }
        return data;
    }

    private static BufferBinding uniform(RGIBuffer buffer, long offset, long size) {
        return new BufferBinding(BufferBinding.Kind.UNIFORM, "TransformBlock", 3, buffer, offset, size);
    }

    private static BufferBinding storage(RGIBuffer buffer, long offset, long size) {
        return new BufferBinding(BufferBinding.Kind.STORAGE, "TintBlock", 5, buffer, offset, size);
    }

    private static RGIShaderBindings bindings(RGIInterface device, RGIShaderProgram program, BufferBinding... ranges) {
        return device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(
                program, new RGIShaderBindings.Value[0], ranges));
    }

    private static void draw(RGICommands commands, RGICommandContext context, RGIRenderTarget target,
            RGIGraphicsPipeline pipeline, RGIVertexInput input, RGIShaderBindings a, RGIShaderBindings b) {
        commands.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
        commands.RGIBeginResourcePass(target, 0, 0, 0, 1);
        context.RGISetGraphicsPipeline(pipeline);
        context.RGISetVertexInput(input);
        context.RGISetShaderBindings(a);
        context.RGIDrawPrimitive(0, 3, 1);
        context.RGISetShaderBindings(b);
        context.RGIDrawPrimitive(0, 3, 1);
        context.RGISetShaderBindings(a);
        context.RGIDrawPrimitive(0, 3, 1);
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

    private static byte[] read(RGICommands commands, RGIRenderTarget target) {
        ByteBuffer pixels = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        commands.RGIReadRenderTargetResource(target, pixels);
        byte[] result = new byte[pixels.remaining()];
        pixels.get(result);
        return result;
    }

    private static void checkTriangles(byte[] pixels) {
        checkPixel(pixels, WIDTH / 4, HEIGHT / 2, 255, 0, 0);
        checkPixel(pixels, WIDTH * 3 / 4, HEIGHT / 2, 0, 0, 255);
        checkPixel(pixels, WIDTH / 2, HEIGHT / 2, 0, 0, 0);
        int red = 0;
        int blue = 0;
        for (int i = 0; i < pixels.length; i += 4) {
            if ((pixels[i] & 255) == 255 && pixels[i + 1] == 0 && pixels[i + 2] == 0) {
                red++;
            }
            if (pixels[i] == 0 && pixels[i + 1] == 0 && (pixels[i + 2] & 255) == 255) {
                blue++;
            }
        }
        if (red < 100 || blue < 100) {
            throw new AssertionError("Range verification rendered insufficient colored coverage");
        }
    }

    private static void checkPixel(byte[] pixels, int x, int y, int red, int green, int blue) {
        int i = (y * WIDTH + x) * 4;
        if ((pixels[i] & 255) != red || (pixels[i + 1] & 255) != green
                || (pixels[i + 2] & 255) != blue || (pixels[i + 3] & 255) != 255) {
            throw new AssertionError("Unexpected pixel at " + x + "," + y);
        }
    }

    private static void expectInvalid(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Invalid buffer range was accepted");
    }

    private static void expectHeld(Runnable action) {
        try {
            action.run();
        } catch (IllegalStateException expected) {
            return;
        }
        throw new AssertionError("An in-place upload changed a retained buffer version");
    }

    private static void requireEqual(String stage, byte[] expected, byte[] actual) {
        if (!Arrays.equals(expected, actual)) {
            throw new AssertionError(stage + " changed RGBA pixels");
        }
    }

    private void write(String name, byte[] pixels) throws Exception {
        Files.write(output.resolve(name + ".rgba"), pixels);
        StringBuilder digest = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(pixels)) {
            digest.append(String.format("%02x", value & 255));
        }
        System.out.println("RGI_BUFFER_PIXELS stage=" + name + " width=" + WIDTH + " height=" + HEIGHT
                + " bytes=" + pixels.length + " sha256=" + digest);
    }

    private void initializeLegacy() {
        legacyColor = new Texture2D(WIDTH, HEIGHT, Image.Format.RGBA8);
        legacyTarget = new FrameBuffer(WIDTH, HEIGHT, 1);
        legacyTarget.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(legacyColor));
        legacyCamera = new Camera(WIDTH, HEIGHT);
        legacyCamera.setParallelProjection(true);
        legacyCamera.setFrustum(.1f, 10, -1, 1, 1, -1);
        legacyCamera.setLocation(new Vector3f(0, 0, 3));
        legacyCamera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        legacyQuad = new Geometry("Unchanged legacy restoration fixture", new Quad(1, 1));
        legacyQuad.setLocalTranslation(-.5f, -.5f, 0);
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", ColorRGBA.Blue);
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
        checkPixel(result, WIDTH / 2, HEIGHT / 2, 0, 0, 255);
        return result;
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
        if (legacyQuad != null) {
            for (VertexBuffer buffer : legacyQuad.getMesh().getBufferList().getArray()) {
                renderer.deleteBuffer(buffer);
            }
        }
    }
}
