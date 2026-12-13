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
 * Storage-image compute, sampling and command replay diagnostic. Requires OpenGL
 * 4.3 or the optional Vulkan module with a compute/graphics queue. No controls.
 * Eight outputs are checked against CPU colors and direct/replay equality.
 * Image unit zero and sampler unit zero deliberately bind different textures.
 * Inline sources isolate the low-level contract; ordinary applications should
 * declare compute shaders in Material definitions and set TextureImage parameters.
 * No existing material or shader assets are modified; this is not an FPS test.
 *
 * <pre>{@code
 * // 第一步：用引擎 examples runtimeClasspath 启动离屏验证，不启动 SDK。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIStorageImages --verify
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIStorageImages --vulkan --verify
 * // 第二步：用 StorageImageBinding 捕获名称、纹理、mip、layer 和访问方式。
 * //         level=0，layer=-1；公开 Texture 分配器默认是单层 RGBA8 二维图像。
 * // 第三步：第一次计算从 sampler 读取蓝通道，用 imageStore 写入图案。
 * // 第四步：STORAGE_IMAGE 屏障后，用 imageLoad/imageStore 在原图上交换红绿。
 * // 第五步：再次发布，读取原图并写到第二张图，避免同一 dispatch 的读写别名。
 * // 第六步：SAMPLED_TEXTURE 屏障后切到绘制 pass，采样第二张图并逐像素对照。
 * // 第七步：GPU 完成后再释放资源；重放时同样保留全部依赖到执行结束。
 * }</pre>
 * Override output with -Drgi.images.output=PATH (default build/rgi-storage-images).
 */
