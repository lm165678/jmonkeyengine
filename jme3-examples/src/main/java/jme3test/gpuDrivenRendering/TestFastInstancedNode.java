package jme3test.gpuDrivenRendering;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Matrix4f;
import com.jme3.math.Ray;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.gpuscene.GpuScenePipeline;
import com.jme3.scene.instancing.FastInstancedNode;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import java.util.Arrays;

/**
 * Automated, no input. Run TestFastInstancedNode.main with the examples runtime
 * classpath. Requires Vulkan compute, storage and indirect instancing, or use
 * --gl for OpenGL 4.3. --cpu checks the instancing fallback. Add --overlay
 * to replay the visible instances in orange after the main view. Readbacks
 * synchronize the GPU for verification only.
 * <pre>{@code
 * java -cp "$EXAMPLES_CLASSPATH" jme3test.gpuDrivenRendering.TestFastInstancedNode
 * java -cp "$EXAMPLES_CLASSPATH" jme3test.gpuDrivenRendering.TestFastInstancedNode --overlay
 * // 第一步：创建共享网格和材质，实例位置使用节点局部坐标。
 * FastInstancedNode layer = new FastInstancedNode("Layer", mesh, material);
 * int id = layer.addInstance(new Transform(new Vector3f(0, 0, -5)));
 * // 第二步：设置距离并挂载。GPUScene 先剔除分块，再检查每个实例。
 * layer.setDistanceCull(12);
 * rootNode.attachChild(layer);
 * // 第三步：跨块移动只更改本实例，删除后可以复用原 ID。
 * layer.setInstanceTransform(id, new Transform(new Vector3f(17, 0, -5)));
 * layer.removeInstance(id);
 * layer.setDistanceCull(-1f);
 * // 第四步：需要重分块时仅应用一次，实例 ID 不变。恢复默认边长用 16f。
 * layer.setCellSize(8f);
 * layer.setCellSize(16f);
 * // 第五步：仅点击时按射线查询候选。在渲染线程的主视图之后调用
 * // renderFastOverlay 重用可见实例。取消选中时跳过此调用，无需恢复原材质。
 * Ray ray = new Ray(cam.getLocation(), cam.getDirection());
 * layer.forEachInstanceAlongRay(ray, cam.getLocation(), System.out::println);
 * }</pre>
 */
public final class TestFastInstancedNode extends SimpleApplication {
    private final int[] expected = {1, 2, 1, 2, 1, 2, 1, 2, 1, 1, 2, 2, 1};
    private FastInstancedNode layer;
    private GpuScenePipeline gpu;
    private int step;
    private boolean cpu;
    private boolean overlay;
    private Material mask;

    public static void main(String[] args) {
        TestFastInstancedNode app = new TestFastInstancedNode();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(Arrays.asList(args).contains("--gl")
                ? AppSettings.LWJGL_OPENGL43 : AppSettings.VULKAN_10);
        settings.setAudioRenderer(null);
        settings.setResolution(640, 360);
        settings.setGpuSceneEnabled(false);
        app.cpu = Arrays.asList(args).contains("--cpu");
        app.overlay = Arrays.asList(args).contains("--overlay");
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        cam.setLocation(Vector3f.ZERO);
        cam.setFrustumPerspective(50, 16f / 9f, .1f, 500);
        cam.lookAtDirection(new Vector3f(0, 0, -1), Vector3f.UNIT_Y);
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        layer = new FastInstancedNode("Layer", new Box(.1f, .1f, .1f), material);
        if (overlay) {
            mask = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
            mask.setBoolean("UseInstancing", true);
            mask.setColor("Color", ColorRGBA.Orange);
            mask.getAdditionalRenderState().setDepthWrite(false);
        }
        layer.addInstance(at(0, -5));
        layer.addInstance(at(0, -25));
        layer.addInstance(at(0, 5));
        for (int i = 1; i <= 10; i++) {
            layer.addInstance(at(i * 16, -5));
        }
        rootNode.setDistanceCull(12);
        rootNode.attachChild(layer);
        gpu = new GpuScenePipeline(assetManager, rootNode);
        gpu.setEnabled(!cpu);
        gpu.setFrustumCulling(true);
        gpu.setOcclusionCulling(false);
        renderManager.setPipeline(viewPort, gpu);
    }

    private static Transform at(float x, float z) {
        return new Transform(new Vector3f(x, 0, z));
    }

    @Override
    public void simpleUpdate(float tpf) {
        switch (step) {
            case 1:
                layer.setDistanceCull(0);
                break;
            case 2:
                cam.lookAtDirection(Vector3f.UNIT_Z, Vector3f.UNIT_Y);
                break;
            case 3:
                cam.lookAtDirection(new Vector3f(0, 0, -1), Vector3f.UNIT_Y);
                break;
            case 4:
                layer.setDistanceCull(-1);
                break;
            case 5:
                layer.setInstanceTransform(1, at(1, -6));
                break;
            case 6:
                layer.removeInstance(0);
                break;
            case 7:
                if (layer.addInstance(at(0, -5)) != 0) {
                    throw new AssertionError("Slot was not reused");
                }
                break;
            case 8:
                layer.setInstanceTransform(1, at(32, -8));
                break;
            case 9:
                layer.setCellSize(4);
                break;
            case 10:
                layer.setInstanceTransform(1, at(1, -6));
                break;
            case 11:
                layer.setCellSize(16);
                break;
            case 12:
                layer.removeInstance(1);
                break;
            default:
                break;
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        FastInstancedNode.Batch batch = (FastInstancedNode.Batch) layer.getChild(0);
        if (overlay) {
            if (step == 0) {
                var candidates = new java.util.ArrayList<Integer>();
                Ray ray = new Ray(cam.getLocation(), cam.getDirection());
                layer.forEachInstanceAlongRay(ray, cam.getLocation(), candidates::add);
                if (!candidates.equals(java.util.List.of(0))) {
                    throw new AssertionError("Unexpected pick candidates " + candidates);
                }
            }
            manager.setCamera(cam, false);
            manager.setWorldMatrix(Matrix4f.IDENTITY);
            boolean managed = gpu.renderFastOverlay(batch, mask);
            if (managed == cpu) {
                throw new AssertionError("Unexpected overlay path");
            }
            if (!managed && batch.getNumVisibleInstances() > 0) {
                mask.render(batch, manager);
            }
        }
        int visible = cpu ? batch.getNumVisibleInstances() : gpu.readVisibleCount();
        if (visible != expected[step]) {
            throw new AssertionError("Step " + step + " expected " + expected[step] + " got " + visible);
        }
        step++;
        if (step == expected.length) {
            System.out.println("FAST_INSTANCE_PASS cpu=" + cpu + " counts=" + Arrays.toString(expected));
            stop();
        }
    }

    @Override
    public void handleError(String message, Throwable failure) {
        failure.printStackTrace();
        System.exit(1);
    }
}
