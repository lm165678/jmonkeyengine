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
import com.jme3.math.FastMath;
import com.jme3.renderer.rgi.*;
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
import java.util.Arrays;

/**
 * Vertex-stream and instancing diagnostic, requiring GL 4.3 or Vulkan 1.0.
 * Entry: main, no controls. Tests sparse bindings, mixed formats, shared and
 * separate streams, tightly packed stride, base offsets, indexed instances,
 * firstInstance and shader-generated vertices. Inline GLSL
 * is only a low-level fixture; applications should keep Material-owned sources.
 * Ordinary Renderer submission also checks indexed/nonindexed triangle lists,
 * strips and fans with back-face culling and a CPU rectangle oracle.
 *
 * <pre>{@code
 * // 第一步：分别运行两个后端，保持输入、格式和实例数量完全相同。
 * java -cp <examples-runtime-classpath> jme3test.renderer.TestRGIVertexStreams --verify
 * java -cp <examples-runtime-classpath> jme3test.renderer.TestRGIVertexStreams --vulkan
 * // 可选：启用顶点依赖失效跟踪，和默认关闭时的 Vulkan 输出逐字节比较。
 * java -Djme.vulkan.preparedVertexDependencies=true -cp <examples-runtime-classpath> jme3test.renderer.TestRGIVertexStreams --vulkan
 * // 第二步：RGIVertexLayout 描述格式和稀疏 binding，RGIVertexInput 提供缓冲及起始偏移。
 * // 第三步：instanceSpan=1 表示每实例数据；stride=0 表示紧密排列。
 * // 第四步：逐字节比较 build/rgi-vertex-streams/{opengl,vulkan} 中的 RGBA。
 * }</pre>
 *
 * <p>All operations use the device-owning thread. Resource updates/destruction
 * follow GPU completion, and no backend fallback is performed. Output root can
 * be overridden with -Drgi.vertex.output=PATH. The existing OpenGL path rejects
 * Half vertex storage; Vulkan Half outputs are compared with the equivalent
 * OpenGL Float output. This is not a full scene/FPS test.
 * The dependency option defaults to false and is read when the device is created.
 * Remove it or set false for the next run to restore field-based validation.
 * It changes only imported vertex-input validation; mutable array membership and
 * custom VertexBuffer subclasses retain conservative checks. Source changes remain
 * owner-thread operations, and GPU resource lifetime is unchanged.
 */