public final class TestRGIStorageImages extends SimpleApplication {
    private static final int WIDTH = 64;
    private static final int HEIGHT = 48;
    private static final String WRITE = "layout(local_size_x=8,local_size_y=8) in;\n"
            + "layout(rgba8) uniform writeonly image2D outputImage; uniform sampler2D sourceTexture; uniform int seed;\n"
            + "void main(){ ivec2 p=ivec2(gl_GlobalInvocationID.xy); imageStore(outputImage,p,vec4("
            + "float(((p.x/16+seed)&3)+1)/5.0,float(((p.y/12+seed)&3)+1)/5.0,texelFetch(sourceTexture,ivec2(0),0).b,1)); }";
    private static final String MODIFY = "layout(local_size_x=8,local_size_y=8) in;\n"
            + "layout(rgba8) uniform image2D image; void main(){ ivec2 p=ivec2(gl_GlobalInvocationID.xy);"
            + "vec4 value=imageLoad(image,p); imageStore(image,p,value.grba); }";
    private static final String COPY = "layout(local_size_x=8,local_size_y=8) in;\n"
            + "layout(rgba8) uniform readonly image2D sourceImage; layout(rgba8) uniform writeonly image2D destinationImage;"
            + "void main(){ ivec2 p=ivec2(gl_GlobalInvocationID.xy); imageStore(destinationImage,p,imageLoad(sourceImage,p)); }";
    private static final String VERTEX = "void main(){ vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2); gl_Position=vec4(p*2-1,0,1); }";
    private static final String FRAGMENT = "uniform sampler2D image; layout(location=0) out vec4 result;"
            + "void main(){result=texelFetch(image,ivec2(gl_FragCoord.xy),0);}";

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--vulkan")) {
            RGIInterface device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
            verify(device, "vulkan");
            return;
        }
        TestRGIStorageImages app = new TestRGIStorageImages();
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

    private static RGIShaderProgram compute(RGIInterface device, String source) {
        return device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Compute, "GLSL430", source, "")));
    }

    private static RGIShaderBindings.StorageImageBinding image(String name, RGITexture texture, com.jme3.texture.TextureImage.Access access) {
        return new RGIShaderBindings.StorageImageBinding(name, texture, 0, -1, access);
    }

    private static void verify(RGIInterface device, String backend) throws Exception {
        try {
            Path output = Path.of(System.getProperty("rgi.images.output", "build/rgi-storage-images"), backend);
            Files.createDirectories(output);
            RGITexture first = device.RGICreateTextureResource(new RGITexture.Descriptor(WIDTH, HEIGHT), BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4));
            RGITexture second = device.RGICreateTextureResource(new RGITexture.Descriptor(WIDTH, HEIGHT), BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4));
            RGITexture source = device.RGICreateTextureResource(new RGITexture.Descriptor(1, 1), BufferUtils.createByteBuffer(new byte[]{0, 0, 102, -1}));
            RGISampler sampler = device.RGICreateSamplerResource(new RGISampler.Descriptor(RGISampler.Filter.NEAREST, RGISampler.Filter.NEAREST,
                    RGISampler.Wrap.CLAMP_TO_EDGE, RGISampler.Wrap.CLAMP_TO_EDGE));
            RGIShaderProgram writer = compute(device, WRITE);
            RGIShaderProgram modifier = compute(device, MODIFY);
            RGIShaderProgram copier = compute(device, COPY);
            boolean rejected = false;
            try {
                device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(modifier,
                        new RGIShaderBindings.Value[0], new RGIShaderBindings.BufferBinding[0], new RGIShaderBindings.SampledTextureBinding[0],
                        new RGIShaderBindings.StorageImageBinding[]{new RGIShaderBindings.StorageImageBinding(
                            "image", first, 1, -1, com.jme3.texture.TextureImage.Access.ReadWrite)}));
            } catch (IllegalArgumentException expected) {
                rejected = true;
            }
            if (!rejected) {
                throw new AssertionError("Accepted an unallocated image mip level");
            }
            RGIShaderBindings modify = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(modifier,
                    new RGIShaderBindings.Value[0], new RGIShaderBindings.BufferBinding[0], new RGIShaderBindings.SampledTextureBinding[0],
                    new RGIShaderBindings.StorageImageBinding[]{image("image", first, com.jme3.texture.TextureImage.Access.ReadWrite)}));
            RGIShaderBindings copy = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(copier,
                    new RGIShaderBindings.Value[0], new RGIShaderBindings.BufferBinding[0], new RGIShaderBindings.SampledTextureBinding[0],
                    new RGIShaderBindings.StorageImageBinding[]{image("sourceImage", first, com.jme3.texture.TextureImage.Access.ReadOnly),
                        image("destinationImage", second, com.jme3.texture.TextureImage.Access.WriteOnly)}));
            rejected = false;
            try {
                device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(copier,
                        new RGIShaderBindings.Value[0], new RGIShaderBindings.BufferBinding[0], new RGIShaderBindings.SampledTextureBinding[0],
                        new RGIShaderBindings.StorageImageBinding[]{image("sourceImage", first, com.jme3.texture.TextureImage.Access.ReadOnly),
                            image("destinationImage", first, com.jme3.texture.TextureImage.Access.WriteOnly)}));
            } catch (IllegalArgumentException | UnsupportedOperationException expected) {
                rejected = true;
            }
            if (!rejected) {
                throw new AssertionError("Accepted multiple image aliases in one dispatch");
            }
            RGIShaderProgram graphics = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                    new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", VERTEX, ""),
                    new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430", FRAGMENT, "")));
            RGIShaderBindings read = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(graphics,
                    new RGIShaderBindings.Value[0], new RGIShaderBindings.BufferBinding[0],
                    new RGIShaderBindings.SampledTextureBinding[]{new RGIShaderBindings.SampledTextureBinding("image", second, sampler)}));
            RGIVertexInput input = device.RGICreateVertexInput(new RGIVertexInput.Descriptor(null, null, 0));
            RenderState state = new RenderState();
            state.setDepthTest(false);
            state.setDepthWrite(false);
            state.setFaceCullMode(RenderState.FaceCullMode.Off);
            RGIGraphicsPipeline pipeline = device.RGICreateGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(graphics,
                    new RGIVertexLayout(), state, RGIGraphicsPipeline.Topology.TRIANGLES, 0, new Image.Format[]{Image.Format.RGBA8}, null, 1));
            RGIRenderTarget target = device.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(WIDTH, HEIGHT));
            for (int seed = 0; seed < 4; seed++) {
                RGIShaderBindings write = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(writer,
                        new RGIShaderBindings.Value[]{new RGIShaderBindings.Value("seed", VarType.Int, seed)}, new RGIShaderBindings.BufferBinding[0],
                        new RGIShaderBindings.SampledTextureBinding[]{new RGIShaderBindings.SampledTextureBinding("sourceTexture", source, sampler)},
                        new RGIShaderBindings.StorageImageBinding[]{image("outputImage", first, com.jme3.texture.TextureImage.Access.WriteOnly)}));
                execute(device, device.RGIGetCommandContext(), target, pipeline, input, write, modify, copy, read);
                byte[] direct = read(device, target);
                Files.write(output.resolve("direct-" + seed + ".rgba"), direct);
                checkPixels(direct, seed);
                RGICommandList list = new RGICommandList(RGIResourceRetention.callerOwned());
                try {
                    list.begin();
                    execute(list, list, target, pipeline, input, write, modify, copy, read);
                    list.seal();
                    list.executeResources(device);
                    byte[] replay = read(device, target);
                    Files.write(output.resolve("replay-" + seed + ".rgba"), replay);
                    if (!Arrays.equals(direct, replay)) {
                        throw new AssertionError("Storage image replay mismatch seed=" + seed);
                    }
                } finally {
                    list.discard();
                }
                device.RGIDestroyResource(write);
            }
            System.out.println("RGI_STORAGE_IMAGES_OK backend=" + backend + " outputs=8 access=write,readwrite,read samplerAndImageZero=true");
        } finally {
            device.RGICloseResourceCommands();
        }
    }

    private static void barrier(RGICommands resources, int domains) {
        if (resources instanceof RGICommandList) {
            ((RGICommandList) resources).RGIResourceBarrier(domains);
        } else {
            ((RGIInterface) resources).RGIResourceBarrier(domains);
        }
    }

    private static void execute(RGICommands resources, RGICommandContext commands, RGIRenderTarget target,
            RGIGraphicsPipeline pipeline, RGIVertexInput input, RGIShaderBindings write, RGIShaderBindings modify,
            RGIShaderBindings copy, RGIShaderBindings read) {
        commands.RGISetShaderBindings(write);
        commands.RGIDispatch(WIDTH / 8, HEIGHT / 8, 1);
        barrier(resources, RGIBarrier.STORAGE_IMAGE);
        commands.RGISetShaderBindings(modify);
        commands.RGIDispatch(WIDTH / 8, HEIGHT / 8, 1);
        barrier(resources, RGIBarrier.STORAGE_IMAGE);
        commands.RGISetShaderBindings(copy);
        commands.RGIDispatch(WIDTH / 8, HEIGHT / 8, 1);
        barrier(resources, RGIBarrier.SAMPLED_TEXTURE);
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
                int p = (y * WIDTH + x) * 4;
                if ((data[p] & 255) != (((y / 12 + seed) & 3) + 1) * 51
                        || (data[p + 1] & 255) != (((x / 16 + seed) & 3) + 1) * 51
                        || (data[p + 2] & 255) != 102 || (data[p + 3] & 255) != 255) {
                    throw new AssertionError("Storage image mismatch x=" + x + " y=" + y + " seed=" + seed);
                }
            }
        }
    }
}
