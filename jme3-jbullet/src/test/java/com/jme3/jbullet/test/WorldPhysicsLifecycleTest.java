package com.jme3.jbullet.test;

import com.jme3.app.Application;
import com.jme3.app.state.AppStateManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.bullet.BulletAppState;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.control.RigidBodyControl;
import com.jme3.bullet.world.WorldPhysicsLifecycle;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.scene.Node;
import com.jme3.scene.world.WorldContent;
import com.jme3.scene.world.WorldNode;
import com.jme3.scene.world.WorldObject;
import com.jme3.scene.world.WorldStreamingState;
import com.jme3.terrain.geomipmap.TerrainQuad;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Actual JBullet heights/model colliders, async admission gating and complete retirement. */
public class WorldPhysicsLifecycleTest {
    @Test
    public void ordinaryStateManagerShutdownReleasesReadyBodiesWithoutRequiringAnotherTick() throws Exception {
        try (Fixture fixture = new Fixture(true, false)) {
            fixture.until(() -> fixture.streaming.getActiveCount() == 2, true);
            RigidBodyControl body = fixture.streaming.findActiveContent("house").getChild(0).getControl(RigidBodyControl.class);
            fixture.shutdownAll();
            assertTrue(fixture.collisions.isDrained(), "Global shutdown queued removals into a destroyed physics space");
            assertNull(body.getPhysicsSpace(), "A retired source still references the destroyed physics space");
        }
    }

    @Test
    public void ordinaryStateManagerShutdownAlsoRetiresAdmissionsThatNeverRan() throws Exception {
        try (Fixture fixture = new Fixture(true, false)) {
            fixture.until(() -> fixture.streaming.getPendingServiceCount() == 2, false);
            fixture.shutdownAll();
            assertTrue(fixture.collisions.isDrained(), "Pending admissions leaked at shutdown");
        }
    }

    @Test
    public void terrainAndModelCollisionsBecomeReadyTogetherAndRetireWithoutGhostBodies() throws Exception {
        try (Fixture fixture = new Fixture(true, false)) {
            fixture.until(() -> fixture.streaming.getActiveCount() == 2, true);
            assertTrue(fixture.streaming.isRegionReady(0, 0, 0, 0));
            assertEquals(2, fixture.physics.getPhysicsSpace().getRigidBodyList().size());
            TerrainQuad terrain = (TerrainQuad) fixture.streaming.findActiveContent("terrain").getChild(0);
            float expectedHeight = terrain.getHeight(new Vector2f(40, 40)) + terrain.getWorldTranslation().y;
            assertEquals(expectedHeight, fixture.hitHeight(40, 40), .05f, "Heightfield pose/scale/centering differs from the rendered terrain");
            assertEquals(7, fixture.hitHeight(96, 32), .05f, "Authored model body was left at its standalone asset origin");
            assertNull(terrain.getControl(RigidBodyControl.class), "Runtime-generated collision was inserted into the persistent graph");
            fixture.streaming.selectCell(100, 100);
            fixture.frame(true);
            fixture.until(fixture.collisions::isDrained, true);
            assertEquals(0, fixture.streaming.getActiveCount());
            assertEquals(0, fixture.physics.getPhysicsSpace().getRigidBodyList().size());
            assertTrue(Float.isNaN(fixture.hitHeight(40, 40)), "Old terrain collision survived unloading");
            fixture.streaming.selectCell(0, 0);
            fixture.until(() -> fixture.streaming.getActiveCount() == 2, true);
            assertEquals(expectedHeight, fixture.hitHeight(40, 40), .05f);
            assertEquals(2, fixture.physics.getPhysicsSpace().getRigidBodyList().size());
        }
    }

    @Test
    public void noActivationOccursBeforeThePhysicsQueueRunsAndCancelledAdmissionAddsNothing() throws Exception {
        try (Fixture fixture = new Fixture(true, false)) {
            fixture.until(() -> fixture.streaming.getPendingServiceCount() == 2, false);
            assertEquals(0, fixture.streaming.getActiveCount());
            assertFalse(fixture.streaming.isRegionReady(0, 0, 0, 0));
            assertEquals(0, fixture.physics.getPhysicsSpace().getRigidBodyList().size());
            fixture.streaming.selectCell(100, 100);
            fixture.frame(false);
            fixture.frame(true);
            fixture.until(fixture.collisions::isDrained, true);
            assertEquals(0, fixture.physics.getPhysicsSpace().getRigidBodyList().size());
            assertEquals(0, fixture.collisions.getPendingOperationCount());
        }
    }

