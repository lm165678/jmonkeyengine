/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.ui.Picture;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Ordered GPU dependencies across concurrently recorded native pass groups.
 * Requires desktop OpenGL4.3 and the optional Vulkan module. No input controls.
 * Twenty-four dependent targets repeatedly clear and copy a changing clipped
 * rectangle from the previous target, with no intermediate readback. Thirty-two
 * frames compare both backends and a CPU oracle, first stationary then changing.
 * Deleting a framebuffer before
 * submission exercises pending worker/native resource lifetime.
 *
 * <pre>{@code
 * // 第一步：用 examples runtimeClasspath 启动离屏验证，不启动 SDK。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIParallelPasses --verify
 * // 第二步：创建设备前配置任务大小；后端默认开启整批 Pass 录制。
 * System.setProperty("jme.vulkan.parallelPasses", "true");
 * System.setProperty("jme.vulkan.recordingThreads", "2");
 * System.setProperty("jme.vulkan.recordingBatchPasses", "10");
 * // 可选：加 -Djme.vulkan.reusePassCommands=true 检查稳定段的原生命令缓冲复用。
 * // 第三步：普通 Material 采样前一 Pass 的纹理；场景准备仍留在所属线程。
 * material.setTexture("ColorMap", previousTargetTexture);
 * // 第四步：CPU 可并发录制，GPU 仍按原顺序执行屏障和相互依赖的 Pass。
 * // 第五步：将 parallelPasses 设为 false 并重启，验证仅在 Pass 内分批的回退。
 * // recordingThreads=0 验证串行；1/2/4 验证不同工作线程数。
 * // 加 -Drgi.passDraws=17 -Djme.vulkan.recordingBatchDraws=8 验证大小 Pass 混合录制。
 * // 加 -Drgi.alternatePassTargets=true -Djme.vulkan.reusePassDispatch=true
 * // 和 -Djme.vulkan.reusePassCommands=true，验证交替目标、命令替换与删除后的重建。
 * // 加 -Drgi.growingPassDraws=70000，验证先小后大的 Pass 在同帧分批续录。
 * }</pre>
 * This checks native recording, not concurrent FrameGraph Java callbacks or FPS.
 */
public final class TestRGIParallelPasses extends SimpleApplication {
    private static final int WIDTH = 32;
    private static final int HEIGHT = 24;
    private static final int PASSES = 24;

