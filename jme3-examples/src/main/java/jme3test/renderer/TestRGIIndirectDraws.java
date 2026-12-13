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
import com.jme3.material.RenderState;
import com.jme3.renderer.rgi.*;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.shader.VarType;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * GPU-generated indexed indirect commands and draw-count diagnostic. Requires
 * OpenGL4.3 plus ARB_indirect_parameters, or Vulkan graphics/compute with
 * drawIndirectFirstInstance, multiDrawIndirect and KHR_draw_indirect_count.
 * No controls; low-level source fixtures isolate the command API. Applications
 * normally own compute sources in a Material. No existing shader asset changes.
 * Checks nonzero command/count offsets, firstIndex, negative baseVertex,
 * per-instance attribute offsets, zero-based gl_InstanceID despite nonzero
 * firstInstance, GPU count clamping, zero count and replay.
 *
 * <pre>{@code
 * // 第一步：用引擎 examples runtimeClasspath 分别运行两个后端，不启动 SDK。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIIndirectDraws --verify
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIIndirectDraws --vulkan --verify
 * // 第二步：STORAGE 缓冲保存连续的五个 32 位字段：indexCount, instanceCount,
 * //         firstIndex, baseVertex（有符号）, firstInstance。偏移至少四字节对齐。
 * commands.RGISetShaderBindings(computeBindings);
 * commands.RGIDispatch(1, 1, 1);
 * // 第三步：发布到间接命令读取，随后进入图形 pass，绑定 pipeline/input/bindings。
 * device.RGIResourceBarrier(RGIBarrier.INDIRECT_COMMAND);
 * commands.RGIDrawIndexedIndirect(buffer, offset, maximumDraws, countBuffer, countOffset, null, null, 3);
 * // 第四步：读回并对照普通 indexed draw。资源保持存活至 GPU 完成，再统一关闭设备。
 * }</pre>
 * Default output build/rgi-indirect-draws; override with -Drgi.indirect.output=PATH.
 * Exact pixel checks are correctness coverage, not an FPS benchmark.
 */
