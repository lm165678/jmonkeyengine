package com.jme3.scene.world;

import com.jme3.app.Application;
import com.jme3.app.state.AppStateManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.renderer.Camera;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import static org.junit.Assert.*;

/** Real async payload loads with controlled service readiness, failures and cancellation races. */
public class WorldContentLifecycleTest {
    @Test
    public void readinessBlocksResolutionUntilServicesCompleteAndReusesInactivePreparation() throws Exception {
        AtomicBoolean ready = new AtomicBoolean();
        AtomicInteger activated = new AtomicInteger();
        AtomicInteger deactivated = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        Thread sceneThread = Thread.currentThread();
        try (Fixture fixture = new Fixture()) {
            fixture.start((descriptor, content) -> {
                assertNotSame(sceneThread, Thread.currentThread());
                return new WorldContentLifecycle.Prepared() {
                    @Override
                    public void activate(WorldContent loaded) {
                        assertSame(sceneThread, Thread.currentThread());
                        assertNotNull(loaded.getParent());
                        activated.incrementAndGet();
                    }

                    @Override
                    public boolean isReady() {
                        return ready.get();
                    }

                    @Override
                    public void deactivate() {
                        assertSame(sceneThread, Thread.currentThread());
                        deactivated.incrementAndGet();
                    }

                    @Override
                    public void close() {
                        closed.incrementAndGet();
                    }
                };
            });
            fixture.until(() -> fixture.stream.getPendingServiceCount() == 1);
            assertEquals(0, fixture.stream.getActiveCount());
            assertNull(fixture.stream.findActiveContent("object"));
            assertFalse(fixture.stream.isRegionReady(0, 0, 0, 0));
            assertEquals(0, fixture.stream.getRuntimeRoot().getQuantity());
            assertEquals(Spatial.CullHint.Inherit, fixture.stream.getPreparedContents().get(0).getLocalCullHint());
            assertEquals(0, CountingControl.updates.get());
            ready.set(true);
            fixture.until(() -> fixture.stream.getActiveCount() == 1);
            assertTrue(fixture.stream.isRegionReady(0, 0, 0, 0));
            assertTrue(CountingControl.updates.get() > 0);
            assertEquals(Spatial.CullHint.Inherit, fixture.stream.findActiveContent("object").getLocalCullHint());
            fixture.stream.selectCell(1, 0);
            fixture.tick();
            assertEquals(0, fixture.stream.getActiveCount());
            assertEquals(1, deactivated.get());
            assertEquals(0, closed.get());
            fixture.stream.selectCell(0, 0);
            fixture.until(() -> fixture.stream.getActiveCount() == 1);
            assertEquals(2, activated.get());
            assertEquals(1, fixture.stream.getCompletedLoads());
            fixture.stream.selectCell(100, 100);
            fixture.tick();
            assertEquals(2, deactivated.get());
            assertEquals(1, closed.get());
            assertEquals(0, fixture.stream.getReservedBytes());
        }
        assertEquals(1, closed.get());
    }

    @Test
    public void failedActivationRollsBackVisibilityServicesAndBudgetBeforeRetry() throws Exception {
        AtomicBoolean fail = new AtomicBoolean(true);
        AtomicInteger deactivated = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        try (Fixture fixture = new Fixture()) {
            fixture.start((descriptor, content) -> new WorldContentLifecycle.Prepared() {
                @Override
                public void activate(WorldContent loaded) throws IOException {
                    if (fail.get()) {
                        throw new IOException("Intentional partial physics activation failure");
                    }
                }

                @Override
                public void deactivate() {
                    deactivated.incrementAndGet();
                }

                @Override
                public void close() {
                    closed.incrementAndGet();
                }
            });
            fixture.until(() -> fixture.stream.getFailedIds().contains("object"));
            assertEquals(1, deactivated.get());
            assertEquals(1, closed.get());
            assertEquals(0, fixture.stream.getRuntimeRoot().getQuantity());
            assertEquals(0, fixture.stream.getActiveCount());
            assertEquals(0, fixture.stream.getResidentCount());
            assertEquals(0, fixture.stream.getReservedBytes());
            fail.set(false);
            fixture.stream.retryFailed();
            fixture.until(() -> fixture.stream.getActiveCount() == 1);
            fixture.stream.setEnabled(false);
            assertEquals(2, deactivated.get());
            assertEquals(2, closed.get());
        }
        assertEquals(2, closed.get());
    }

