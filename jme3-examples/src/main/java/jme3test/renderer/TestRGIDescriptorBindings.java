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
import com.jme3.renderer.rgi.RGIShaderBindings.BufferBinding;
import com.jme3.renderer.rgi.RGIShaderBindings.SampledTextureBinding;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Cross-backend descriptor verification. Entry: main, no interactive controls.
 * Requires OpenGL 4.3 or Vulkan 1.0; Vulkan is loaded only with --vulkan. Exercises
 * two named textures, independent sampler modes, a shared-stage uniform block,
 * a read-only storage block, binding replacement and descriptor-pool growth/reuse.
 * Inline common GLSL is a low-level fixture; applications still use Material/J3MD.
 *
 * <pre>{@code
 * // 第一步：用 examples runtimeClasspath 分别运行两个后端，不启动 SDK。
 * java -cp <examples-runtime-classpath> jme3test.renderer.TestRGIDescriptorBindings --verify
 * java -cp <examples-runtime-classpath> jme3test.renderer.TestRGIDescriptorBindings --vulkan
 * // 第二步：同一 program 的 set 0 使用稀疏 binding 3/5/7/11；后端读取真实布局。
 * // 第三步：创建不可变 ShaderBindings，直接提交与录制回放使用相同参数。
 * // 第四步：改变 sampler 或 buffer range 时创建新绑定；恢复原绑定应恢复相同像素。
 * // 第五步：GPU 完成后再释放依赖。callerOwned 不允许提前销毁或覆写资源。
 * // 对照 build/rgi-descriptor-bindings/opengl 和 vulkan 中的全部 RGBA 文件。
 * }</pre>
 *
 * <p>Override output root with -Drgi.descriptors.output=PATH. All native work
 * runs on the creating thread; no automatic backend fallback. Each output must
 * contain colored coverage and sampler switches must change pixels. This is a
 * correctness diagnostic, not full Material/FrameGraph, writable SSBO or FPS
 * acceptance. No existing shader assets are modified.</p>
 */
