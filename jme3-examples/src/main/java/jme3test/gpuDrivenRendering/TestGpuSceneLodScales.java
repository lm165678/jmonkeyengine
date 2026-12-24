package jme3test.gpuDrivenRendering;

import com.jme3.app.SimpleApplication;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.post.WorldSettings;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.gpuscene.GpuScenePipeline;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.util.BufferUtils;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * Run TestGpuSceneLodScales.main on a GPU Scene capable OpenGL 4.3 device.
 * Automated check: gradlew :jme3-examples:gpuLodScalesCheck
 * No input. Two reloaded scene roots share one mesh and material in one draw batch.
 * The fixture verifies mixed and uniform thresholds, live inheritance and unloading.
 * <pre>{@code
 * // 第一步：启用自动 GPU Scene，项目倍率通常由 Render/project.properties 提供。
 * viewPort.setProjectGpuLodThresholdScale(1.25f);
 * // 第二步：在渲染线程加载两个 J3O，建筑固定原阈值，森林继承项目倍率。
 * Node building = (Node) assetManager.loadModel("Scenes/Building.j3o");
 * building.getControl(WorldSettings.class).setGpuLodThresholdScale(1f);
 * rootNode.attachChild(building);
 * rootNode.attachChild(assetManager.loadModel("Scenes/Forest.j3o"));
 * // 第三步：清除场景覆盖后重新继承，项目倍率默认值为 1。
 * building.getControl(WorldSettings.class).clearGpuLodThresholdScale();
 * }</pre>
 */
public final class TestGpuSceneLodScales extends SimpleApplication {
    private Node forest;
    private Node building;
    private int frame;

    public static void main(String[] args) {
        TestGpuSceneLodScales app = new TestGpuSceneLodScales();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(Boolean.getBoolean("test.vulkan") ? AppSettings.VULKAN_13 : AppSettings.LWJGL_OPENGL43);
        settings.setGpuSceneEnabled(true);
        settings.setResolution(640, 480);
        settings.setAudioRenderer(null);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setPauseOnLostFocus(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        flyCam.setEnabled(false);
        cam.setLocation(Vector3f.ZERO);
        cam.lookAtDirection(Vector3f.UNIT_Z.negate(), Vector3f.UNIT_Y);
        cam.setParallelProjection(true);
        cam.setFrustum(1, 30, -1, 1, 1, -1);
        viewPort.setProjectGpuLodThresholdScale(1.25f);
        // Projected bounding sphere diameter is about 91 px, between 80 and 100.
        Box mesh = new Box(.11f, .11f, .11f);
        VertexBuffer coarse = new VertexBuffer(VertexBuffer.Type.Index);
        coarse.setupData(VertexBuffer.Usage.Static, 3, VertexBuffer.Format.UnsignedShort,
                BufferUtils.createShortBuffer((short) 0, (short) 1, (short) 2));
        mesh.setLodLevels(new VertexBuffer[]{mesh.getBuffer(VertexBuffer.Type.Index), coarse});
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        forest = scene(1.25f, -.4f, mesh, material);
        building = scene(1f, .4f, mesh, material);
    }

    private Node scene(float scale, float x, Box mesh, Material material) {
        Node scene = new Node();
        WorldSettings world = new WorldSettings();
        world.setDisplayOutput(WorldSettings.DisplayOutput.Application);
        world.setGpuLodThresholds(80f);
        world.setGpuLodThresholdScale(scale);
        scene.addControl(world);
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            BinaryExporter.getInstance().save(scene, bytes);
            scene = (Node) new BinaryImporter().load(bytes.toByteArray());
        } catch (IOException error) {
            throw new AssertionError(error);
        }
        Geometry box = new Geometry("Shared", mesh);
        box.setMaterial(material);
        box.setLocalTranslation(x, 0, -4);
        scene.attachChild(box);
        rootNode.attachChild(scene);
        return scene;
    }

    @Override
    public void simpleUpdate(float tpf) {
        frame++;
        if (frame == 4) {
            building.getControl(WorldSettings.class).clearGpuLodThresholdScale();
        } else if (frame == 6) {
            viewPort.setProjectGpuLodThresholdScale(1f);
        } else if (frame == 8) {
            forest.setLocalScale(2f);
            building.setLocalScale(2f);
        } else if (frame == 10) {
            forest.removeFromParent();
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (frame < 3 || frame % 2 == 0) {
            return;
        }
        GpuScenePipeline gpu = (GpuScenePipeline) manager.getPipeline(viewPort);
        long triangles = gpu.readVisibleTriangleCount();
        long expected = 13;
        if (frame == 5) {
            expected = 2;
        } else if (frame == 9) {
            expected = 24;
        } else if (frame == 11) {
            expected = 12;
        }
        if (triangles != expected || gpu.getBatchCount() != 1) {
            throw new AssertionError("Frame " + frame + " triangles " + triangles
                    + " expected " + expected + " batches " + gpu.getBatchCount());
        }
        System.out.println("Frame " + frame + " triangles " + triangles);
        if (frame == 11) {
            System.out.println("GPU_SCENE_LOD_SCALES_PASS");
            stop();
        }
    }
}