    public static void main(String[] args) {
        System.setProperty("jme.vulkan.preparedDrawDiagnostics", "true");
        System.setProperty("jme.vulkan.retainedGeometry", "true");
        TestRGIParallelPasses app = new TestRGIParallelPasses();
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
            byte[][] reference = verify(renderer, "OpenGL");
            byte[][] actual = verify(backend, "Vulkan");
            for (int frame = 0; frame < actual.length; frame++) {
                if (!Arrays.equals(reference[frame], actual[frame])) {
                    throw new AssertionError("Pass group pixels differ at frame " + frame);
                }
            }
            long[] counters = (long[]) device.getClass().getMethod("RGIGetRecordingStatistics").invoke(device);
            int threads = Integer.getInteger("jme.vulkan.recordingThreads", 2);
            if (Boolean.parseBoolean(System.getProperty("jme.vulkan.parallelPasses", "true")) && threads > 0
                    && (counters[0] == 0 || counters[0] != counters[2] || counters[3] != threads)) {
                throw new AssertionError("Pass recording workers not exercised: " + Arrays.toString(counters));
            }
            System.out.println("RGI_PARALLEL_PASSES_OK frames=" + actual.length + " passesPerFrame=" + PASSES
                    + " exact=true cpuOracle=true recording=" + Arrays.toString(counters));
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

    private byte[][] verify(Renderer backend, String label) {
        int passDraws = Integer.getInteger("rgi.passDraws", 1);
        if (passDraws < 1 || passDraws > 2048) {
            throw new IllegalArgumentException("rgi.passDraws must be 1..2048");
        }
        int growingPassDraws = Integer.getInteger("rgi.growingPassDraws", 0);
        if (growingPassDraws < 0 || growingPassDraws > 131072) {
            throw new IllegalArgumentException("rgi.growingPassDraws must be 0..131072");
        }
        RenderManager manager = new RenderManager(backend);
        Camera camera = new Camera(WIDTH, HEIGHT);
        camera.setParallelProjection(true);
        camera.setFrustum(.1f, 10, -1, 1, 1, -1);
        camera.setLocation(new Vector3f(0, 0, 2));
        camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        Texture2D[] textures = new Texture2D[PASSES];
        FrameBuffer[] targets = new FrameBuffer[PASSES];
        Picture[] pictures = new Picture[PASSES];
        for (int pass = 0; pass < PASSES; pass++) {
            textures[pass] = new Texture2D(WIDTH, HEIGHT, Image.Format.RGBA8);
            textures[pass].setMinFilter(Texture.MinFilter.NearestNoMipMaps);
            textures[pass].setMagFilter(Texture.MagFilter.Nearest);
            targets[pass] = new FrameBuffer(WIDTH, HEIGHT, 1);
            targets[pass].addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(textures[pass]));
            targets[pass].setMipMapsGenerationHint(false);
            if (pass > 0) {
                Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
                material.setTexture("ColorMap", textures[pass - 1]);
                material.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
                material.getAdditionalRenderState().setDepthTest(false);
                material.getAdditionalRenderState().setDepthWrite(false);
                pictures[pass] = new Picture("Pass " + pass);
                pictures[pass].setWidth(2);
                pictures[pass].setHeight(2);
                pictures[pass].setLocalTranslation(-1, -1, 0);
                pictures[pass].setMaterial(material);
                pictures[pass].updateGeometricState();
            }
        }
        boolean alternate = Boolean.getBoolean("rgi.alternatePassTargets");
        FrameBuffer alternateTarget = new FrameBuffer(WIDTH, HEIGHT, 1);
        alternateTarget.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(textures[11]));
        alternateTarget.setMipMapsGenerationHint(false);
        byte[][] results = new byte[alternate ? 64 : 32][];
        ColorRGBA[] palette = {ColorRGBA.Red, ColorRGBA.Green, ColorRGBA.Blue};
        for (int frame = 0; frame < results.length; frame++) {
            int phase = alternate && frame < 48 ? frame % 2 : frame < 16 ? 0 : frame;
            byte[] expected = null;
            for (int pass = 0; pass < PASSES; pass++) {
                ColorRGBA color = palette[(pass + phase) % palette.length];
                byte[] next = new byte[WIDTH * HEIGHT * 4];
                for (int i = 0; i < next.length; i += 4) {
                    next[i] = (byte) (255 * color.r);
                    next[i + 1] = (byte) (255 * color.g);
                    next[i + 2] = (byte) (255 * color.b);
                    next[i + 3] = (byte) 255;
                }
                backend.clearClipRect();
                backend.setFrameBuffer(alternate && pass == 11 && frame % 2 != 0
                        ? alternateTarget : targets[pass]);
                backend.setViewPort(0, 0, WIDTH, HEIGHT);
                backend.setBackgroundColor(color);
                backend.clearBuffers(true, false, false);
                if (pass > 0) {
                    int x = (pass + phase) % 7;
                    int y = (pass * 3 + phase) % 5;
                    int width = WIDTH - x - pass % 3;
                    int height = HEIGHT - y - pass % 4;
                    backend.setClipRect(x, y, width, height);
                    manager.setCamera(camera, false);
                    int draws = pass % 3 == 0 ? passDraws : 1;
                    if (growingPassDraws > 0 && frame == 8 && pass == 3) {
                        draws = growingPassDraws;
                    }
                    for (int draw = 0; draw < draws; draw++) {
                        manager.renderGeometry(pictures[pass]);
                    }
                    for (int row = y; row < y + height; row++) {
                        int offset = (row * WIDTH + x) * 4;
                        System.arraycopy(expected, offset, next, offset, width * 4);
                    }
                }
                expected = next;
            }
            if (frame == 19) {
                // This framebuffer is referenced by a worker batch not yet submitted.
                backend.deleteFrameBuffer(targets[11]);
            }
            ByteBuffer data = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
            backend.readFrameBuffer(targets[PASSES - 1], data);
            byte[] pixels = new byte[data.capacity()];
            data.clear();
            data.get(pixels);
            if (!Arrays.equals(pixels, expected)) {
                throw new AssertionError(label + " pass order, clear or scissor mismatch at frame " + frame);
            }
            results[frame] = pixels;
            backend.postFrame();
        }
        backend.clearClipRect();
        backend.setFrameBuffer(null);
        backend.deleteFrameBuffer(alternateTarget);
        for (int pass = 0; pass < PASSES; pass++) {
            backend.deleteFrameBuffer(targets[pass]);
            backend.deleteImage(textures[pass].getImage());
            if (pictures[pass] != null) {
                for (com.jme3.scene.VertexBuffer buffer : pictures[pass].getMesh().getBufferList()) {
                    backend.deleteBuffer(buffer);
                }
            }
        }
        backend.postFrame();
        return results;
    }
}