public final class TestRGIVertexStreams extends SimpleApplication {
    private static final int WIDTH = 160;
    private static final int HEIGHT = 112;
    private static final String VERTEX = "layout(location=0) in vec2 inPosition;\n"
            + "layout(location=1) in vec4 inColor; layout(location=2) in vec2 inTexCoord2;\n"
            + "layout(location=0) out vec4 color; void main() { color=inColor;"
            + "gl_Position=vec4((inPosition*2.0-1.0)*vec2(.32,.45)+inTexCoord2,0,1); }";
    private static final String FRAGMENT = "layout(location=0) in vec4 color;\n"
            + "layout(location=0) out vec4 result; void main() { result=color; }";

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--vulkan")) {
            RGIInterface device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv")
                    .getConstructor().newInstance();
            try {
                verify(device, "vulkan");
                verifyLegacyTopologies((com.jme3.renderer.Renderer) device.getClass().getMethod("RGICreateRenderer").invoke(device), "vulkan");
            } finally {
                device.RGICloseResourceCommands();
            }
            return;
        }
        TestRGIVertexStreams app = new TestRGIVertexStreams();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setGraphicsDebug(true);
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
            verifyLegacyTopologies(renderer, "opengl");
            device.RGICloseResourceCommands();
            stop();
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        }
    }

    private static void verify(RGIInterface device, String backend) throws Exception {
        Path root = Path.of(System.getProperty("rgi.vertex.output", "build/rgi-vertex-streams"), backend);
        Files.createDirectories(root);
        RGIShaderProgram program = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", VERTEX, ""),
                new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430", FRAGMENT, "")));
        RGIShaderBindings bindings = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(program));
        RGIRenderTarget target = device.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(WIDTH, HEIGHT));
        RenderState state = new RenderState();
        state.setDepthTest(false);
        state.setDepthWrite(false);
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        ByteBuffer indices = bytes(18);
        indices.putShort((short) 42).putShort((short) 42).putShort((short) 42);
        for (int index : new int[]{0, 1, 2, 0, 2, 3}) {
            indices.putShort((short) index);
        }
        indices.flip();
        RGIBuffer index = device.RGICreateBufferResource(new RGIBuffer.Descriptor(18, RGIBuffer.Descriptor.Usage.INDEX), indices);
        byte[] reference = null;
        for (VertexBuffer.Format format : new VertexBuffer.Format[]{VertexBuffer.Format.Float, VertexBuffer.Format.Half,
            VertexBuffer.Format.Byte, VertexBuffer.Format.UnsignedByte, VertexBuffer.Format.Short, VertexBuffer.Format.UnsignedShort}) {
            if (format == VertexBuffer.Format.Half && backend.equals("opengl")) {
                System.out.println("RGI_VERTEX_HALF_REFERENCE uses equivalent Float data; OpenGL Half is unsupported");
                continue;
            }
            for (boolean normalized : new boolean[]{false, true}) {
                for (boolean shared : new boolean[]{false, true}) {
                    String name = format + "-" + normalized + "-" + shared;
                    ByteBuffer positions = bytes(8 + format.getComponentSize() * 8);
                    positions.position(8);
                    for (int value : new int[]{0, 0, 1, 0, 1, 1, 0, 1}) {
                        put(positions, format, normalized, value);
                    }
                    positions.flip();
                    RGIBuffer position = vertex(device, positions);
                    ByteBuffer colors = bytes(8 + (shared ? 12 : 4) * 3);
                    colors.position(8);
                    for (int i = 0; i < 3; i++) {
                        colors.put(new byte[]{(byte) (i == 0 ? 255 : 0), (byte) (i == 1 ? 255 : 0), (byte) (i == 2 ? 255 : 0), -1});
                        if (shared) {
                            colors.putFloat((i - 1) * .55f).putFloat(0);
                        }
                    }
                    colors.flip();
                    RGIBuffer color = vertex(device, colors);
                    ByteBuffer offsets = bytes(32);
                    offsets.position(8);
                    offsets.putFloat(-.55f).putFloat(0).putFloat(0).putFloat(0).putFloat(.55f).putFloat(0).flip();
                    RGIBuffer translation = shared ? color : vertex(device, offsets);
                    RGIVertexLayout layout = new RGIVertexLayout(
                            new RGIVertexLayout.Attribute(0, 2, VertexBuffer.Type.Position, format, 2, 0, 0, 0, normalized),
                            new RGIVertexLayout.Attribute(1, 5, VertexBuffer.Type.Color, VertexBuffer.Format.UnsignedByte, 4, shared ? 12 : 0, 0, 1, true),
                            new RGIVertexLayout.Attribute(2, shared ? 5 : 7, VertexBuffer.Type.TexCoord2, VertexBuffer.Format.Float, 2, shared ? 12 : 0, shared ? 4 : 0, 1, false));
                    RGIVertexInput input = device.RGICreateVertexInput(new RGIVertexInput.Descriptor(index, RGIIndexType.UINT16, 2,
                            new RGIVertexInput.Attribute(position, VertexBuffer.Type.Position, format, 2, 0, 8, 0, normalized),
                            new RGIVertexInput.Attribute(color, VertexBuffer.Type.Color, VertexBuffer.Format.UnsignedByte, 4, shared ? 12 : 0, 8, 1, true),
                            new RGIVertexInput.Attribute(translation, VertexBuffer.Type.TexCoord2, VertexBuffer.Format.Float, 2, shared ? 12 : 0, shared ? 12 : 8, 1, false)));
                    RGIGraphicsPipeline pipeline = pipeline(device, program, layout, state);
                    byte[] pixels = render(device, target, pipeline, input, bindings, 0, true);
                    Files.write(root.resolve(name + ".rgba"), pixels);
                    if (reference == null) {
                        reference = pixels;
                        if (Byte.toUnsignedInt(pixels[((HEIGHT / 2) * WIDTH + WIDTH / 2) * 4 + 1]) != 255) {
                            throw new AssertionError("Missing central green instance");
                        }
                    } else if (!Arrays.equals(reference, pixels)) {
                        throw new AssertionError("Vertex conversion/interleaving changed pixels: " + name);
                    }
                    byte[] skipped = render(device, target, pipeline, input, bindings, 1, true);
                    Files.write(root.resolve(name + "-firstInstance.rgba"), skipped);
                    if (Arrays.equals(reference, skipped)) {
                        throw new AssertionError("firstInstance did not skip the red instance");
                    }
                    if (!Arrays.equals(reference, render(device, target, pipeline, input, bindings, 0, true))) {
                        throw new AssertionError("Vertex stream restoration changed pixels");
                    }
                    device.RGIDestroyResource(input);
                    device.RGIDestroyResource(pipeline);
                    device.RGIDestroyResource(position);
                    device.RGIDestroyResource(color);
                    if (!shared) {
                        device.RGIDestroyResource(translation);
                    }
                }
            }
        }
        RGIShaderProgram generated = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", "layout(location=0) out vec4 color;"
                        + "void main() { vec2 p[3]=vec2[](vec2(-.8,-.7),vec2(.8,-.7),vec2(0,.7));"
                        + "gl_Position=vec4(p[gl_VertexID],0,1); color=vec4(0,1,1,1); }", ""),
                new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430", FRAGMENT, "")));
        RGIShaderBindings generatedBindings = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(generated));
        RGIVertexInput empty = device.RGICreateVertexInput(new RGIVertexInput.Descriptor(null, null, 0));
        byte[] generatedPixels = render(device, target, pipeline(device, generated, new RGIVertexLayout(), state), empty, generatedBindings, 0, false);
        Files.write(root.resolve("generated.rgba"), generatedPixels);
        System.out.println("RGI_VERTEX_STREAMS_OK backend=" + backend);
    }

    private static ByteBuffer bytes(int size) {
        return BufferUtils.createByteBuffer(size).order(ByteOrder.nativeOrder());
    }

    private static void verifyLegacyTopologies(com.jme3.renderer.Renderer backend, String name) throws Exception {
        com.jme3.shader.Shader shader = new com.jme3.shader.Shader();
        shader.addSource(ShaderType.Vertex, "Topology.vert",
                "in vec3 inPosition; void main() { gl_Position=vec4(inPosition,1); }", "", "GLSL430");
        shader.addSource(ShaderType.Fragment, "Topology.frag",
                "out vec4 result; void main() { result=vec4(0,1,0,1); }", "", "GLSL430");
        com.jme3.texture.FrameBuffer target = new com.jme3.texture.FrameBuffer(WIDTH, HEIGHT, 1);
        target.addColorTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        RenderState state = new RenderState();
        state.setDepthTest(false);
        state.setDepthWrite(false);
        state.setFaceCullMode(RenderState.FaceCullMode.Back);
        float[] corners = {-.5f, -.5f, 0, .5f, -.5f, 0, .5f, .5f, 0, -.5f, .5f, 0};
        Path root = Path.of(System.getProperty("rgi.vertex.output", "build/rgi-vertex-streams"), name);
        com.jme3.scene.Mesh.Mode[] modes = {com.jme3.scene.Mesh.Mode.Triangles,
            com.jme3.scene.Mesh.Mode.TriangleStrip, com.jme3.scene.Mesh.Mode.TriangleFan};
        for (com.jme3.scene.Mesh.Mode mode : modes) {
            int[] order = mode == com.jme3.scene.Mesh.Mode.Triangles ? new int[]{0, 1, 2, 0, 2, 3}
                    : mode == com.jme3.scene.Mesh.Mode.TriangleStrip ? new int[]{0, 1, 3, 2} : new int[]{0, 1, 2, 3};
            for (boolean indexed : new boolean[]{false, true}) {
                com.jme3.scene.Mesh mesh = new com.jme3.scene.Mesh();
                mesh.setMode(mode);
                if (indexed) {
                    mesh.setBuffer(VertexBuffer.Type.Position, 3, corners);
                    mesh.setBuffer(VertexBuffer.Type.Index, 1, order);
                } else {
                    float[] vertices = new float[order.length * 3];
                    for (int i = 0; i < order.length; i++) {
                        System.arraycopy(corners, order[i] * 3, vertices, i * 3, 3);
                    }
                    mesh.setBuffer(VertexBuffer.Type.Position, 3, vertices);
                }
                backend.setFrameBuffer(target);
                backend.setViewPort(0, 0, WIDTH, HEIGHT);
                backend.setBackgroundColor(com.jme3.math.ColorRGBA.Black);
                backend.clearBuffers(true, false, false);
                backend.prepareRenderState(state);
                backend.prepareShader(shader);
                backend.renderMesh(mesh, 0, 1, null);
                ByteBuffer data = bytes(WIDTH * HEIGHT * 4);
                backend.readFrameBuffer(target, data);
                byte[] pixels = new byte[data.remaining()];
                data.get(pixels);
                for (int y = 0; y < HEIGHT; y++) {
                    for (int x = 0; x < WIDTH; x++) {
                        int index = (y * WIDTH + x) * 4;
                        boolean covered = x >= WIDTH / 4 && x < WIDTH * 3 / 4 && y >= HEIGHT / 4 && y < HEIGHT * 3 / 4;
                        if (pixels[index] != 0 || (pixels[index + 1] & 255) != (covered ? 255 : 0)
                                || pixels[index + 2] != 0 || (pixels[index + 3] & 255) != 255) {
                            throw new AssertionError("Topology mismatch: " + name + " " + mode + " indexed=" + indexed);
                        }
                    }
                }
                Files.write(root.resolve("topology-" + mode + "-" + indexed + ".rgba"), pixels);
                for (VertexBuffer buffer : mesh.getBufferList()) {
                    backend.deleteBuffer(buffer);
                }
            }
        }
        backend.setFrameBuffer(null);
        backend.deleteFrameBuffer(target);
        backend.deleteShader(shader);
        backend.postFrame();
        System.out.println("RGI_TRIANGLE_TOPOLOGIES_OK backend=" + name + " cases=6 cpuOracle=true");
    }

    private static RGIBuffer vertex(RGIInterface device, ByteBuffer values) {
        return device.RGICreateBufferResource(new RGIBuffer.Descriptor(values.remaining(), RGIBuffer.Descriptor.Usage.VERTEX), values);
    }

    private static void put(ByteBuffer bytes, VertexBuffer.Format format, boolean normalized, int value) {
        switch (format) {
            case Float:
                bytes.putFloat(value);
                break;
            case Half:
                bytes.putShort(FastMath.convertFloatToHalf(value));
                break;
            case Byte:
            case UnsignedByte:
                bytes.put((byte) (value * (normalized ? (format == VertexBuffer.Format.Byte ? 127 : 255) : 1)));
                break;
            default:
                bytes.putShort((short) (value * (normalized ? (format == VertexBuffer.Format.Short ? 32767 : 65535) : 1)));
        }
    }

    private static RGIGraphicsPipeline pipeline(RGIInterface device, RGIShaderProgram program, RGIVertexLayout layout, RenderState state) {
        return device.RGICreateGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(program, layout, state,
                RGIGraphicsPipeline.Topology.TRIANGLES, 0, new Image.Format[]{Image.Format.RGBA8}, null, 1));
    }

    private static byte[] render(RGIInterface device, RGIRenderTarget target, RGIGraphicsPipeline pipeline,
            RGIVertexInput input, RGIShaderBindings bindings, int firstInstance, boolean indexed) {
        device.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
        device.RGIBeginResourcePass(target, 0, 0, 0, 1);
        RGICommandContext context = device.RGIGetCommandContext();
        context.RGISetGraphicsPipeline(pipeline);
        context.RGISetVertexInput(input);
        context.RGISetShaderBindings(bindings);
        if (indexed) {
            context.RGIDrawIndexedPrimitive(2, 6, 0, 3 - firstInstance, firstInstance, 3);
        } else {
            context.RGIDrawPrimitive(0, 3, 1);
        }
        device.RGIEndResourcePass();
        device.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
        device.RGISubmitResourceCommands();
        ByteBuffer output = bytes(WIDTH * HEIGHT * 4);
        device.RGIReadRenderTargetResource(target, output);
        byte[] pixels = new byte[output.remaining()];
        output.get(pixels);
        return pixels;
    }
}
