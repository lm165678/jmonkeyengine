package jme3test.sdf;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.RayFluxMode;
import com.jme3.scene.plugins.sdf.SDFGIAppState;
import com.jme3.scene.plugins.sdf.SDFGISettings;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;

/**
 * Offscreen RayFlux policy check. Requires Vulkan compute and storage images.
 * Run {@code gradlew :jme3-examples:rayFluxModeCheck}. No interactive controls.
 * The camera stays fixed during edits, then moves to expose a new slab.
 * See {@link com.jme3.scene.Spatial#setRayFluxMode(RayFluxMode)}.
 */
public final class TestRayFluxMode extends SimpleApplication {
    private Geometry door;
    private SDFGIAppState gi;
    private int frame;

    public static void main(String[] args) {
        TestRayFluxMode app = new TestRayFluxMode();
        AppSettings config = new AppSettings(true);
        config.setRenderer(AppSettings.VULKAN_10);
        config.setAudioRenderer(null);
        config.setResolution(512, 384);
        config.setFrameRate(-1);
        app.setShowSettings(false);
        app.setSettings(config);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    private Geometry cube(float x) {
        Geometry geometry = new Geometry("box", new Box(0.5f, 0.5f, 0.5f));
        geometry.setMaterial(new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md"));
        geometry.setLocalTranslation(x, x, x);
        rootNode.attachChild(geometry);
        return geometry;
    }

    @Override
    public void simpleInitApp() {
        cam.setLocation(new Vector3f(0, 2, 9));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        // 第一步：两个固定物体保持场景边界不变。门默认继承 Static。
        cube(-5);
        cube(5);
        door = cube(0);
        SDFGISettings options = new SDFGISettings();
        options.setEnabled(true);
        options.setGpuDistanceField(true);
        options.setShaderVoxelization(!Boolean.getBoolean("rayflux.cpu"));
        options.setTriangleColor(!Boolean.getBoolean("rayflux.fragment"));
        options.setAutomaticVoxelLod(false);
        options.setIncrementalTransforms(true);
        options.setSurfaceCards(false);
        options.setFarField(false);
        options.setMinCellSize(0.2f);
        gi = new SDFGIAppState(rootNode, viewPort, options);
        stateManager.attach(gi);
    }

    @Override
    public void simpleUpdate(float tpf) {
        frame++;
        if (frame == 12) {
            door.move(1, 0, 0);
        } else if (frame == 16) {
            cam.setLocation(new Vector3f(16, 2, 9));
        } else if (frame == 20) {
            // 第二步：需要及时更新遮挡时切换为 Dynamic。
            door.setRayFluxMode(RayFluxMode.Dynamic);
        } else if (frame == 24) {
            door.move(1, 0, 0);
        } else if (frame == 28) {
            // 第三步：停止贡献体素，保留正常渲染。恢复继承后重新参与。
            door.setRayFluxMode(RayFluxMode.Disabled);
        } else if (frame == 32) {
            door.setRayFluxMode(RayFluxMode.Inherit);
        }
    }

    @Override
    public void update() {
        super.update();
        if (frame == 12 || frame == 16 || frame == 24 || frame == 28 || frame == 32) {
            String status = gi.getStatus();
            int count = frame == 28 ? 2 : 3;
            boolean unchanged = status.contains(", 0 voxels,");
            if (!status.contains(" " + count + " instances,")
                    || frame == 12 && !unchanged
                    || (frame == 16 || frame == 24) && unchanged) {
                throw new AssertionError("Frame " + frame + " " + status);
            }
            System.out.println("RayFlux frame " + frame + " " + status);
        }
        if (frame == 33) {
            System.out.println("RAYFLUX_MODE_PASS");
            stop();
        }
    }

    @Override
    public void handleError(String message, Throwable cause) {
        cause.printStackTrace();
        System.exit(1);
    }
}