    @Test
    public void disablingAutomaticTerrainGenerationKeepsAuthoredCollisionOnly() throws Exception {
        try (Fixture fixture = new Fixture(false, false)) {
            fixture.until(() -> fixture.streaming.getActiveCount() == 2, true);
            assertEquals(1, fixture.physics.getPhysicsSpace().getRigidBodyList().size());
            assertTrue(Float.isNaN(fixture.hitHeight(40, 40)));
            assertEquals(7, fixture.hitHeight(96, 32), .05f);
        }
    }

    @Test
    public void unsupportedLocalPhysicsFailsThePayloadWithoutRegisteringItAtTheWrongOrigin() throws Exception {
        try (Fixture fixture = new Fixture(true, true)) {
            fixture.until(() -> fixture.streaming.getFailedIds().contains("house"), true);
            fixture.until(() -> fixture.streaming.getActiveCount() == 1, true);
            assertNull(fixture.streaming.findActiveContent("house"));
            assertFalse(fixture.streaming.isRegionReady(0, 0, 0, 0));
            assertEquals(1, fixture.physics.getPhysicsSpace().getRigidBodyList().size());
            assertTrue(Float.isNaN(fixture.hitHeight(96, 32)));
        }
    }


    @Test
    public void payloadJointsAreAdmittedOnceAndRemovedWithBothBodies() throws Exception {
        try (Fixture fixture = new Fixture(true, false)) {
            WorldContent content = new WorldContent(fixture.world.getWorldId(), "house");
            RigidBodyControl[] bodies = new RigidBodyControl[2];
            for (int i = 0; i < 2; i++) {
                Node object = new Node("Joint body " + i);
                object.setLocalTranslation(96 + i * 3, 10, 32);
                bodies[i] = new RigidBodyControl(new BoxCollisionShape(new Vector3f(1, 1, 1)), 1);
                object.addControl(bodies[i]);
                content.attachChild(object);
            }
            new com.jme3.bullet.joints.Point2PointJoint(bodies[0], bodies[1], new Vector3f(1.5f, 0, 0),
                    new Vector3f(-1.5f, 0, 0));
            new BinaryExporter().save(content, fixture.directory.resolve("house.j3o").toFile());
            fixture.until(() -> fixture.streaming.getActiveCount() == 2, true);
            assertEquals(3, fixture.physics.getPhysicsSpace().getRigidBodyList().size());
            assertEquals(1, fixture.physics.getPhysicsSpace().getJointList().size());
            fixture.streaming.selectCell(100, 100);
            fixture.until(fixture.collisions::isDrained, true);
            assertEquals(0, fixture.physics.getPhysicsSpace().getJointList().size());
            assertEquals(0, fixture.physics.getPhysicsSpace().getRigidBodyList().size());
        }
    }

    @Test
    public void authoredVegetationCollisionsActivateAndRetireWithTheirPayload() throws Exception {
        try (Fixture fixture = new Fixture(true, false)) {
            fixture.assets.registerLoader(com.jme3.material.plugins.J3MLoader.class, "j3m", "j3md");
            fixture.assets.registerLocator("/", com.jme3.asset.plugins.ClasspathLocator.class);
            var assets = new DesktopAssetManager(true);
            var material = new com.jme3.material.Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
            material.setBoolean("UseInstancing", true);
            var geometry = new com.jme3.scene.Geometry("Tree", new com.jme3.scene.shape.Box(2, 2, 2));
            geometry.setMaterial(material);
            var type = com.jme3.scene.vegetation.VegetationType.defaults("Tree", "Models/Tree.j3o").withCollisionEnabled(true);
            var trees = new com.jme3.scene.vegetation.VegetationInstancedNode(type, "Vegetation/Tree.j3v", 0, 0, 128);
            var placement = new Node("Tree placement");
            placement.attachChild(geometry);
            var collision = new com.jme3.scene.vegetation.VegetationCollisionNode();
            var body = new RigidBodyControl(new BoxCollisionShape(new Vector3f(2, 2, 2)), 0);
            body.setKinematic(true);
            collision.addControl(body);
            placement.attachChild(collision);
            placement.setLocalTranslation(96, 5, 32);
            trees.addInstance(placement, "tree");
            WorldContent payload = new WorldContent(fixture.world.getWorldId(), "house");
            payload.attachChild(trees);
            new BinaryExporter().save(payload, fixture.directory.resolve("house.j3o").toFile());
            fixture.until(() -> fixture.streaming.getActiveCount() == 2, true);
            assertEquals(2, fixture.physics.getPhysicsSpace().getRigidBodyList().size());
            assertEquals(7, fixture.hitHeight(96, 32), .05f);
            fixture.streaming.selectCell(100, 100);
            fixture.until(fixture.collisions::isDrained, true);
            assertEquals(0, fixture.physics.getPhysicsSpace().getRigidBodyList().size());
        }
    }

