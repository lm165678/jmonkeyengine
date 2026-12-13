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
 * Low-level compute-to-graphics SSBO range and command replay diagnostic. Ordinary
 * application compute usage remains material-owned; these inline GLSL programs
 * isolate backend bindings and barriers. Requires OpenGL 4.3 or Vulkan1.0 with
 * a graphics/compute queue, plus the optional Vulkan module for --vulkan.
 * No controls; writes eight 64x48 RGBA files and checks every pixel against CPU
 * expected colors, then checks direct/replayed equivalence. Does not benchmark FPS.
 *
 * <pre>{@code
 * // 第一步：用 examples runtimeClasspath 运行两个后端，不启动 SDK。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIComputeBuffers --verify
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIComputeBuffers --vulkan --verify
 * // 第二步：创建 STORAGE 缓冲，按 RGIGetBufferOffsetAlignment 对齐非零绑定偏移。
 * // 第三步：Compute program 的 ShaderBindings 同时绑定数值参数和输出缓冲范围。
 * commands.RGISetShaderBindings(computeBindings);
 * commands.RGIDispatch(4, 1, 1);
 * // 第四步：明确发布到后续 fragment 的存储缓冲读取；不等待 CPU。
 * device.RGIResourceBarrier(RGIBarrier.STORAGE_BUFFER);
 * // 第五步：开始图形 pass，绑定只读范围并绘制；读回会等待 GPU 完成。
 * // 第六步：RGICommandList.callerOwned 录制时保持所有依赖存活，结束后关闭设备。
 * }</pre>
 * Output root: -Drgi.compute.output=PATH (default build/rgi-compute-buffers).
 */
