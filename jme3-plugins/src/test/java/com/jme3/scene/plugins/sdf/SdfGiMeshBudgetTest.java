package com.jme3.scene.plugins.sdf;

import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.plugins.sdf.SDFGISettings.NearBudgetPolicy;
import com.jme3.scene.shape.Box;
import com.jme3.terrain.geomipmap.TerrainPatch;
import com.jme3.terrain.geomipmap.TerrainQuad;
import com.jme3.util.BufferUtils;
import java.util.List;
import java.util.Properties;
import org.junit.Test;
import static org.junit.Assert.*;

public class SdfGiMeshBudgetTest {
    @Test
    public void staticCatalogRejectsUnsupportedAndOversizedSources() {
        Geometry tree = new Geometry("tree", new Box(1, 1, 1));
        tree.updateGeometricState();
        assertTrue(SdfGiVoxels.canCacheMeshes(List.of(tree), Vector3f.ZERO, 1));
        Geometry invalid = new Geometry("empty", new Mesh());
        assertFalse(SdfGiVoxels.canCacheMeshes(List.of(tree, invalid), Vector3f.ZERO, 1));
        Mesh large = new Box(1, 1, 1) {
            @Override
            public int getTriangleCount() {
                return 33 << 20;
            }
        };
        Geometry oversized = new Geometry("oversized", large);
        oversized.updateGeometricState();
        assertFalse(SdfGiVoxels.canCacheMeshes(List.of(oversized), Vector3f.ZERO, 0));
    }

    @Test
    public void incrementalChecksIncludeSharedDataAndChangedInstancesInSnapshotOrder() {
        Mesh shared = new Box(1, 1, 1);
        Geometry a = new Geometry("a", shared);
        Geometry b = new Geometry("b", shared);
        Geometry c = new Geometry("c", shared);
        Node root = new Node("root");
        Node branch = new Node("branch");
        root.attachChild(a);
        root.attachChild(branch);
        branch.attachChild(b);
        branch.attachChild(c);
        root.updateGeometricState();
        var geometries = List.of(a, b, c);
        var inputs = List.of(new SdfGiVoxels.MeshInput(a), new SdfGiVoxels.MeshInput(b),
                new SdfGiVoxels.MeshInput(c));
        var checks = new SdfGiVoxels.InputChecks();
        checks.watch(geometries, inputs);
        var pending = checks.begin(geometries, inputs);
        assertArrayEquals(new int[]{0}, pending.stream().toArray());
        pending.clear();
        branch.move(2, 0, 0);
        c.move(0, 1, 0);
        root.updateGeometricState();
        assertArrayEquals(new int[]{0, 1, 2}, checks.begin(geometries, inputs).stream().toArray());
        pending.clear();
        b.setMesh(new Box(2, 2, 2));
        assertArrayEquals(new int[]{0, 1}, checks.begin(geometries, inputs).stream().toArray());
        pending.clear();
        shared.getBuffer(VertexBuffer.Type.Position).updateData(shared.getBuffer(VertexBuffer.Type.Position).getData());
        assertFalse(inputs.get(0).matches(a, new float[3]));
        root.detachChild(branch);
        assertEquals(3, checks.begin(geometries, inputs).cardinality());
        checks.clear();
        a.move(1, 0, 0);
        assertNull(checks.begin(geometries, inputs));
        assertTrue(pending.isEmpty());
    }

