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
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Native MSAA render/resolve, multisample copy, alpha-to-coverage and per-sample parity.
 * Requires OpenGL4.3, Vulkan and 2/4/8-sample color/depth support. No controls.
 * Inline GLSL is diagnostic; existing material shaders are not changed. Default
 * output is build/rgi-multisample. Exact readbacks and nonempty edge coverage are
 * checked; this is correctness coverage, not an FPS or full-window acceptance.
 * <pre>{@code
 * // 第一步：用 examples runtimeClasspath 启动离屏验证，不启动 SDK。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIMultisample --verify
 * // 第二步：创建采样数相同的颜色、深度附件和 FrameBuffer。
 * Texture2D color = new Texture2D(32, 32, 4, Image.Format.RGBA8);
 * FrameBuffer ms = new FrameBuffer(32, 32, 4);
 * ms.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(color));
 * // 第三步：在后端所属线程绘制，然后解析到同尺寸、同格式的单采样目标。
 * renderer.setAlphaToCoverage(true); // 默认关闭；需要透明边缘覆盖时开启，绘制后恢复原值。
 * renderer.copyFrameBuffer(ms, resolved, true, false);
 * // 第四步：CPU 读取 resolved；shader 可用 sampler2DMS/texelFetch 读取 ms。
 * // 深度解析需要 KHR_depth_stencil_resolve；不支持的采样数/缩放解析会明确拒绝。
 * // 第五步：GPU 完成后删除 framebuffer、image 和 shader；恢复主目标。
 * }</pre>
 */
public final class TestRGIMultisample extends SimpleApplication {
    private static final int SIZE = 32;