    private static final class Fixture implements AutoCloseable {
        final Path directory = Files.createTempDirectory("world-physics-");
        final DesktopAssetManager assets = new DesktopAssetManager(false);
        final WorldNode world = new WorldNode("world", 256);
        final BulletAppState physics = new BulletAppState();
        final WorldStreamingState streaming = new WorldStreamingState(world);
        final WorldPhysicsLifecycle collisions;
        final AppStateManager manager;
        private boolean terminated;

        Fixture(boolean terrainCollision, boolean localPhysics) throws IOException {
            assets.registerLocator(directory.toString(), FileLocator.class);
            float[] heights = new float[65 * 65];
            for (int z = 0; z < 65; z++) {
                for (int x = 0; x < 65; x++) {
                    heights[z * 65 + x] = x * .1f + z * .05f;
                }
            }
            TerrainQuad terrain = new TerrainQuad("Ground", 17, 65, heights);
            terrain.setLocalTranslation(32, 7, 32);
            terrain.setLocalScale(1, 2, 1);
            WorldContent ground = new WorldContent(world.getWorldId(), "terrain");
            ground.attachChild(terrain);
            new BinaryExporter().save(ground, directory.resolve("terrain.j3o").toFile());
            world.addObject(new WorldObject("terrain", "terrain.j3o", 0, 0, 64, 64));
            Node house = new Node("House collider");
            house.setLocalTranslation(96, 5, 32);
            RigidBodyControl body = new RigidBodyControl(new BoxCollisionShape(new Vector3f(2, 2, 2)), 0);
            body.setApplyPhysicsLocal(localPhysics);
            house.addControl(body);
            WorldContent object = new WorldContent(world.getWorldId(), "house");
            object.attachChild(house);
            new BinaryExporter().save(object, directory.resolve("house.j3o").toFile());
            world.addObject(new WorldObject("house", "house.j3o", 90, 28, 102, 36));
            AppStateManager[] holder = new AppStateManager[1];
            Camera camera = new Camera(64, 64);
            Application application = (Application) Proxy.newProxyInstance(Application.class.getClassLoader(), new Class<?>[]{Application.class},
                    (proxy, method, arguments) -> method.getName().equals("getAssetManager") ? assets
                            : method.getName().equals("getCamera") ? camera
                            : method.getName().equals("getStateManager") ? holder[0] : null);
            manager = new AppStateManager(application);
            holder[0] = manager;
            manager.attach(physics);
            manager.update(1f / 60);
            collisions = new WorldPhysicsLifecycle(physics, terrainCollision);
            streaming.setContentLifecycle(collisions);
            streaming.setRadius(0);
            streaming.selectCell(0, 0);
            manager.attach(streaming);
        }

        void frame(boolean stepPhysics) {
            manager.update(1f / 60);
            world.updateLogicalState(1f / 60);
            world.updateGeometricState();
            if (stepPhysics) {
                manager.render(null);
                manager.postRender();
            }
        }

        void until(BooleanSupplier condition, boolean stepPhysics) {
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
                frame(stepPhysics);
                LockSupport.parkNanos(1_000_000);
            }
            assertTrue(condition.getAsBoolean(), "World physics test timed out; failed=" + streaming.getFailedIds());
        }

        float hitHeight(float x, float z) {
            float fraction = Float.POSITIVE_INFINITY;
            for (var hit : physics.getPhysicsSpace().rayTest(new Vector3f(x, 80, z), new Vector3f(x, -80, z))) {
                fraction = Math.min(fraction, hit.getHitFraction());
            }
            return Float.isFinite(fraction) ? 80 - fraction * 160 : Float.NaN;
        }

        void shutdownAll() {
            terminated = true;
            manager.cleanup();
        }

        @Override
        public void close() throws IOException {
            if (!terminated) {
                streaming.setEnabled(false);
                until(collisions::isDrained, true);
                manager.cleanup();
            }
            Files.deleteIfExists(directory.resolve("terrain.j3o"));
            Files.deleteIfExists(directory.resolve("house.j3o"));
            Files.deleteIfExists(directory);
        }
    }
}
