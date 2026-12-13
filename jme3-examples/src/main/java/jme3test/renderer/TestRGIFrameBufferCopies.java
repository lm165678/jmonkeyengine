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
import java.util.Arrays;

/**
 * Offscreen color/depth copy parity, including scaling, float conversion,
 * same-size scissors, preserved binding and an independent CPU pixel oracle.
 * Clear-only frames also verify captured colors, partial scissors, restoration
 * and ordering across unrelated buffer allocation and updates.
 * Requires OpenGL4.3 and the optional Vulkan module. No controls or FPS claims.
 * Inline shaders are low-level diagnostics, not the application material API.
 * <pre>{@code
 * // 第一步：用引擎 examples runtimeClasspath 启动独立验证，不启动 SDK。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIFrameBufferCopies --verify
 * // 第二步：在渲染线程建立单采样离屏 source/destination，并完成源内容绘制。
 * renderer.copyFrameBuffer(source, destination, true, true);
 * // 第三步：原目标绑定不变；切换到 destination 后正常绘制或读回。
 * // 多附件默认只写第0项；setTargetIndex 选择单项，setMultiTarget(true) 同时写多项。
 * destination.setTargetIndex(0);
 * renderer.setFrameBuffer(destination);
 * renderer.readFrameBuffer(destination, pixels);
 * // 第四步：主视口重定向，null 指向 override；恢复前先取消 override，再绑定 null。
 * renderer.setMainFrameBufferOverride(destination);
 * renderer.setFrameBuffer(null);
 * renderer.setMainFrameBufferOverride(null);
 * renderer.setFrameBuffer(null);
 * // 第五步：释放 framebuffer；postFrame 完成已提交工作的资源回收。
 * renderer.deleteFrameBuffer(source);
 * renderer.deleteFrameBuffer(destination);
 * renderer.postFrame();
 * }</pre>
 * Output: rgi.copy.output (default build/rgi-framebuffer-copies). Vulkan currently
 * rejects implicit window endpoints, overlapping images and scaled partial
 * scissors rather than approximating their semantics. MSAA remains separate work.
 */
public final class TestRGIFrameBufferCopies extends SimpleApplication {
    private static final int WIDTH = 80;
    private static final int HEIGHT = 64;

