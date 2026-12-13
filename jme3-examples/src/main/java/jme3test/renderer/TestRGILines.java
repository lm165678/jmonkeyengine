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
import com.jme3.shader.Shader;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Exact native OpenGL/Vulkan line, wireframe and point comparison; no controls.
 * Requires OpenGL4.3 and Vulkan non-solid fill. Compared widths are limited to
 * both backends' reported range; the core OpenGL renderer clamps to1.
 * Wider Vulkan lines additionally have a horizontal coverage CPU oracle.
 * Uses both indexed and nonindexed ordinary Renderer submissions, material
 * and mesh width overrides, scissor and return to solid fill. Point coverage
 * exercises integer/fractional programmable sizes and point-coordinate direction.
 * Vulkan selects EXT_line_rasterization Bresenham when available, otherwise
 * native default lines; absence of the extension is not a parity guarantee.
 * Inline GLSL is a low-level diagnostic, not application material guidance.
 * <pre>{@code
 * // 第一步：用 examples runtimeClasspath 启动离屏验证，不启动 SDK。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGILines --verify
 * // 第二步：设置线段拓扑；材质 RenderState 默认线宽为1。
 * mesh.setMode(Mesh.Mode.LineStrip);
 * material.getAdditionalRenderState().setLineWidth(3);
 * // 第三步：三角形线框模式保持原有拓扑，绘制后恢复填充状态。
 * material.getAdditionalRenderState().setWireframe(true);
 * material.getAdditionalRenderState().setWireframe(false);
 * // 第四步：检查 build/rgi-lines/parity.txt 和两个后端的原始 RGBA。
 * }</pre>
 * All backend calls and cleanup run on the owning thread. Width is clamped
 * to the device limit; unsupported non-solid fill fails explicitly. Output
 * can be changed with rgi.lines.output. This is not a scene/FPS acceptance.
 */
public final class TestRGILines extends SimpleApplication {
    private static final int SIZE = 64;

    public static void main(String[] args) {
        TestRGILines app = new TestRGILines();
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
        try {
            RGIInterface device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
            try {
                Renderer imported = (Renderer) device.getClass().getMethod("RGICreateRenderer").invoke(device);
                Path root = Path.of(System.getProperty("rgi.lines.output", "build/rgi-lines"));
                Files.createDirectories(root);
                float commonWidth = Math.min(renderer.getMaxLineWidth(), imported.getMaxLineWidth());
                System.out.println("RGI_LINES_LIMIT commonWidth=" + commonWidth);
                List<byte[]> expected = verify(renderer, root, "opengl", commonWidth);
                List<byte[]> actual = verify(imported, root, "vulkan", commonWidth);
                verifyWideLines(imported, root);
                List<String> report = new ArrayList<>();
                int failures = 0;
                for (int i = 0; i < expected.size(); i++) {
                    boolean exact = Arrays.equals(expected.get(i), actual.get(i));
                    report.add(i + " exact=" + exact);
                    if (!exact) {
                        failures++;
                    }
                }
                Files.write(root.resolve("parity.txt"), report);
                if (failures != 0) {
                    throw new AssertionError("Line differences " + failures + "/" + expected.size());
                }
                System.out.println("RGI_LINES_OK cases=" + expected.size());
            } finally {
                device.RGICloseResourceCommands();
            }
            stop();
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        }
    }

