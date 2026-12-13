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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
 * Add -Drgi.debug=true for OpenGL error checking; it is disabled by default and
 * must not be used for performance comparisons.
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
 * destroyed. Each direct draw is compared byte-for-byte with command-list replay.
 * A producer thread records the list; the original device thread executes it.
 * A two-slot executor also streams 32 batches while both threads remain active,
 * checks bounded backpressure/recycling and compares the final pixels exactly.
 * Both backends submit real GPU completion tokens at both target sizes, check
 * producer-only status reads and wrong-thread rejection, performs finite owner
 * waits, retires the tokens and compares readback without forcing glFinish.
 * Tracked replay additionally reuses the CPU list while its GPU dependencies stay
 * held, requests binding destruction and checks that uploads stay rejected until
 * successful completion retirement. The resulting pixels must remain identical.
 * Completion cleanup has a ten-second total deadline. A hung reader or GPU token
 * terminates this standalone diagnostic rather than racing device teardown.
 * Vulkan additionally queues differently colored targets across repeated native
 * command-slot reuse, retains completion tokens across that reuse and destroys
 * a submitted target before explicit wait. This checks GPU-safe destruction and
 * independent target contents without relying on a synchronous submit.
 * This verifies command publication, not a threaded application/window loop.
 * OpenGL also verifies destruction requests while recorded commands retain resources.
 * OpenGL ends its low-level pass before normal engine rendering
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
            settings.setGraphicsDebug(Boolean.getBoolean("rgi.debug"));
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
        if ("vulkan".equals(backend)) {
            // 缓冲用途已接通；不存在的块依旧必须在绑定创建时拒绝。
            RGIBuffer uniform = commands.RGICreateBufferResource(
                    new RGIBuffer.Descriptor(16, RGIBuffer.Descriptor.Usage.UNIFORM), null);
            RGIBuffer storage = commands.RGICreateBufferResource(
                    new RGIBuffer.Descriptor(16, RGIBuffer.Descriptor.Usage.STORAGE), null);
            expectInvalid(() -> commands.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(
                    program, new RGIShaderBindings.Value[0], new RGIShaderBindings.BufferBinding[]{
                        new RGIShaderBindings.BufferBinding(RGIShaderBindings.BufferBinding.Kind.UNIFORM,
                                "UnsupportedBlock", 0, vertex, 0, 16)
                    })));
            commands.RGIDestroyResource(uniform);
            commands.RGIDestroyResource(storage);
            System.out.println("RGI_INVALID_BUFFER_BINDINGS_REJECTED vulkan");
            verifyQueuedTargets(commands);
        }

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
            verifyReplay(commands, backend, target, pipeline, bindings, input, data);
            verifyResourceReplay(commands, backend, target, pipeline, bindings, input, vertex, vertices, data);
            verifyExecutor(commands, backend, target, pipeline, bindings, input, data);
            verifyGpuCompletion(commands, backend, target, pipeline, bindings, input, data);
            if ("opengl".equals(backend)) {
                verifyTrackedResourceUse(commands, target, pipeline, program, texture,
                        input, vertex, vertices, data);
            }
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
        if ("opengl".equals(backend)) {
            verifyRecordedDestruction(commands, pipeline, input, program, pixels);
        }
        RGIRenderTarget retirementTarget = null;
        if ("vulkan".equals(backend)) {
            // 第四步：录制后立即删除全部绘制依赖；尚未提交的 GPU 命令仍须拥有有效存储。
            retirementTarget = commands.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(128, 96));
            commands.RGIBeginResourcePass(retirementTarget, 0, 0, 0, 1);
            context.RGISetGraphicsPipeline(pipeline);
            context.RGISetShaderBindings(bindings);
            context.RGISetVertexInput(input);
            context.RGIDrawIndexedPrimitive(2, 6, 1, 2, 2, 4);
            commands.RGIEndResourcePass();
        } else {
            commands.RGIWaitResourceCommands();
        }
        commands.RGIDestroyResource(input);
        commands.RGIDestroyResource(bindings);
        commands.RGIDestroyResource(pipeline);
        commands.RGIDestroyResource(program);
        commands.RGIDestroyResource(texture);
        commands.RGIDestroyResource(index);
        commands.RGIDestroyResource(vertex);
        if (retirementTarget != null) {
            expectInvalid(() -> context.RGISetShaderBindings(bindings));
            commands.RGITransitionResource(retirementTarget, RGIAccess.TRANSFER_SOURCE);
            ByteBuffer output = BufferUtils.createByteBuffer(128 * 96 * 4);
            commands.RGIReadRenderTargetResource(retirementTarget, output);
            byte[] data = new byte[output.remaining()];
            output.get(data);
            checkPixels(data, 128, 96);
            byte[] expected = Files.readAllBytes(Path.of("build", "rgi-resource-verification", "vulkan-128x96.rgba"));
            if (!Arrays.equals(expected, data)) {
                throw new AssertionError("Retired draw dependencies changed pixels");
            }
            commands.RGIDestroyResource(retirementTarget);
            System.out.println("RGI_VULKAN_RETIRED_DRAW_OK dependencies=7 unsubmitted=true");
        }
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

    private static RGICommandList record(RGIResourceRetention retention,
            RGIGraphicsPipeline pipeline, RGIShaderBindings bindings,
            RGIVertexInput input) throws InterruptedException {
        RGICommandList list = new RGICommandList(retention);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread producer = new Thread(() -> {
            try {
                // 第一步：生产线程只记录稳定句柄和参数，图形上下文留在设备线程。
                list.begin();
                list.RGISetGraphicsPipeline(pipeline);
                list.RGISetShaderBindings(bindings);
                list.RGISetVertexInput(input);
                list.RGIDrawIndexedPrimitive(2, 6, 1, 2, 2, 4);
                list.seal();
            } catch (Throwable problem) {
                try {
                    list.discard();
                } catch (Throwable cleanupFailure) {
                    problem.addSuppressed(cleanupFailure);
                }
                failure.set(problem);
            }
        }, "RGI command producer");
        producer.start();
        producer.join();
        if (failure.get() != null) {
            throw new AssertionError("Recording failed", failure.get());
        }
        return list;
    }

    private static void verifyReplay(RGIInterface device, String backend,
            RGIRenderTarget target, RGIGraphicsPipeline pipeline,
            RGIShaderBindings bindings, RGIVertexInput input, byte[] direct) throws Exception {
        // Vulkan's existing synchronous fixture explicitly owns all resources until readback.
        RGIResourceRetention retention = "opengl".equals(backend)
                ? device.RGIGetResourceRetention() : RGIResourceRetention.callerOwned();
        RGICommandList list = record(retention, pipeline, bindings, input);
        try {
            device.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
            device.RGIBeginResourcePass(target, 0, 0, 0, 1);
            // 第二步：设备所属线程执行命令，producer.join 提供发布边界。
            list.execute(device.RGIGetCommandContext());
            device.RGIEndResourcePass();
            device.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
            ByteBuffer output = BufferUtils.createByteBuffer(direct.length);
            device.RGIReadRenderTargetResource(target, output);
            byte[] recorded = new byte[direct.length];
            output.get(recorded);
            if (!Arrays.equals(direct, recorded)) {
                throw new AssertionError("Command replay changed " + backend + " pixels");
            }
            System.out.println("RGI_RECORDED_PIXELS_OK " + backend + " bytes=" + direct.length);
        } finally {
            list.discard();
        }
    }

    private static void expectUnsupported(Runnable action) {
        try {
            action.run();
        } catch (UnsupportedOperationException expected) {
            return;
        }
        throw new AssertionError("Unsupported backend resource capability was accepted");
    }

    private static void verifyResourceReplay(RGIInterface device, String backend,
            RGIRenderTarget target, RGIGraphicsPipeline pipeline,
            RGIShaderBindings bindings, RGIVertexInput input, RGIBuffer vertex,
            ByteBuffer vertices, byte[] expected) throws Exception {
        RGIResourceRetention retention = "opengl".equals(backend)
                ? device.RGIGetResourceRetention() : RGIResourceRetention.callerOwned();
        RGICommandList list = new RGICommandList(retention);
        ByteBuffer upload = BufferUtils.createByteBuffer(vertices.remaining() + 4);
        upload.position(4);
        upload.put(vertices.duplicate());
        upload.flip();
        upload.position(4);
        upload.mark();
        device.RGIUpdateBufferResource(vertex, 0, BufferUtils.createByteBuffer(vertices.remaining()));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread producer = new Thread(() -> {
            try {
                // 第一步：录制上传、完整 pass 和同步边界，源数据属于准备线程。
                list.begin();
                list.RGIUpdateBufferResource(vertex, 0, upload);
                if ("opengl".equals(backend)) {
                    list.RGIResourceBarrier(RGIBarrier.VERTEX_BUFFER | RGIBarrier.INDEX_BUFFER);
                }
                list.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
                list.RGIBeginResourcePass(target, 0, 0, 0, 1);
                list.RGISetGraphicsPipeline(pipeline);
                list.RGISetShaderBindings(bindings);
                list.RGISetVertexInput(input);
                list.RGIDrawIndexedPrimitive(2, 6, 1, 2, 2, 4);
                list.RGIEndResourcePass();
                list.RGISubmitResourceCommands();
                list.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
                list.RGIWaitResourceCommands();
                list.seal();
            } catch (Throwable problem) {
                try {
                    list.discard();
                } catch (Throwable cleanupFailure) {
                    problem.addSuppressed(cleanupFailure);
                }
                failure.set(problem);
            }
        }, "RGI resource producer");
        producer.start();
        producer.join();
        if (failure.get() != null) {
            throw new AssertionError("Resource recording failed", failure.get());
        }
        try {
            upload.reset();
            if (upload.position() != 4) {
                throw new AssertionError("Recording changed the upload position or mark");
            }
            // 第二步：破坏原上传内容，验证消费者只读取命令列表拥有的字节快照。
            for (int i = upload.position(); i < upload.limit(); i++) {
                upload.put(i, (byte) 0);
            }
            list.executeResources(device);
            ByteBuffer readback = BufferUtils.createByteBuffer(expected.length);
            device.RGIReadRenderTargetResource(target, readback);
            byte[] actual = new byte[expected.length];
            readback.get(actual);
            if (!Arrays.equals(expected, actual)) {
                throw new AssertionError("Recorded upload/pass replay changed " + backend + " pixels");
            }
            System.out.println("RGI_RECORDED_UPLOAD_PASS_OK " + backend + " bytes=" + actual.length);
        } finally {
            list.discard();
        }
    }

    private static void verifyQueuedTargets(RGIInterface device) throws Exception {
        RGIRenderTarget[] targets = new RGIRenderTarget[6];
        RGIGpuCompletion[] completions = new RGIGpuCompletion[12];
        try {
            // 第一步：创建不同的目标，在不读回的情况下连续提交，覆盖三槽循环复用。
            for (int i = 0; i < targets.length; i++) {
                targets[i] = device.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(16, 8));
            }
            for (int round = 0; round < 2; round++) {
                for (int i = 0; i < targets.length; i++) {
                    int color = i ^ round;
                    device.RGIBeginResourcePass(targets[i], color & 1, (color >> 1) & 1, (color >> 2) & 1, 1);
                    device.RGIEndResourcePass();
                    completions[round * targets.length + i] = device.RGISubmitGpuCompletion();
                }
            }
            // 第二步：销毁刚提交的目标，必须先保护 GPU 使用，其他目标内容不受影响。
            device.RGIDestroyResource(targets[5]);
            targets[5] = null;
            for (int i = 0; i < 5; i++) {
                device.RGITransitionResource(targets[i], RGIAccess.TRANSFER_SOURCE);
                ByteBuffer data = BufferUtils.createByteBuffer(16 * 8 * 4);
                device.RGIReadRenderTargetResource(targets[i], data);
                int color = i ^ 1;
                for (int pixel = 0; pixel < 16 * 8; pixel++) {
                    for (int channel = 0; channel < 4; channel++) {
                        int expected = channel == 3 || ((color >> channel) & 1) != 0 ? 255 : 0;
                        if ((data.get(pixel * 4 + channel) & 255) != expected) {
                            throw new AssertionError("Queued Vulkan target changed during command-slot reuse");
                        }
                    }
                }
            }
            // 第三步：原生 fence 复用后，旧 token 仍保持自己的永久完成结果。
            for (RGIGpuCompletion completion : completions) {
                if (device.RGIPollGpuCompletion(completion) != RGIGpuCompletion.Status.SUCCEEDED) {
                    throw new AssertionError("Readback did not finish preceding submissions");
                }
                device.RGIRetireGpuCompletion(completion);
                device.RGIRetireGpuCompletion(completion);
            }
            System.out.println("RGI_VULKAN_QUEUED_TARGETS_OK submissions=" + completions.length);
        } finally {
            // 出错时外层 finally 仍关闭整个 Vulkan 设备；这里清理正常运行中的显式所有权。
            for (RGIRenderTarget target : targets) {
                if (target != null) {
                    device.RGIDestroyResource(target);
                }
            }
        }
    }

    private static void verifyGpuCompletion(RGIInterface device, String backend, RGIRenderTarget target,
            RGIGraphicsPipeline pipeline, RGIShaderBindings bindings,
            RGIVertexInput input, byte[] expected) throws Exception {
        // 第一步：重新实际绘制；token 必须覆盖这次 GPU 工作，而不只是空命令流。
        device.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
        device.RGIBeginResourcePass(target, 0, 0, 0, 1);
        Throwable drawFailure = null;
        try {
            RGICommandContext commands = device.RGIGetCommandContext();
            commands.RGISetGraphicsPipeline(pipeline);
            commands.RGISetShaderBindings(bindings);
            commands.RGISetVertexInput(input);
            commands.RGIDrawIndexedPrimitive(2, 6, 1, 2, 2, 4);
        } catch (Exception | Error problem) {
            drawFailure = problem;
            throw problem;
        } finally {
            try {
                device.RGIEndResourcePass();
            } catch (Exception | Error cleanup) {
                if (drawFailure != null) {
                    mergeDiagnosticFailure(drawFailure, cleanup);
                } else {
                    throw cleanup;
                }
            }
        }
        CountDownLatch readerReady = new CountDownLatch(1);
        CountDownLatch ownerRetired = new CountDownLatch(1);
        CountDownLatch readerFinished = new CountDownLatch(1);
        AtomicReference<Throwable> readerFailure = new AtomicReference<>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        RGIGpuCompletion completion = device.RGISubmitGpuCompletion();
        Thread reader = null;
        boolean retired = false;
        Throwable primary = null;
        try {
            reader = new Thread(() -> {
                try {
                    // 第二步：准备线程只读 token；GPU 可能已经完成，不要求最初 PENDING。
                    long sequence = completion.getSequence();
                    if (sequence <= 0 || completion.getStatus() == RGIGpuCompletion.Status.FAILED
                            || completion.getFailure() != null) {
                        throw new AssertionError("Invalid published GPU completion", completion.getFailure());
                    }
                    expectCompletionWrongThread(backend, () -> device.RGIPollGpuCompletion(completion));
                    expectCompletionWrongThread(backend, () -> device.RGIWaitGpuCompletion(completion, 0));
                    expectCompletionWrongThread(backend, () -> device.RGIRetireGpuCompletion(completion));
                    readerReady.countDown();
                    awaitCompletionLatch(ownerRetired, deadline, "owner retirement");
                    if (completion.getStatus() != RGIGpuCompletion.Status.SUCCEEDED
                            || completion.getFailure() != null || completion.getSequence() != sequence) {
                        throw new AssertionError("Retirement changed the producer-visible completion result",
                                completion.getFailure());
                    }
                } catch (Throwable problem) {
                    readerFailure.set(problem);
                } finally {
                    readerReady.countDown();
                    readerFinished.countDown();
                }
            }, "RGI GPU completion reader");
            reader.start();
            awaitCompletionLatch(readerReady, deadline, "producer status checks");
            if (readerFailure.get() != null) {
                throw new AssertionError("GPU completion reader failed", readerFailure.get());
            }
            // 第三步：设备线程用无 flush 的 poll 和单次最多 1 ms wait 推进状态。
            RGIGpuCompletion.Status status = awaitGpuCompletion(device, completion, deadline);
            if (status != RGIGpuCompletion.Status.SUCCEEDED) {
                throw new AssertionError("GPU completion failed", completion.getFailure());
            }
            device.RGIRetireGpuCompletion(completion);
            retired = true;
            ownerRetired.countDown();
            awaitCompletionLatch(readerFinished, deadline, "post-retirement producer read");
            if (readerFailure.get() != null) {
                throw new AssertionError("GPU completion reader failed", readerFailure.get());
            }
            // 第四步：只有成功完成和退休后才读回；原始逐字节像素门槛保持不变。
            device.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
            ByteBuffer output = BufferUtils.createByteBuffer(expected.length);
            device.RGIReadRenderTargetResource(target, output);
            byte[] actual = new byte[expected.length];
            output.get(actual);
            if (!Arrays.equals(expected, actual)) {
                throw new AssertionError("GPU completion draw changed " + backend + " pixels");
            }
            System.out.println("RGI_GPU_COMPLETION_OK " + backend + " bytes=" + actual.length
                    + " sequence=" + completion.getSequence() + " status=" + completion.getStatus());
        } catch (Exception | Error problem) {
            primary = problem;
            throw problem;
        } finally {
            ownerRetired.countDown();
            Throwable cleanup = stopGpuCompletionReader(reader, deadline, primary);
            if (!retired) {
                try {
                    if (completion.getStatus() == RGIGpuCompletion.Status.PENDING) {
                        awaitGpuCompletion(device, completion, deadline);
                    }
                } catch (Exception | Error problem) {
                    cleanup = mergeDiagnosticFailure(cleanup, problem);
                }
                if (completion.getStatus() == RGIGpuCompletion.Status.PENDING) {
                    fatalGpuCompletion("GPU completion did not finish before its deadline", primary, cleanup);
                }
                try {
                    device.RGIRetireGpuCompletion(completion);
                } catch (Exception | Error problem) {
                    cleanup = mergeDiagnosticFailure(cleanup, problem);
                }
            }
            if (cleanup != null) {
                if (primary != null) {
                    mergeDiagnosticFailure(primary, cleanup);
                } else if (cleanup instanceof Error) {
                    throw (Error) cleanup;
                } else {
                    throw (Exception) cleanup;
                }
            }
        }
    }

    private static void verifyTrackedResourceUse(RGIInterface device, RGIRenderTarget target,
            RGIGraphicsPipeline pipeline, RGIShaderProgram program, RGITexture texture,
            RGIVertexInput input, RGIBuffer vertex, ByteBuffer vertices, byte[] expected) throws Exception {
        RGIShaderBindings trackedBindings = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(
                program, new RGIShaderBindings.Value("colorTexture", VarType.Texture2D, texture)));
        RGICommandList list = new RGICommandList(device.RGIGetResourceRetention());
        RGIGpuCompletion completion = null;
        boolean destroyRequested = false;
        boolean retired = false;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        Throwable primary = null;
        try {
            // 第一步：完整批次在回放前预留 GPU 引用，不能等 CPU 引用释放后再补持有。
            list.begin();
            list.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
            list.RGIBeginResourcePass(target, 0, 0, 0, 1);
            list.RGISetGraphicsPipeline(pipeline);
            list.RGISetShaderBindings(trackedBindings);
            list.RGISetVertexInput(input);
            list.RGIDrawIndexedPrimitive(2, 6, 1, 2, 2, 4);
            list.RGIEndResourcePass();
            list.seal();
            completion = list.tryExecuteTrackedResources(device);
            if (completion == null) {
                throw new AssertionError("An empty GPU submission budget rejected the first tracked batch");
            }
            // 第二步：列表可以立即复用；销毁请求和原地更新不能越过 GPU 引用。
            list.begin();
            list.discard();
            device.RGIDestroyResource(trackedBindings);
            destroyRequested = true;
            expectTrackedUpdateRejected(device, vertex, vertices);
            if (awaitGpuCompletion(device, completion, deadline) != RGIGpuCompletion.Status.SUCCEEDED) {
                throw new AssertionError("Tracked GPU resource use failed", completion.getFailure());
            }
            // 已 signaled 但尚未退休仍不能复用；显式退休才归还资源版本。
            expectTrackedUpdateRejected(device, vertex, vertices);
            device.RGIRetireGpuCompletion(completion);
            retired = true;
            device.RGIUpdateBufferResource(vertex, 0, vertices);
            device.RGISubmitResourceCommands();
            expectInvalid(() -> device.RGIGetCommandContext().RGISetShaderBindings(trackedBindings));
            // 第三步：资源生命周期变化不能改变最终像素。
            device.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
            ByteBuffer output = BufferUtils.createByteBuffer(expected.length);
            device.RGIReadRenderTargetResource(target, output);
            byte[] actual = new byte[expected.length];
            output.get(actual);
            if (!Arrays.equals(expected, actual)) {
                throw new AssertionError("Tracked resource use changed OpenGL pixels");
            }
            System.out.println("RGI_TRACKED_RESOURCE_USE_OK opengl bytes=" + actual.length);
        } catch (Exception | Error problem) {
            primary = problem;
            throw problem;
        } finally {
            Throwable cleanup = null;
            if (completion != null && !retired) {
                try {
                    if (awaitGpuCompletion(device, completion, deadline) != RGIGpuCompletion.Status.SUCCEEDED) {
                        fatalGpuCompletion("Tracked GPU use failed", primary, completion.getFailure());
                    }
                    device.RGIRetireGpuCompletion(completion);
                } catch (Exception | Error problem) {
                    fatalGpuCompletion("Tracked GPU use could not be retired", primary, problem);
                }
            } else if (completion == null && list.getState() == RGICommandList.State.FAILED) {
                fatalGpuCompletion("Tracked replay failed without a completion token", primary, null);
            }
            try {
                list.discard();
                if (!destroyRequested) {
                    device.RGIDestroyResource(trackedBindings);
                }
            } catch (Exception | Error problem) {
                cleanup = problem;
            }
            if (cleanup != null) {
                if (primary != null) {
                    mergeDiagnosticFailure(primary, cleanup);
                } else if (cleanup instanceof Error) {
                    throw (Error) cleanup;
                } else {
                    throw (Exception) cleanup;
                }
            }
        }
    }

    private static void expectTrackedUpdateRejected(RGIInterface device, RGIBuffer vertex,
            ByteBuffer vertices) {
        try {
            device.RGIUpdateBufferResource(vertex, 0, vertices);
        } catch (IllegalStateException expected) {
            return;
        }
        throw new AssertionError("CPU replay completion incorrectly released GPU resource ownership");
    }

    private static RGIGpuCompletion.Status awaitGpuCompletion(RGIInterface device,
            RGIGpuCompletion completion, long deadline) {
        RGIGpuCompletion.Status status = device.RGIPollGpuCompletion(completion);
        while (status == RGIGpuCompletion.Status.PENDING) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new AssertionError("GPU completion deadline expired");
            }
            status = device.RGIWaitGpuCompletion(completion, Math.min(remaining, 1_000_000L));
        }
        return status;
    }

    private static void awaitCompletionLatch(CountDownLatch latch, long deadline, String label)
            throws InterruptedException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0 || !latch.await(remaining, TimeUnit.NANOSECONDS)) {
            throw new AssertionError("GPU completion deadline expired waiting for " + label);
        }
    }

    private static void expectCompletionWrongThread(String backend, Runnable operation) {
        try {
            operation.run();
        } catch (IllegalStateException expected) {
            StackTraceElement[] trace = expected.getStackTrace();
            String guardClass = "vulkan".equals(backend) ? "com.jme3.renderer.vulkan.VulkanDrv"
                    : "com.jme3.renderer.opengl.OpenGLDrv";
            String guardMethod = "vulkan".equals(backend) ? "checkThread" : "checkExplicitThread";
            if (trace.length == 0
                    || !guardClass.equals(trace[0].getClassName())
                    || !guardMethod.equals(trace[0].getMethodName())) {
                // A native binding failure would be too late: no graphics call is permitted here.
                throw new AssertionError("Completion reached beyond the device ownership guard", expected);
            }
            return;
        }
        throw new AssertionError("Wrong-thread GPU completion operation was accepted");
    }

    private static Throwable stopGpuCompletionReader(Thread reader, long deadline, Throwable primary) {
        if (reader == null) {
            return null;
        }
        reader.interrupt();
        boolean interrupted = Thread.interrupted();
        Throwable cleanup = null;
        while (reader.isAlive()) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                break;
            }
            try {
                reader.join(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
            } catch (InterruptedException problem) {
                interrupted = true;
                cleanup = mergeDiagnosticFailure(cleanup, problem);
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        if (reader.isAlive()) {
            fatalGpuCompletion("GPU completion reader did not stop before its deadline", primary, cleanup);
        }
        return cleanup;
    }

    private static Throwable mergeDiagnosticFailure(Throwable primary, Throwable additional) {
        if (primary == null) {
            return additional;
        }
        if (primary != additional) {
            primary.addSuppressed(additional);
        }
        return primary;
    }

    private static void fatalGpuCompletion(String message, Throwable primary, Throwable cleanup) {
        AssertionError fatal = new AssertionError("FATAL: " + message + "; refusing unsafe device teardown");
        if (primary != null) {
            fatal.addSuppressed(primary);
        }
        if (cleanup != null && cleanup != primary) {
            fatal.addSuppressed(cleanup);
        }
        fatal.printStackTrace(System.err);
        System.err.flush();
        System.exit(2);
        throw fatal;
    }

    private static void verifyExecutor(RGIInterface device, String backend,
            RGIRenderTarget target, RGIGraphicsPipeline pipeline,
            RGIShaderBindings bindings, RGIVertexInput input, byte[] expected) throws Exception {
        RGIResourceRetention retention = "opengl".equals(backend)
                ? device.RGIGetResourceRetention() : RGIResourceRetention.callerOwned();
        AtomicReference<RGICommandExecutor> published = new AtomicReference<>();
        AtomicReference<Throwable> producerFailure = new AtomicReference<>();
        CountDownLatch preloaded = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        final int batches = 32;
        Thread producer = new Thread(() -> {
            RGICommandExecutor executor = published.get();
            RGICommandExecutor.Batch[] outstanding = new RGICommandExecutor.Batch[2];
            try {
                // 第一步：准备线程复用两个批次的存储，满池时等待旧批次并回收。
                for (int index = 0; index < batches; index++) {
                    int slot = index % outstanding.length;
                    if (outstanding[slot] != null) {
                        awaitAndRecycle(executor, outstanding[slot]);
                    }
                    RGICommandExecutor.Batch batch = executor.tryAcquire();
                    if (batch == null) {
                        throw new AssertionError("Recycled executor slot was not available");
                    }
                    outstanding[slot] = batch;
                    batch.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
                    batch.RGIBeginResourcePass(target, 0, 0, 0, 1);
                    batch.RGISetGraphicsPipeline(pipeline);
                    batch.RGISetShaderBindings(bindings);
                    batch.RGISetVertexInput(input);
                    batch.RGIDrawIndexedPrimitive(2, 6, 1, 2, 2, 4);
                    batch.RGIEndResourcePass();
                    batch.RGISubmitResourceCommands();
                    executor.submit(batch);
                    if (index == 1) {
                        if (executor.tryAcquire() != null) {
                            throw new AssertionError("Two-slot queue accepted a third outstanding batch");
                        }
                        preloaded.countDown();
                    }
                }
                for (RGICommandExecutor.Batch batch : outstanding) {
                    awaitAndRecycle(executor, batch);
                }
                if (executor.getOutstandingBatchCount() != 0) {
                    throw new AssertionError("Completed batches were not recycled");
                }
            } catch (Throwable problem) {
                producerFailure.set(problem);
            } finally {
                try {
                    executor.close();
                } catch (Throwable cleanup) {
                    Throwable original = producerFailure.get();
                    if (original == null) {
                        producerFailure.set(cleanup);
                    } else if (original != cleanup) {
                        original.addSuppressed(cleanup);
                    }
                }
                preloaded.countDown();
                finished.countDown();
            }
        }, "RGI bounded producer");
        RGICommandExecutor executor = new RGICommandExecutor(producer, Thread.currentThread(),
                device.RGIGetCommandContext(), device, retention, 2);
        published.set(executor);
        producer.start();
        int consumed = 0;
        Throwable consumerFailure = null;
        try {
            if (!preloaded.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("Producer did not fill the initial executor slots");
            }
            // 第二步：上下文所属线程消费命令；FrameGraph/游戏回调不在这里执行。
            while (finished.getCount() != 0 || !executor.isDrained()) {
                if (!executor.awaitWork(10, TimeUnit.SECONDS)) {
                    if (executor.isClosed() && executor.isDrained()) {
                        break;
                    }
                    throw new AssertionError("Executor made no progress before its deadline");
                }
                consumed += executor.pump(2);
                executor.throwIfFailed();
            }
        } catch (Exception | Error problem) {
            consumerFailure = problem;
            throw problem;
        } finally {
            Throwable cleanupFailure = stopExecutorProducer(executor, producer, consumerFailure);
            if (cleanupFailure != null) {
                if (consumerFailure != null) {
                    if (consumerFailure != cleanupFailure) {
                        consumerFailure.addSuppressed(cleanupFailure);
                    }
                } else if (cleanupFailure instanceof Error) {
                    throw (Error) cleanupFailure;
                } else {
                    throw (Exception) cleanupFailure;
                }
            }
        }
        if (producerFailure.get() != null) {
            throw new AssertionError("Executor producer failed", producerFailure.get());
        }
        if (consumed != batches) {
            throw new AssertionError("Executor consumed " + consumed + " of " + batches + " batches");
        }
        // 第三步：CPU 批次完成不等于 GPU 完成；按设备读回契约等待并比对像素。
        device.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
        ByteBuffer output = BufferUtils.createByteBuffer(expected.length);
        device.RGIReadRenderTargetResource(target, output);
        byte[] actual = new byte[expected.length];
        output.get(actual);
        if (!Arrays.equals(expected, actual)) {
            throw new AssertionError("Bounded executor changed " + backend + " pixels");
        }
        System.out.println("RGI_BOUNDED_EXECUTOR_OK " + backend + " batches=" + consumed
                + " capacity=2 producer=" + producer.getName()
                + " consumer=" + Thread.currentThread().getName());
    }

    private static Throwable stopExecutorProducer(RGICommandExecutor executor,
            Thread producer, Throwable primary) {
        Throwable cleanupFailure = null;
        try {
            if (!executor.isDrained()) {
                executor.abort(new IllegalStateException("Native executor diagnostic cancelled"));
            }
        } catch (Exception | Error problem) {
            cleanupFailure = problem;
        }
        producer.interrupt();
        boolean interrupted = Thread.interrupted();
        long start = System.nanoTime();
        long budget = TimeUnit.SECONDS.toNanos(10);
        while (producer.isAlive()) {
            long remaining = budget - (System.nanoTime() - start);
            if (remaining <= 0) {
                break;
            }
            try {
                producer.join(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
            } catch (InterruptedException problem) {
                interrupted = true;
                if (cleanupFailure == null) {
                    cleanupFailure = problem;
                } else {
                    cleanupFailure.addSuppressed(problem);
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        if (producer.isAlive()) {
            // This standalone diagnostic cannot close a device while a producer
            // still owns resource holds. Fail the process instead of racing teardown.
            AssertionError fatal = new AssertionError(
                    "FATAL: RGI executor producer did not stop; refusing concurrent device teardown");
            if (primary != null) {
                fatal.addSuppressed(primary);
            }
            if (cleanupFailure != null && cleanupFailure != primary) {
                fatal.addSuppressed(cleanupFailure);
            }
            fatal.printStackTrace(System.err);
            System.err.flush();
            System.exit(2);
            throw fatal;
        }
        return cleanupFailure;
    }

    private static void awaitAndRecycle(RGICommandExecutor executor,
            RGICommandExecutor.Batch batch) throws InterruptedException {
        if (!executor.awaitCompletion(batch, 10, TimeUnit.SECONDS)) {
            throw new AssertionError("Executor batch did not complete before its deadline");
        }
        executor.throwIfFailed();
        if (batch.getState() != RGICommandExecutor.State.SUCCEEDED) {
            throw new AssertionError("Unexpected executor batch state: " + batch.getState());
        }
        executor.recycle(batch);
    }

    private static void verifyRecordedDestruction(RGIInterface device,
            RGIGraphicsPipeline pipeline, RGIVertexInput input,
            RGIShaderProgram program, ByteBuffer pixels) throws Exception {
        RGITexture texture = device.RGICreateTextureResource(new RGITexture.Descriptor(2, 2), pixels);
        RGIShaderBindings bindings = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(
                program, new RGIShaderBindings.Value("colorTexture", VarType.Texture2D, texture)));
        RGIRenderTarget target = device.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(128, 96));
        RGICommandList list = record(device.RGIGetResourceRetention(), pipeline, bindings, input);
        try {
            // 第三步：请求销毁后，已录制命令的资源依赖仍然有效。
            device.RGIDestroyResource(texture);
            device.RGIDestroyResource(bindings);
            device.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
            device.RGIBeginResourcePass(target, 0, 0, 0, 1);
            list.execute(device.RGIGetCommandContext());
            device.RGIEndResourcePass();
            device.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
            ByteBuffer output = BufferUtils.createByteBuffer(128 * 96 * 4);
            device.RGIReadRenderTargetResource(target, output);
            byte[] data = new byte[output.remaining()];
            output.get(data);
            checkPixels(data, 128, 96);
            expectInvalid(() -> device.RGIGetResourceRetention().retain(texture));
            System.out.println("RGI_RECORDED_RESOURCE_RETIREMENT_OK");
        } finally {
            list.discard();
            device.RGIDestroyResource(target);
        }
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
