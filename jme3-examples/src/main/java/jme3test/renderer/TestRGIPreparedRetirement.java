/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

import com.jme3.material.RenderState;
import com.jme3.renderer.rgi.*;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.shader.VarType;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Native Vulkan prepared-draw lifetime regression; entry main, no controls or SDK.
 * Requires the examples/Vulkan runtime classpath and a Vulkan graphics device.
 * Warms a prepared record twice, retires each of its seven dependency kinds,
 * rejects further use, then verifies that its earlier unsubmitted pixels survive.
 * Reflection deliberately exercises the adapter-only cache; it is not an
 * application-facing API example. Applications use Material/RenderManager.
 * <pre>{@code
 * // 第一步：单独运行原生正确性诊断，不启动 SDK；全部操作由设备所属线程完成。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIPreparedRetirement
 * // 第二步：分别加 recordingThreads=0、1、2、4，验证串行和工作线程。
 * // 第三步：可加 parallelPasses=true、reusePassCommands=true、submitOnWorker=true。
 * }</pre>
 * This is a correctness test, not a throughput or presentation benchmark.
 */
public final class TestRGIPreparedRetirement {
    public static void main(String[] args) throws Exception {
        for (int retired = 0; retired < 7; retired++) {
            verify(retired);
        }
        System.out.println("RGI_PREPARED_RETIREMENT_OK dependencies=7 warmed=true unsubmitted=true");
    }

    private static String source(String name) throws Exception {
        try (InputStream input = TestRGIPreparedRetirement.class.getResourceAsStream("/MatDefs/RGI/" + name)) {
            if (input == null) {
                throw new IllegalStateException("Missing shared fixture " + name);
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void verify(int retired) throws Exception {
        RGIInterface device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
        try {
            ByteBuffer vertices = BufferUtils.createByteBuffer(64).order(ByteOrder.nativeOrder());
            // Resource.vert offsets instance zero by -2 on X.
            for (float value : new float[]{1.2f, -.8f, 0, 0, 2.8f, -.8f, 1, 0,
                2.8f, .8f, 1, 1, 1.2f, .8f, 0, 1}) {
                vertices.putFloat(value);
            }
            vertices.flip();
            RGIBuffer vertex = device.RGICreateBufferResource(new RGIBuffer.Descriptor(64, RGIBuffer.Descriptor.Usage.VERTEX), vertices);
            ByteBuffer indices = BufferUtils.createByteBuffer(24).order(ByteOrder.nativeOrder());
            for (int value : new int[]{0, 1, 2, 2, 3, 0}) {
                indices.putInt(value);
            }
            indices.flip();
            RGIBuffer index = device.RGICreateBufferResource(new RGIBuffer.Descriptor(24, RGIBuffer.Descriptor.Usage.INDEX), indices);
            RGITexture texture = device.RGICreateTextureResource(new RGITexture.Descriptor(1, 1),
                    BufferUtils.createByteBuffer(new byte[]{0, 0, (byte) 255, (byte) 255}));
            RGIShaderProgram program = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                    new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", source("Resource.vert"), ""),
                    new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430", source("Resource.frag"), "")));
            RenderState state = new RenderState();
            state.setDepthTest(false);
            state.setDepthWrite(false);
            state.setFaceCullMode(RenderState.FaceCullMode.Off);
            RGIVertexLayout layout = new RGIVertexLayout(
                    new RGIVertexLayout.Attribute(0, 0, VertexBuffer.Type.Position, VertexBuffer.Format.Float, 2, 16, 0, 0, false),
                    new RGIVertexLayout.Attribute(1, 0, VertexBuffer.Type.TexCoord, VertexBuffer.Format.Float, 2, 16, 8, 0, false));
            RGIGraphicsPipeline pipeline = device.RGICreateGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(
                    program, layout, state, RGIGraphicsPipeline.Topology.TRIANGLES, 0, new Image.Format[]{Image.Format.RGBA8}, null, 1));
            RGIShaderBindings bindings = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(
                    program, new RGIShaderBindings.Value("colorTexture", VarType.Texture2D, texture)));
            RGIVertexInput input = device.RGICreateVertexInput(new RGIVertexInput.Descriptor(index, RGIIndexType.UINT32, 0,
                    new RGIVertexInput.Attribute(vertex, VertexBuffer.Type.Position, VertexBuffer.Format.Float, 2, 16, 0, 0, false),
                    new RGIVertexInput.Attribute(vertex, VertexBuffer.Type.TexCoord, VertexBuffer.Format.Float, 2, 16, 8, 0, false)));
            Method prepare = device.getClass().getDeclaredMethod("prepareSubmission", RGIGraphicsPipeline.class, RGIVertexInput.class);
            prepare.setAccessible(true);
            Object prepared = prepare.invoke(device, pipeline, input);
            Method draw = device.getClass().getDeclaredMethod("drawPrepared", prepare.getReturnType(), RGIShaderBindings.class, int.class, int.class);
            draw.setAccessible(true);
            RGIRenderTarget original = device.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(32, 32));
            RGIRenderTarget probe = device.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(32, 32));
            device.RGIBeginResourcePass(original, 0, 0, 0, 1);
            draw.invoke(device, prepared, bindings, 6, 1);
            draw.invoke(device, prepared, bindings, 6, 1);
            device.RGIEndResourcePass();
            RGIResource[] dependencies = {vertex, index, input, pipeline, program, texture, bindings};
            device.RGIDestroyResource(dependencies[retired]);
            device.RGIBeginResourcePass(probe, 0, 0, 0, 1);
            try {
                draw.invoke(device, prepared, bindings, 6, 1);
                throw new AssertionError("Retired dependency accepted: " + retired);
            } catch (InvocationTargetException failure) {
                if (!(failure.getCause() instanceof IllegalArgumentException)) {
                    throw failure;
                }
            }
            device.RGIEndResourcePass();
            device.RGITransitionResource(original, RGIAccess.TRANSFER_SOURCE);
            ByteBuffer pixels = BufferUtils.createByteBuffer(32 * 32 * 4);
            device.RGIReadRenderTargetResource(original, pixels);
            int blue = 0;
            for (int i = 0; i < pixels.capacity(); i += 4) {
                if (pixels.get(i) == 0 && pixels.get(i + 1) == 0 && (pixels.get(i + 2) & 255) == 255) {
                    blue++;
                }
            }
            if (blue == 0) {
                throw new AssertionError("Earlier pending draw lost its storage: " + retired);
            }
        } finally {
            device.RGICloseResourceCommands();
        }
    }
}
