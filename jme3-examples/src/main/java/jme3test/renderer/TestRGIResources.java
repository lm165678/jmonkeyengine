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
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.rgi.*;
import com.jme3.scene.Geometry;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.shader.VarType;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.util.BufferUtils;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Low-level RGI extension example: the same typed resources and commands render
 * two textured indexed instances on OpenGL and Vulkan, then resize and read back.
 * Ordinary applications keep using Material/J3MD. This low-level extension loads
 * one GLSL source pair for both backends; Vulkan compiles SPIR-V at program creation.
 *
 * <p>Entry: main, no interactive controls. OpenGL needs 4.3; Vulkan needs a 1.0
 * graphics device and the optional jme3-vulkan module. Vulkan uses offscreen
 * images, not a window/swapchain. The optional Vulkan module supplies shaderc.
 * Unsupported capabilities fail instead of silently
 * comparing different paths.</p>
 *
 * <pre>{@code
 * // 第一步：运行 OpenGL 公共命令验证；不会启动 SDK。
 * gradlew :jme3-examples:rgiOpenGLResourceSmoke
 * // 第二步：运行可选 Vulkan 后端，相同资源布局与命令；无需 OpenGL 上下文。
 * gradlew :jme3-examples:rgiVulkanResourceSmoke
 * // 第三步：两次运行打印相同大小读回的 SHA-256，可比较输出的 rgba 文件。
 * // 每个后端都验证偏移、baseVertex、实例、读回、更新、目标重建及销毁保护。
 * }</pre>
 *
 * <p>All resource operations execute on one render thread. Uploads retain caller
 * positions, readback completes before returning, and resources are explicitly
 * destroyed. OpenGL ends its low-level pass before normal engine rendering
 * resumes. Vulkan closes its independent device in finally.</p>
 */
public final class TestRGIResources extends SimpleApplication {
    public static void main(String[] arguments) throws Exception {
        if (arguments.length > 0 && "--vulkan".equals(arguments[0])) {
            RGIInterface commands = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv")
                    .getConstructor().newInstance();
            try {
                verify(commands, "vulkan");
            } finally {
                commands.RGICloseResourceCommands();
            }
        } else {
            TestRGIResources app = new TestRGIResources();
            AppSettings settings = new AppSettings(true);
            settings.setRenderer(AppSettings.LWJGL_OPENGL43);
            settings.setAudioRenderer(null);
            settings.setResolution(128, 96);
            settings.setVSync(false);
            app.setSettings(settings);
            app.setShowSettings(false);
            app.start(JmeContext.Type.OffscreenSurface);
        }
    }

    @Override
    public void simpleInitApp() {
        try {
            byte[] before = legacyMaterialFrame();
            verify(((RGIRenderer) renderer).getRGI(), "opengl");
            byte[] after = legacyMaterialFrame();
            if (!Arrays.equals(before, after)) {
                throw new AssertionError("Legacy material output changed after RGI resource commands");
            }
            System.out.println("RGI_LEGACY_MATERIAL_RESTORE_OK");
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        } finally {
            stop();
        }
    }

