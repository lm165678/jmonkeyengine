package com.jme3.scene.plugins.sdf;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Box;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.Texture3D;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class SdfGiSceneTest {
    @Test
    public void probeBindingsPreserveShaderInputsButSurfaceEditsInvalidateThem() {
        Material material = new Material(new DesktopAssetManager(true), "Common/MatDefs/Light/Lighting.j3md");
        material.setColor("Diffuse", ColorRGBA.White.clone());
        material.setTexture("DiffuseMap", new Texture2D(2, 2, Image.Format.RGBA8));
        var inputs = new SdfGiShaderVoxels.SurfaceInputs(material);
        for (int i = 0; i < 3; i++) {
            material.setBoolean("GiEnabled", true);
            material.setInt("GiVolumeCount", i);
            material.setTexture("GiIrradiance", new Texture2D(2, 2, Image.Format.RGBA8));
            assertTrue(inputs.matches(material));
            material.clearParam("GiIrradiance");
            material.setBoolean("GiEnabled", false);
            assertTrue(inputs.matches(material));
        }
        material.setColor("Diffuse", ColorRGBA.Red);
        assertFalse(inputs.matches(material));

        inputs = new SdfGiShaderVoxels.SurfaceInputs(material);
        material.setTexture("DiffuseMap", new Texture2D(2, 2, Image.Format.RGBA8));
        assertFalse(inputs.matches(material));

        inputs = new SdfGiShaderVoxels.SurfaceInputs(material);
        material.setFloat("AlphaDiscardThreshold", 0.4f);
        assertFalse(inputs.matches(material));
        inputs = new SdfGiShaderVoxels.SurfaceInputs(material);
        material.setFloat("AlphaDiscardThreshold", 0.6f);
        assertFalse(inputs.matches(material));
        inputs = new SdfGiShaderVoxels.SurfaceInputs(material);
        material.clearParam("AlphaDiscardThreshold");
        assertFalse(inputs.matches(material));
    }

    @Test
    public void sameAlbedoWithDifferentDirectLightConventionInvalidatesMesh() {
        DesktopAssetManager assets = new DesktopAssetManager(true);
        Geometry geometry = new Geometry("mesh", new Box(1f, 1f, 1f));
        Material phong = new Material(assets, "Common/MatDefs/Light/Lighting.j3md");
        phong.setColor("Diffuse", ColorRGBA.White);
        geometry.setMaterial(phong);
        geometry.updateGeometricState();
        SdfGiVoxels.MeshInput snapshot = new SdfGiVoxels.MeshInput(geometry);
        float[] scratch = new float[3];
        assertTrue(snapshot.matches(geometry, scratch));
        Material pbr = new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md");
        pbr.setColor("BaseColor", ColorRGBA.White);
        geometry.setMaterial(pbr);
        assertFalse(snapshot.matches(geometry, scratch));
    }

    @Test
    public void meshSnapshotIgnoresUnrelatedParametersButTracksRasterInputs() {
        Geometry geometry = new Geometry("mesh", new Box(1f, 1f, 1f));
        Material material = new Material(new DesktopAssetManager(true), "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", ColorRGBA.Red);
        geometry.setMaterial(material);
        geometry.updateGeometricState();
        SdfGiVoxels.MeshInput snapshot = new SdfGiVoxels.MeshInput(geometry);
        float[] scratch = new float[3];
        material.setBoolean("VertexColor", true);
        assertTrue(snapshot.matches(geometry, scratch));
        material.setColor("Color", ColorRGBA.Blue);
        assertFalse(snapshot.matches(geometry, scratch));
        material.setColor("Color", ColorRGBA.Red);
        geometry.setLocalTranslation(0f, 1f, 0f);
        geometry.updateGeometricState();
        assertFalse(snapshot.matches(geometry, scratch));
        geometry.setLocalTranslation(0f, 0f, 0f);
        geometry.updateGeometricState();
        assertTrue(snapshot.matches(geometry, scratch));
        VertexBuffer positions = geometry.getMesh().getBuffer(VertexBuffer.Type.Position);
        positions.updateData(positions.getData());
        assertFalse(snapshot.matches(geometry, scratch));
    }

    @Test
    public void skyUpdatesLeaveTheOpaqueVoxelSnapshotIntact() {
        Node root = new Node();
        Geometry sky = new Geometry("sky", new Box(1f, 1f, 1f));
        sky.setQueueBucket(RenderQueue.Bucket.Sky);
        root.attachChild(sky);
        root.updateGeometricState();
        try (SurfaceSceneIndex index = new SurfaceSceneIndex(root, 16f, null)) {
            sky.setShadowMode(RenderQueue.ShadowMode.Off);
            index.synchronize();
            assertEquals(0, index.getVisitedNodeCount());
            assertTrue(index.query(Vector3f.ZERO, 4f).isEmpty());
            sky.setQueueBucket(RenderQueue.Bucket.Opaque);
            index.synchronize();
            assertEquals(List.of(sky), index.query(Vector3f.ZERO, 4f));
            sky.setQueueBucket(RenderQueue.Bucket.Sky);
            index.synchronize();
            assertTrue(index.query(Vector3f.ZERO, 4f).isEmpty());
        }
    }

    @Test
    public void compactProbeFitIsBoundedAndIndependentOfGridResolution() {
        Vector3f lower = new Vector3f(-3f, 1f, 0f);
        Vector3f upper = new Vector3f(3f, 7f, 6f);
        SDFGISettings options = new SDFGISettings();
        options.setBaseProbeSpacing(1f);
        options.setGpuDistanceField(true);
        options.setSharedVoxelization(false);
        for (int size : new int[]{64, 128}) {
            options.setGpuGridSize(size);
            options.setMinCellSize(16f / size);
            float pitch = SdfGiScene.cpuCellSize(options);
            assertEquals(0.25f, pitch, 0f);
            Vector3f eye = new Vector3f(0f, 4f, -13f);
            SdfGiScene.fitProbeCenter(eye, lower, upper, 1f, pitch);
            assertEquals(new Vector3f(0f, 4f, 2.5f), eye);
            eye.z = -50f;
            SdfGiScene.fitProbeCenter(eye, lower, upper, 1f, pitch);
            assertEquals(-34f, eye.z, 0f);
            SdfGiScene.fitProbeCenter(eye, lower, new Vector3f(6f, 7f, 6f), 1f, pitch);
            assertEquals(-34f, eye.z, 0f);
        }
    }

    @Test
    public void independentVoxelizationKeepsFourToEightCellsPerProbeInterval() {
        for (float spacing : new float[]{0.5f, 1f, 1.5f, 2f, 4f}) {
            float pitch = SdfGiScene.sceneCellSize(spacing, true);
            assertTrue(pitch >= spacing / 8f && pitch <= spacing / 4f);
            if (spacing >= 1f && spacing <= 2f) {
                assertEquals(0.25f, pitch, 0f);
            }
            assertEquals(spacing * 0.5f, SdfGiScene.sceneCellSize(spacing, false), 0f);
        }
    }

    @Test
    public void compactSurfacesKeepTheirHaloAndNestedScrollWindows() {
        assertEquals(-11f, SdfGiVoxels.fittedOrigin(-12f, 0.25f, -2.8f, 2.8f, 64), 0f);
        assertEquals(-20f, SdfGiVoxels.fittedOrigin(8f, 1f, -108f, -30f, 64), 0f);
        for (int size : new int[]{64, 128}) {
            float offset = size / 2f - 4f;
            float farCell = 4f * size / 64f;
            for (int eye = -2 * size; eye <= 2 * size; eye++) {
                float fine = SdfGiVoxels.fittedOrigin(eye, 1f, -10f, 10f, size);
                float middle = SdfGiVoxels.enclosingOrigin(eye, 2f, fine, -10f, 10f, size);
                float outer = ((float) Math.floor(eye / farCell) - 32f) * farCell;
                assertTrue(middle <= fine && fine + size - 1 <= middle + 2 * (size - 1));
                assertTrue(outer <= middle && middle + 2 * (size - 1) <= outer + 63f * farCell);
                assertTrue(middle < eye && eye < middle + 2 * (size - 1));
                assertEquals(0f, (fine + offset) % 8f, 0f);
                assertEquals(0f, (middle + 2f * offset) % 16f, 0f);
            }
        }
    }

    @Test
    public void secondGridKeepsTheBackWallAfterItLeavesTheFineGrid() {
        for (float direction : new float[]{-1f, 1f}) {
            float eye = -18.2f * direction;
            float low = Math.min(0f, 5.6f * direction);
            float high = Math.max(0f, 5.6f * direction);
            float fine = SdfGiVoxels.fittedOrigin(eye, 0.125f, low, high, 128);
            float middle = SdfGiVoxels.enclosingOrigin(eye, 0.25f, fine, low, high, 128);
            assertTrue(fine > low || fine + 127 * 0.125f < high);
            assertTrue(middle <= low - 7 * 0.25f && middle + 120 * 0.25f >= high);
            assertTrue(middle <= fine && middle + 127 * 0.25f >= fine + 127 * 0.125f);
        }
    }

    @Test
    public void independentGridPitchDoublesThroughTheCpuFarField() {
        Node root = new Node();
        root.updateGeometricState();
        try (SdfGiScene scene = new SdfGiScene(SdfGiScene.sceneCellSize(2f, true), 64)) {
            scene.update(root, Vector3f.ZERO, new Imports().renderer());
            assertEquals(0.25f, scene.grids()[0].w, 0f);
            assertEquals(0.5f, scene.grids()[1].w, 0f);
            assertEquals(1f, scene.grids()[2].w, 0f);
        }
    }

    // Simulate renderer-owned imports. Never assign a GL id or clear the GL flag.
    private static final class Imports {
        final List<Float> red = new ArrayList<>();
        int volumeUpdates;
        int retired;
        Texture3D watched;
        float[] gpu;
        boolean unsupported;

        Renderer renderer() {
            return (Renderer) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Renderer.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "setTexture":
                                if (watched != null && args[1] == watched) {
                                    FloatBuffer source = watched.getImage().getData(0).asFloatBuffer();
                                    gpu = new float[source.remaining()];
                                    source.get(gpu);
                                }
                                break;
                            case "modifyTexture":
                                Image tile = (Image) args[1];
                                assertEquals(0, args[4]);
                                assertEquals(0, args[5]);
                                assertEquals(tile.getWidth(), args[6]);
                                assertEquals(tile.getHeight(), args[7]);
                                if (tile.getFormat() == Image.Format.RGBA16F) {
                                    red.add(FastMath.convertHalfToFloat(tile.getData(0).getShort(0)));
                                }
                                break;
                            case "updateTexture3DRegion":
                                volumeUpdates++;
                                if (unsupported) {
                                    throw new UnsupportedOperationException();
                                }
                                if (args[0] == watched) {
                                    int side = watched.getImage().getWidth();
                                    FloatBuffer source = ((ByteBuffer) args[7]).asFloatBuffer();
                                    for (int z = 0; z < (int) args[6]; z++) {
                                        for (int y = 0; y < (int) args[5]; y++) {
                                            int row = (int) args[1] + side * ((int) args[2] + y
                                                    + side * ((int) args[3] + z));
                                            source.get(gpu, row, (int) args[4]);
                                        }
                                    }
                                    assertFalse(source.hasRemaining());
                                }
                                break;
                            case "deleteImage":
                                retired++;
                                break;
                            default:
                                break;
                        }
                        return null;
                    });
        }
    }

    private Geometry box(float red) {
        Geometry model = new Geometry("Baked", new Box(1, 1, 1));
        SdfVolume field = SdfGenerator.bake(model,
                new SdfSettings(13, 13, 13, .2f, SdfSettings.SignMode.UNSIGNED), null);
        field.attachTo(model);
        SurfaceBakeData data = SurfaceBakeData.prepare(model, "revision");
        data.setTriangleHash(field.getSourceGeometryHash());
        float[][] cards = new float[6][8 * 8 * 13];
        for (float[] card : cards) {
            for (int i = 0; i < 64; i++) {
                card[i * 4] = red;
                card[i * 4 + 3] = 1;
                card[64 * 4 + i * 4] = 1;
                card[64 * 12 + i] = .25f;
            }
        }
        data.complete(new SurfaceAttributeData(8, cards));
        data.attachTo(model);
        return model;
    }

    @Test
    public void localMeshFallbackTracksCardMembershipWithoutMutatingRequests() {
        Node root = new Node();
        Geometry spawn = new Geometry("Spawn", new Box(1, 1, 1));
        Geometry baked = box(.25f);
        Renderer renderer = new Imports().renderer();
        SDFGISettings options = new SDFGISettings();
        options.setSurfaceCards(true);
        options.setFarField(true);
        try (SdfGiScene scene = new SdfGiScene(.5f, 64)) {
            root.attachChild(spawn);
            root.updateGeometricState();
            scene.index(root, Vector3f.ZERO, renderer, null, options);
            assertTrue(scene.needsMeshAttributes());
            root.attachChild(baked);
            root.updateGeometricState();
            scene.index(root, Vector3f.ZERO, renderer, null, options);
            assertTrue(scene.needsMeshAttributes());
            assertTrue(scene.wasReplaced());
            spawn.removeFromParent();
            root.updateGeometricState();
            scene.index(root, Vector3f.ZERO, renderer, null, options);
            assertFalse(scene.needsMeshAttributes());
            root.attachChild(spawn);
            root.updateGeometricState();
            scene.index(root, Vector3f.ZERO, renderer, null, options);
            assertTrue(scene.needsMeshAttributes());
            assertTrue(options.isSurfaceCards());
            assertTrue(options.isFarField());
            assertTrue(options.isAsyncFarField());
        }
    }

    @Test
    public void invalidateHistoryOnSamePositionSceneSwapButNotDuringRigidMotion() {
        Node root = new Node();
        Geometry first = box(.25f);
        root.attachChild(first);
        root.updateGeometricState();
        Renderer renderer = new Imports().renderer();
        try (SdfGiScene scene = new SdfGiScene(.5f, 64)) {
            scene.update(root, Vector3f.ZERO, renderer);
            assertFalse(scene.wasReplaced());
            first.move(1, 0, 0);
            root.updateGeometricState();
            scene.update(root, Vector3f.ZERO, renderer);
            assertFalse(scene.wasReplaced());
            root.detachAllChildren();
            root.attachChild(box(.75f));
            root.updateGeometricState();
            scene.update(root, Vector3f.ZERO, renderer);
            assertTrue(scene.wasReplaced());
            scene.update(root, Vector3f.ZERO, renderer);
            assertFalse(scene.wasReplaced());
        }
    }

    @Test
    public void updatesImportedRegionsAndRetiresAllTexturesEvenWithoutGlIds() {
        Node root = new Node();
        Geometry first = box(.25f);
        root.attachChild(first);
        Geometry second = box(.75f);
        second.setLocalTranslation(3000, 0, 0);
        root.attachChild(second);
        root.updateGeometricState();
        Imports imports = new Imports();
        Renderer renderer = imports.renderer();
        try (SdfGiScene scene = new SdfGiScene(.5f, 64)) {
            scene.update(root, Vector3f.ZERO, renderer);
            assertEquals(1, scene.getInstanceCount());
            assertEquals(4, scene.getResidentCardCount());
            assertEquals(2, scene.getMissingCardCount());
            scene.update(root, Vector3f.ZERO, renderer);
            assertEquals(6, scene.getResidentCardCount());
            assertTrue(imports.red.contains(.25f));
            scene.update(root, Vector3f.ZERO, renderer);
            assertEquals(0, scene.getUploadedBytes());
            assertEquals(0, scene.getUpdatedVoxelCount());
            first.move(1, 0, 0);
            root.updateGeometricState();
            scene.update(root, Vector3f.ZERO, renderer);
            assertTrue(imports.volumeUpdates > 0);
            imports.red.clear();
            scene.update(root, second.getWorldTranslation(), renderer);
            assertEquals(1, scene.getInstanceCount());
            assertEquals(4, scene.getResidentCardCount());
            assertTrue(imports.red.contains(.75f));
            assertFalse(imports.red.contains(.25f));
        }
        assertEquals(9, imports.retired);
    }

    @Test
    public void candidateProjectionUsesRelativeCoordinatesAndEvictsMismatchedData() {
        Node root = new Node();
        Geometry model = box(.25f);
        model.setLocalTranslation(-12000, 25, 8300);
        model.setLocalScale(-2, .5f, 3);
        model.rotate(.25f, .5f, 0);
        root.attachChild(model);
        root.updateGeometricState();
        Vector3f eye = model.getWorldTranslation();
        Imports imports = new Imports();
        Renderer renderer = imports.renderer();
        Material material = new Material(new DesktopAssetManager(true), "Common/MatDefs/SdfGi/Update.j3md");
        try (SdfGiScene scene = new SdfGiScene(.5f, 64)) {
            scene.update(root, eye, renderer);
            scene.bind(material);
            Vector4f grid = material.getParamValue("SdfGrid2");
            Vector3f p = model.localToWorld(Vector3f.UNIT_X, null).subtractLocal(grid.x, grid.y, grid.z);
            Texture2D texture = material.getParamValue("SdfTable");
            FloatBuffer data = texture.getImage().getData(0).asFloatBuffer();
            int x = (int) (p.x / (4 * grid.w));
            int y = (int) (p.y / (4 * grid.w));
            int z = (int) (p.z / (4 * grid.w));
            int record = (int) data.get(8 * (x + 16 * (y + 16 * z))) & 65535;
            assertTrue(record > 0);
            assertTrue(data.get(4 * (record + 5)) >= 0);
            assertTrue(data.get(4 * (record + 10) + 2) > 0);
            SurfaceBakeData bake = model.getUserData(SurfaceBakeData.USER_DATA_KEY);
            Vector3f uv = bake.getLayout().project(0, Vector3f.UNIT_X);
            for (int i = 0; i < 3; i++) {
                int row = 4 * (record + 11 + i);
                float clip = data.get(row) * p.x + data.get(row + 1) * p.y
                        + data.get(row + 2) * p.z + data.get(row + 3);
                assertEquals(uv.get(i), .5f * (clip + 1), .002f);
            }
            bake.setTriangleHash("incompatible");
            scene.update(root, eye, renderer);
            assertEquals(0, scene.getResidentCardCount());
            assertEquals(1, scene.getInstanceCount());
            assertEquals(0, data.get(4 * (record + 10) + 2), 0);
        }
    }

    @Test
    public void ringScrollUploadsOnlyExposedSlabsAndMatchesLinearRecomposition() {
        Node root = new Node();
        Geometry moving = box(.25f);
        root.attachChild(moving);
        Geometry fixed = box(.5f);
        fixed.setLocalTranslation(6, -2, 1);
        root.attachChild(fixed);
        root.updateGeometricState();
        Imports imports = new Imports();
        Renderer renderer = imports.renderer();
        Vector3f camera = new Vector3f();
        int side = 32;
        try (GlobalDistanceField ring = new GlobalDistanceField(side, 1, .5f, true)) {
            imports.watched = ring.getTexture(0);
            ring.update(root, camera, renderer);
            assertEquals(side * side * side * 4L, ring.getUploadedBytes());
            camera.x = .5f;
            ring.update(root, camera, renderer);
            assertEquals(side * side, ring.getUpdatedVoxelCount());
            assertEquals(side * side * 4L, ring.getUploadedBytes());
            assertEquals(1, imports.volumeUpdates);
            assertRing(root, camera, ring, imports.gpu);
            camera.set(7.5f, 4f, -6.5f);
            ring.update(root, camera, renderer);
            assertRing(root, camera, ring, imports.gpu);
            camera.set(9f, 3f, -9f);
            moving.setLocalTranslation(4, -1, -3);
            root.updateGeometricState();
            ring.update(root, camera, renderer);
            assertRing(root, camera, ring, imports.gpu);
            camera.set(7f, 1f, -7f);
            ring.update(root, camera, renderer);
            assertRing(root, camera, ring, imports.gpu);
            imports.unsupported = true;
            camera.x += .5f;
            ring.update(root, camera, renderer);
            assertEquals(ring.getTextureBytes(), ring.getUploadedBytes());
            assertRing(root, camera, ring, imports.gpu);
            imports.unsupported = false;
            camera.set(-2000, -20, 10);
            ring.update(root, camera, renderer);
            assertEquals(ring.getTextureBytes(), ring.getUploadedBytes());
            assertRing(root, camera, ring, imports.gpu);
        }
    }

    private void assertRing(Node root, Vector3f camera, GlobalDistanceField ring, float[] gpu) {
        int side = ring.getResolution();
        int mask = side - 1;
        float step = ring.getCellSize(0);
        Vector3f start = ring.getMin(0).divideLocal(step);
        try (GlobalDistanceField linear = new GlobalDistanceField(side, 1, step)) {
            linear.update(root, camera);
            for (int z = 0; z < side; z++) {
                for (int y = 0; y < side; y++) {
                    for (int x = 0; x < side; x++) {
                        int px = ((int) start.x + x) & mask;
                        int py = ((int) start.y + y) & mask;
                        int pz = ((int) start.z + z) & mask;
                        float expected = linear.getDistance(0, x, y, z);
                        assertEquals(expected, ring.getDistance(0, x, y, z), 1e-5f);
                        assertEquals(expected, gpu[px + side * (py + side * pz)], 1e-5f);
                    }
                }
            }
        }
    }

    @Test
    public void incrementalFacesAndShortScrollReuseOnlyContainedUnchangedRecords() {
        Geometry model = box(.25f);
        model.updateGeometricState();
        List<Spatial> ordered = List.of(model);
        SdfGiTable table = new SdfGiTable();
        SdfGiLocalPool local = new SdfGiLocalPool();
        Vector3f anchor = new Vector3f(-64, -64, -64);
        try (SurfaceAttributeAtlas atlas = new SurfaceAttributeAtlas(64, 224, 4, true)) {
            atlas.update(model, Vector3f.ZERO);
            assertTrue(table.rebuild(ordered, atlas, local, anchor, 2) > 0);
            FloatBuffer data = table.texture.getImage().getData(0).asFloatBuffer();
            int face4 = 4 * (8192 + 10 + 4 * 4);
            assertEquals(0f, data.get(face4 + 2), 0);
            atlas.update(model, Vector3f.ZERO);
            anchor.x += 2;
            assertTrue(table.rebuild(ordered, atlas, local, anchor, 2) > 0);
            assertEquals(new Vector3f(2, 0, 0), table.offset);
            assertTrue(data.get(face4 + 2) > 0);
            int mask = 0;
            for (int i = 0; i < 16 * 16 * 16 * 8; i += 8) {
                mask |= ((int) data.get(i)) >>> 16;
                assertEquals(0f, data.get(i + 1), 0);
            }
            assertEquals(63, mask);
            anchor.x += 2;
            assertEquals(0, table.rebuild(ordered, atlas, local, anchor, 2));
            assertEquals(new Vector3f(4, 0, 0), table.offset);
            anchor.x += 2;
            assertTrue(table.rebuild(ordered, atlas, local, anchor, 2) > 0);
            assertEquals(Vector3f.ZERO, table.offset);
            assertTrue(table.rebuild(ordered, atlas, local, anchor, 2, true) > 0);
            assertEquals(0, table.rebuild(ordered, atlas, local, anchor, 2, true));
            anchor.x += 16;
            assertEquals(0, table.rebuild(ordered, atlas, local, anchor, 2, true));
            assertEquals(new Vector3f(16, 0, 0), table.offset);
            anchor.x += 2;
            assertTrue(table.rebuild(ordered, atlas, local, anchor, 2, true) > 0);
            assertEquals(Vector3f.ZERO, table.offset);
            assertTrue(table.rebuild(ordered, atlas, local, anchor, 2) > 0);
            model.setLocalTranslation(anchor.x, 0, 0);
            model.updateGeometricState();
            assertTrue(table.rebuild(ordered, atlas, local, anchor, 2) > 0);
            // Part of the asset was clipped. A new slab can contain new faces.
            anchor.x -= 2;
            assertTrue(table.rebuild(ordered, atlas, local, anchor, 2) > 0);
            assertEquals(Vector3f.ZERO, table.offset);
        }
    }

    @Test
    public void disjointCardPixelsSeparateCoincidentBuildingBounds() {
        Node model = new Node("building");
        int geometries = 25;
        int resolution = 16;
        int count = resolution * resolution;
        float[][] cards = new float[geometries * 6][count * 13];
        for (int i = 0; i < geometries; i++) {
            model.attachChild(new Geometry("room" + i, new Box(12, 12, 12)));
            // Same building-scale AABB, different occupied portion of face 0.
            int pixel = 1 + (i % 5) * 3 + resolution * (1 + (i / 5) * 3);
            float[] face = cards[i * 6];
            face[pixel * 4 + 3] = 1f;
            face[count * 4 + pixel * 4] = 1f;
            face[count * 12 + pixel] = .25f;
        }
        model.updateGeometricState();
        SdfVolume field = SdfGenerator.bake(model,
                new SdfSettings(13, 13, 13, .2f, SdfSettings.SignMode.UNSIGNED), null);
        field.attachTo(model);
        SurfaceBakeData bake = SurfaceBakeData.prepare(model, "revision");
        bake.setTriangleHash(field.getSourceGeometryHash());
        bake.complete(new SurfaceAttributeData(resolution, cards));
        bake.attachTo(model);
        SdfGiTable table = new SdfGiTable();
        Vector3f anchor = new Vector3f(-32, -32, -32);
        try (SurfaceAttributeAtlas atlas = new SurfaceAttributeAtlas(256, 224, cards.length, true)) {
            atlas.update(model, Vector3f.ZERO);
            assertEquals(cards.length, atlas.getResidentCardCount());
            table.rebuild(List.of(model), atlas, new SdfGiLocalPool(), anchor, 1f);
            assertEquals(0, table.overflow);
            FloatBuffer data = table.texture.getImage().getData(0).asFloatBuffer();
            for (int i = 0; i < geometries; i++) {
                Vector3f clip = new Vector3f((1.5f + i % 5 * 3) / 8f - 1f,
                        (1.5f + i / 5 * 3) / 8f - 1f, -.5f);
                Vector3f point = atlas.getWorldToCard(model, i * 6).invert().mult(clip);
                point.subtractLocal(anchor).divideLocal(4f);
                int base = 8 * ((int) point.x + 16 * ((int) point.y + 16 * (int) point.z));
                boolean found = false;
                for (int j = 0; j < 8; j++) {
                    int entry = (int) data.get(base + j);
                    if ((entry & 65535) == 8192 + 36 * i) {
                        assertEquals(1, entry >>> 16);
                        found = true;
                    }
                }
                assertTrue("missing room " + i, found);
            }
        }
    }

    @Test
    public void denseBrickSubdividesAndRetainsAllSeparatedGeometries() {
        List<Spatial> ordered = new ArrayList<>();
        Node root = new Node();
        Geometry source = box(.25f);
        for (int i = 0; i < 25; i++) {
            Geometry model = source.clone(false);
            model.setUserData(SdfVolume.USER_DATA_KEY, source.getUserData(SdfVolume.USER_DATA_KEY));
            model.setUserData(SurfaceBakeData.USER_DATA_KEY, source.getUserData(SurfaceBakeData.USER_DATA_KEY));
            model.setLocalTranslation(.8f + i % 5 * 1.5f, .8f + i / 5 * 1.5f, 3f);
            model.setLocalScale(.08f);
            root.attachChild(model);
            ordered.add(model);
        }
        root.updateGeometricState();
        SdfGiTable table = new SdfGiTable();
        SdfGiLocalPool local = new SdfGiLocalPool();
        Vector3f anchor = new Vector3f(-64, -64, -64);
        try (SurfaceAttributeAtlas atlas = new SurfaceAttributeAtlas(64, 224, 6, true)) {
            atlas.update(root, Vector3f.ZERO);
            table.rebuild(ordered, atlas, local, anchor, 2);
            assertEquals(0, table.overflow);
            FloatBuffer data = table.texture.getImage().getData(0).asFloatBuffer();
            int base = (8 + 16 * (8 + 16 * 8)) * 8;
            assertTrue(data.get(base) < 0);
            for (int i = 0; i < ordered.size(); i++) {
                Vector3f p = ordered.get(i).getWorldTranslation().divide(8);
                int leaf = base;
                for (int depth = 0; depth < 3 && data.get(leaf) < 0; depth++) {
                    p.multLocal(2);
                    Vector3f child = new Vector3f((int) p.x, (int) p.y, (int) p.z);
                    int index = (int) (child.x + 2 * child.y + 4 * child.z);
                    leaf = -(int) data.get(leaf) * 4 + index * 8;
                    p.subtractLocal(child);
                }
                boolean found = false;
                for (int j = 0; j < 8; j++) {
                    found |= (int) data.get(leaf + j) == 8192 + 36 * i;
                }
                assertTrue("missing geometry " + i, found);
            }
            for (Spatial model : ordered) {
                model.setLocalTranslation(3, 3, 3);
            }
            root.updateGeometricState();
            table.rebuild(ordered.subList(0, 24), atlas, local, anchor, 2);
            assertEquals(0, table.overflow);
            int leaf = base;
            Vector3f p = new Vector3f(3f / 8f, 3f / 8f, 3f / 8f);
            for (int depth = 0; depth < 3 && data.get(leaf) < 0 && data.get(leaf) > -65536; depth++) {
                p.multLocal(2);
                Vector3f child = new Vector3f((int) p.x, (int) p.y, (int) p.z);
                int index = (int) (child.x + 2 * child.y + 4 * child.z);
                leaf = -(int) data.get(leaf) * 4 + index * 8;
                p.subtractLocal(child);
            }
            assertTrue(data.get(leaf) <= -65536);
            int block = -(int) data.get(leaf) * 4;
            for (int i = 0; i < 24; i++) {
                assertEquals(8192 + 36 * i, (int) data.get(block + i));
            }
            table.rebuild(ordered, atlas, local, anchor, 2);
            assertTrue(table.overflow > 0);
            table.rebuild(ordered.subList(0, 9), atlas, local, anchor, 2);
            assertEquals(0, table.overflow);
            assertEquals(8192 + 36 * 8, (int) data.get(block + 8));
            assertEquals(0, (int) data.get(block + 9));
        }
    }

    @Test
    public void largeVolumeKeepsBothEndpointsAndFitsOneRefinementSlot() {
        int width = 131;
        int height = 3;
        int depth = 65;
        float[] values = new float[width * height * depth];
        for (int i = 0; i < values.length; i++) {
            values[i] = i;
        }
        SdfVolume field = new SdfVolume(new SdfSettings(width, height, depth, .1f,
                SdfSettings.SignMode.UNSIGNED), Vector3f.ZERO, new Vector3f(2, 1, 3), values);
        Node model = new Node();
        field.attachTo(model);
        SdfGiLocalPool pool = new SdfGiLocalPool();
        pool.update(new Imports().renderer(), List.of(model));
        assertEquals(0, pool.slot(field));
        assertTrue(SdfGiLocalPool.margin(field) > field.getInterpolationMargin());
        FloatBuffer pixels = pool.texture.getImage().getData(0).asFloatBuffer();
        assertEquals(0f, pixels.get(0), 0);
        assertEquals(2f, pixels.get(1), 0);
        assertEquals(width, pixels.get(128), 0);
        assertEquals(values.length - 1f, pixels.get(63 + 128 * (2 + 128 * 63)), 0);
    }

    @Test
    public void limitsLocalVolumeAdmissionsAndDeduplicatesRigidClones() {
        List<Spatial> ordered = new ArrayList<>();
        SdfGiLocalPool pool = new SdfGiLocalPool();
        Imports imports = new Imports();
        Renderer renderer = imports.renderer();
        for (int i = 0; i < 10; i++) {
            Geometry model = box(.25f);
            ordered.add(model);
            Geometry clone = model.clone(false);
            clone.setUserData(SdfVolume.USER_DATA_KEY, model.getUserData(SdfVolume.USER_DATA_KEY));
            ordered.add(clone);
        }
        assertEquals(128 * 128 * 128 * 4, pool.update(renderer, ordered));
        assertTrue(pool.pending);
        for (int i = 0; i < 3; i++) {
            assertEquals(2 * 13 * 13 * 13 * 4, pool.update(renderer, ordered));
        }
        assertFalse(pool.pending);
        assertEquals(6, imports.volumeUpdates);
        assertEquals(0, pool.update(renderer, ordered));
        assertTrue(pool.slot(ordered.get(15).getUserData(SdfVolume.USER_DATA_KEY)) >= 0);
        assertEquals(-1, pool.slot(ordered.get(16).getUserData(SdfVolume.USER_DATA_KEY)));
    }
}