    private static List<byte[]> verify(Renderer backend, Path root, String name, float commonWidth) throws Exception {
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "Lines.vert",
                "in vec3 inPosition; void main() { gl_Position=vec4(inPosition,1); }", "", "GLSL430");
        shader.addSource(Shader.ShaderType.Fragment, "Lines.frag",
                "out vec4 result; void main() { result=vec4(0,1,0,1); }", "", "GLSL430");
        FrameBuffer target = new FrameBuffer(SIZE, SIZE, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        RenderState state = new RenderState();
        state.setDepthTest(false);
        state.setDepthWrite(false);
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        List<byte[]> results = new ArrayList<>();
        float[] vertices = {-.81f, -.61f, 0, .74f, -.38f, 0, .56f, .73f, 0, -.67f, .29f, 0};
        Mesh.Mode[] modes = {Mesh.Mode.Lines, Mesh.Mode.LineStrip, Mesh.Mode.Triangles,
            Mesh.Mode.TriangleStrip, Mesh.Mode.TriangleFan};
        for (Mesh.Mode mode : modes) {
            int[] order = mode == Mesh.Mode.Triangles ? new int[]{0, 1, 2, 0, 2, 3}
                    : mode == Mesh.Mode.TriangleStrip ? new int[]{0, 1, 3, 2} : new int[]{0, 1, 2, 3};
            state.setWireframe(mode != Mesh.Mode.Lines && mode != Mesh.Mode.LineStrip);
            for (boolean indexed : new boolean[]{false, true}) {
                Mesh mesh = new Mesh();
                mesh.setMode(mode);
                if (indexed) {
                    mesh.setBuffer(VertexBuffer.Type.Position, 3, vertices);
                    mesh.setBuffer(VertexBuffer.Type.Index, 1, order);
                } else {
                    float[] expanded = new float[order.length * 3];
                    for (int i = 0; i < order.length; i++) {
                        System.arraycopy(vertices, order[i] * 3, expanded, i * 3, 3);
                    }
                    mesh.setBuffer(VertexBuffer.Type.Position, 3, expanded);
                }
                for (int width = 1; width <= 3; width++) {
                    state.setLineWidth(Math.min(width, commonWidth));
                    for (boolean clipped : new boolean[]{false, true}) {
                        save(backend, target, shader, mesh, state, clipped, root, name, results);
                    }
                }
                mesh.setLineWidth(Math.min(2, commonWidth));
                state.setLineWidth(Math.min(3, commonWidth));
                save(backend, target, shader, mesh, state, false, root, name, results);
                mesh.setLineWidth(1);
                state.setLineWidth(1);
                save(backend, target, shader, mesh, state, false, root, name, results);
                backend.deleteBuffer(mesh.getBuffer(VertexBuffer.Type.Position));
                if (indexed) {
                    backend.deleteBuffer(mesh.getBuffer(VertexBuffer.Type.Index));
                }
            }
        }
        Mesh triangle = new Mesh();
        triangle.setBuffer(VertexBuffer.Type.Position, 3, new float[]{-.8f, -.8f, 0, .8f, -.8f, 0, 0, .8f, 0});
        state.setWireframe(false);
        save(backend, target, shader, triangle, state, false, root, name, results);
        byte[] filled = results.get(results.size() - 1);
        if (Byte.toUnsignedInt(filled[(SIZE / 2 * SIZE + SIZE / 2) * 4 + 1]) != 255) {
            throw new AssertionError("Wireframe-to-fill restoration failed");
        }
        backend.setFrameBuffer(null);
        backend.deleteFrameBuffer(target);
        backend.deleteBuffer(triangle.getBuffer(VertexBuffer.Type.Position));
        backend.deleteShader(shader);
        verifyPoints(backend, root, name, results);
        backend.postFrame();
        return results;
    }

