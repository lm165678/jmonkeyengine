package jme3test.terrain;

import com.jme3.app.SimpleApplication;
import com.jme3.scene.world.WorldNode;
import com.jme3.scene.world.WorldStreamingState;
import com.jme3.terrain.geomipmap.WorldTerrainState;

/**
 * Opens a project world entry with automatic world and terrain services. Requires
 * jme3-terrain and a desktop renderer; no special GPU capability is needed by
 * the discovery service. Supply an existing world J3O asset key on the classpath.
 * WASD/mouse use the standard fly camera. Removing the world releases owned
 * services; ordinary scene files need no world state.
 * <pre>{@code
 * // 第一步：把 SDK 保存的世界入口和 .j3o.world-data 全部放入应用 Assets。
 * // 第二步：运行本例并提供世界入口键；不要只复制入口文件。
 * // java ... jme3test.terrain.TestAutomaticWorldServices Scenes/World1.j3o
 * // 第三步：simpleInitApp 中挂载后直接查询，修改预算或切换手动/跟随模式。
 * // 自动验证（无需 SDK 或 GPU）：
 * // ./gradlew :jme3-terrain:test --tests '*AutomaticWorldServicesTest'
 * }</pre>
 */
public final class TestAutomaticWorldServices extends SimpleApplication {
    private String entry = "Scenes/World1.j3o";

    public static void main(String[] arguments) {
        TestAutomaticWorldServices app = new TestAutomaticWorldServices();
        if (arguments.length > 0) {
            app.entry = arguments[0];
        }
        app.start();
    }

    @Override
    public void simpleInitApp() {
        WorldNode world = (WorldNode) assetManager.loadModel(entry);
        rootNode.attachChild(world);
        WorldStreamingState streaming = getWorldServices().getStreaming(world);
        streaming.setActivationBudget(2, 2_000_000);
        streaming.setResidencyBudget(256, 512L * 1024 * 1024, 16L * 1024 * 1024);
        WorldTerrainState terrain = getWorldServices().getService(world, WorldTerrainState.class);
        if (terrain == null) {
            throw new IllegalStateException("Include jme3-terrain and its service resources");
        }
        flyCam.setMoveSpeed(100);
    }
}
