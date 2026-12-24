package jme3test.gpuDrivenRendering;

import com.jme3.app.SimpleApplication;
import com.jme3.foliage.BillboardLod;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.gpuscene.GpuScenePipeline;
import com.jme3.renderer.queue.RenderQueue.ShadowMode;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.instancing.ClusteredInstancedNode;
import com.jme3.scene.instancing.InstancedNode;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Texture;

/**
 * Run TestDistanceCull.main on a GPU Scene capable OpenGL 4.3 device, or use
 * -Dtest.vulkan=true. Automated verification: gradlew :jme3-examples:distanceCullCheck
 * No input. A camera approaches and retreats through the overlap. The test
 * reads indirect triangle counts and checks live changes to both cutoffs.
 * Without GPU Scene, legacy instancing uses CPU distance tests and the
 * material still performs the transition.
 */
public final class TestDistanceCull extends SimpleApplication {
    private final InstancedNode trees = new ClusteredInstancedNode("Trees");
    private int frame;

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(Boolean.getBoolean("test.vulkan") ? AppSettings.VULKAN_13 : AppSettings.LWJGL_OPENGL43);
        settings.setGpuSceneEnabled(true);
        settings.setAudioRenderer(null);
        settings.setResolution(640, 480);
        TestDistanceCull app = new TestDistanceCull();
        app.setShowSettings(false);
        app.setSettings(settings);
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
        cam.setFrustumPerspective(50, 4f / 3f, .1f, 100f);
        // 第一步：更新线程为近景组设置上限，保留最后两米给抖动过渡。
        trees.setDistanceCull(10f);
        Material near = new Material(assetManager, "Common/MatDefs/Foliage/FoliagePBRLighting.j3md");
        near.setBoolean("UseInstancing", true);
        BillboardLod.fadeOut(near, 8f, 10f);
        // 第二步：同一位置放置远景组，和近景共用过渡区，远景不重复投影。
        InstancedNode cards = new InstancedNode("Cards");
        cards.setShadowMode(ShadowMode.Receive);
        Texture color = assetManager.loadTexture("Textures/Foliage/White.png");
        Texture normal = assetManager.loadTexture("Textures/Foliage/FlatNormal.png");
        Material distant = BillboardLod.material(assetManager, color, normal, 8, 10, 0);
        Mesh box = new Box(.5f, .5f, .5f);
        Mesh quad = BillboardLod.quad(1f, 1f, -.5f, 0f, 0f, 1f, 1f);
        for (int i = 0; i < 2; ++i) {
            Geometry real = new Geometry("Model", box);
            real.setMaterial(near);
            real.setDistanceCull(1f);
            real.setLocalTranslation(i - .5f, 0, -6 - 12 * i);
            trees.attachChild(real);
            Geometry card = new Geometry("Card", quad);
            card.setMaterial(distant);
            card.setLocalTranslation(real.getLocalTranslation());
            cards.attachChild(card);
        }
        // 第三步：一次实例化，移动时由 GPU 从常驻记录筛选，无需逐帧重建。
        trees.instance();
        cards.instance();
        rootNode.attachChild(trees);
        rootNode.attachChild(cards);
    }

    @Override
    public void simpleUpdate(float tpf) {
        frame++;
        if (frame == 4) {
            cam.setLocation(new Vector3f(0, 0, 3));
        } else if (frame == 6) {
            cam.setLocation(new Vector3f(0, 0, 6));
        } else if (frame == 8) {
            cam.setLocation(Vector3f.ZERO);
            // 第四步：清除局部限制，验证继承。实际关闭时同时移除贴片并清除材质参数。
            trees.setDistanceCull(-1f);
        } else if (frame == 10) {
            ((GpuScenePipeline) renderManager.getPipeline(viewPort)).setMaxDistance(4f);
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (frame < 3 || frame % 2 == 0) {
            return;
        }
        GpuScenePipeline gpu = (GpuScenePipeline) manager.getPipeline(viewPort);
        long actual = gpu.readVisibleTriangleCount();
        long expected = new int[]{14, 16, 4, 26, 0}[(frame - 3) / 2];
        if (actual != expected) {
            throw new AssertionError("Frame " + frame + " submitted " + actual + " expected " + expected);
        }
        System.out.println("Frame " + frame + " submitted " + actual);
        if (frame == 11) {
            System.out.println("DISTANCE_CULL_PASS");
            stop();
        }
    }

    @Override
    public void handleError(String message, Throwable failure) {
        failure.printStackTrace();
        System.exit(1);
    }
}