public final class TestRGIIndirectDraws extends SimpleApplication {
    private static final int WIDTH = 96;
    private static final int HEIGHT = 64;
    private static final String COMPUTE = "layout(local_size_x=1) in;\n"
            + "layout(std430,binding=2) buffer Commands { uint data[]; };\n"
            + "layout(std430,binding=5) buffer Count { uint draws[]; };\n"
            + "uniform int u_Count; void main() { for(int i=0;i<2;i++) { int p=i*5;"
            + " data[p]=3u; data[p+1]=1u; data[p+2]=3u; data[p+3]=uint(-1); data[p+4]=uint(i+1); } draws[0]=uint(u_Count); }";
    private static final String VERTEX = "layout(location=0) in vec2 inPosition;\n"
            + "layout(location=1) in vec2 inTexCoord; layout(location=2) in vec4 inColor;\n"
            + "layout(location=0) out vec4 color; void main(){ gl_Position=vec4(inPosition+inTexCoord,0,1);"
            + " color=gl_InstanceID==0 ? inColor : vec4(1,0,1,1); }";
    private static final String FRAGMENT = "layout(location=0) in vec4 color; layout(location=0) out vec4 result; void main(){result=color;}";

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--vulkan")) {
            RGIInterface device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
            verify(device, "vulkan");
            return;
        }
        TestRGIIndirectDraws app = new TestRGIIndirectDraws();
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
        try {
            getSceneServices().setEnabled(false);
            verify(((RGIRenderer) renderer).getRGI(), "opengl");
            stop();
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        }
    }

    private static void verify(RGIInterface device, String name) throws Exception {
        try {
            Path output = Path.of(System.getProperty("rgi.indirect.output", "build/rgi-indirect-draws"), name);
            Files.createDirectories(output);
            int offset = Math.toIntExact(device.RGIGetBufferOffsetAlignment(RGIBuffer.Descriptor.Usage.STORAGE));
            offset = Math.max(4, offset);
            RGIBuffer commands = buffer(device, RGIBuffer.Descriptor.Usage.STORAGE, BufferUtils.createByteBuffer(offset + 40));
            RGIBuffer count = buffer(device, RGIBuffer.Descriptor.Usage.STORAGE, BufferUtils.createByteBuffer(offset + 4));
            RGIBuffer vertices = floats(device, -.3f, -.6f, .3f, -.6f, 0, .6f);
            RGIBuffer instances = floats(device, 9, 9, -.45f, 0, .45f, 0);
            RGIBuffer colors = floats(device, 0, 0, 1, 1, 1, .2f, .4f, 1, .2f, 1, .4f, 1);
            ByteBuffer indicesData = BufferUtils.createByteBuffer(24);
            indicesData.asIntBuffer().put(new int[]{0, 0, 0, 1, 2, 3});
            RGIBuffer indices = buffer(device, RGIBuffer.Descriptor.Usage.INDEX, indicesData);
            RGIShaderProgram compute = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                    new RGIShaderProgram.Stage(ShaderType.Compute, "GLSL430", COMPUTE, "")));
            RGIShaderProgram graphics = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                    new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", VERTEX, ""),
                    new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430", FRAGMENT, "")));
            RGIVertexLayout layout = new RGIVertexLayout(
                    attribute(0, VertexBuffer.Type.Position, 2, false),
                    attribute(1, VertexBuffer.Type.TexCoord, 2, true),
                    attribute(2, VertexBuffer.Type.Color, 4, true));
            RGIVertexInput input = device.RGICreateVertexInput(new RGIVertexInput.Descriptor(indices, RGIIndexType.UINT32, 0,
                    stream(vertices, VertexBuffer.Type.Position, 2, false),
                    stream(instances, VertexBuffer.Type.TexCoord, 2, true),
                    stream(colors, VertexBuffer.Type.Color, 4, true)));
            RenderState state = new RenderState();
            state.setDepthTest(false);
            state.setDepthWrite(false);
            state.setFaceCullMode(RenderState.FaceCullMode.Off);
            RGIGraphicsPipeline pipeline = device.RGICreateGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(graphics,
                    layout, state, RGIGraphicsPipeline.Topology.TRIANGLES, 0, new Image.Format[]{Image.Format.RGBA8}, null, 1));
            RGIShaderBindings graphicsBindings = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(graphics));
            RGIRenderTarget target = device.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(WIDTH, HEIGHT));
            RGICommandContext context = device.RGIGetCommandContext();
            for (int requested : new int[]{0, 1, 2, 99}) {
                RGIShaderBindings write = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(compute,
                        new RGIShaderBindings.Value[]{new RGIShaderBindings.Value("u_Count", VarType.Int, requested)},
                        new RGIShaderBindings.BufferBinding[]{new RGIShaderBindings.BufferBinding(RGIShaderBindings.BufferBinding.Kind.STORAGE,
                            "Commands", 2, commands, offset, 40), new RGIShaderBindings.BufferBinding(RGIShaderBindings.BufferBinding.Kind.STORAGE,
                            "Count", 5, count, offset, 4)}));
                context.RGISetShaderBindings(write);
                context.RGIDispatch(1, 1, 1);
                device.RGIResourceBarrier(RGIBarrier.INDIRECT_COMMAND);
                begin(device, context, target, pipeline, input, graphicsBindings);
                for (int i = 0; i < Math.min(requested, 2); i++) {
                    context.RGIDrawIndexedPrimitive(3, 3, -1, 1, i + 1, 3);
                }
                device.RGIEndResourcePass();
                byte[] expected = read(device, target);
                Files.write(output.resolve("direct-" + requested + ".rgba"), expected);
                if (requested > 0) {
                    int lit = 0;
                    for (int p = 0; p < expected.length; p += 4) {
                        if ((expected[p] & 255) == 255 && expected[p + 1] == 0 && (expected[p + 2] & 255) == 255) {
                            throw new AssertionError("gl_InstanceID includes firstInstance");
                        }
                        if (expected[p] != 0 || expected[p + 1] != 0) {
                            lit++;
                        }
                    }
                    if (lit < 300) {
                        throw new AssertionError("Insufficient visible indirect reference coverage");
                    }
                }
                begin(device, context, target, pipeline, input, graphicsBindings);
                context.RGIDrawIndexedIndirect(commands, offset, 2, count, offset, null, null, 3);
                device.RGIEndResourcePass();
                compare(device, target, expected, output.resolve("count-" + requested + ".rgba"));
                begin(device, context, target, pipeline, input, graphicsBindings);
                context.RGIDrawIndexedIndirect(commands, offset, Math.min(requested, 2), null, 0, null, null, 3);
                device.RGIEndResourcePass();
                compare(device, target, expected, output.resolve("indirect-" + requested + ".rgba"));
                RGICommandList replay = new RGICommandList(RGIResourceRetention.callerOwned());
                try {
                    replay.begin();
                    replay.RGISetShaderBindings(write);
                    replay.RGIDispatch(1, 1, 1);
                    replay.RGIResourceBarrier(RGIBarrier.INDIRECT_COMMAND);
                    begin(replay, replay, target, pipeline, input, graphicsBindings);
                    replay.RGIDrawIndexedIndirect(commands, offset, 2, count, offset, null, null, 3);
                    replay.RGIEndResourcePass();
                    replay.seal();
                    replay.executeResources(device);
                    compare(device, target, expected, output.resolve("replay-" + requested + ".rgba"));
                } finally {
                    replay.discard();
                }
                device.RGIDestroyResource(write);
            }
            System.out.println("RGI_INDIRECT_OK backend=" + name + " outputs=16 GPUCount=true negativeBaseVertex=true");
        } finally {
            device.RGICloseResourceCommands();
        }
    }

    private static RGIVertexLayout.Attribute attribute(int slot, VertexBuffer.Type type, int components, boolean instanced) {
        return new RGIVertexLayout.Attribute(slot, slot, type, VertexBuffer.Format.Float, components, components * 4, 0, instanced ? 1 : 0, false);
    }

    private static RGIVertexInput.Attribute stream(RGIBuffer buffer, VertexBuffer.Type type, int components, boolean instanced) {
        return new RGIVertexInput.Attribute(buffer, type, VertexBuffer.Format.Float, components, components * 4, 0, instanced ? 1 : 0, false);
    }

    private static RGIBuffer floats(RGIInterface device, float... values) {
        ByteBuffer data = BufferUtils.createByteBuffer(values.length * 4);
        data.asFloatBuffer().put(values);
        return buffer(device, RGIBuffer.Descriptor.Usage.VERTEX, data);
    }

    private static RGIBuffer buffer(RGIInterface device, RGIBuffer.Descriptor.Usage usage, ByteBuffer bytes) {
        return device.RGICreateBufferResource(new RGIBuffer.Descriptor(bytes.remaining(), usage), bytes);
    }

    private static void begin(RGICommands device, RGICommandContext context, RGIRenderTarget target,
            RGIGraphicsPipeline pipeline, RGIVertexInput input, RGIShaderBindings bindings) {
        device.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
        device.RGIBeginResourcePass(target, 0, 0, 0, 1);
        context.RGISetGraphicsPipeline(pipeline);
        context.RGISetVertexInput(input);
        context.RGISetShaderBindings(bindings);
    }

    private static byte[] read(RGIInterface device, RGIRenderTarget target) {
        device.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
        ByteBuffer data = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        device.RGIReadRenderTargetResource(target, data);
        byte[] result = new byte[data.remaining()];
        data.get(result);
        return result;
    }

    private static void compare(RGIInterface device, RGIRenderTarget target, byte[] expected, Path file) throws Exception {
        byte[] actual = read(device, target);
        Files.write(file, actual);
        if (!Arrays.equals(expected, actual)) {
            throw new AssertionError("Indirect output differs: " + file);
        }
    }
}