    @Test
    public void terrainIgnoresRenderStitchingButTracksHeightEdits() {
        TerrainQuad terrain = new TerrainQuad("tile", 65, 129, new float[129 * 129]);
        terrain.updateGeometricState();
        TerrainPatch patch = (TerrainPatch) terrain.getChild(0);
        Mesh mesh = patch.getMesh();
        assertEquals(Mesh.Mode.TriangleStrip, mesh.getMode());
        var input = new SdfGiVoxels.MeshInput(patch);
        var budget = new SdfGiMeshBudget(List.of(patch), Vector3f.ZERO, 512, NearBudgetPolicy.Prioritize, 3);
        assertEquals(512, budget.triangles);
        var grid = budget.accepted.get(0).indices();
        assertEquals(0, grid.get(0));
        assertEquals(65 * 65 - 1, grid.get(grid.size() - 1));
        assertSame(grid, SdfGiTerrainIndices.forStrip((TerrainPatch) terrain.getChild(1)));
        for (int i = 0; i < grid.size(); i += 3) {
            int a = grid.get(i);
            int b = grid.get(i + 1);
            int c = grid.get(i + 2);
            int winding = (b / 65 - a / 65) * (c % 65 - a % 65)
                    - (c / 65 - a / 65) * (b % 65 - a % 65);
            assertEquals(16, winding);
        }
        mesh.clearBuffer(VertexBuffer.Type.Index);
        mesh.setBuffer(VertexBuffer.Type.Index, 1, new int[]{0, 4160, 64, 4224});
        assertSame(grid, SdfGiTerrainIndices.forStrip(patch));
        assertTrue(input.matches(patch, new float[3]));
        terrain.setHeight(new Vector2f(0, 0), 4);
        assertFalse(input.matches(patch, new float[3]));
        var edited = new SdfGiVoxels.MeshInput(patch);
        terrain.move(0, 1, 0);
        terrain.updateGeometricState();
        assertFalse(edited.matches(patch, new float[3]));
    }

