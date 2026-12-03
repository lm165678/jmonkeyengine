package com.jme3.scene.world;

import com.jme3.app.Application;
import com.jme3.app.state.AppStateManager;
import com.jme3.asset.AssetInfo;
import com.jme3.asset.AssetKey;
import com.jme3.asset.AssetLocator;
import com.jme3.asset.AssetManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Stress-tests scheduling limits across a64km metadata fixture. Generated tiny
 * payloads isolate scheduler complexity; this is not a65km rendered-content FPS
 * or physical JVM/GPU memory acceptance. Timing is reported, never a flaky host-speed assertion.
 */
public class WorldStreamingBudgetTest {
    @Test
    public void teleportsKeepIoResidencyAndCrossCellIdentityBounded() {
        WorldNode world = new WorldNode("64km scheduler fixture", 1024);
        for (int z = 0; z < 64; z++) {
            for (int x = 0; x < 64; x++) {
                String id = "cell-" + x + "-" + z;
                world.addObject(new WorldObject(id, "cells/" + id + ".j3o", x * 1024, z * 1024,
                        Math.nextDown((x + 1) * 1024.0), Math.nextDown((z + 1) * 1024.0), 1024 * 1024));
            }
        }
        world.addObject(new WorldObject("cross-region", "cells/cross-region.j3o", 0, 32000, 65535, 34000, 1024 * 1024));
        DesktopAssetManager assets = new DesktopAssetManager(false);
        assets.registerLocator(world.getWorldId(), GeneratedContentLocator.class);
        Camera camera = new Camera(32, 32);
        camera.setLocation(new Vector3f(2.5f * 1024, 0, 2.5f * 1024));
        Application app = (Application) Proxy.newProxyInstance(Application.class.getClassLoader(), new Class<?>[]{Application.class},
                (proxy, method, args) -> method.getName().equals("getAssetManager") ? assets
                        : method.getName().equals("getCamera") ? camera : null);
        AppStateManager manager = new AppStateManager(app);
        WorldStreamingState stream = new WorldStreamingState(world);
        stream.setResidencyBudget(16, 16L * 1024 * 1024, 1024 * 1024);
        manager.attach(stream);
        long[] maximumUpdate = {0};
        int[] maxResident = {0};
        try {
            for (int i = 0; i < 64; i++) {
                int x = 2 + i * 17 % 60;
                int z = 2 + i * 29 % 60;
                camera.setLocation(new Vector3f((x + .5f) * 1024, 0, (z + .5f) * 1024));
                for (int frame = 0; frame < 4; frame++) {
                    tick(manager, world, stream, maximumUpdate, maxResident);
                }
            }
            camera.setLocation(new Vector3f(32.5f * 1024, 0, 32.5f * 1024));
            await(() -> stream.getActiveCount() == 10 && stream.getPendingLoadCount() == 0 && stream.getQueuedLoadCount() == 0,
                    () -> tick(manager, world, stream, maximumUpdate, maxResident));
            assertTrue(stream.getBudgetLimitedCount() > 0);
            assertNotNull(stream.findActiveContent("cross-region"));
            stream.deselectRegions();
            tick(manager, world, stream, maximumUpdate, maxResident);
            assertEquals(0, stream.getResidentCount());
            assertEquals(0, stream.getActiveCount());
            assertEquals(0, stream.getReservedBytes());
            assertEquals(0, stream.getPendingLoadCount());
            assertEquals(0, stream.getQueuedLoadCount());
            stream.followCamera();
            await(() -> stream.getActiveCount() == 10,
                    () -> tick(manager, world, stream, maximumUpdate, maxResident));
            System.out.println("WORLD_STREAMING_BUDGET_PASS indexed=4097 span=65536 teleports=64 maxResident="
                    + maxResident[0] + " maxInFlight=8 reservedLimit=16777216 maxUpdateNanos=" + maximumUpdate[0]);
        } finally {
            manager.cleanup();
            assertEquals(0, stream.getReservedBytes());
        }
    }

    private static void tick(AppStateManager manager, WorldNode world, WorldStreamingState stream,
            long[] maximumUpdate, int[] maxResident) {
        long start = System.nanoTime();
        manager.update(.016f);
        maximumUpdate[0] = Math.max(maximumUpdate[0], System.nanoTime() - start);
        world.updateLogicalState(.016f);
        world.updateGeometricState();
        maxResident[0] = Math.max(maxResident[0], stream.getResidentCount());
        assertTrue(stream.getPendingLoadCount() <= 8);
        assertTrue(stream.getResidentCount() <= 16);
        assertTrue(stream.getReservedBytes() <= 16L * 1024 * 1024);
        HashSet<String> unique = new HashSet<>();
        for (Spatial child : stream.getRuntimeRoot().getChildren()) {
            assertTrue(unique.add(((WorldContent) child).getObjectId()));
        }
    }

    private static void await(BooleanSupplier ready, Runnable frame) {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!ready.getAsBoolean() && System.nanoTime() < deadline) {
            frame.run();
            LockSupport.parkNanos(1_000_000);
        }
        assertTrue("Budget fixture did not settle", ready.getAsBoolean());
    }

    public static final class GeneratedContentLocator implements AssetLocator {
        private String owner;

        @Override
        public void setRootPath(String rootPath) {
            owner = rootPath;
        }

        @Override
        public AssetInfo locate(AssetManager manager, AssetKey key) {
            if (!key.getName().startsWith("cells/") || !key.getName().endsWith(".j3o")) {
                return null;
            }
            return new AssetInfo(manager, key) {
                @Override
                public java.io.InputStream openStream() {
                    String id = key.getName().substring(6, key.getName().length() - 4);
                    WorldContent content = new WorldContent(owner, id);
                    content.attachChild(new Node("Detached scheduling fixture"));
                    try {
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                        new BinaryExporter().save(content, bytes);
                        return new ByteArrayInputStream(bytes.toByteArray());
                    } catch (java.io.IOException failure) {
                        throw new com.jme3.asset.AssetLoadException("Cannot generate world scheduling fixture", failure);
                    }
                }
            };
        }
    }
}