public final class TestRGIComputeBuffers extends SimpleApplication {
    private static final int WIDTH = 64;
    private static final int HEIGHT = 48;
    private static final String COMPUTE = "layout(local_size_x=4) in;\n"
            + "layout(std430,binding=2) buffer Colors { vec4 colors[]; };\n"
            + "uniform int u_Seed;\nvoid main() { uint i=gl_GlobalInvocationID.x;\n"
            + "colors[i]=vec4(float(((int(i)+u_Seed)&3)+1)/5.0,float(((int(i)/4+u_Seed)&3)+1)/5.0,.4,1); }\n";
    private static final String VERTEX = "void main() { vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);"
            + " gl_Position=vec4(p*2.0-1.0,0,1); }\n";
    private static final String FRAGMENT = "layout(std430,binding=2) readonly buffer Colors { vec4 colors[]; };\n"
            + "layout(location=0) out vec4 result; void main() { int i=int(gl_FragCoord.x)/16+4*(int(gl_FragCoord.y)/12); result=colors[i]; }\n";

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--vulkan")) {
            RGIInterface device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
            verify(device, "vulkan");
            return;
        }
        TestRGIComputeBuffers app = new TestRGIComputeBuffers();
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

    private static void verify(RGIInterface device, String backend) throws Exception {
        try {
            Path output = Path.of(System.getProperty("rgi.compute.output", "build/rgi-compute-buffers"), backend);
            Files.createDirectories(output);
            int offset = Math.toIntExact(device.RGIGetBufferOffsetAlignment(RGIBuffer.Descriptor.Usage.STORAGE));
            ByteBuffer zero = BufferUtils.createByteBuffer(Math.addExact(offset, 256));
            RGIBuffer data = device.RGICreateBufferResource(new RGIBuffer.Descriptor(zero.remaining(), RGIBuffer.Descriptor.Usage.STORAGE), zero);
            RGIShaderBindings.BufferBinding range = new RGIShaderBindings.BufferBinding(
                    RGIShaderBindings.BufferBinding.Kind.STORAGE, "Colors", 2, data, offset, 256);
            RGIShaderProgram compute = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                    new RGIShaderProgram.Stage(ShaderType.Compute, "GLSL430", COMPUTE, "")));
            RGIShaderProgram graphics = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                    new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", VERTEX, ""),
                    new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430", FRAGMENT, "")));
            RGIShaderBindings read = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(graphics,
                    new RGIShaderBindings.Value[0], new RGIShaderBindings.BufferBinding[]{range}));
            RGIVertexInput input = device.RGICreateVertexInput(new RGIVertexInput.Descriptor(null, null, 0));
            RenderState state = new RenderState();
            state.setDepthTest(false);
            state.setDepthWrite(false);
            state.setFaceCullMode(RenderState.FaceCullMode.Off);
            RGIGraphicsPipeline pipeline = device.RGICreateGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(graphics,
                    new RGIVertexLayout(), state, RGIGraphicsPipeline.Topology.TRIANGLES, 0, new Image.Format[]{Image.Format.RGBA8}, null, 1));
            RGIRenderTarget target = device.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(WIDTH, HEIGHT));
            for (int seed = 0; seed < 4; seed++) {
                RGIShaderBindings write = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(compute,
                        new RGIShaderBindings.Value[]{new RGIShaderBindings.Value("u_Seed", VarType.Int, seed)},
                        new RGIShaderBindings.BufferBinding[]{range}));
                execute(device, device.RGIGetCommandContext(), target, pipeline, input, write, read);
                byte[] direct = read(device, target);
                Files.write(output.resolve("direct-" + seed + ".rgba"), direct);
                checkPixels(direct, seed);
                RGICommandList list = new RGICommandList(RGIResourceRetention.callerOwned());
                try {
                    list.begin();
                    execute(list, list, target, pipeline, input, write, read);
                    list.seal();
                    list.executeResources(device);
                    byte[] replay = read(device, target);
                    if (!Arrays.equals(direct, replay)) {
                        throw new AssertionError("Recorded compute differs for seed " + seed);
                    }
                    Files.write(output.resolve("replay-" + seed + ".rgba"), replay);
                } finally {
                    list.discard();
                }
                device.RGIDestroyResource(write);
            }
            System.out.println("RGI_COMPUTE_BUFFERS_OK backend=" + backend + " outputs=8 nonzeroRange=true");
        } finally {
            device.RGICloseResourceCommands();
        }
    }

    private static void execute(RGICommands resources, RGICommandContext commands, RGIRenderTarget target,
            RGIGraphicsPipeline pipeline, RGIVertexInput input, RGIShaderBindings write, RGIShaderBindings read) {
        commands.RGISetShaderBindings(write);
        commands.RGIDispatch(4, 1, 1);
        if (resources instanceof RGICommandList) {
            ((RGICommandList) resources).RGIResourceBarrier(RGIBarrier.STORAGE_BUFFER);
        } else {
            ((RGIInterface) resources).RGIResourceBarrier(RGIBarrier.STORAGE_BUFFER);
        }
        resources.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
        resources.RGIBeginResourcePass(target, 0, 0, 0, 1);
        commands.RGISetGraphicsPipeline(pipeline);
        commands.RGISetVertexInput(input);
        commands.RGISetShaderBindings(read);
        commands.RGIDrawPrimitive(0, 3, 1);
        resources.RGIEndResourcePass();
    }

    private static byte[] read(RGIInterface device, RGIRenderTarget target) {
        device.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
        ByteBuffer data = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        device.RGIReadRenderTargetResource(target, data);
        byte[] result = new byte[data.remaining()];
        data.get(result);
        return result;
    }

    private static void checkPixels(byte[] data, int seed) {
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                int i = (y * WIDTH + x) * 4;
                // Avoid halfway UNORM conversion ties; test SSBO contents and range addressing.
                if (Byte.toUnsignedInt(data[i]) != (((x / 16 + seed) & 3) + 1) * 51
                        || Byte.toUnsignedInt(data[i + 1]) != (((y / 12 + seed) & 3) + 1) * 51
                        || Byte.toUnsignedInt(data[i + 2]) != 102 || Byte.toUnsignedInt(data[i + 3]) != 255) {
                    throw new AssertionError("Compute output mismatch at " + x + "," + y + " seed=" + seed
                            + " actual=" + Byte.toUnsignedInt(data[i]) + "," + Byte.toUnsignedInt(data[i + 1])
                            + "," + Byte.toUnsignedInt(data[i + 2]) + "," + Byte.toUnsignedInt(data[i + 3]));
                }
            }
        }
    }
}
