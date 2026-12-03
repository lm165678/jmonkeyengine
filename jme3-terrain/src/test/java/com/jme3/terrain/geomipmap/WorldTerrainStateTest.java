package com.jme3.terrain.geomipmap;

import com.jme3.app.Application;
import com.jme3.app.state.AppStateManager;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.scene.Node;
import com.jme3.scene.world.WorldNode;
import com.jme3.scene.world.WorldStreamingState;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.FutureTask;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorldTerrainStateTest {
    @Test
    void validatesUniformGridAndLinksAllFourDirections() {
        TerrainQuad center = tile("center", 10000, 20000);
        TerrainQuad right = tile("right", 10064, 20000);
        TerrainQuad left = tile("left", 9936, 20000);
        TerrainQuad top = tile("top", 10000, 19936);
        TerrainQuad down = tile("down", 10000, 20064);
        WorldTerrainState.Neighbours neighbours = new WorldTerrainState.Neighbours(List.of(center, right, left, top, down));
        assertSame(right, neighbours.getRightQuad(center));
        assertSame(left, neighbours.getLeftQuad(center));
        assertSame(top, neighbours.getTopQuad(center));
        assertSame(down, neighbours.getDownQuad(center));
        assertNull(neighbours.getRightQuad(right));
        assertThrows(IllegalArgumentException.class, () -> new WorldTerrainState.Neighbours(List.of(center, tile("overlap", 10000, 20000))));
        assertThrows(IllegalArgumentException.class, () -> new WorldTerrainState.Neighbours(List.of(center, tile("offset", 10065, 20000))));
        TerrainQuad duplicate = tile("center", 10064, 20000);
        assertThrows(IllegalArgumentException.class, () -> new WorldTerrainState.Neighbours(List.of(center, duplicate)));
    }

    @Test
    void asyncLodSurvivesPartialUnloadReloadAndServiceReplacement() throws Exception {
        Camera camera = new Camera(64, 64);
        camera.setLocation(new Vector3f(10000, 50, 20000));
        ConcurrentLinkedQueue<Runnable> queued = new ConcurrentLinkedQueue<>();
        Application app = (Application) Proxy.newProxyInstance(Application.class.getClassLoader(), new Class<?>[]{Application.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getCamera")) {
                        return camera;
                    }
                    if (method.getName().equals("enqueue")) {
                        FutureTask<?> task = args[0] instanceof Runnable ? new FutureTask<>((Runnable) args[0], null)
                                : new FutureTask<>((java.util.concurrent.Callable<?>) args[0]);
                        queued.add(task);
                        return task;
                    }
                    return null;
                });
        WorldStreamingState streaming = new WorldStreamingState(new WorldNode("world", 64));
        Node runtime = streaming.getRuntimeRoot();
        TerrainQuad left = tile("left", 10000, 20000);
        TerrainQuad right = tile("right", 10064, 20000);
        runtime.attachChild(left);
        runtime.attachChild(right);
        runtime.updateGeometricState();
        AppStateManager manager = new AppStateManager(app);
        WorldTerrainState first = new WorldTerrainState(streaming);
        manager.attach(first);
        try {
            await(manager, runtime, queued, () -> first.getTerrainCount() == 2 && left.findRightQuad() == right);
            assertNull(first.getProblem());
            camera.setLocation(new Vector3f(15000, 1000, 25000));
            first.forceUpdate();
            await(manager, runtime, queued, () -> anyPatchLod(left) > 0 && anyPatchLod(right) > 0);
            right.removeFromParent();
            await(manager, runtime, queued, () -> first.getTerrainCount() == 1 && left.findRightQuad() == null);
            runtime.attachChild(right);
            await(manager, runtime, queued, () -> first.getTerrainCount() == 2 && left.findRightQuad() == right);
            first.forceUpdate();
            pump(manager, runtime, queued);
            manager.detach(first);
            WorldTerrainState replacement = new WorldTerrainState(streaming);
            manager.attach(replacement);
            await(manager, runtime, queued, () -> replacement.getTerrainCount() == 2 && left.findRightQuad() == right);
            assertNull(replacement.getProblem());
            // An old retirement callback must not erase the replacement's neighbour graph.
            for (int i = 0; i < 20; i++) {
                pump(manager, runtime, queued);
                Thread.sleep(1);
            }
            assertSame(right, left.findRightQuad());
            manager.detach(replacement);
            await(manager, runtime, queued, () -> left.neighbourFinder == null && right.neighbourFinder == null);
            assertEquals(0, anyPatchLod(left));
            assertEquals(0, anyPatchLod(right));
        } finally {
            manager.cleanup();
        }
    }

    private static int anyPatchLod(TerrainQuad terrain) {
        int[] maximum = {0};
        terrain.depthFirstTraversal(spatial -> {
            if (spatial instanceof TerrainPatch) {
                maximum[0] = Math.max(maximum[0], ((TerrainPatch) spatial).getLod());
            }
        });
        return maximum[0];
    }

    private static TerrainQuad tile(String name, float x, float z) {
        TerrainQuad tile = new TerrainQuad(name, 17, 65, new float[65 * 65]);
        tile.setLocalTranslation(x, 7, z);
        tile.updateGeometricState();
        return tile;
    }

    private static void pump(AppStateManager manager, Node runtime, ConcurrentLinkedQueue<Runnable> queued) {
        Runnable task;
        while ((task = queued.poll()) != null) {
            task.run();
        }
        manager.update(0);
        runtime.updateLogicalState(0);
        runtime.updateGeometricState();
        manager.render(null);
    }

    private static void await(AppStateManager manager, Node runtime, ConcurrentLinkedQueue<Runnable> queued,
            BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        do {
            pump(manager, runtime, queued);
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(2);
        } while (System.nanoTime() < deadline);
        fail("Timed out awaiting terrain service membership/LOD");
    }
}
