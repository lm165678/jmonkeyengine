package com.jme3.scene.world;

import com.jme3.app.Application;
import com.jme3.app.state.AppStateManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.light.DirectionalLight;
import com.jme3.renderer.Camera;
import com.jme3.scene.Node;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import static org.junit.Assert.*;

public class WorldDistantStateTest {
    @Test
    public void optionalProxyPersistsAndContentSaveInvalidatesItsOldGeometry() throws Exception {
        try (Fixture f = new Fixture()) {
            WorldObject object = f.world.getObjects().get(0);
            assertEquals("far.j3o", object.getDistantAsset());
            Path entry = f.root.resolve("world.j3o");
            new BinaryExporter().save(f.world, entry.toFile());
            WorldNode read = (WorldNode) new BinaryImporter().load(entry.toFile());
            assertEquals("far.j3o", read.getObjects().get(0).getDistantAsset());
            assertEquals(2048, read.getObjects().get(0).getDistantResidentBytes());
            assertNull(new WorldObject("legacy", "legacy.j3o", 0, 0, 1, 1).getDistantAsset());
            WorldContent changed = new WorldContent(f.world.getWorldId(), "object");
            changed.attachChild(new Node("changed near mesh"));
            WorldNode saved = new WorldFileStore(f.assets, f.root).commit("world.j3o", f.world,
                    java.util.Collections.singletonMap("object", changed));
            assertNull(saved.getObjects().get(0).getDistantAsset());
        }
    }

    @Test
    public void pendingDetailKeepsProxyThenSwapsWithoutDoubleDrawingOrProxyControls() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start();
            f.until(() -> f.near.getPendingServiceCount() == 1 && f.far.getStreaming().getActiveCount() == 1);
            assertNull(f.near.findActiveContent("object"));
            assertNotNull(f.far.getStreaming().findActiveContent("object"));
            assertEquals(1, f.far.getStreaming().findActiveContent("object").getWorldLightList().size());
            f.ready.set(true);
            f.until(() -> f.near.getActiveCount() == 1);
            assertEquals(0, f.far.getStreaming().getActiveCount());
            assertEquals(0, f.far.getStreaming().getRuntimeRoot().getQuantity());
            assertEquals(0, f.far.getStreaming().getReservedBytes());
            f.ready.set(false);
            f.camera.setLocation(new com.jme3.math.Vector3f(600, 0, 0));
            f.until(() -> f.near.getActiveCount() == 0 && f.far.getStreaming().getActiveCount() == 1);
            assertEquals(2048, f.far.getStreaming().getReservedBytes());
            f.near.setEnabled(false);
            f.tick();
            assertEquals(0, f.far.getStreaming().getActiveCount());
            assertEquals(0, f.far.getStreaming().getReservedBytes());
        }
    }

    @Test
    public void proxyLightsAreRejectedAndBudgetFailureCannotMakeNearRegionReady() throws Exception {
        try (Fixture f = new Fixture()) {
            WorldContent invalid = new WorldContent(f.world.getWorldId(), "object");
            invalid.addLight(new DirectionalLight());
            new BinaryExporter().save(invalid, f.root.resolve("far.j3o").toFile());
            f.start();
            f.until(() -> f.far.getStreaming().getFailedIds().contains("object"));
            assertEquals(0, f.far.getStreaming().getActiveCount());
            assertEquals(0, f.far.getStreaming().getReservedBytes());
            assertFalse(f.near.isRegionReady(0, 0, 0, 0));
            WorldContent valid = new WorldContent(f.world.getWorldId(), "object");
            valid.attachChild(new Node("static proxy"));
            new BinaryExporter().save(valid, f.root.resolve("far.j3o").toFile());
            f.far.getStreaming().setResidencyBudget(1, 1024, 1024);
            f.far.getStreaming().retryFailed();
            f.until(() -> f.far.getStreaming().getBudgetLimitedCount() == 1);
            assertEquals(0, f.far.getStreaming().getReservedBytes());
            assertFalse(f.near.isRegionReady(0, 0, 0, 0));
        }
    }

    private static final class Fixture implements AutoCloseable {
        final Path root = Files.createTempDirectory("world-distant-");
        final WorldNode world = new WorldNode("world", 256);
        final DesktopAssetManager assets = new DesktopAssetManager(false);
        final Camera camera = new Camera(32, 32);
        final AtomicBoolean ready = new AtomicBoolean();
        final WorldStreamingState near = new WorldStreamingState(world);
        final WorldDistantState far = new WorldDistantState(world, near);
        final AppStateManager manager;

        Fixture() throws Exception {
            world.addObject(new WorldObject("object", "near.j3o", 0, 0, 16, 16, 4096)
                    .withDistantAsset("far.j3o", 2048));
            world.addLight(new DirectionalLight());
            for (String name : new String[]{"near", "far"}) {
                WorldContent content = new WorldContent(world.getWorldId(), "object");
                content.attachChild(new Node(name));
                new BinaryExporter().save(content, root.resolve(name + ".j3o").toFile());
            }
            assets.registerLocator(root.toString(), FileLocator.class);
            AppStateManager[] owner = new AppStateManager[1];
            Application app = (Application) Proxy.newProxyInstance(Application.class.getClassLoader(),
                    new Class<?>[]{Application.class}, (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "getAssetManager": return assets;
                            case "getCamera": return camera;
                            case "getStateManager": return owner[0];
                            default: return null;
                        }
                    });
            manager = new AppStateManager(app);
            owner[0] = manager;
            near.setRadius(0);
            near.setContentLifecycle((descriptor, content) -> new WorldContentLifecycle.Prepared() {
                @Override
                public boolean isReady() {
                    return ready.get();
                }
            });
        }

        void start() {
            manager.attach(near);
            manager.attach(far);
        }

        void tick() {
            manager.update(.016f);
            world.updateLogicalState(.016f);
            world.updateGeometricState();
            assertFalse("Near and proxy were visible in the same frame",
                    near.findActiveContent("object") != null && far.getStreaming().findActiveContent("object") != null);
        }

        void until(BooleanSupplier condition) {
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
                tick();
                LockSupport.parkNanos(1_000_000);
            }
            assertTrue("Distant tier test timed out", condition.getAsBoolean());
        }

        @Override
        public void close() throws Exception {
            manager.cleanup();
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                for (Path path : (Iterable<Path>) paths.sorted(java.util.Comparator.reverseOrder())::iterator) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }
}
