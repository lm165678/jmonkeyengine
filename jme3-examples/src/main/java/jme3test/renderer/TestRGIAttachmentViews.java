/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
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
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.*;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Native framebuffer-view parity for 2D mips, cube faces and array layers in
 * RGBA8/RGBA16F. Requires OpenGL4.3 and the optional Vulkan module; no controls.
 * Renders distinct colors into every subresource, copies them to RGBA8, then
 * samples the retained image after its framebuffers have been deleted. Cropped
 * matching-format readbacks also check byte/half storage and caller buffer state. Each
 * output also has an independent CPU oracle. Inline shaders are diagnostics.
 * <pre>{@code
 * // 第一步：用 examples runtimeClasspath 运行独立验证，不启动 SDK。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIAttachmentViews --verify
 * // 第二步：建立 cubemap，显式选择一个面和 mip，目标尺寸对应 mip 尺寸。
 * TextureCubeMap cube = new TextureCubeMap(16, 16, Image.Format.RGBA8);
 * cube.getImage().setMipMapSizes(new int[]{1024, 256, 64});
 * FrameBuffer target = new FrameBuffer(8, 8, 1);
 * target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(cube).face(0).level(1));
 * // 第三步：手工写每级时禁止自动生成 mip，避免覆盖已写入的内容。
 * target.setMipMapsGenerationHint(false);
 * renderer.setFrameBuffer(target);
 * // 在设备所属线程完成绘制后切换目标；删除 framebuffer 不删除 cube。
 * renderer.setFrameBuffer(null);
 * renderer.deleteFrameBuffer(target);
 * renderer.postFrame();
 * // 第四步：不再使用纹理时显式删除图像；输出在 build/rgi-attachment-views。
 * renderer.deleteImage(cube.getImage());
 * }</pre>
 * Vulkan currently accepts individual 2D subresources, not layered draws or
 * 3D framebuffer slices. This fixture does not establish full IBL/FPS parity.
 */
