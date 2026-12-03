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
import java.io.*;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.locks.LockSupport;
import org.junit.Test;
import static org.junit.Assert.*;

/** Real J3O/worker lifecycle regressions without a graphics context. */
public class WorldStreamingTest {
    private static byte[] save(com.jme3.export.Savable value) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new BinaryExporter().save(value, bytes);
        return bytes.toByteArray();
    }

    @Test
    public void negativeCellsCrossingAndOversizedObjects() {
        WorldNode world = new WorldNode("world", 256);
        WorldObject crossing = new WorldObject("house", "Objects/house.j3o", 250, 10, 270, 20);
        WorldObject large = new WorldObject("large", "Objects/large.j3o", -1e8, -1e8, 1e8, 1e8);
        world.addObject(crossing);
        world.addObject(large);
        WorldSpatialIndex index = new WorldSpatialIndex(world);
        assertEquals(-1, index.cell(-0.1));
        assertTrue(index.around(0, 0, 0).contains(crossing));
        assertTrue(index.around(1, 0, 0).contains(crossing));
        assertEquals(2, index.around(0, 0, 1).size());
        assertTrue(index.around(100, -100, 0).contains(large));
    }

    @Test
    public void entryRoundTripNeverLoadsReferencedFiles() throws IOException {
        WorldNode world = new WorldNode("entry", 512);
        world.addObject(new WorldObject("missing", "does-not-exist.j3o", 0, 0, 10, 10));
        world.attachChild(new Node("persistent"));
        WorldNode restored = (WorldNode) new BinaryImporter().load(new ByteArrayInputStream(save(world)));
        assertEquals(world.getWorldId(), restored.getWorldId());
        assertEquals(1, restored.getObjects().size());
        assertEquals(1, restored.getQuantity());
        WorldNode cloned = (WorldNode) restored.clone();
        cloned.removeObject("missing");
        assertEquals(1, restored.getObjects().size());
    }

    @Test
    public void directInternalOpenRejectedButOrdinarySceneWorks() throws IOException {
        WorldContent content = new WorldContent("world", "object");
        content.attachChild(new Node("payload"));
        assertNull("Importer must not return a partial internal object",
                new BinaryImporter().load(new ByteArrayInputStream(save(content))));
        Node ordinary = new Node("ordinary");
        ordinary.addLight(new DirectionalLight());
        Node restored = (Node) new BinaryImporter().load(new ByteArrayInputStream(save(ordinary)));
        assertEquals(1, restored.getLocalLightList().size());
    }

    @Test
    public void asyncDedupUnloadAndReloadPreserveSceneContent() throws Exception {
        Path directory = Files.createTempDirectory("world-streaming-");
        WorldNode world = new WorldNode("entry", 256);
        WorldObject object = new WorldObject("house", "house.j3o", 250, 0, 270, 20);
        world.addObject(object);
        WorldContent payload = new WorldContent(world.getWorldId(), "house");
        payload.attachChild(new Node("door"));
        payload.addLight(new DirectionalLight());
        Files.write(directory.resolve("house.j3o"), save(payload));
        DesktopAssetManager assets = new DesktopAssetManager(false);
        assets.registerLoader(BinaryImporter.class, "j3o");
        assets.registerLocator(directory.toString(), FileLocator.class);
        Node host = new Node("runtime host");
        Application app = application(assets);
        WorldStreamingState streaming = new WorldStreamingState(world, host);
        AppStateManager manager = new AppStateManager(app);
        manager.attach(streaming);
        manager.update(0);
        try {
            streaming.setRadius(0);
            streaming.selectCell(0, 0);
            awaitActive(manager, streaming, 1);
            assertEquals(1, streaming.getCompletedLoads());
            streaming.selectCell(1, 0);
            manager.update(0);
            assertEquals(1, streaming.getActiveCount());
            assertEquals(1, streaming.getCompletedLoads());
            WorldContent loaded = (WorldContent) ((Node) host.getChild(0)).getChild(0);
            assertNotNull(loaded.getChild("door"));
            assertEquals(1, loaded.getLocalLightList().size());
            streaming.selectCell(100, 100);
            manager.update(0);
            assertEquals(0, streaming.getResidentCount());
            assertEquals(0, streaming.getActiveCount());
            streaming.selectCell(0, 0);
            awaitActive(manager, streaming, 1);
            assertEquals(2, streaming.getCompletedLoads());
            assertEquals(0, world.getQuantity());
            streaming.setEnabled(false);
            assertEquals(0, host.getQuantity());
            assertEquals(0, streaming.getResidentCount());
        } finally {
            manager.cleanup();
            Files.delete(directory.resolve("house.j3o"));
            Files.delete(directory);
        }
    }

    @Test
    public void wrongOwnerNeverActivatesAndCanBeRetried() throws Exception {
        Path directory = Files.createTempDirectory("world-owner-");
        WorldNode world = new WorldNode("entry", 256);
        world.addObject(new WorldObject("id", "content.j3o", 0, 0, 1, 1));
        Files.write(directory.resolve("content.j3o"), save(new WorldContent("different-world", "id")));
        DesktopAssetManager assets = new DesktopAssetManager(false);
        assets.registerLoader(BinaryImporter.class, "j3o");
        assets.registerLocator(directory.toString(), FileLocator.class);
        Application app = application(assets);
        AppStateManager manager = new AppStateManager(app);
        WorldStreamingState streaming = new WorldStreamingState(world, new Node());
        manager.attach(streaming);
        manager.update(0);
        try {
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (streaming.getFailedIds().isEmpty() && System.nanoTime() < deadline) {
                manager.update(0);
                LockSupport.parkNanos(1_000_000);
            }
            assertTrue(streaming.getFailedIds().contains("id"));
            assertEquals(0, streaming.getActiveCount());
            Files.write(directory.resolve("content.j3o"), save(new WorldContent(world.getWorldId(), "id")));
            streaming.retryFailed();
            awaitActive(manager, streaming, 1);
        } finally {
            manager.cleanup();
            Files.delete(directory.resolve("content.j3o"));
            Files.delete(directory);
        }
    }

    private static Application application(DesktopAssetManager assets) {
        Camera camera = new Camera(64, 64);
        return (Application) Proxy.newProxyInstance(Application.class.getClassLoader(), new Class[]{Application.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getAssetManager")) {
                        return assets;
                    }
                    if (method.getName().equals("getCamera")) {
                        return camera;
                    }
                    return null;
                });
    }

    @Test
    public void copyOnWriteSaveRejectsStaleSnapshotsAndPreservesOldGeneration() throws Exception {
        Path directory = Files.createTempDirectory("world-save-");
        DesktopAssetManager assets = new DesktopAssetManager(false);
        assets.registerLoader(BinaryImporter.class, "j3o");
        assets.registerLocator(directory.toString(), FileLocator.class);
        WorldFileStore store = new WorldFileStore(assets, directory);
        WorldNode original = new WorldNode("entry", 256);
        original.addObject(new WorldObject("house", "unused.j3o", 250, 0, 270, 20));
        WorldContent first = new WorldContent(original.getWorldId(), "house");
        first.attachChild(new Node("before"));
        try {
            WorldNode version1 = store.commit("World.j3o", original, Collections.singletonMap("house", first));
            String oldKey = version1.getObjects().get(0).getAsset();
            WorldContent second = new WorldContent(original.getWorldId(), "house");
            second.attachChild(new Node("after"));
            WorldNode version2 = store.commit("World.j3o", version1, Collections.singletonMap("house", second));
            assertEquals(2, version2.getStorageVersion());
            assertNotEquals(oldKey, version2.getObjects().get(0).getAsset());
            assertNotNull(WorldContent.load(assets, oldKey, original.getWorldId(), "house").getChild("before"));
            assertNotNull(WorldContent.load(assets, version2.getObjects().get(0).getAsset(),
                    original.getWorldId(), "house").getChild("after"));
            WorldNode live = (WorldNode) version1.clone();
            WorldNode snapshot = (WorldNode) live.clone();
            live.removeObject("house");
            live.addObject(new WorldObject("house", oldKey, 1000, 1000, 1100, 1100));
            live.addObject(new WorldObject("new", "uncommitted.j3o", 0, 0, 1, 1));
            live.acceptSaved(snapshot, version2);
            assertEquals(2, live.getStorageVersion());
            assertEquals(2, live.getObjects().size());
            assertEquals(1000, live.getObjects().get(0).getMinX(), 0);
            assertEquals(version2.getObjects().get(0).getAsset(), live.getObjects().get(0).getAsset());
            assertEquals("new", live.getObjects().get(1).getId());
            byte[] committed = Files.readAllBytes(directory.resolve("World.j3o"));
            WorldContent broken = new WorldContent(original.getWorldId(), "house");
            broken.attachChild(new FailingNode());
            try {
                store.commit("World.j3o", version2, Collections.singletonMap("house", broken));
                fail("Serialization failure was ignored");
            } catch (IOException expected) {
                assertArrayEquals(committed, Files.readAllBytes(directory.resolve("World.j3o")));
            }
            try {
                store.commit("World.j3o", version1, Collections.singletonMap("house", first));
                fail("Stale editor overwrote the world");
            } catch (IOException expected) {
                assertArrayEquals(committed, Files.readAllBytes(directory.resolve("World.j3o")));
            }
            try {
                store.commit("../escape.j3o", original, Collections.emptyMap());
                fail("Escaped asset root");
            } catch (IOException expected) {
                assertArrayEquals(committed, Files.readAllBytes(directory.resolve("World.j3o")));
            }
        } finally {
            // Only files created beneath this test's fresh temporary directory.
            try (java.util.stream.Stream<Path> files = Files.walk(directory)) {
                for (Path file : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) {
                    Files.delete(file);
                }
            }
        }
    }

    private static void awaitActive(AppStateManager manager, WorldStreamingState streaming, int count) {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (streaming.getActiveCount() != count && System.nanoTime() < deadline) {
            manager.update(0);
            LockSupport.parkNanos(1_000_000);
        }
        assertEquals(streaming.getFailedIds().toString(), count, streaming.getActiveCount());
    }

    @Test
    public void manualRectanglePinsAndActivationCountBudget() throws Exception {
        WorldNode world = new WorldNode("entry", 256);
        Map<String, byte[]> data = new HashMap<>();
        for (int i = 0; i < 40; i++) {
            String id = "item-" + i;
            String key = id + ".j3o";
            double x = i < 20 ? 8 : 264;
            world.addObject(new WorldObject(id, key, x, 8, x + 1, 9));
            data.put(key, save(new WorldContent(world.getWorldId(), id)));
        }
        DesktopAssetManager assets = memoryAssets(data, null, null);
        WorldStreamingState streaming = new WorldStreamingState(world, new Node());
        streaming.selectRegion(0, 0, 1, 0);
        streaming.setResidencyBudget(64, 1024L * 1024 * 1024, 16L * 1024 * 1024);
        streaming.setActivationBudget(1, 100_000_000);
        AppStateManager manager = new AppStateManager(application(assets));
        manager.attach(streaming);
        try {
            int previous = 0;
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (streaming.getActiveCount() < 40 && System.nanoTime() < deadline) {
                manager.update(0);
                assertTrue("Exceeded activation count budget", streaming.getActiveCount() - previous <= 1);
                assertTrue("Unbounded async requests", streaming.getPendingLoadCount() <= 8);
                previous = streaming.getActiveCount();
                LockSupport.parkNanos(1_000_000);
            }
            assertEquals(40, streaming.getActiveCount());
            streaming.pinContent("item-0");
            streaming.selectCell(100, 100);
            manager.update(0);
            assertEquals(1, streaming.getActiveCount());
            assertEquals(1, streaming.getResidentCount());
            streaming.unpinContent("item-0");
            manager.update(0);
            assertEquals(0, streaming.getResidentCount());
            assertEquals(0, streaming.getActiveCount());
        } finally {
            manager.cleanup();
        }
    }

    @Test
    public void lateUninterruptibleReadsCannotActivateAfterTeleport() throws Exception {
        WorldNode world = new WorldNode("entry", 256);
        Map<String, byte[]> data = new HashMap<>();
        for (int i = 0; i < 16; i++) {
            String id = "blocked-" + i;
            world.addObject(new WorldObject(id, id + ".j3o", 0, 0, 1, 1));
            data.put(id + ".j3o", save(new WorldContent(world.getWorldId(), id)));
        }
        world.addObject(new WorldObject("destination", "destination.j3o", 25608, 25608, 25609, 25609));
        data.put("destination.j3o", save(new WorldContent(world.getWorldId(), "destination")));
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(2);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        DesktopAssetManager assets = memoryAssets(data, entered, release);
        WorldStreamingState streaming = new WorldStreamingState(world, new Node());
        AppStateManager manager = new AppStateManager(application(assets));
        manager.attach(streaming);
        try {
            manager.update(0);
            assertTrue("Workers never entered real content reads", entered.await(2, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(8, streaming.getPendingLoadCount());
            streaming.selectCell(100, 100);
            manager.update(0);
            assertEquals(0, streaming.getActiveCount());
            assertEquals(1, streaming.getResidentCount());
            release.countDown();
            awaitActive(manager, streaming, 1);
            assertEquals("destination", streaming.getRuntimeRoot().getChild(0).getName());
            assertEquals(1, streaming.getCompletedLoads());
            for (int i = 0; i < 20; i++) {
                manager.update(0);
            }
            assertEquals(1, streaming.getActiveCount());
            assertTrue(streaming.getFailedIds().isEmpty());
        } finally {
            release.countDown();
            manager.cleanup();
        }
    }

    private static DesktopAssetManager memoryAssets(Map<String, byte[]> data,
            java.util.concurrent.CountDownLatch entered, java.util.concurrent.CountDownLatch release) {
        return new DesktopAssetManager(false) {
            @Override
            public com.jme3.asset.AssetInfo locateAsset(com.jme3.asset.AssetKey<?> key) {
                byte[] bytes = data.get(key.getName());
                if (bytes == null) {
                    return null;
                }
                return new com.jme3.asset.AssetInfo(this, key) {
                    @Override
                    public InputStream openStream() {
                        if (entered != null && key.getName().startsWith("blocked-")) {
                            entered.countDown();
                            boolean interrupted = false;
                            while (release.getCount() != 0) {
                                try {
                                    release.await();
                                } catch (InterruptedException ignored) {
                                    interrupted = true;
                                }
                            }
                            if (interrupted) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        return new ByteArrayInputStream(bytes);
                    }
                };
            }
        };
    }

    public static final class FailingNode extends Node {
        @Override
        public void write(com.jme3.export.JmeExporter exporter) throws IOException {
            throw new IOException("Deliberate serialization failure");
        }
    }

    @Test
    public void incrementalWorldCreationGeneratesEachPayloadOnceAndNeverOverwritesAnEntry() throws Exception {
        Path directory = Files.createTempDirectory("world-create-");
        DesktopAssetManager assets = new DesktopAssetManager(false);
        assets.registerLocator(directory.toString(), FileLocator.class);
        WorldFileStore store = new WorldFileStore(assets, directory);
        WorldNode plan = new WorldNode("World", 1024);
        for (int z = 0; z < 8; z++) {
            for (int x = 0; x < 8; x++) {
                String id = "tile-" + x + "-" + z;
                plan.addObject(new WorldObject(id, "pending/" + id + ".j3o",
                        x * 1024, z * 1024, (x + 1) * 1024, (z + 1) * 1024));
            }
        }
        int[] calls = {0};
        try {
            WorldNode saved = store.create("World.j3o", plan, descriptor -> {
                calls[0]++;
                WorldContent content = new WorldContent(plan.getWorldId(), descriptor.getId());
                content.attachChild(new Node("generated"));
                return content;
            });
            assertEquals(64, calls[0]);
            assertEquals(64, saved.getObjects().size());
            assertEquals(0, plan.getStorageVersion());
            assertEquals(1, saved.getStorageVersion());
            assertEquals("tile-0-0", saved.getObjects().get(0).getId());
            assertEquals("tile-7-7", saved.getObjects().get(63).getId());
            assertNotNull(WorldContent.load(assets, saved.getObjects().get(63).getAsset(),
                    saved.getWorldId(), "tile-7-7").getChild("generated"));
            byte[] committed = Files.readAllBytes(directory.resolve("World.j3o"));
            try {
                store.create("World.j3o", plan, descriptor -> {
                    throw new AssertionError("Existing entry invoked the generator");
                });
                fail("World creation overwrote an existing entry");
            } catch (IOException expected) {
                assertArrayEquals(committed, Files.readAllBytes(directory.resolve("World.j3o")));
            }
            try {
                store.create("Failed.j3o", plan, descriptor -> {
                    if (descriptor.getId().equals("tile-1-0")) {
                        throw new IOException("Generation failed");
                    }
                    return new WorldContent(plan.getWorldId(), descriptor.getId());
                });
                fail("Generator failure was ignored");
            } catch (IOException expected) {
                assertFalse(Files.exists(directory.resolve("Failed.j3o")));
            }
        } finally {
            try (java.util.stream.Stream<Path> files = Files.walk(directory)) {
                for (Path file : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) {
                    Files.delete(file);
                }
            }
        }
    }

    @Test
    public void editorStartsEmptyAndReusesUndoOwnedPayloadWithoutDuplicateInstances() throws Exception {
        WorldNode world = new WorldNode("World", 256);
        world.addObject(new WorldObject("object", "object.j3o", 0, 0, 1, 1));
        Map<String, byte[]> data = Collections.singletonMap("object.j3o", save(new WorldContent(world.getWorldId(), "object")));
        WorldStreamingState streaming = new WorldStreamingState(world, new Node());
        streaming.setPreserveEditorReferences(true);
        streaming.deselectRegions();
        AppStateManager manager = new AppStateManager(application(memoryAssets(data, null, null)));
        manager.attach(streaming);
        try {
            manager.update(0);
            assertEquals(0, streaming.getResidentCount());
            assertEquals(0, streaming.getPendingLoadCount());
            streaming.selectCell(0, 0);
            awaitActive(manager, streaming, 1);
            WorldContent undoTarget = streaming.getPreparedContents().get(0);
            streaming.deselectRegions();
            manager.update(0);
            assertEquals(0, streaming.getResidentCount());
            assertEquals(0, streaming.getActiveCount());
            assertSame(undoTarget, streaming.getPreparedContents().get(0));
            undoTarget.attachChild(new Node("undo-restored"));
            streaming.selectCell(0, 0);
            awaitActive(manager, streaming, 1);
            assertSame(undoTarget, streaming.getRuntimeRoot().getChild(0));
            assertNotNull(undoTarget.getChild("undo-restored"));
            assertEquals(1, streaming.getCompletedLoads());
            streaming.setEnabled(false);
            assertTrue(streaming.getPreparedContents().isEmpty());
        } finally {
            manager.cleanup();
        }
    }

    @Test
    public void runtimeChildInheritsWorldLightingButIsNeverClonedOrSerialized() throws Exception {
        WorldNode world = new WorldNode("World", 256);
        DirectionalLight sun = new DirectionalLight();
        world.addLight(sun);
        Node authored = new Node("persistent");
        authored.addControl(new CounterControl());
        world.attachChild(authored);
        WorldRuntimeNode runtime = new WorldRuntimeNode();
        WorldContent payload = new WorldContent(world.getWorldId(), "payload");
        com.jme3.scene.Geometry geometry = new com.jme3.scene.Geometry("runtime mesh",
                new com.jme3.scene.shape.Box(1, 1, 1));
        geometry.addControl(new NeverCloneControl());
        payload.attachChild(geometry);
        runtime.attachChild(payload);
        world.attachChild(runtime);
        world.updateLogicalState(0);
        world.updateGeometricState();
        assertSame(sun, geometry.getWorldLightList().get(0));
        WorldNode clone = (WorldNode) world.clone();
        assertEquals(1, clone.getQuantity());
        clone.updateLogicalState(0);
        assertEquals(2, clone.getChild("persistent").getControl(CounterControl.class).updates);
        assertEquals(1, authored.getControl(CounterControl.class).updates);
        WorldNode restored = (WorldNode) new BinaryImporter().load(save(world));
        assertEquals(1, restored.getQuantity());
        assertEquals(1, restored.getLocalLightList().size());
        assertEquals(2, world.getQuantity());
        assertSame(world, runtime.getParent());
        assertSame(payload, runtime.getChild(0));
    }

    @Test
    public void disjointEditorRegionsAndWeakReferencesRetainOneCrossCellActor() throws Exception {
        WorldNode world = new WorldNode("World", 256);
        world.addObject(new WorldObject("shared", "shared.j3o", 0, 0, 300, 1));
        world.addObject(new WorldObject("far", "far.j3o", 25600, 25600, 25601, 25601));
        Map<String, byte[]> data = new HashMap<>();
        data.put("shared.j3o", save(new WorldContent(world.getWorldId(), "shared")));
        data.put("far.j3o", save(new WorldContent(world.getWorldId(), "far")));
        WorldObjectRef reference = (WorldObjectRef) new BinaryImporter().load(save(
                new WorldObjectRef(world.getWorldId(), "shared")));
        WorldStreamingState streaming = new WorldStreamingState(world, new Node());
        streaming.deselectRegions();
        AppStateManager manager = new AppStateManager(application(memoryAssets(data, null, null)));
        manager.attach(streaming);
        try {
            manager.update(0);
            assertNull(reference.resolve(streaming));
            streaming.addRegion(0, 0, 1, 0);
            streaming.addRegion(100, 100, 100, 100);
            awaitActive(manager, streaming, 2);
            WorldContent original = reference.resolve(streaming);
            assertNotNull(original);
            assertEquals(3, streaming.getSelectedCells().size());
            assertEquals(1, streaming.getSpatialIndex().countCell(1, 0));
            try {
                streaming.addRegion(0, 0, 64, 0);
                fail("Oversized selection was accepted");
            } catch (IllegalArgumentException expected) {
                assertEquals(3, streaming.getSelectedCells().size());
            }
            streaming.removeRegion(0, 0, 0, 0);
            manager.update(0);
            assertSame(original, reference.resolve(streaming));
            streaming.removeRegion(1, 0, 1, 0);
            manager.update(0);
            assertNull(reference.resolve(streaming));
            assertEquals(1, streaming.getActiveCount());
            assertEquals(2, streaming.getCompletedLoads());
            streaming.deselectRegions();
            manager.update(0);
            assertEquals(0, streaming.getActiveCount());
            assertTrue(streaming.getSelectedCells().isEmpty());
            assertNull(new WorldObjectRef("another-world", "far").resolve(streaming));
        } finally {
            manager.cleanup();
        }
    }

    @Test
    public void partialReadAndNestedWorldContentNeverActivate() throws Exception {
        WorldNode world = new WorldNode("world", 256);
        WorldContent broken = new WorldContent(world.getWorldId(), "broken");
        broken.attachChild(new BrokenReadNode());
        WorldContent nested = new WorldContent(world.getWorldId(), "nested");
        nested.attachChild(new WorldContent(world.getWorldId(), "another-object"));
        Map<String, byte[]> data = new HashMap<>();
        data.put("broken.j3o", save(broken));
        data.put("nested.j3o", save(nested));
        DesktopAssetManager assets = memoryAssets(data, null, null);
        for (String id : new String[]{"broken", "nested"}) {
            try {
                WorldContent.load(assets, id + ".j3o", world.getWorldId(), id);
                fail("Partially read/nested payload accepted: " + id);
            } catch (IOException expected) {
                assertNotNull(expected.getMessage());
            }
        }
    }

    public static class BrokenReadNode extends Node {
        @Override
        public void read(com.jme3.export.JmeImporter importer) throws IOException {
            super.read(importer);
            throw new IOException("Deliberate nested reader failure");
        }
    }

    @Test
    public void strictImporterRejectsNestedReadFailureAndResetsBetweenLoads() throws Exception {
        byte[] bytes = save(new ReadFailureHolder());
        BinaryImporter importer = new BinaryImporter();
        assertNotNull(importer.load(bytes));
        importer.setFailOnReadError(true);
        try {
            importer.load(bytes);
            fail("Strict importer accepted a failed nested Savable");
        } catch (IOException expected) {
            assertNotNull(expected.getCause());
        }
        assertNotNull(importer.load(save(new Node("healthy"))));
        importer.setFailOnReadError(false);
        assertNotNull(importer.load(bytes));
        WorldNode entry = new WorldNode("world", 256);
        entry.attachChild(new BrokenReadNode());
        DesktopAssetManager assets = memoryAssets(Collections.singletonMap("entry.j3o", save(entry)), null, null);
        try {
            WorldNode.load(assets, "entry.j3o");
            fail("A world entry with unreadable persistent content was accepted");
        } catch (IOException expected) {
            assertNotNull(expected.getCause());
        }
    }

    public static class ReadFailureHolder implements com.jme3.export.Savable {
        @Override
        public void write(com.jme3.export.JmeExporter exporter) throws IOException {
            exporter.getCapsule(this).write(new BrokenReadNode(), "child", null);
        }

        @Override
        public void read(com.jme3.export.JmeImporter importer) throws IOException {
            importer.getCapsule(this).readSavable("child", null);
        }
    }

    @Test
    public void estimatedBudgetsBoundResidencyAndPrioritizeActiveDemand() throws Exception {
        WorldNode world = new WorldNode("world", 256);
        world.addObject(new WorldObject("a", "a.j3o", 0, 0, 1, 1, 4));
        world.addObject(new WorldObject("large", "large.j3o", 0, 0, 1, 1, 100));
        world.addObject(new WorldObject("b", "b.j3o", 256, 0, 257, 1, 4));
        world.addObject(new WorldObject("c", "c.j3o", 512, 0, 513, 1, 4));
        Map<String, byte[]> data = new HashMap<>();
        for (WorldObject object : world.getObjects()) {
            data.put(object.getAsset(), save(new WorldContent(world.getWorldId(), object.getId())));
        }
        WorldStreamingState streaming = new WorldStreamingState(world, new Node());
        streaming.setResidencyBudget(2, 8, 4);
        streaming.selectCell(0, 0);
        AppStateManager manager = new AppStateManager(application(memoryAssets(data, null, null)));
        manager.attach(streaming);
        try {
            awaitActive(manager, streaming, 1);
            long deadline = System.nanoTime() + 5_000_000_000L;
            while ((streaming.getPendingLoadCount() != 0 || streaming.getQueuedLoadCount() != 0)
                    && System.nanoTime() < deadline) {
                manager.update(0);
                LockSupport.parkNanos(1_000_000);
            }
            assertEquals(2, streaming.getResidentCount());
            assertEquals(8, streaming.getReservedBytes());
            assertEquals(1, streaming.getBudgetLimitedCount());
            assertFalse(streaming.isOverBudget());
            streaming.selectCell(2, 0);
            manager.update(0);
            awaitActive(manager, streaming, 1);
            assertNotNull(streaming.findActiveContent("c"));
            assertNull(streaming.findActiveContent("a"));
            assertTrue(streaming.getReservedBytes() <= 8);
            assertTrue(streaming.getResidentCount() <= 2);
            streaming.setResidencyBudget(3, 128, 4);
            streaming.selectCell(0, 0);
            awaitActive(manager, streaming, 2);
            assertNotNull(streaming.findActiveContent("large"));
            assertTrue(streaming.getReservedBytes() <= 128);
            assertThrows(IllegalArgumentException.class, () -> streaming.setResidencyBudget(1, 1, 1));
            streaming.deselectRegions();
            manager.update(0);
            assertEquals(0, streaming.getReservedBytes());
            assertEquals(0, streaming.getResidentCount());
            WorldObject editor = new WorldObject("edited", "edited.j3o", 0, 0, 1, 1, 1024);
            world.addObject(editor);
            streaming.registerPrepared(editor, new WorldContent(world.getWorldId(), "edited"));
            streaming.pinContent("edited");
            manager.update(0);
            assertTrue(streaming.isOverBudget());
            assertEquals(1024, streaming.getReservedBytes());
            assertNotNull(streaming.findActiveContent("edited"));
            streaming.setEnabled(false);
            assertEquals(0, streaming.getReservedBytes());
        } finally {
            manager.cleanup();
        }
    }

    @Test
    public void metadataUpdatesDoNotReloadAndDiscardLiveChanges() throws Exception {
        WorldNode world = new WorldNode("world", 256);
        world.addObject(new WorldObject("object", "object.j3o", 0, 0, 1, 1));
        Map<String, byte[]> data = Collections.singletonMap("object.j3o", save(new WorldContent(world.getWorldId(), "object")));
        WorldStreamingState streaming = new WorldStreamingState(world, new Node());
        streaming.selectCell(0, 0);
        AppStateManager manager = new AppStateManager(application(memoryAssets(data, null, null)));
        manager.attach(streaming);
        try {
            awaitActive(manager, streaming, 1);
            WorldContent live = streaming.findActiveContent("object");
            live.setUserData("unsaved", 42);
            world.updateObjects(Collections.singletonList(new WorldObject("object", "object.j3o", 256, 0, 257, 1)));
            streaming.selectCell(1, 0);
            manager.update(0);
            assertSame(live, streaming.findActiveContent("object"));
            WorldNode snapshot = (WorldNode) world.clone();
            WorldNode saved = (WorldNode) snapshot.clone();
            saved.advanceStorageVersion();
            world.acceptSaved(snapshot, saved);
            manager.update(0);
            assertSame(live, streaming.findActiveContent("object"));
            assertEquals(Integer.valueOf(42), live.getUserData("unsaved"));
            assertEquals(1, streaming.getCompletedLoads());
        } finally {
            manager.cleanup();
        }
    }

    public static class CounterControl extends com.jme3.scene.control.AbstractControl {
        int updates;

        @Override
        protected void controlUpdate(float tpf) {
            updates++;
        }

        @Override
        protected void controlRender(com.jme3.renderer.RenderManager manager, com.jme3.renderer.ViewPort viewport) {
        }
    }

    public static final class NeverCloneControl extends CounterControl {
        @Override
        public void cloneFields(com.jme3.util.clone.Cloner cloner, Object original) {
            throw new AssertionError("A world entry clone visited its runtime-only mesh/control");
        }
    }
}