    private static void verifyPoints(Renderer backend, Path root, String name, List<byte[]> results) throws Exception {
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "Points.vert",
                "in vec3 inPosition; uniform float m_Size; void main() { gl_Position=vec4(inPosition,1); gl_PointSize=m_Size; }", "", "GLSL430");
        shader.addSource(Shader.ShaderType.Fragment, "Points.frag",
                "out vec4 result; void main() { result=vec4(gl_PointCoord.x,1,gl_PointCoord.y,1); }", "", "GLSL430");
        FrameBuffer target = new FrameBuffer(SIZE, SIZE, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        RenderState state = new RenderState();
        state.setDepthTest(false);
        state.setDepthWrite(false);
        for (boolean indexed : new boolean[]{false, true}) {
            Mesh mesh = new Mesh();
            mesh.setMode(Mesh.Mode.Points);
            mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{-.6f, -.3f, 0, .04f, .01f, 0, .92f, .97f, 0});
            if (indexed) {
                mesh.setBuffer(VertexBuffer.Type.Index, 1, new int[]{2, 0, 1});
            }
            for (float size : new float[]{1, 3, 7, 12, 12.5f, 31}) {
                shader.getUniform("m_Size").setValue(com.jme3.shader.VarType.Float, size);
                for (boolean clipped : new boolean[]{false, true}) {
                    save(backend, target, shader, mesh, state, clipped, root, name, results);
                }
            }
            backend.deleteBuffer(mesh.getBuffer(VertexBuffer.Type.Position));
            if (indexed) {
                backend.deleteBuffer(mesh.getBuffer(VertexBuffer.Type.Index));
            }
        }
        backend.setFrameBuffer(null);
        backend.deleteFrameBuffer(target);
        backend.deleteShader(shader);
    }

    private static void save(Renderer backend, FrameBuffer target, Shader shader, Mesh mesh,
            RenderState state, boolean clipped, Path root, String name, List<byte[]> results) throws Exception {
        backend.setFrameBuffer(target);
        backend.setViewPort(0, 0, SIZE, SIZE);
        backend.clearClipRect();
        backend.setBackgroundColor(ColorRGBA.Black);
        backend.clearBuffers(true, false, false);
        if (clipped) {
            backend.setClipRect(SIZE / 2, 0, SIZE / 2, SIZE);
        }
        backend.prepareRenderState(state);
        backend.prepareShader(shader);
        backend.renderMesh(mesh, 0, 1, null);
        ByteBuffer data = BufferUtils.createByteBuffer(SIZE * SIZE * 4);
        backend.readFrameBufferWithFormat(target, data, Image.Format.RGBA8);
        byte[] pixels = new byte[data.remaining()];
        data.get(pixels);
        int green = 0;
        for (int i = 1; i < pixels.length; i += 4) {
            if (Byte.toUnsignedInt(pixels[i]) == 255) {
                green++;
            }
        }
        if (green == 0 || green == SIZE * SIZE) {
            throw new AssertionError("Empty or unbounded line coverage");
        }
        Files.write(root.resolve(name + "-" + results.size() + ".rgba"), pixels);
        results.add(pixels);
    }

    private static void verifyWideLines(Renderer backend, Path root) throws Exception {
        if (backend.getMaxLineWidth() < 3) {
            System.out.println("RGI_WIDE_LINES_SKIPPED device limit below3");
            return;
        }
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "WideLines.vert",
                "in vec3 inPosition; void main() { gl_Position=vec4(inPosition,1); }", "", "GLSL430");
        shader.addSource(Shader.ShaderType.Fragment, "WideLines.frag",
                "out vec4 result; void main() { result=vec4(0,1,0,1); }", "", "GLSL430");
        FrameBuffer target = new FrameBuffer(SIZE, SIZE, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        Mesh mesh = new Mesh();
        mesh.setMode(Mesh.Mode.Lines);
        mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{-.75f, 0, 0, .75f, 0, 0});
        RenderState state = new RenderState();
        state.setDepthTest(false);
        state.setDepthWrite(false);
        List<byte[]> results = new ArrayList<>();
        for (int width = 1; width <= 3; width++) {
            state.setLineWidth(width);
            save(backend, target, shader, mesh, state, false, root, "vulkan-wide", results);
            int green = 0;
            for (int i = 1; i < results.get(width - 1).length; i += 4) {
                if (Byte.toUnsignedInt(results.get(width - 1)[i]) == 255) {
                    green++;
                }
            }
            if (green != 48 * width) {
                throw new AssertionError("Wide line coverage " + green + " expected " + 48 * width);
            }
        }
        backend.setFrameBuffer(null);
        backend.deleteFrameBuffer(target);
        backend.deleteBuffer(mesh.getBuffer(VertexBuffer.Type.Position));
        backend.deleteShader(shader);
        backend.postFrame();
        System.out.println("RGI_WIDE_LINES_OK widths=1,2,3 oracle=horizontalCoverage");
    }
}