    private byte[] legacyMaterialFrame() {
        Texture2D color = new Texture2D(128, 96, Image.Format.RGBA8);
        FrameBuffer target = new FrameBuffer(128, 96, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(color));
        Camera camera = new Camera(128, 96);
        camera.setParallelProjection(true);
        camera.setFrustum(.1f, 10, -1, 1, 1, -1);
        camera.setLocation(new Vector3f(0, 0, 3));
        camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        Geometry quad = new Geometry("Legacy Material after RGI", new Quad(1, 1));
        quad.setLocalTranslation(-.5f, -.5f, 0);
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", ColorRGBA.Blue);
        quad.setMaterial(material);
        quad.updateGeometricState();
        try {
            renderer.setFrameBuffer(target);
            renderer.setViewPort(0, 0, 128, 96);
            renderer.clearClipRect();
            renderer.setBackgroundColor(ColorRGBA.Black);
            renderer.clearBuffers(true, false, false);
            renderManager.setCamera(camera, false);
            renderManager.renderGeometry(quad);
            ByteBuffer pixels = BufferUtils.createByteBuffer(128 * 96 * 4);
            renderer.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA8);
            byte[] bytes = new byte[pixels.capacity()];
            pixels.clear();
            pixels.get(bytes);
            int center = (48 * 128 + 64) * 4;
            if (bytes[center] != 0 || bytes[center + 1] != 0 || (bytes[center + 2] & 255) != 255) {
                throw new AssertionError("Legacy J3MD material did not render a blue quad");
            }
            return bytes;
        } finally {
            renderer.setFrameBuffer(null);
            renderer.deleteFrameBuffer(target);
            renderer.deleteImage(color.getImage());
        }
    }

    private static String source(String name) throws Exception {
        try (InputStream input = TestRGIResources.class.getResourceAsStream("/MatDefs/RGI/" + name)) {
            if (input == null) {
                throw new IllegalStateException("Missing shared GLSL fixture " + name);
            }
            byte[] bytes = input.readAllBytes();
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static void verify(RGIInterface commands, String backend) throws Exception {
        if (!commands.RGISupportsResourceCommands()) {
            throw new UnsupportedOperationException("The RGI resource contract is unavailable");
        }
        expectInvalid(() -> commands.RGICreateBufferResource(
                new RGIBuffer.Descriptor(4, RGIBuffer.Descriptor.Usage.VERTEX), ByteBuffer.allocate(4)));
        expectInvalid(() -> commands.RGIDestroyResource(new RGIResource() { }));
        AtomicReference<Throwable> threadFailure = new AtomicReference<>();
        Thread otherThread = new Thread(() -> {
            try {
                commands.RGIWaitResourceCommands();
            } catch (Throwable failure) {
                threadFailure.set(failure);
            }
        }, "RGI wrong-thread verification");
        otherThread.start();
        otherThread.join();
        if (!(threadFailure.get() instanceof IllegalStateException)) {
            throw new AssertionError("Cross-thread resource commands were not rejected", threadFailure.get());
        }
        // 第一步：保留缓冲前缀，验证绑定字节偏移与 baseVertex 不是只在零偏移下工作。
        ByteBuffer vertices = BufferUtils.createByteBuffer(96).order(ByteOrder.nativeOrder());
        vertices.position(32);
        for (float component : new float[]{-.3f, -.6f, 0, 0, .3f, -.6f, 1, 0,
            .3f, .6f, 1, 1, -.3f, .6f, 0, 1}) {
            vertices.putFloat(component);
        }
        vertices.flip();
        RGIBuffer vertex = commands.RGICreateBufferResource(
                new RGIBuffer.Descriptor(96, RGIBuffer.Descriptor.Usage.VERTEX), null);
        commands.RGIUpdateBufferResource(vertex, 0, vertices);
        ByteBuffer indices = BufferUtils.createByteBuffer(36).order(ByteOrder.nativeOrder());
        indices.position(12);
        for (int index : new int[]{0, 1, 2, 2, 3, 0}) {
            indices.putInt(index);
        }
        indices.flip();
        RGIBuffer index = commands.RGICreateBufferResource(
                new RGIBuffer.Descriptor(36, RGIBuffer.Descriptor.Usage.INDEX), indices);
        ByteBuffer pixels = BufferUtils.createByteBuffer(16);
        pixels.put(new byte[]{(byte) 255, 0, 0, (byte) 255, 0, (byte) 255, 0, (byte) 255,
            0, 0, (byte) 255, (byte) 255, (byte) 255, (byte) 255, 0, (byte) 255}).flip();
        RGITexture texture = commands.RGICreateTextureResource(new RGITexture.Descriptor(2, 2), pixels);
        RGIShaderProgram program = commands.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", source("Resource.vert"), ""),
                new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430", source("Resource.frag"), "")));
        RenderState state = new RenderState();
        state.setDepthTest(false);
        state.setDepthWrite(false);
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        RGIVertexLayout layout = new RGIVertexLayout(
                new RGIVertexLayout.Attribute(0, 0, VertexBuffer.Type.Position, VertexBuffer.Format.Float,
                        2, 16, 0, 0, false),
                new RGIVertexLayout.Attribute(1, 0, VertexBuffer.Type.TexCoord, VertexBuffer.Format.Float,
                        2, 16, 8, 0, false));
        RGIGraphicsPipeline pipeline = commands.RGICreateGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(
                program, layout, state, RGIGraphicsPipeline.Topology.TRIANGLES, 0,
                new Image.Format[]{Image.Format.RGBA8}, null, 1));
        RGIShaderBindings bindings = commands.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(
                program, new RGIShaderBindings.Value("colorTexture", VarType.Texture2D, texture)));
        RGIVertexInput input = commands.RGICreateVertexInput(new RGIVertexInput.Descriptor(
                index, RGIIndexType.UINT32, 4,
                new RGIVertexInput.Attribute(vertex, VertexBuffer.Type.Position, VertexBuffer.Format.Float,
                        2, 16, 16, 0, false),
                new RGIVertexInput.Attribute(vertex, VertexBuffer.Type.TexCoord, VertexBuffer.Format.Float,
                        2, 16, 24, 0, false)));
        RGICommandContext context = commands.RGIGetCommandContext();

        // 第二步：相同命令渲染两实例，重建目标模拟 resize，进行两次独立读回。
        for (int[] extent : new int[][]{{128, 96}, {160, 112}}) {
            RGIRenderTarget target = commands.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(extent[0], extent[1]));
            commands.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
            commands.RGIBeginResourcePass(target, 0, 0, 0, 1);
            context.RGISetGraphicsPipeline(pipeline);
            context.RGISetShaderBindings(bindings);
            context.RGISetVertexInput(input);
            context.RGIDrawIndexedPrimitive(2, 6, 1, 2, 2, 4);
            commands.RGIEndResourcePass();
            commands.RGISubmitResourceCommands();
            commands.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
            ByteBuffer output = BufferUtils.createByteBuffer(extent[0] * extent[1] * 4 + 8);
            output.position(8);
            expectInvalid(() -> commands.RGIReadRenderTargetResource(target, output.asReadOnlyBuffer()));
            expectInvalid(() -> commands.RGIReadRenderTargetResource(target, ByteBuffer.allocate(output.remaining())));
            commands.RGIReadRenderTargetResource(target, output);
            if (output.position() != 8) {
                throw new AssertionError("Readback changed the caller's position");
            }
            byte[] data = new byte[extent[0] * extent[1] * 4];
            output.duplicate().get(data);
            checkPixels(data, extent[0], extent[1]);
            Path directory = Path.of("build", "rgi-resource-verification");
            Files.createDirectories(directory);
            Files.write(directory.resolve(backend + "-" + extent[0] + "x" + extent[1] + ".rgba"), data);
            StringBuilder hash = new StringBuilder();
            for (byte value : MessageDigest.getInstance("SHA-256").digest(data)) {
                hash.append(String.format("%02x", value & 255));
            }
            System.out.println(backend + " " + extent[0] + "x" + extent[1] + " SHA-256=" + hash);
            commands.RGIDestroyResource(target);
            try {
                commands.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
                throw new AssertionError("Destroyed resource was accepted");
            } catch (IllegalArgumentException expected) {
                // A destroyed opaque resource must never alias a new native allocation.
            }
        }
        // 第三步：更新数据保持调用方 position，并释放资源；关闭后原 OpenGL 材质路径继续可用。
        commands.RGIUpdateBufferResource(vertex, 0, vertices);
        if (vertices.position() != 0 || indices.position() != 0 || pixels.position() != 0) {
            throw new AssertionError("Upload changed a caller's buffer position");
        }
        commands.RGIWaitResourceCommands();
        commands.RGIDestroyResource(input);
        commands.RGIDestroyResource(bindings);
        commands.RGIDestroyResource(pipeline);
        commands.RGIDestroyResource(program);
        commands.RGIDestroyResource(texture);
        commands.RGIDestroyResource(index);
        commands.RGIDestroyResource(vertex);
        // 即使 pass 内验证失败，finally 中关闭仍需结束 pass 并释放所有资源。
        RGIRenderTarget cleanupTarget = commands.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(8, 8));
        commands.RGIBeginResourcePass(cleanupTarget, 0, 0, 0, 1);
        try {
            commands.RGIDrawIndexedResource(3, 1, 0, 0, 0);
            throw new AssertionError("Drawing without bindings was accepted");
        } catch (IllegalStateException expected) {
            // The close operation must end this still-active pass.
        } finally {
            commands.RGICloseResourceCommands();
        }
        if ("vulkan".equals(backend)) {
            try {
                commands.RGIWaitResourceCommands();
                throw new AssertionError("Closed Vulkan device was accepted");
            } catch (IllegalStateException expected) {
                // Vulkan closes its independent device; OpenGL releases its lazy helper.
            }
        }
        System.out.println("RGI_RESOURCE_CONTRACT_OK " + backend);
    }

    private static void expectInvalid(Runnable operation) {
        try {
            operation.run();
            throw new AssertionError("Invalid resource argument was accepted");
        } catch (IllegalArgumentException expected) {
            // Invalid inputs are rejected before native allocation or submission.
        }
    }

    private static void checkPixels(byte[] data, int width, int height) {
        int[][] expected = {{255, 0, 0}, {0, 255, 0}, {0, 0, 255}, {255, 255, 0}};
        for (int instance = 0; instance < 2; instance++) {
            for (int quadrant = 0; quadrant < 4; quadrant++) {
                float centerX = instance == 0 ? -.4f : .4f;
                float x = centerX + ((quadrant & 1) == 0 ? -.15f : .15f);
                float y = quadrant < 2 ? -.3f : .3f;
                int offset = (((int) ((y + 1) * .5f * height)) * width
                        + (int) ((x + 1) * .5f * width)) * 4;
                for (int channel = 0; channel < 3; channel++) {
                    if ((data[offset + channel] & 255) != expected[quadrant][channel]) {
                        throw new AssertionError("Incorrect texture, offset or instance at quadrant " + quadrant);
                    }
                }
            }
        }
        if (data[0] != 0 || data[1] != 0 || data[2] != 0 || (data[3] & 255) != 255) {
            throw new AssertionError("Incorrect clear or readback extent");
        }
    }
}