    @Test
    public void preparationReturningAfterCancellationClosesOnceWithoutActivation() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger activated = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        try (Fixture fixture = new Fixture()) {
            fixture.start((descriptor, content) -> {
                entered.countDown();
                boolean done = false;
                while (!done) {
                    try {
                        done = release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        // Simulates native cooking that cannot be interrupted mid-operation.
                    }
                }
                return new WorldContentLifecycle.Prepared() {
                    @Override
                    public void activate(WorldContent loaded) {
                        activated.incrementAndGet();
                    }

                    @Override
                    public void close() {
                        closed.incrementAndGet();
                    }
                };
            });
            fixture.until(() -> entered.getCount() == 0);
            fixture.stream.selectCell(100, 100);
            fixture.tick();
            release.countDown();
            fixture.until(() -> closed.get() == 1);
            assertEquals(0, activated.get());
            assertEquals(0, fixture.stream.getActiveCount());
            assertEquals(0, fixture.stream.getResidentCount());
            assertEquals(0, fixture.stream.getReservedBytes());
        } finally {
            release.countDown();
        }
        assertEquals(1, closed.get());
    }

    @Test
    public void pendingActivationIsRetiredBeforeAnOldReadySignalCanPublishIt() throws Exception {
        AtomicBoolean ready = new AtomicBoolean();
        AtomicInteger deactivated = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        try (Fixture fixture = new Fixture()) {
            fixture.start((descriptor, content) -> new WorldContentLifecycle.Prepared() {
                @Override
                public boolean isReady() {
                    return ready.get();
                }

                @Override
                public void deactivate() {
                    deactivated.incrementAndGet();
                }

                @Override
                public void close() {
                    closed.incrementAndGet();
                }
            });
            fixture.until(() -> fixture.stream.getPendingServiceCount() == 1);
            fixture.stream.selectCell(100, 100);
            fixture.tick();
            ready.set(true);
            fixture.tick();
            assertEquals(0, fixture.stream.getPendingServiceCount());
            assertEquals(0, fixture.stream.getActiveCount());
            assertEquals(0, fixture.stream.getRuntimeRoot().getQuantity());
            assertEquals(1, deactivated.get());
            assertEquals(1, closed.get());
        }
    }

    @Test
    public void runtimeServicesCannotBeReplacedOrBypassedByEditorInjection() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.start((descriptor, content) -> WorldContentLifecycle.Prepared.EMPTY);
            fixture.until(() -> fixture.stream.getActiveCount() == 1);
            try {
                fixture.stream.setContentLifecycle(WorldContentLifecycle.NONE);
                fail("Live service replacement accepted");
            } catch (IllegalStateException expected) {
                assertEquals(1, fixture.stream.getActiveCount());
            }
            try {
                fixture.stream.registerPrepared(fixture.world.getObjects().get(0), new WorldContent(fixture.world.getWorldId(), "object"));
                fail("Editor injection bypassed service preparation");
            } catch (IllegalStateException expected) {
                assertEquals(1, fixture.stream.getActiveCount());
            }
        }
    }

    private static final class Fixture implements AutoCloseable {
        final Path root = Files.createTempDirectory("world-lifecycle-");
        final WorldNode world = new WorldNode("world", 256);
        final DesktopAssetManager assets = new DesktopAssetManager(false);
        final WorldStreamingState stream = new WorldStreamingState(world);
        final AppStateManager manager;

        Fixture() throws IOException {
            world.addObject(new WorldObject("object", "object.j3o", 0, 0, 16, 16));
            WorldContent content = new WorldContent(world.getWorldId(), "object");
            Node model = new Node("Model with collision data");
            model.addControl(new CountingControl());
            content.attachChild(model);
            CountingControl.updates.set(0);
            new BinaryExporter().save(content, root.resolve("object.j3o").toFile());
            assets.registerLocator(root.toString(), FileLocator.class);
            Camera camera = new Camera(32, 32);
            Application app = (Application) Proxy.newProxyInstance(Application.class.getClassLoader(), new Class<?>[]{Application.class},
                    (proxy, method, arguments) -> method.getName().equals("getAssetManager") ? assets
                            : method.getName().equals("getCamera") ? camera : null);
            manager = new AppStateManager(app);
            stream.setRadius(0);
            stream.selectCell(0, 0);
        }

        void start(WorldContentLifecycle lifecycle) {
            stream.setContentLifecycle(lifecycle);
            manager.attach(stream);
            tick();
        }

        void tick() {
            manager.update(0);
            world.updateLogicalState(.016f);
            world.updateGeometricState();
        }

        void until(BooleanSupplier ready) {
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (!ready.getAsBoolean() && System.nanoTime() < deadline) {
                tick();
                LockSupport.parkNanos(1_000_000);
            }
            assertTrue("World lifecycle test timed out", ready.getAsBoolean());
        }

        @Override
        public void close() throws IOException {
            manager.cleanup();
            Files.deleteIfExists(root.resolve("object.j3o"));
            Files.deleteIfExists(root);
        }
    }

    public static class CountingControl extends com.jme3.scene.control.AbstractControl {
        static final AtomicInteger updates = new AtomicInteger();

        @Override
        protected void controlUpdate(float tpf) {
            updates.incrementAndGet();
        }

        @Override
        protected void controlRender(com.jme3.renderer.RenderManager manager, com.jme3.renderer.ViewPort viewport) {
        }
    }
}
