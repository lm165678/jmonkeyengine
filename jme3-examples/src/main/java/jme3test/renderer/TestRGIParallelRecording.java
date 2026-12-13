/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.scene.Mesh;
import com.jme3.scene.Geometry;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Ordered secondary-command recording diagnostic. Main has no controls. Requires
 * OpenGL4.3 or Vulkan1.0; the latter needs jme3-vulkan on the runtime classpath.
 * Queues320 changing transparent draws per frame, alternating vertex/index data,
 * viewport/scissor state and partial clears across12 frames/three submission slots.
 * Readback occurs only after the final frame. Original resources are deleted
 * before readback; native storage must remain alive through recorded execution.
 * Inline GLSL is a backend fixture, not the application material authoring API.
 * Add {@code -Drgi.parallel.mutateStreams=true} on all compared runs to also
 * exercise offset-only layout changes, CPU vertex updates and buffer deletion
 * followed by reimport during a frame. Use a separate output directory for this
 * variant; it intentionally renders different geometry from the default case.
 * Add {@code -Drgi.parallel.splitPasses=true} to insert draws to a smaller scratch
 * target and return to the original target with unchanged geometry/material.
 * The final pixels must also match the unsplit variant. This checks native state
 * reuse across passes, viewport restoration and command-buffer slot resets.
 * Use recordingBatchDraws=8 in that worker test; each split pass has fewer than
 * 32 draws and would otherwise exercise only the local short-tail fallback.
 *
 * <pre>{@code
 * // 第一步：生成普通 OpenGL 对照，不启动 SDK。
 * java -cp <examples-runtime-classpath> jme3test.renderer.TestRGIParallelRecording --opengl
 * // 第二步：运行串行 Vulkan，保存独立结果。
 * java -Djme.vulkan.recordingThreads=0 -Drgi.parallel.label=vulkan-direct -cp <examples-runtime-classpath> jme3test.renderer.TestRGIParallelRecording --vulkan
 * // 第三步：启用两个原生工作线程，每32次 Draw 分为一个批次；RGIThread 不参与。
 * java -Djme.vulkan.recordingThreads=2 -Djme.vulkan.recordingBatchDraws=32 -Drgi.parallel.label=vulkan-parallel -cp <examples-runtime-classpath> jme3test.renderer.TestRGIParallelRecording --vulkan
 * // 第四步：逐字节比较 build/rgi-parallel-recording/*.rgba；线程计数必须大于零。
 * // 第五步：退出会排空命令并释放资源；线程数设0恢复串行，删除属性恢复默认2线程。
 * // 第六步：三个后端均加 -Drgi.parallel.mutateStreams=true，验证动态布局和删除重建。
 * // 第七步：改用 -Drgi.parallel.splitPasses=true；与未拆分版本逐字节比较。
 * // 第八步：加 -Drgi.parallel.preparedSources=true -Djme.vulkan.preparedDraws=true，
 * // 验证物体缓存命中后修改/删除顶点缓冲和切换渲染目标，输出须与普通路径一致。
 * // 第九步：加 -Drgi.parallel.frames=64 -Drgi.parallel.animateParameters=true，
 * // 先持续修改再固定参数；比较阶段读回，验证共享暂存与恢复稳定缓存期间的画面。
 * // 第十步：加 -Drgi.parallel.alternateStates=true，验证共享 shader 的不同混合状态，
 * // 并在第16、32、48帧改变状态，检查已有绘制缓存能及时失效。
 * // 第十一步：加 -Drgi.parallel.repeatSources=true，同一物体一帧绘制十次且参数不同，
 * // 验证在途参数版本不足时不会覆盖先前命令需要的数据。
 * // 第十二步：加 -Drgi.parallel.growingPasses=true -Djme.vulkan.parallelPasses=true，
 * // 第一帧只画16次，后续增长到320次，验证 LOAD 续录和透明绘制顺序。
 * // 再加 -Drgi.parallel.depth=true，验证续录保留先前绘制写入的深度。
 * }</pre>
 *
 * <p>Output root: rgi.parallel.output (default build/rgi-parallel-recording).
 * Workers never access this example's mutable Shader or Mesh. The device thread
 * resolves their current contents and lifetimes before publishing command data.
 * With the default batch size512, this small fixture exercises the local tail.
 * Use batch size32 as above to require worker execution. This is a correctness/
 * stress fixture, not performance or whole-backend acceptance.</p>
 */
public final class TestRGIParallelRecording extends SimpleApplication {
    private static final int WIDTH = 160;
    private static final int HEIGHT = 112;