    public static void main(String[] args) {
        TestRGIFrameBufferCopies app = new TestRGIFrameBufferCopies();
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
        RGIInterface device = null;
        try {
            getSceneServices().setEnabled(false);
            device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
            Renderer backend = (Renderer) device.getClass().getMethod("RGICreateRenderer").invoke(device);
            Path output = Path.of(System.getProperty("rgi.copy.output", "build/rgi-framebuffer-copies"));
            Files.createDirectories(output);
            byte[][] reference = verify(renderer, "opengl", output);
            byte[][] actual = verify(backend, "vulkan", output);
            for (int i = 0; i < actual.length; i++) {
                if (!Arrays.equals(reference[i], actual[i])) {
                    throw new AssertionError("Framebuffer copy differs at case " + i);
                }
            }
            byte[][] selectedReference = verifySelectedTargets(renderer, "opengl", output);
            byte[][] selectedActual = verifySelectedTargets(backend, "vulkan", output);
            for (int i = 0; i < selectedActual.length; i++) {
                if (!Arrays.equals(selectedReference[i], selectedActual[i])) {
                    throw new AssertionError("Selected framebuffer target differs at case " + i);
                }
            }
            byte[][] overrideReference = verifyMainOverride(renderer, "opengl", output);
            byte[][] overrideActual = verifyMainOverride(backend, "vulkan", output);
            for (int i = 0; i < overrideActual.length; i++) {
                if (!Arrays.equals(overrideReference[i], overrideActual[i])) {
                    throw new AssertionError("Main framebuffer override differs at case " + i);
                }
            }
            byte[][] clearReference = verifyClearOrdering(renderer, "opengl", output);
            byte[][] clearActual = verifyClearOrdering(backend, "vulkan", output);
            for (int i = 0; i < clearActual.length; i++) {
                if (!Arrays.equals(clearReference[i], clearActual[i])) {
                    throw new AssertionError("Clear ordering differs at case " + i);
                }
            }
            System.out.println("RGI_FRAMEBUFFER_COPIES_OK cases=5 selectedTargets=9 mainOverride=3 clearOrdering="
                    + clearActual.length + " exact=true cpuOracle=true");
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

    private byte[][] verify(Renderer backend, String name, Path output) throws Exception {
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "CopyPattern.vert",
                "in vec3 inPosition; uniform float m_Depth; void main() { gl_Position=vec4(inPosition.xy*2-1,m_Depth,1); }", "", "GLSL430");
        shader.addSource(Shader.ShaderType.Fragment, "CopyPattern.frag",
                "uniform int m_Mode; out vec4 result; void main() { ivec2 cell=ivec2(gl_FragCoord.xy)/8;\n"
                + "result=m_Mode==0 ? vec4((cell.x&1)==0?0.2:0.8,(cell.y&1)==0?0.2:0.6,0.4,1) : vec4(1,1,0,1); }", "", "GLSL430");
        Mesh quad = new Quad(1, 1);
        RenderState state = new RenderState();
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        byte[][] results = new byte[5][];
        for (int test = 0; test < results.length; test++) {
            boolean scaled = test == 1;
            boolean clipped = test == 2;
            boolean depthOnly = test == 3;
            int width = scaled ? WIDTH / 2 : WIDTH;
            int height = scaled ? HEIGHT / 2 : HEIGHT;
            FrameBuffer source = target(WIDTH, HEIGHT, test == 4 ? Image.Format.RGBA16F : Image.Format.RGBA8);
            FrameBuffer destination = target(width, height, Image.Format.RGBA8);
            FrameBuffer guard = target(16, 16, Image.Format.RGBA8);
            clear(backend, source, ColorRGBA.Black);
            shader.getUniform("m_Depth").setValue(VarType.Float, 0f);
            shader.getUniform("m_Mode").setValue(VarType.Int, 0);
            backend.prepareRenderState(state);
            backend.prepareShader(shader);
            backend.renderMesh(quad, 0, 1, null);
            clear(backend, destination, ColorRGBA.Blue);
            clear(backend, guard, ColorRGBA.Red);
            if (clipped) {
                backend.setClipRect(20, 16, 40, 32);
            }
            backend.copyFrameBuffer(source, destination, !depthOnly, !scaled && test != 4);
            backend.clearClipRect();
            if (backend.getCurrentFrameBuffer() != guard) {
                throw new AssertionError("Copy changed the current target");
            }
            byte[] guardPixels = read(backend, guard);
            for (int i = 0; i < guardPixels.length; i += 4) {
                if ((guardPixels[i] & 255) != 255 || guardPixels[i + 1] != 0 || guardPixels[i + 2] != 0) {
                    throw new AssertionError("Copy modified unrelated target");
                }
            }
            backend.setFrameBuffer(destination);
            backend.setViewPort(0, 0, width, height);
            if (!scaled && test != 4) {
                shader.getUniform("m_Depth").setValue(VarType.Float, .5f);
                shader.getUniform("m_Mode").setValue(VarType.Int, 1);
                backend.prepareRenderState(state);
                backend.prepareShader(shader);
                backend.renderMesh(quad, 0, 1, null);
            }
            byte[] pixels = read(backend, destination);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int sourceX = scaled ? x * 2 + 1 : x;
                    int sourceY = scaled ? y * 2 + 1 : y;
                    int red = (sourceX / 8 & 1) == 0 ? 51 : 204;
                    int green = (sourceY / 8 & 1) == 0 ? 51 : 153;
                    int blue = 102;
                    if (depthOnly) {
                        red = 0;
                        green = 0;
                        blue = 255;
                    } else if (clipped && (x < 20 || x >= 60 || y < 16 || y >= 48)) {
                        red = 255;
                        green = 255;
                        blue = 0;
                    }
                    int index = (y * width + x) * 4;
                    if ((pixels[index] & 255) != red || (pixels[index + 1] & 255) != green
                            || (pixels[index + 2] & 255) != blue || (pixels[index + 3] & 255) != 255) {
                        throw new AssertionError("Copy CPU oracle mismatch: " + name + " case=" + test + " pixel=" + x + "," + y);
                    }
                }
            }
            Files.write(output.resolve(name + "-" + test + ".rgba"), pixels);
            results[test] = pixels;
            backend.setFrameBuffer(null);
            backend.deleteFrameBuffer(source);
            backend.deleteFrameBuffer(destination);
            backend.deleteFrameBuffer(guard);
            backend.postFrame();
        }
        backend.deleteShader(shader);
        backend.postFrame();
        return results;
    }

    private static FrameBuffer target(int width, int height, Image.Format format) {
        FrameBuffer target = new FrameBuffer(width, height, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(format));
        target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth32F));
        return target;
    }

    private static byte[][] verifySelectedTargets(Renderer backend, String name, Path output) throws Exception {
        FrameBuffer target = new FrameBuffer(16, 16, 1);
        Texture2D first = new Texture2D(16, 16, Image.Format.RGBA8);
        Texture2D last = new Texture2D(16, 16, Image.Format.RGBA8);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(first));
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(last));
        ColorRGBA[] initial = {ColorRGBA.Red, ColorRGBA.Green, ColorRGBA.Blue};
        for (int i = 0; i < initial.length; i++) {
            target.setTargetIndex(i);
            clear(backend, target, initial[i]);
        }
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "SelectedTarget.vert",
                "in vec3 inPosition; void main() { gl_Position=vec4(inPosition.xy*2-1,0,1); }", "", "GLSL430");
        shader.addSource(Shader.ShaderType.Fragment, "SelectedTarget.frag",
                "layout(location=0) out vec4 first; layout(location=1) out vec4 second; layout(location=2) out vec4 third;"
                + "void main() { first=vec4(1,1,0,1); second=vec4(0,1,1,1); third=vec4(1,0,1,1); }", "", "GLSL430");
        RenderState state = new RenderState();
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        state.setDepthTest(false);
        state.setDepthWrite(false);
        Mesh quad = new Quad(1, 1);
        int[][] expected = {{0xff0000, 0x00ff00, 0x0000ff}, {0xff0000, 0xffff00, 0x0000ff},
            {0xffff00, 0x00ffff, 0xff00ff}};
        byte[][] results = new byte[9][];
        for (int phase = 0; phase < 3; phase++) {
            if (phase > 0) {
                if (phase == 1) {
                    target.setTargetIndex(1);
                } else {
                    target.setMultiTarget(true);
                }
                backend.setFrameBuffer(target);
                backend.prepareRenderState(state);
                backend.prepareShader(shader);
                backend.renderMesh(quad, 0, 1, null);
            }
            for (int i = 0; i < 3; i++) {
                // Readback must honor a changed selection even without a separate bind.
                target.setTargetIndex(i);
                byte[] pixels = read(backend, target);
                int rgb = expected[phase][i];
                for (int offset = 0; offset < pixels.length; offset += 4) {
                    int actual = (pixels[offset] & 255) << 16 | (pixels[offset + 1] & 255) << 8 | pixels[offset + 2] & 255;
                    if (actual != rgb || (pixels[offset + 3] & 255) != 255) {
                        throw new AssertionError("Selected target CPU mismatch: " + name + " phase=" + phase + " target=" + i);
                    }
                }
                results[phase * 3 + i] = pixels;
                Files.write(output.resolve(name + "-selected-" + phase + "-" + i + ".rgba"), pixels);
            }
            backend.postFrame();
        }
        backend.setFrameBuffer(null);
        backend.deleteFrameBuffer(target);
        backend.deleteImage(first.getImage());
        backend.deleteImage(last.getImage());
        backend.deleteShader(shader);
        for (com.jme3.scene.VertexBuffer buffer : quad.getBufferList()) {
            backend.deleteBuffer(buffer);
        }
        backend.postFrame();
        return results;
    }

    private static byte[][] verifyMainOverride(Renderer backend, String name, Path output) throws Exception {
        FrameBuffer first = target(16, 16, Image.Format.RGBA8);
        FrameBuffer second = target(16, 16, Image.Format.RGBA8);
        FrameBuffer guard = target(16, 16, Image.Format.RGBA8);
        backend.setFrameBuffer(null);
        backend.setMainFrameBufferOverride(first);
        if (backend.getCurrentFrameBuffer() != first) {
            throw new AssertionError("Override did not replace the default target");
        }
        clear(backend, first, ColorRGBA.Blue);
        byte[][] results = new byte[3][];
        results[0] = read(backend, null);
        clear(backend, guard, ColorRGBA.Red);
        backend.setMainFrameBufferOverride(second);
        if (backend.getCurrentFrameBuffer() != guard) {
            throw new AssertionError("Override replaced an explicitly bound target");
        }
        backend.copyFrameBuffer(first, null, true, false);
        if (backend.getCurrentFrameBuffer() != guard) {
            throw new AssertionError("Copy to override changed explicit binding");
        }
        backend.setFrameBuffer(null);
        if (backend.getCurrentFrameBuffer() != second) {
            throw new AssertionError("Null binding did not select the new override");
        }
        results[1] = read(backend, null);
        clear(backend, first, ColorRGBA.White);
        backend.copyFrameBuffer(null, first, true, false);
        results[2] = read(backend, first);
        for (int test = 0; test < results.length; test++) {
            byte[] pixels = results[test];
            for (int i = 0; i < pixels.length; i += 4) {
                if (pixels[i] != 0 || pixels[i + 1] != 0 || (pixels[i + 2] & 255) != 255 || (pixels[i + 3] & 255) != 255) {
                    throw new AssertionError("Main override CPU oracle mismatch: " + name + " case=" + test);
                }
            }
            Files.write(output.resolve(name + "-override-" + test + ".rgba"), pixels);
        }
        backend.setMainFrameBufferOverride(null);
        if (backend.getCurrentFrameBuffer() != first) {
            throw new AssertionError("Removing override changed explicit binding");
        }
        backend.setFrameBuffer(null);
        backend.deleteFrameBuffer(first);
        backend.deleteFrameBuffer(second);
        backend.deleteFrameBuffer(guard);
        backend.postFrame();
        return results;
    }

    private static byte[][] verifyClearOrdering(Renderer backend, String name, Path output) throws Exception {
        FrameBuffer target = target(16, 16, Image.Format.RGBA8);
        com.jme3.shader.bufferobject.BufferObject buffer = new com.jme3.shader.bufferobject.BufferObject();
        buffer.setData(BufferUtils.createByteBuffer(16));
        byte[][] results = new byte[5][];
        for (int test = 0; test < results.length; test++) {
            clear(backend, target, ColorRGBA.Blue);
            backend.setBackgroundColor(ColorRGBA.Red);
            backend.setClipRect(0, 0, 16, 16);
            if (test == 0) {
                // Changing the current color must not change the already requested clear.
                backend.clearBuffers(false, true, false);
            } else if (test == 1) {
                backend.clearBuffers(true, false, false);
                backend.setBackgroundColor(ColorRGBA.Green);
            } else if (test == 2) {
                backend.setClipRect(0, 0, 8, 16);
                backend.clearBuffers(true, false, false);
            } else {
                backend.clearBuffers(true, false, false);
                buffer.getData().putInt(0, test);
                buffer.setUpdateNeeded();
                backend.updateShaderStorageBufferObjectData(buffer);
                ByteBuffer value = BufferUtils.createByteBuffer(4);
                backend.readBufferData(buffer, 0, value);
                if (value.getInt(0) != test) {
                    throw new AssertionError("Buffer update failed while clear was pending");
                }
            }
            backend.postFrame();
            backend.clearClipRect();
            results[test] = read(backend, target);
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    int offset = (y * 16 + x) * 4;
                    boolean red = test == 1 || test >= 3 || test == 2 && x < 8;
                    if ((results[test][offset] & 255) != (red ? 255 : 0)
                            || results[test][offset + 1] != 0
                            || (results[test][offset + 2] & 255) != (red ? 0 : 255)
                            || (results[test][offset + 3] & 255) != 255) {
                        throw new AssertionError("Clear CPU oracle mismatch: " + name + " case=" + test);
                    }
                }
            }
            Files.write(output.resolve(name + "-clear-order-" + test + ".rgba"), results[test]);
        }
        backend.setFrameBuffer(null);
        backend.deleteBuffer(buffer);
        backend.deleteFrameBuffer(target);
        backend.postFrame();
        return results;
    }

    private static void clear(Renderer backend, FrameBuffer target, ColorRGBA color) {
        backend.setFrameBuffer(target);
        backend.setViewPort(0, 0, target.getWidth(), target.getHeight());
        backend.clearClipRect();
        backend.setBackgroundColor(color);
        backend.clearBuffers(true, true, false);
    }

    private static byte[] read(Renderer backend, FrameBuffer target) {
        FrameBuffer size = target == null ? backend.getCurrentFrameBuffer() : target;
        ByteBuffer bytes = BufferUtils.createByteBuffer(size.getWidth() * size.getHeight() * 4);
        backend.readFrameBuffer(target, bytes);
        byte[] result = new byte[bytes.remaining()];
        bytes.get(result);
        return result;
    }
}
