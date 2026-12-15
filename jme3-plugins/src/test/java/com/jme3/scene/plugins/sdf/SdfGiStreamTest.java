package com.jme3.scene.plugins.sdf;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Renderer;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.scene.shape.Box;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class SdfGiStreamTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private Node model(float red) {
        Node root = new Node("two rooms");
        for (int i = 0; i < 2; i++) {
            Geometry part = new Geometry("room", new Box(1, 1, 1));
            part.setLocalTranslation(i * 5, 0, 0);
            part.rotate(0, .35f * i, 0);
            root.attachChild(part);
        }
        root.updateGeometricState();
        SdfVolume field = SdfGenerator.bake(root, new SdfSettings(13, 13, 13, .2f,
                SdfSettings.SignMode.UNSIGNED), null);
        field.attachTo(root);
        SurfaceBakeData data = SurfaceBakeData.prepare(root, "revision");
        data.setTriangleHash(field.getSourceGeometryHash());
        float[][] cards = new float[12][8 * 8 * 13];
        for (float[] card : cards) {
            card[0] = red;
            card[3] = 1;
        }
        data.complete(new SurfaceAttributeData(8, cards));
        data.attachTo(root);
        return root;
    }

    private DesktopAssetManager assets(Path root) {
        DesktopAssetManager assets = new DesktopAssetManager(false);
        assets.registerLocator(root.toString(), FileLocator.class);
        return assets;
    }

    private void await(SdfGiStream stream, Vector3f camera, BooleanSupplier ready) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            stream.update(camera);
            if (ready.getAsBoolean()) {
                return;
            }
            Thread.sleep(2);
        } while (System.nanoTime() < end);
        fail("Timed out. " + stream.getFailure());
    }

    @Test
    public void roundTripsDetachedMultiGeometryInstancesAndMergesExistingBakes() throws Exception {
        Path directory = folder.newFolder().toPath();
        Node first = model(.25f);
        Node parent = new Node("parent");
        parent.setLocalTranslation(-1200, 4, 600);
        parent.setLocalScale(-2, .5f, 3);
        parent.rotate(.1f, .3f, .1f);
        first.setLocalTranslation(3, 0, 0);
        parent.attachChild(first);
        parent.updateGeometricState();
        Node second = model(.25f);
        second.setLocalTranslation(-1190, 4, 600);
        second.updateGeometricState();
        SdfGiWorld index = new SdfGiWorld();
        index.add(first, directory, "GI/Chunks");
        index.add(second, directory, "GI/Chunks");
        assertEquals(index.entries().get(0).key, index.entries().get(1).key);
        index.save(directory.resolve("GI/World.j3o"));
        DesktopAssetManager assets = assets(directory);
        SdfGiWorld loaded = SdfGiWorld.load(assets, "GI/World.j3o");
        assertEquals(2, loaded.size());
        long budget = loaded.entries().get(0).bytes;
        Vector3f eye = first.getWorldTranslation();
        Renderer renderer = (Renderer) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Renderer.class}, (proxy, method, args) -> null);
        try (SdfGiStream stream = new SdfGiStream(assets, loaded, 60, budget);
                SdfGiScene scene = new SdfGiScene(.5f, 64)) {
            await(stream, eye, () -> stream.getActiveCount() == 2);
            assertEquals(0, stream.getFailedCount());
            assertEquals(budget, stream.getReservedBytes());
            Node proxies = stream.getRoot();
            assertNull(proxies.getParent());
            Spatial a = proxies.getChild(0);
            Spatial b = proxies.getChild(1);
            assertSame(a.getUserData(SdfVolume.USER_DATA_KEY), b.getUserData(SdfVolume.USER_DATA_KEY));
            assertSame(a.getUserData(SurfaceBakeData.USER_DATA_KEY), b.getUserData(SurfaceBakeData.USER_DATA_KEY));
            Spatial proxy = eye.equals(a.getWorldTranslation()) ? a : b;
            assertEquals(first.getWorldTransform(), proxy.getWorldTransform());
            assertNotNull(proxy.getWorldBound());
            assertEquals(0, ((Node) proxy).getQuantity());
            SurfaceBakeData bake = proxy.getUserData(SurfaceBakeData.USER_DATA_KEY);
            assertEquals(2, bake.getLayout().getGeometryCount());
            SurfaceBakeData original = first.getUserData(SurfaceBakeData.USER_DATA_KEY);
            assertEquals(original.getLayout().getGeometryToRoot(1), bake.getLayout().getGeometryToRoot(1));
            scene.update(parent, eye, renderer, proxies);
            assertEquals(2, scene.getInstanceCount());
            scene.update(parent, eye, renderer);
            assertEquals(1, scene.getInstanceCount());
            stream.update(Vector3f.ZERO);
            assertEquals(0, stream.getActiveCount());
            assertEquals(0, stream.getReservedBytes());
            assertEquals(1, parent.getQuantity());
        }
    }

    @Test
    public void prefetchDoesNotAttachAndSharedBatchesRespectActivationLimit() throws Exception {
        Path directory = folder.newFolder().toPath();
        SdfGiWorld index = new SdfGiWorld();
        Node model = model(.25f);
        for (int i = 0; i < 10; i++) {
            model.setLocalTranslation(0, 0, i * .1f);
            model.updateGeometricState();
            index.add(model, directory, "chunks");
        }
        SdfGiWorld.Placement first = index.entries().get(0);
        Vector3f approach = new Vector3f(first.bounds.getMin(null).x - 11, 0, 0);
        try (SdfGiStream stream = new SdfGiStream(assets(directory), index, 10, first.bytes)) {
            await(stream, approach, () -> stream.getPendingCount() == 0);
            assertEquals(0, stream.getActiveCount());
            assertEquals(first.bytes, stream.getReservedBytes());
            stream.update(Vector3f.ZERO);
            assertEquals(8, stream.getActiveCount());
            stream.update(Vector3f.ZERO);
            assertEquals(10, stream.getActiveCount());
            assertEquals(first.bytes, stream.getReservedBytes());
            stream.update(approach);
            assertEquals(0, stream.getActiveCount());
            assertEquals(first.bytes, stream.getReservedBytes());
            stream.update(approach.mult(3));
            assertEquals(0, stream.getReservedBytes());
        }
    }

    @Test
    public void corruptionIsIsolatedAndRetryRequiresValidBytes() throws Exception {
        Path directory = folder.newFolder().toPath();
        SdfGiWorld index = new SdfGiWorld();
        index.add(model(.5f), directory, "chunks");
        Path chunk = directory.resolve(index.entries().get(0).key);
        byte[] valid = Files.readAllBytes(chunk);
        byte[] corrupt = valid.clone();
        corrupt[corrupt.length / 2] ^= 12;
        Files.write(chunk, corrupt);
        try (SdfGiStream stream = new SdfGiStream(assets(directory), index, 10, 1L << 20)) {
            await(stream, Vector3f.ZERO, () -> stream.getFailedCount() == 1);
            assertTrue(stream.getFailure().contains("hash mismatch"));
            assertEquals(0, stream.getActiveCount());
            assertEquals(0, stream.getReservedBytes());
            Files.write(chunk, valid);
            stream.retryFailed();
            await(stream, Vector3f.ZERO, () -> stream.getActiveCount() == 1);
            assertEquals(0, stream.getFailedCount());
        }
        try (SdfGiStream stream = new SdfGiStream(assets(directory), index, 10, 10)) {
            stream.update(Vector3f.ZERO);
            assertEquals(1, stream.getBudgetLimitedCount());
            assertEquals(0, stream.getReservedBytes());
        }
    }

    @Test
    public void cancellationHoldsReservationAndRejectsLateTeleportResult() throws Exception {
        Path directory = folder.newFolder().toPath();
        DesktopAssetManager assets = assets(directory);
        SdfGiWorld index = new SdfGiWorld();
        index.add(model(.25f), directory, "chunks");
        Node second = model(.75f);
        Vector3f far = new Vector3f(12000, 0, -2500);
        second.setLocalTranslation(far);
        second.updateGeometricState();
        index.add(second, directory, "chunks");
        SdfGiWorld.Placement first = index.entries().get(0);
        long budget = Math.max(first.bytes, index.entries().get(1).bytes);
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        try (SdfGiStream stream = new SdfGiStream(index, 20, budget, entry -> {
            SdfGiWorld.Payload payload = SdfGiWorld.loadChunk(assets, entry);
            if (entry == first) {
                reading.countDown();
                try {
                    finish.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException stopped) {
                    interrupted.countDown();
                    try {
                        finish.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException failure) {
                        throw new IOException(failure);
                    }
                }
            }
            return payload;
        })) {
            stream.update(Vector3f.ZERO);
            assertTrue(reading.await(5, TimeUnit.SECONDS));
            stream.update(far);
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
            assertEquals(0, stream.getActiveCount());
            assertEquals(first.bytes, stream.getReservedBytes());
            finish.countDown();
            await(stream, far, () -> stream.getActiveCount() == 1);
            assertEquals(far, stream.getRoot().getChild(0).getWorldTranslation());
            assertEquals(0, stream.getFailedCount());
            assertTrue(stream.getReservedBytes() <= budget);
        } finally {
            finish.countDown();
        }
    }
}
