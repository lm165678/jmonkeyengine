package jme3test.gpuDrivenRendering;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.profile.AppProfiler;
import com.jme3.profile.AppStep;
import com.jme3.profile.SpStep;
import com.jme3.profile.VpStep;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.gpuscene.GpuScenePipeline;
import com.jme3.renderer.queue.RenderQueue.Bucket;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Offscreen visibility regression across materials, meshes and LOD offsets.
 * Requires desktop GL 4.3 or Vulkan with compute, indirect drawing and timer
 * queries. No input, exits automatically. Run on the examples runtime classpath:
 * {@code java jme3test.gpuDrivenRendering.TestGpuSceneVisibility --vulkan}.
 * Omit --vulkan for GL. Use --single for single indirect commands, --compact
 * for command compaction. The reference CPU cull and blocking readback only
 * run outside timing. The GPU query encloses the CullAndCompact framegraph pass.
 * <pre>{@code
 * // 第一步：创建独立视口管线，不同材质保留各自的绘制命令。
 * GpuScenePipeline gpu = new GpuScenePipeline(assetManager, rootNode);
 * gpu.setEnabled(true);
 * gpu.setMultiDrawIndirect(true);
 * renderManager.setPipeline(viewPort, gpu);
 * // 第二步：用正常场景接口移动物体，管线自动更新对应的剔除输入。
 * box.move(1, 0, 0);
 * // 第三步：测试结束后在渲染线程移除管线，释放视口资源。
 * renderManager.setPipeline(viewPort, null);
 * }</pre>
 */
public final class TestGpuSceneVisibility extends SimpleApplication {
    private static final int GROUPS = 160;
    private static final int PER_GROUP = 24;
    private final List<Geometry> boxes = new ArrayList<>();
    private final List<Long> walls = new ArrayList<>();
    private final Meter meter = new Meter();
    private boolean multi;
    private boolean compact;
    private GpuScenePipeline gpu;
    private int frame;
    private long previous;

    public static void main(String[] args) {
        TestGpuSceneVisibility app = new TestGpuSceneVisibility();
        List<String> options = Arrays.asList(args);
        app.multi = !options.contains("--single");
        app.compact = options.contains("--compact");
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(options.contains("--vulkan") ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL43);
        settings.setResolution(640, 360);
        settings.setAudioRenderer(null);
        settings.setVSync(false);
        settings.setFrameRate(-1);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        getSceneServices().setEnabled(false);
        cam.setParallelProjection(true);
        cam.setFrustum(1, 60, -16, 16, 9, -9);
        cam.lookAtDirection(new Vector3f(0, 0, -1), Vector3f.UNIT_Y);
        for (int group = 0; group < GROUPS; group++) {
            Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
            material.setColor("Color", new ColorRGBA(group / 160f, .7f, .2f, 1));
            Mesh mesh = new Box(.18f, .18f, .18f);
            if (group % 2 == 0) {
                VertexBuffer index = mesh.getBuffer(VertexBuffer.Type.Index);
                mesh.setLodLevels(new VertexBuffer[]{index, index});
            }
            for (int i = 0; i < PER_GROUP; i++) {
                Geometry box = new Geometry("box", mesh);
                box.setMaterial(material);
                int slot = group * PER_GROUP + i;
                box.setLocalTranslation((slot % 96 - 48) * .5f, (slot / 96 - 20) * .5f, -20);
                rootNode.attachChild(box);
                boxes.add(box);
            }
        }
        gpu = new GpuScenePipeline(assetManager, rootNode);
        gpu.setEnabled(true);
        gpu.setMultiDrawIndirect(multi);
        gpu.setCommandCompaction(compact);
        gpu.setLodThresholds(24);
        renderManager.setPipeline(viewPort, gpu);
        meter.ids = renderer.generateProfilingTasks(16);
        setAppProfiler(meter);
    }

    @Override
    public void simpleUpdate(float tpf) {
        frame++;
        if (frame == 5) {
            boxes.get(PER_GROUP * 80 + 10).move(20, 0, 0);
        } else if (frame == 7) {
            boxes.get(65 * PER_GROUP + 2).removeFromParent();
        } else if (frame == 9) {
            rootNode.attachChild(boxes.get(65 * PER_GROUP + 2));
        }
        if (frame > 10) {
            cam.setLocation(new Vector3f(5f * (float) Math.cos(frame * .043), 0, 0));
        }
        long now = System.nanoTime();
        if (frame > 160 && frame <= 640) {
            walls.add(now - previous);
        }
        previous = now;
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (frame == 3 || frame == 6 || frame == 8 || frame == 10 || frame == 641) {
            int expected = 0;
            for (Geometry box : boxes) {
                cam.setPlaneState(0);
                if (box.getParent() != null && cam.contains(box.getWorldBound()) != Camera.FrustumIntersect.Outside) {
                    expected++;
                }
            }
            cam.setPlaneState(0);
            int visible = gpu.readVisibleCount();
            if (visible != expected || gpu.readVisibleTriangleCount() != 12L * expected) {
                throw new AssertionError("Frame " + frame + " expected " + expected + " visible, got " + visible);
            }
        }
        if (frame == 641) {
            setAppProfiler(null);
            renderer.deleteProfilingTasks(meter.ids);
            System.out.println("VISIBILITY_PASS batches=" + gpu.getBatchCount() + " frames=" + walls.size()
                    + " wallUs=" + medianMicros(walls) + " cpuCullUs=" + medianMicros(meter.cpu)
                    + " gpuCullUs=" + medianMicros(meter.times));
            stop();
        }
    }

    private static double medianMicros(List<Long> samples) {
        if (samples.isEmpty()) {
            return Double.NaN;
        }
        Collections.sort(samples);
        return samples.get(samples.size() / 2) / 1000d;
    }

    private final class Meter implements AppProfiler {
        final List<Long> times = new ArrayList<>();
        final List<Long> cpu = new ArrayList<>();
        int[] ids;
        int depth;
        int active;
        long start;

        @Override
        public void beginScope(String name) {
            depth++;
            if (frame > 160 && frame <= 640 && name.endsWith("/GpuScene/CullAndCompact")) {
                int id = ids[frame % ids.length];
                if (frame > 160 + ids.length && renderer.isTaskResultAvailable(id)) {
                    times.add(renderer.getProfilingTime(id));
                }
                active = depth;
                renderer.startProfiling(id);
                start = System.nanoTime();
            }
        }

        @Override
        public void endScope() {
            if (active == depth && active != 0) {
                cpu.add(System.nanoTime() - start);
                renderer.stopProfiling();
                active = 0;
            }
            depth--;
        }

        @Override
        public void appStep(AppStep step) {
        }

        @Override
        public void appSubStep(String... info) {
        }

        @Override
        public void vpStep(VpStep step, ViewPort viewport, Bucket bucket) {
        }

        @Override
        public void spStep(SpStep step, String... info) {
        }
    }

    @Override
    public void handleError(String message, Throwable error) {
        error.printStackTrace();
        System.exit(1);
    }
}