    @Test
    public void ordinaryStripsKeepWindingAndTrackIndexChanges() {
        Mesh mesh = new Mesh();
        mesh.setMode(Mesh.Mode.TriangleStrip);
        mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[18]);
        mesh.setBuffer(VertexBuffer.Type.Index, 1, new int[]{0, 1, 2, 3, 3, 4, 4, 2, 5});
        Geometry strip = new Geometry("strip", mesh);
        var input = new SdfGiVoxels.MeshInput(strip);
        var indices = SdfGiTerrainIndices.forStrip(strip);
        int[] expected = {0, 1, 2, 2, 1, 3, 4, 2, 5};
        assertEquals(expected.length, indices.size());
        for (int i = 0; i < indices.size(); i++) {
            assertEquals(expected[i], indices.get(i));
        }
        assertTrue(input.matches(strip, new float[3]));
        mesh.getBuffer(VertexBuffer.Type.Index).setUpdateNeeded();
        assertFalse(input.matches(strip, new float[3]));
        mesh.clearBuffer(VertexBuffer.Type.Index);
        assertEquals(12, SdfGiTerrainIndices.forStrip(strip).size());
        mesh.setBuffer(VertexBuffer.Type.Index, 1, new int[]{0, 1});
        assertEquals(0, SdfGiTerrainIndices.forStrip(strip).size());
        mesh.clearBuffer(VertexBuffer.Type.Index);
        mesh.setBuffer(VertexBuffer.Type.Index, 1, new int[]{0, 0, 0, 1, 1, 1});
        assertEquals(0, SdfGiTerrainIndices.forStrip(strip).size());
    }

    private static VertexBuffer indices(int triangles) {
        VertexBuffer index = new VertexBuffer(VertexBuffer.Type.Index);
        index.setupData(VertexBuffer.Usage.Static, 3, VertexBuffer.Format.UnsignedInt,
                BufferUtils.createIntBuffer(triangles * 3));
        return index;
    }

    @Test
    public void additiveBiasIsLocalAndClampedEvenOnSharedMeshes() {
        Box box = new Box(1, 1, 1);
        VertexBuffer base = box.getBuffer(VertexBuffer.Type.Index);
        box.setLodLevels(new VertexBuffer[]{base, indices(6), indices(2)});
        Geometry near = new Geometry("near", box);
        Geometry far = new Geometry("far", box);
        far.setLocalTranslation(50, 0, 0);
        near.updateGeometricState();
        far.updateGeometricState();
        near.setLodLevel(2);
        long revision = base.getDataRevision();
        List<Geometry> input = List.of(far, near);
        SdfGiMeshBudget plain = new SdfGiMeshBudget(input, Vector3f.ZERO, 18, NearBudgetPolicy.Prioritize, 0);
        assertEquals(18, plain.triangles);
        assertEquals(1, plain.accepted.get(1).level);
        SdfGiMeshBudget biased = new SdfGiMeshBudget(input, Vector3f.ZERO, 18, NearBudgetPolicy.Prioritize, 1);
        assertEquals(8, biased.triangles);
        assertEquals(1, biased.accepted.get(0).level);
        assertEquals(2, biased.accepted.get(1).level);
        assertEquals(6, biased.accepted.get(1).indices().size());
        assertEquals(4, new SdfGiMeshBudget(input, Vector3f.ZERO, 24, NearBudgetPolicy.Reject, Integer.MAX_VALUE).triangles);
        var all = new SdfGiMeshBudget(input, Vector3f.ZERO, 1, NearBudgetPolicy.Prioritize, 0, false);
        assertEquals(24, all.triangles);
        assertEquals(0, all.omitted);
        var manual = new SdfGiMeshBudget(input, Vector3f.ZERO, 1, NearBudgetPolicy.Prioritize, 1, false);
        assertEquals(12, manual.triangles);
        assertEquals(0, manual.omitted);
        assertSame(base, box.getBuffer(VertexBuffer.Type.Index));
        assertEquals(revision, base.getDataRevision());
        assertEquals(2, near.getLodLevel());
        assertEquals(0, far.getLodLevel());
        SdfGiVoxels.MeshInput snapshot = new SdfGiVoxels.MeshInput(near, 1);
        box.setLodLevels(new VertexBuffer[]{base, indices(5), indices(2)});
        assertFalse(snapshot.matches(near, new float[3]));
    }

    @Test
    public void prioritySkipsWholeObjectsAndPreservesStrictPolicies() {
        Box box = new Box(1, 1, 1);
        Geometry far = new Geometry("far", box);
        far.setLocalTranslation(50, 0, 0);
        far.updateGeometricState();
        Geometry near = new Geometry("near", box);
        near.updateGeometricState();
        var input = List.of(far, near);
        var kept = new SdfGiMeshBudget(input, Vector3f.ZERO, 15, NearBudgetPolicy.Prioritize, 0);
        assertSame(near, kept.accepted.get(0).geometry);
        assertEquals(1, kept.omitted);
        assertEquals(12, kept.triangles);
        assertEquals(24, new SdfGiMeshBudget(input, Vector3f.ZERO, 15, NearBudgetPolicy.ReduceLod, 0).triangles);
        assertEquals(0, new SdfGiMeshBudget(input, Vector3f.ZERO, 10, NearBudgetPolicy.Prioritize, 0).triangles);
    }

    @Test
    public void settingsRoundTripWithoutOptingIntoCpu() {
        SDFGISettings options = SDFGISettings.fromProperties(new Properties());
        assertEquals(NearBudgetPolicy.Prioritize, options.getNearBudgetPolicy());
        assertEquals(0, options.getVoxelLodBias());
        assertTrue(options.isGpuDistanceField());
        assertFalse(options.isFarField());
        assertFalse(options.isSurfaceCards());
        options.setNearBudgetPolicy(NearBudgetPolicy.ReduceLod);
        assertTrue(options.isAutomaticVoxelLod());
        options.setAutomaticVoxelLod(false);
        options.setVoxelLodBias(2);
        Properties p = new Properties();
        options.writeTo(p);
        var restored = new SDFGISettings().withOverrides(p);
        assertEquals(NearBudgetPolicy.ReduceLod, restored.getNearBudgetPolicy());
        assertFalse(restored.isAutomaticVoxelLod());
        assertEquals(2, restored.getVoxelLodBias());
        assertThrows(IllegalArgumentException.class, () -> options.setVoxelLodBias(-1));
    }
}