public final class TestRGIAttachmentViews extends SimpleApplication {
    private static final String VERTEX = "in vec3 inPosition; void main() { gl_Position=vec4(inPosition.xy*2-1,0,1); }";
    private static final float[][] DIRECTIONS = {{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};

    public static void main(String[] args) {
        TestRGIAttachmentViews app = new TestRGIAttachmentViews();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setResolution(64, 64);
        settings.setVSync(false);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        RGIInterface device = null;
        try {
            getSceneServices().setEnabled(false);
            device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
            Renderer backend = (Renderer) device.getClass().getMethod("RGICreateRenderer").invoke(device);
            Path output = Path.of(System.getProperty("rgi.views.output", "build/rgi-attachment-views"));
            Files.createDirectories(output);
            List<byte[]> reference = verify(renderer, "opengl", output);
            List<byte[]> actual = verify(backend, "vulkan", output);
            if (reference.size() != actual.size()) {
                throw new AssertionError("Attachment view result count differs");
            }
            for (int i = 0; i < actual.size(); i++) {
                if (!Arrays.equals(reference.get(i), actual.get(i))) {
                    throw new AssertionError("Attachment view differs at case " + i);
                }
            }
            System.out.println("RGI_ATTACHMENT_VIEWS_OK cases=" + actual.size() + " exact=true cpuOracle=true");
            stop();
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        } finally {
            if (device != null) {
                device.RGICloseResourceCommands();
            }
        }
    }

    private static List<byte[]> verify(Renderer backend, String name, Path output) throws Exception {
        List<byte[]> results = new ArrayList<>();
        RenderState state = new RenderState();
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        state.setDepthTest(false);
        state.setDepthWrite(false);
        Mesh quad = new Quad(1, 1);
        Shader writer = shader("uniform vec4 m_Color; out vec4 result; void main() { result=m_Color; }");
        for (Image.Format format : new Image.Format[]{Image.Format.RGBA8, Image.Format.RGBA16F}) {
            for (int kind = 0; kind < 3; kind++) {
                int layers = kind == 0 ? 1 : kind == 1 ? 6 : 3;
                Texture texture = texture(kind, format, layers);
                String type = kind == 0 ? "sampler2D" : kind == 1 ? "samplerCube" : "sampler2DArray";
                String coordinate = kind == 0 ? "vec2(.5)" : kind == 1 ? "m_Direction" : "vec3(.5,.5,m_Layer)";
                Shader reader = shader("uniform " + type + " m_Texture; uniform float m_Level; uniform float m_Layer;"
                        + "uniform vec3 m_Direction; out vec4 result; void main() { result=textureLod(m_Texture," + coordinate + ",m_Level); }");
                FrameBuffer[][] views = new FrameBuffer[layers][3];
                for (int layer = 0; layer < layers; layer++) {
                    for (int level = 0; level < 3; level++) {
                        int size = 16 >> level;
                        FrameBuffer view = new FrameBuffer(size, size, 1);
                        FrameBuffer.FrameBufferTextureTarget attachment = FrameBuffer.FrameBufferTarget.newTarget(texture).level(level);
                        if (kind == 1) {
                            attachment.face(layer);
                        } else if (kind == 2) {
                            attachment.layer(layer);
                        }
                        view.addColorTarget(attachment);
                        view.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
                        view.setMipMapsGenerationHint(false);
                        views[layer][level] = view;
                        backend.setFrameBuffer(view);
                        backend.setViewPort(0, 0, size, size);
                        writer.getUniform("m_Color").setValue(VarType.Vector4, color(layer, level));
                        draw(backend, state, writer, quad);
                    }
                }
                FrameBuffer capture = new FrameBuffer(16, 16, 1);
                capture.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
                for (int phase = 0; phase < 2; phase++) {
                    for (int layer = 0; layer < layers; layer++) {
                        for (int level = 0; level < 3; level++) {
                            backend.setFrameBuffer(capture);
                            backend.setViewPort(0, 0, 16, 16);
                            if (phase == 0) {
                                backend.copyFrameBuffer(views[layer][level], capture, true, false);
                                int size = (16 >> level) - 2;
                                int componentBytes = format == Image.Format.RGBA16F ? 2 : 1;
                                ByteBuffer raw = BufferUtils.createByteBuffer(size * size * 4 * componentBytes + 8);
                                raw.position(8);
                                backend.setViewPort(1, 1, size, size);
                                backend.readFrameBufferWithFormat(views[layer][level], raw, format);
                                if (raw.position() != 8 || raw.getLong(0) != 0) {
                                    throw new AssertionError("Readback modified the destination cursor/prefix");
                                }
                                ColorRGBA expected = color(layer, level);
                                int[] channel = {(int) expected.r, (int) expected.g, (int) expected.b, 1};
                                for (int i = 0; i < size * size * 4; i++) {
                                    int actual = componentBytes == 1 ? raw.get(8 + i) & 255 : raw.getShort(8 + i * 2) & 65535;
                                    int wanted = channel[i % 4] * (componentBytes == 1 ? 255 : 0x3c00);
                                    if (actual != wanted) {
                                        throw new AssertionError("Raw view readback differs: " + name + " " + format + " " + kind + "/" + layer + "/" + level);
                                    }
                                }
                                byte[] rawBytes = new byte[raw.remaining()];
                                raw.get(rawBytes);
                                results.add(rawBytes);
                                Files.write(output.resolve(name + "-raw-" + format + "-" + kind + "-" + layer + "-" + level + ".bin"), rawBytes);
                                backend.setFrameBuffer(capture);
                                backend.setViewPort(0, 0, 16, 16);
                            } else {
                                backend.setTexture(0, texture);
                                reader.getUniform("m_Texture").setValue(VarType.Int, 0);
                                reader.getUniform("m_Level").setValue(VarType.Float, (float) level);
                                reader.getUniform("m_Layer").setValue(VarType.Float, (float) layer);
                                float[] direction = DIRECTIONS[layer];
                                reader.getUniform("m_Direction").setValue(VarType.Vector3,
                                        new com.jme3.math.Vector3f(direction[0], direction[1], direction[2]));
                                draw(backend, state, reader, quad);
                            }
                            ByteBuffer bytes = BufferUtils.createByteBuffer(16 * 16 * 4);
                            backend.readFrameBuffer(capture, bytes);
                            byte[] pixels = new byte[bytes.remaining()];
                            bytes.get(pixels);
                            ColorRGBA expected = color(layer, level);
                            int[] rgba = {(int) (expected.r * 255), (int) (expected.g * 255), (int) (expected.b * 255), 255};
                            for (int i = 0; i < pixels.length; i++) {
                                if ((pixels[i] & 255) != rgba[i % 4]) {
                                    throw new AssertionError("Attachment view CPU mismatch: " + name + " " + format + " kind=" + kind
                                            + " phase=" + phase + " layer=" + layer + " level=" + level + " byte=" + i);
                                }
                            }
                            results.add(pixels);
                            Files.write(output.resolve(name + "-" + format + "-" + kind + "-" + phase + "-" + layer + "-" + level + ".rgba"), pixels);
                        }
                    }
                    if (phase == 0) {
                        for (FrameBuffer[] row : views) {
                            for (FrameBuffer view : row) {
                                backend.deleteFrameBuffer(view);
                            }
                        }
                        backend.postFrame();
                    }
                }
                backend.setFrameBuffer(null);
                backend.deleteFrameBuffer(capture);
                backend.deleteShader(reader);
                backend.deleteImage(texture.getImage());
                backend.postFrame();
            }
        }
        backend.deleteShader(writer);
        for (VertexBuffer buffer : quad.getBufferList()) {
            backend.deleteBuffer(buffer);
        }
        backend.postFrame();
        return results;
    }

    private static Texture texture(int kind, Image.Format format, int layers) {
        ArrayList<ByteBuffer> data = new ArrayList<>();
        int bytes = format.getBitsPerPixel() / 8;
        for (int i = 0; i < layers; i++) {
            // The existing GL array uploader requires buffers for each supplied mip chain.
            data.add(kind == 2 ? BufferUtils.createByteBuffer((256 + 64 + 16) * bytes) : null);
        }
        Image image = new Image(format, 16, 16, 0, data, ColorSpace.Linear);
        image.setMipMapSizes(new int[]{256 * bytes, 64 * bytes, 16 * bytes});
        image.setMipmapsGenerated(true);
        Texture texture = kind == 0 ? new Texture2D(image) : kind == 1 ? new TextureCubeMap(image) : new TextureArray();
        texture.setImage(image);
        texture.setMinFilter(Texture.MinFilter.NearestNearestMipMap);
        texture.setMagFilter(Texture.MagFilter.Nearest);
        return texture;
    }

    private static ColorRGBA color(int layer, int level) {
        int bits = layer + level * 2 + 1;
        return new ColorRGBA(bits & 1, (bits >> 1) & 1, (bits >> 2) & 1, 1);
    }

    private static Shader shader(String fragment) {
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "AttachmentView.vert", VERTEX, "", "GLSL430");
        shader.addSource(Shader.ShaderType.Fragment, "AttachmentView.frag", fragment, "", "GLSL430");
        return shader;
    }

    private static void draw(Renderer renderer, RenderState state, Shader shader, Mesh mesh) {
        renderer.prepareRenderState(state);
        renderer.prepareShader(shader);
        renderer.renderMesh(mesh, 0, 1, null);
    }
}