    public static void main(String[] args) {
        TestRGIMultisample app = new TestRGIMultisample();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setResolution(SIZE, SIZE);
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
            Path output = Path.of(System.getProperty("rgi.msaa.output", "build/rgi-multisample"));
            Files.createDirectories(output);
            List<byte[]> reference = verify(renderer, "opengl", output);
            List<byte[]> actual = verify(backend, "vulkan", output);
            if (reference.size() != actual.size()) {
                throw new AssertionError("Multisample output count differs");
            }
            int failed = 0;
            StringBuilder report = new StringBuilder();
            for (int i = 0; i < actual.size(); i++) {
                boolean exact = Arrays.equals(reference.get(i), actual.get(i));
                if (!exact) {
                    failed++;
                }
                report.append("case=").append(i).append(" exact=").append(exact).append('\n');
            }
            Files.writeString(output.resolve("parity.txt"), report.toString());
            if (failed != 0) {
                throw new AssertionError("Multisample outputs differ: " + failed + "/" + actual.size());
            }
            System.out.println("RGI_MULTISAMPLE_OK cases=" + actual.size() + " exact=true");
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
        Mesh triangle = new Mesh();
        triangle.setBuffer(VertexBuffer.Type.Position, 3, new float[]{-.8f, -.8f, 0, .8f, -.8f, 0, -.8f, .8f, 0});
        triangle.updateCounts();
        Mesh quad = new Quad(1, 1);
        Shader writer = shader("in vec3 inPosition; void main(){gl_Position=vec4(inPosition,1);}",
                "out vec4 result; void main(){result=vec4(1,0,0,1);}");
        Shader reader = shader("in vec3 inPosition; void main(){gl_Position=vec4(inPosition.xy*2-1,0,1);}",
                "uniform sampler2DMS m_Color; uniform sampler2DMS m_Depth; uniform int m_Sample; out vec4 result;"
                + "void main(){ivec2 p=ivec2(gl_FragCoord.xy); result=vec4(texelFetch(m_Color,p,m_Sample).r,"
                + "texelFetch(m_Depth,p,m_Sample).r,0,1);}");
        Shader resolvedDepthReader = shader("in vec3 inPosition; void main(){gl_Position=vec4(inPosition.xy*2-1,0,1);}",
                "uniform sampler2D m_Depth; out vec4 result; void main(){result=vec4(0,texelFetch(m_Depth,ivec2(gl_FragCoord.xy),0).r,0,1);}");
        Shader coverageWriter = shader("in vec3 inPosition; void main(){gl_Position=vec4(inPosition.xy*2-1,0,1);}",
                "uniform float m_Alpha; out vec4 result; void main(){result=vec4(1,0,0,m_Alpha);}");
        for (int samples : new int[]{2, 4, 8}) {
            Texture2D color = new Texture2D(SIZE, SIZE, samples, Image.Format.RGBA8);
            Texture2D depth = new Texture2D(SIZE, SIZE, samples, Image.Format.Depth32F);
            FrameBuffer ms = new FrameBuffer(SIZE, SIZE, samples);
            ms.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(color));
            ms.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(depth));
            FrameBuffer copied = new FrameBuffer(SIZE, SIZE, samples);
            copied.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
            copied.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth32F));
            FrameBuffer resolved = new FrameBuffer(SIZE, SIZE, 1);
            resolved.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
            Texture2D resolvedDepth = new Texture2D(SIZE, SIZE, Image.Format.Depth32F);
            resolved.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(resolvedDepth));
            FrameBuffer depthCapture = new FrameBuffer(SIZE, SIZE, 1);
            depthCapture.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
            backend.setFrameBuffer(ms);
            if (backend.getCurrentFrameBufferSamples() != samples) {
                throw new AssertionError("Current framebuffer sample count is incorrect");
            }
            backend.setViewPort(0, 0, SIZE, SIZE);
            backend.clearClipRect();
            backend.setBackgroundColor(ColorRGBA.Black);
            backend.clearBuffers(true, true, false);
            state.setDepthTest(true);
            state.setDepthWrite(true);
            draw(backend, state, writer, triangle);
            backend.copyFrameBuffer(ms, copied, true, true);
            byte[] baseline = null;
            byte[] baselineDepth = null;
            for (int phase = 0; phase < 3; phase++) {
                backend.setFrameBuffer(resolved);
                backend.clearBuffers(true, true, false);
                if (phase == 2) {
                    backend.setClipRect(0, 0, SIZE / 2, SIZE);
                }
                backend.copyFrameBuffer(phase == 1 ? copied : ms, resolved, true, true);
                backend.clearClipRect();
                byte[] pixels = capture(backend, resolved, output, name + "-" + samples + "-resolve-" + phase);
                if (phase == 0) {
                    baseline = pixels;
                    int partial = 0;
                    for (int i = 0; i < pixels.length; i += 4) {
                        if ((pixels[i] & 255) > 0 && (pixels[i] & 255) < 255) {
                            partial++;
                        }
                    }
                    if (partial == 0 || (pixels[(5 * SIZE + 5) * 4] & 255) != 255 || pixels[(28 * SIZE + 28) * 4] != 0) {
                        throw new AssertionError("Missing MSAA edge/interior/background coverage: " + name + "/" + samples);
                    }
                } else {
                    byte[] expected = baseline.clone();
                    if (phase == 2) {
                        for (int y = 0; y < SIZE; y++) {
                            for (int x = SIZE / 2; x < SIZE; x++) {
                                expected[(y * SIZE + x) * 4] = 0;
                            }
                        }
                    }
                    if (!Arrays.equals(expected, pixels)) {
                        throw new AssertionError("MSAA copy/scissor changed resolved coverage");
                    }
                }
                results.add(pixels);
                backend.setFrameBuffer(depthCapture);
                backend.setTexture(0, resolvedDepth);
                resolvedDepthReader.getUniform("m_Depth").setValue(VarType.Int, 0);
                state.setDepthTest(false);
                state.setDepthWrite(false);
                draw(backend, state, resolvedDepthReader, quad);
                byte[] depthPixels = capture(backend, depthCapture, output, name + "-" + samples + "-depth-" + phase);
                if (phase == 0) {
                    baselineDepth = depthPixels;
                } else {
                    byte[] expected = baselineDepth.clone();
                    if (phase == 2) {
                        for (int y = 0; y < SIZE; y++) {
                            for (int x = SIZE / 2; x < SIZE; x++) {
                                expected[(y * SIZE + x) * 4 + 1] = (byte) 255;
                            }
                        }
                    }
                    if (!Arrays.equals(expected, depthPixels)) {
                        throw new AssertionError("Depth resolve/copy/scissor changed coverage");
                    }
                }
                results.add(depthPixels);
            }
            backend.setFrameBuffer(resolved);
            backend.setTexture(0, color);
            backend.setTexture(1, depth);
            reader.getUniform("m_Color").setValue(VarType.Int, 0);
            reader.getUniform("m_Depth").setValue(VarType.Int, 1);
            state.setDepthTest(false);
            state.setDepthWrite(false);
            for (int sample = 0; sample < samples; sample++) {
                reader.getUniform("m_Sample").setValue(VarType.Int, sample);
                draw(backend, state, reader, quad);
                byte[] samplePixels = capture(backend, resolved, output, name + "-" + samples + "-sample-" + sample);
                results.add(samplePixels);
            }
            for (boolean coverage : new boolean[]{true, false}) {
                backend.setAlphaToCoverage(coverage);
                if (backend.getAlphaToCoverage() != coverage) {
                    throw new AssertionError("Alpha-to-coverage state was not retained");
                }
                for (float alpha : new float[]{0, .25f, .5f, 1}) {
                    backend.setFrameBuffer(ms);
                    backend.clearBuffers(true, true, false);
                    coverageWriter.getUniform("m_Alpha").setValue(VarType.Float, alpha);
                    draw(backend, state, coverageWriter, quad);
                    backend.copyFrameBuffer(ms, resolved, true, false);
                    byte[] pixels = capture(backend, resolved, output, name + "-" + samples + "-coverage-" + coverage + "-" + alpha);
                    if (!coverage || alpha == 0 || alpha == 1) {
                        int expectedRed = coverage && alpha == 0 ? 0 : 255;
                        for (int i = 0; i < pixels.length; i += 4) {
                            if ((pixels[i] & 255) != expectedRed) {
                                throw new AssertionError("Alpha-to-coverage endpoint failed");
                            }
                        }
                    }
                    results.add(pixels);
                }
            }
            backend.setFrameBuffer(null);
            backend.deleteFrameBuffer(ms);
            backend.deleteFrameBuffer(copied);
            backend.deleteFrameBuffer(resolved);
            backend.deleteFrameBuffer(depthCapture);
            backend.deleteImage(color.getImage());
            backend.deleteImage(depth.getImage());
            backend.deleteImage(resolvedDepth.getImage());
            backend.postFrame();
        }
        backend.deleteShader(writer);
        backend.deleteShader(reader);
        backend.deleteShader(resolvedDepthReader);
        backend.deleteShader(coverageWriter);
        backend.postFrame();
        return results;
    }

    private static byte[] capture(Renderer backend, FrameBuffer target, Path output, String name) throws Exception {
        ByteBuffer bytes = BufferUtils.createByteBuffer(SIZE * SIZE * 4);
        backend.readFrameBuffer(target, bytes);
        byte[] pixels = new byte[bytes.remaining()];
        bytes.get(pixels);
        Files.write(output.resolve(name + ".rgba"), pixels);
        return pixels;
    }

    private static Shader shader(String vertex, String fragment) {
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "MSAA.vert", vertex, "", "GLSL150");
        shader.addSource(Shader.ShaderType.Fragment, "MSAA.frag", fragment, "", "GLSL150");
        return shader;
    }

    private static void draw(Renderer backend, RenderState state, Shader shader, Mesh mesh) {
        // Exercise the older public entry points as well as the new prepared path.
        backend.applyRenderState(state);
        backend.setShader(shader);
        backend.renderMesh(mesh, 0, 1, null);
    }
}