    public static void main(String[] args) throws Exception {
        System.setProperty("jme.vulkan.preparedDrawDiagnostics", "true");
        if (Arrays.asList(args).contains("--vulkan")) {
            RGIInterface device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
            try {
                Renderer renderer = (Renderer) device.getClass().getMethod("RGICreateRenderer").invoke(device);
                verify(renderer, System.getProperty("rgi.parallel.label", "vulkan"));
                long[] counts = (long[]) device.getClass().getMethod("RGIGetRecordingStatistics").invoke(device);
                int expected = Integer.getInteger("jme.vulkan.recordingThreads", 2);
                int batchSize = Integer.getInteger("jme.vulkan.recordingBatchDraws", 512);
                boolean requireWorkers = expected > 0
                        && batchSize <= (Boolean.getBoolean("rgi.parallel.splitPasses") ? 8 : 32);
                if (counts[2] != counts[0] || (requireWorkers && (counts[0] == 0 || counts[3] != expected))
                        || (expected == 0 && counts[0] != 0)) {
                    throw new AssertionError("Recording workers did not execute all batches: " + Arrays.toString(counts));
                }
                System.out.println("RGI_PARALLEL_WORKERS published/local/recorded/used=" + Arrays.toString(counts));
            } finally {
                device.RGICloseResourceCommands();
            }
            return;
        }
        TestRGIParallelRecording app = new TestRGIParallelRecording();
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
            verify(renderer, "opengl");
            stop();
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        }
    }

    private static void verify(Renderer renderer, String label) throws Exception {
        boolean mutateStreams = Boolean.getBoolean("rgi.parallel.mutateStreams");
        boolean animateParameters = Boolean.getBoolean("rgi.parallel.animateParameters");
        boolean alternateStates = Boolean.getBoolean("rgi.parallel.alternateStates");
        boolean repeatSources = Boolean.getBoolean("rgi.parallel.repeatSources");
        boolean growingPasses = Boolean.getBoolean("rgi.parallel.growingPasses");
        boolean depth = Boolean.getBoolean("rgi.parallel.depth");
        int frames = Integer.getInteger("rgi.parallel.frames", 12);
        if (frames < 1 || frames > 128) {
            throw new IllegalArgumentException("Diagnostic frames must be between 1 and 128");
        }
        Path root = Path.of(System.getProperty("rgi.parallel.output", "build/rgi-parallel-recording"));
        Files.createDirectories(root);
        FrameBuffer target = new FrameBuffer(WIDTH, HEIGHT, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        if (depth) {
            target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
        }
        FrameBuffer scratch = null;
        if (Boolean.getBoolean("rgi.parallel.splitPasses")) {
            scratch = new FrameBuffer(WIDTH / 2, HEIGHT / 2, 1);
            scratch.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
            if (depth) {
                scratch.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
            }
        }
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "Parallel.vert",
                "in vec3 inPosition; void main() { gl_Position=vec4(inPosition,1); }", "", "GLSL430");
        shader.addSource(Shader.ShaderType.Fragment, "Parallel.frag",
                "uniform vec4 m_Color; out vec4 result; void main() { result=m_Color; }", "", "GLSL430");
        Mesh[] meshes = new Mesh[2];
        for (int i = 0; i < meshes.length; i++) {
            Mesh mesh = new Mesh();
            mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{-1, -1, 0, 1, -1, 0, 1, 1, 0, -1, 1, 0});
            if (mutateStreams) {
                mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{
                    -1, -1, 0, 1, -1, 0, 1, 1, 0, -1, 1, 0,
                    -.5f, -.5f, 0, .5f, -.5f, 0, .5f, .5f, 0, -.5f, .5f, 0});
            }
            mesh.setBuffer(VertexBuffer.Type.Index, 1, i == 0 ? new int[]{0, 1, 2, 0, 2, 3} : new int[]{3, 0, 1, 3, 1, 2});
            meshes[i] = mesh;
            if (depth) {
                java.nio.FloatBuffer positions = (java.nio.FloatBuffer) mesh.getBuffer(VertexBuffer.Type.Position).getData();
                for (int vertex = 0; vertex < positions.limit() / 3; vertex++) {
                    positions.put(vertex * 3 + 2, i == 0 ? -.5f : .5f);
                }
                mesh.getBuffer(VertexBuffer.Type.Position).setUpdateNeeded();
            }
        }
        RenderState state = new RenderState();
        state.setDepthTest(depth);
        state.setDepthWrite(depth);
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        state.setBlendMode(RenderState.BlendMode.Alpha);
        Geometry[] sources = new Geometry[320];
        if (Boolean.getBoolean("rgi.parallel.preparedSources")) {
            for (int i = 0; i < sources.length; i++) {
                sources[i] = new Geometry("Prepared " + i, meshes[i & 1]);
            }
        }
        int totalDraws = 0;
        for (int frame = 0; frame < frames; frame++) {
            renderer.setFrameBuffer(target);
            renderer.setViewPort(0, 0, WIDTH, HEIGHT);
            renderer.clearClipRect();
            renderer.setBackgroundColor(ColorRGBA.Black);
            renderer.clearBuffers(true, depth, false);
            int draws = growingPasses && frame == 0 ? 16 : 320;
            totalDraws += draws;
            for (int draw = 0; draw < draws; draw++) {
                if (alternateStates) {
                    state.setBlendMode(((draw + frame / 16) & 1) == 0
                            ? RenderState.BlendMode.Alpha : RenderState.BlendMode.Additive);
                }
                if (mutateStreams) {
                    VertexBuffer position = meshes[draw & 1].getBuffer(VertexBuffer.Type.Position);
                    position.setOffset((draw / 29 % 2) * 48);
                    if (draw % 67 == 0) {
                        ((java.nio.FloatBuffer) position.getData()).put(0, -.75f + .025f * frame);
                        position.setUpdateNeeded();
                    }
                    if (draw % 97 == 0) {
                        renderer.deleteBuffer(position);
                    }
                }
                int x = (draw * 17 + frame * 3) % 80;
                int y = (draw * 11 + frame) % 56;
                renderer.setViewPort((draw / 47) % 2, 0, WIDTH - 1, HEIGHT);
                renderer.setClipRect(x, y, 80, 56);
                if (draw % 83 == 0) {
                    renderer.clearBuffers(true, false, false);
                }
                float modulation = animateParameters ? .65f + .2f * (float) Math.sin(Math.min(frame, 28) * .25) : 1;
                shader.getUniform("m_Color").setValue(VarType.Vector4,
                        new ColorRGBA((draw % 3) * .5f * modulation, ((draw + 1) % 3) * .5f,
                                ((draw + 2) % 3) * .5f, .25f));
                renderer.prepareRenderState(state);
                renderer.prepareShader(shader);
                if (scratch != null && draw % 31 == 0) {
                    renderer.setFrameBuffer(scratch);
                    renderer.setViewPort(0, 0, WIDTH / 2, HEIGHT / 2);
                    renderer.clearClipRect();
                    renderer.clearBuffers(true, false, false);
                    render(renderer, meshes[draw & 1], sources[repeatSources ? draw % 32 : draw]);
                    renderer.setFrameBuffer(target);
                    renderer.setViewPort((draw / 47) % 2, 0, WIDTH - 1, HEIGHT);
                    renderer.setClipRect(x, y, 80, 56);
                }
                render(renderer, meshes[draw & 1], sources[repeatSources ? draw % 32 : draw]);
            }
            renderer.clearClipRect();
            renderer.postFrame();
            if ((animateParameters || growingPasses) && (frame == 1 || frame == 12 || frame == 27 || frame == 28
                    || frame == 29 || frame == 44 || frame == 60 || frame == 63)) {
                ByteBuffer checkpoint = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
                renderer.readFrameBuffer(target, checkpoint);
                byte[] captured = new byte[checkpoint.remaining()];
                checkpoint.get(captured);
                Files.write(root.resolve(label + "-frame-" + frame + ".rgba"), captured);
            }
        }
        renderer.deleteShader(shader);
        for (Mesh mesh : meshes) {
            for (VertexBuffer buffer : mesh.getBufferList()) {
                renderer.deleteBuffer(buffer);
            }
        }
        ByteBuffer data = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        renderer.readFrameBuffer(target, data);
        byte[] pixels = new byte[data.remaining()];
        data.get(pixels);
        int colored = 0;
        for (int i = 0; i < pixels.length; i += 4) {
            if (pixels[i] != 0 || pixels[i + 1] != 0 || pixels[i + 2] != 0) {
                colored++;
            }
        }
        if (colored < WIDTH * HEIGHT / 2) {
            throw new AssertionError("Missing rendered content: " + colored);
        }
        Files.write(root.resolve(label + ".rgba"), pixels);
        renderer.setFrameBuffer(null);
        renderer.deleteFrameBuffer(target);
        if (scratch != null) {
            renderer.deleteFrameBuffer(scratch);
        }
        renderer.postFrame();
        System.out.println("RGI_PARALLEL_RECORDING_OK backend=" + label + " frames=" + frames
                + " draws=" + totalDraws + " colored=" + colored);
    }

    private static void render(Renderer renderer, Mesh mesh, Geometry source) {
        try (Renderer.GeometryScope scope = source == null ? null : renderer.beginGeometrySource(source)) {
            renderer.renderMesh(mesh, 0, 1, null);
        }
    }
}