public final class TestRGIDescriptorBindings extends SimpleApplication {
    private static final int WIDTH = 160;
    private static final int HEIGHT = 112;
    private static final String FRAME = "layout(std140,binding=3) uniform FrameData { vec4 offset; };\n";
    private static final String VERTEX = FRAME
            + "layout(location=0) in vec2 inPosition; layout(location=1) in vec2 inTexCoord;\n"
            + "layout(location=0) out vec2 uv;\n"
            + "void main() { uv=inTexCoord; gl_Position=vec4(inPosition+offset.xy,0,1); }";
    private static final String FRAGMENT = FRAME
            + "layout(std430,binding=5) readonly buffer TintData { vec4 tint; };\n"
            + "RGI_SAMPLER(0,7) uniform sampler2D firstTexture;\n"
            + "RGI_SAMPLER(0,11) uniform sampler2D secondTexture;\n"
            + "layout(location=0) in vec2 uv; layout(location=0) out vec4 result;\n"
            + "void main() { result=(uv.x < 0.5 ? texture(firstTexture,uv) : texture(secondTexture,uv))*tint*offset.w; }";

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--vulkan")) {
            RGIInterface device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv")
                    .getConstructor().newInstance();
            try {
                verify(device, "vulkan");
            } finally {
                device.RGICloseResourceCommands();
            }
            return;
        }
        TestRGIDescriptorBindings app = new TestRGIDescriptorBindings();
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
        RGIInterface device = ((RGIRenderer) renderer).getRGI();
        try {
            getSceneServices().setEnabled(false);
            verify(device, "opengl");
            device.RGICloseResourceCommands();
            stop();
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        }
    }

    private static void verify(RGIInterface device, String backend) throws Exception {
        RGIShaderProgram program = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", VERTEX, ""),
                new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430", FRAGMENT, "")));
        RGIBuffer frame = buffer(device, RGIBuffer.Descriptor.Usage.UNIFORM, 0, 0, 0, 1);
        RGIBuffer tint = buffer(device, RGIBuffer.Descriptor.Usage.STORAGE, 1, 1, 1, 1);
        RGIBuffer vertex = buffer(device, RGIBuffer.Descriptor.Usage.VERTEX,
                -.8f, -.75f, -1.25f, -1.25f, .8f, -.75f, 2.25f, -1.25f,
                .8f, .75f, 2.25f, 2.25f, -.8f, -.75f, -1.25f, -1.25f,
                .8f, .75f, 2.25f, 2.25f, -.8f, .75f, -1.25f, 2.25f);
        ByteBuffer pixels = BufferUtils.createByteBuffer(16);
        pixels.put(new byte[]{-1, 0, 0, -1, 0, -1, 0, -1, 0, 0, -1, -1, -1, -1, 0, -1}).flip();
        RGITexture first = device.RGICreateTextureResource(new RGITexture.Descriptor(2, 2), pixels);
        ByteBuffer other = BufferUtils.createByteBuffer(16);
        other.put(new byte[]{0, -1, -1, -1, -1, 0, -1, -1, -1, -1, -1, -1, 0, -1, 0, -1}).flip();
        RGITexture second = device.RGICreateTextureResource(new RGITexture.Descriptor(2, 2), other);
        RGIVertexLayout layout = new RGIVertexLayout(
                new RGIVertexLayout.Attribute(0, 0, VertexBuffer.Type.Position, VertexBuffer.Format.Float, 2, 16, 0, 0, false),
                new RGIVertexLayout.Attribute(1, 0, VertexBuffer.Type.TexCoord, VertexBuffer.Format.Float, 2, 16, 8, 0, false));
        RGIVertexInput input = device.RGICreateVertexInput(new RGIVertexInput.Descriptor(null, null, 0,
                new RGIVertexInput.Attribute(vertex, VertexBuffer.Type.Position, VertexBuffer.Format.Float, 2, 16, 0, 0, false),
                new RGIVertexInput.Attribute(vertex, VertexBuffer.Type.TexCoord, VertexBuffer.Format.Float, 2, 16, 8, 0, false)));
        RenderState state = new RenderState();
        state.setDepthTest(false);
        state.setDepthWrite(false);
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        RGIGraphicsPipeline pipeline = device.RGICreateGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(
                program, layout, state, RGIGraphicsPipeline.Topology.TRIANGLES, 0,
                new Image.Format[]{Image.Format.RGBA8}, null, 1));
        RGIRenderTarget target = device.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(WIDTH, HEIGHT));
        RGISampler nearest = device.RGICreateSamplerResource(new RGISampler.Descriptor());
        RGIShaderBindings reference = bindings(device, program, frame, tint, first, second, nearest, nearest);
        byte[] expected = render(device, target, pipeline, input, reference);
        write(backend, "nearest-clamp", expected);
        for (RGISampler.Wrap wrap : RGISampler.Wrap.values()) {
            for (RGISampler.Filter filter : RGISampler.Filter.values()) {
                RGISampler sampler = device.RGICreateSamplerResource(new RGISampler.Descriptor(filter, filter, wrap, wrap));
                RGIShaderBindings changed = bindings(device, program, frame, tint, first, second, nearest, sampler);
                byte[] actual = render(device, target, pipeline, input, changed);
                if ((filter != RGISampler.Filter.NEAREST || wrap != RGISampler.Wrap.CLAMP_TO_EDGE)
                        && Arrays.equals(expected, actual)) {
                    throw new AssertionError("Sampler mode did not change the image");
                }
                write(backend, filter + "-" + wrap, actual);
                equal(expected, render(device, target, pipeline, input, reference));
                device.RGIDestroyResource(changed);
                device.RGIDestroyResource(sampler);
            }
        }
        RGICommandList list = new RGICommandList(RGIResourceRetention.callerOwned());
        try {
            list.begin();
            draw(list, list, target, pipeline, input, reference);
            list.seal();
            list.executeResources(device);
            equal(expected, read(device, target));
        } finally {
            list.discard();
        }
        // 超过一个池的容量，再释放并重新分配，验证稀疏布局与 descriptor 重用。
        List<RGIShaderBindings> allocations = new ArrayList<>();
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < 150; i++) {
                allocations.add(bindings(device, program, frame, tint, first, second, nearest, nearest));
            }
            equal(expected, render(device, target, pipeline, input, allocations.get(149)));
            for (RGIShaderBindings binding : allocations) {
                device.RGIDestroyResource(binding);
            }
            allocations.clear();
        }
        // 纹理自身也不能受旧的固定 256 descriptor 池限制。
        List<RGITexture> textures = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            textures.add(device.RGICreateTextureResource(new RGITexture.Descriptor(2, 2), pixels));
        }
        RGIShaderBindings lastTexture = bindings(device, program, frame, tint, textures.get(299), second, nearest, nearest);
        equal(expected, render(device, target, pipeline, input, lastTexture));
        device.RGIDestroyResource(lastTexture);
        for (RGITexture texture : textures) {
            device.RGIDestroyResource(texture);
        }
        System.out.println("RGI_DESCRIPTOR_BINDINGS_OK backend=" + backend + " allocations=300 modes=6");
    }

    private static RGIBuffer buffer(RGIInterface device, RGIBuffer.Descriptor.Usage usage, float... values) {
        ByteBuffer bytes = BufferUtils.createByteBuffer(values.length * 4).order(ByteOrder.nativeOrder());
        for (float value : values) {
            bytes.putFloat(value);
        }
        bytes.flip();
        return device.RGICreateBufferResource(new RGIBuffer.Descriptor(bytes.remaining(), usage), bytes);
    }

    private static RGIShaderBindings bindings(RGIInterface device, RGIShaderProgram program, RGIBuffer frame,
            RGIBuffer tint, RGITexture first, RGITexture second, RGISampler a, RGISampler b) {
        return device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(program, new RGIShaderBindings.Value[0],
                new BufferBinding[]{new BufferBinding(BufferBinding.Kind.UNIFORM, "FrameData", 3, frame, 0, 16),
                    new BufferBinding(BufferBinding.Kind.STORAGE, "TintData", 5, tint, 0, 16)},
                new SampledTextureBinding[]{new SampledTextureBinding("firstTexture", first, a),
                    new SampledTextureBinding("secondTexture", second, b)}));
    }

    private static byte[] render(RGIInterface device, RGIRenderTarget target, RGIGraphicsPipeline pipeline,
            RGIVertexInput input, RGIShaderBindings bindings) {
        draw(device, device.RGIGetCommandContext(), target, pipeline, input, bindings);
        return read(device, target);
    }

    private static void draw(RGICommands commands, RGICommandContext context, RGIRenderTarget target,
            RGIGraphicsPipeline pipeline, RGIVertexInput input, RGIShaderBindings bindings) {
        commands.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
        commands.RGIBeginResourcePass(target, 0, 0, 0, 1);
        context.RGISetGraphicsPipeline(pipeline);
        context.RGISetVertexInput(input);
        context.RGISetShaderBindings(bindings);
        context.RGIDrawPrimitive(0, 6, 1);
        commands.RGIEndResourcePass();
        commands.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
        commands.RGISubmitResourceCommands();
    }

    private static byte[] read(RGIInterface device, RGIRenderTarget target) {
        ByteBuffer buffer = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        device.RGIReadRenderTargetResource(target, buffer);
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        int colored = 0;
        for (int i = 0; i < bytes.length; i += 4) {
            if (bytes[i] != 0 || bytes[i + 1] != 0 || bytes[i + 2] != 0) {
                colored++;
            }
        }
        if (colored < WIDTH * HEIGHT / 2) {
            throw new AssertionError("Insufficient colored coverage: " + colored);
        }
        return bytes;
    }

    private static void equal(byte[] expected, byte[] actual) {
        if (!Arrays.equals(expected, actual)) {
            throw new AssertionError("Descriptor restoration/replay changed pixels");
        }
    }

    private static void write(String backend, String name, byte[] pixels) throws Exception {
        Path root = Path.of(System.getProperty("rgi.descriptors.output", "build/rgi-descriptor-bindings"), backend);
        Files.createDirectories(root);
        Files.write(root.resolve(name + ".rgba"), pixels);
        StringBuilder hash = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(pixels)) {
            hash.append(String.format("%02x", value & 255));
        }
        System.out.println("RGI_DESCRIPTOR_PIXELS " + backend + " " + name + " " + hash);
    }
}
