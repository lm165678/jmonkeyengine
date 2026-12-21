package com.jme3.scene.plugins.sdf;

import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.plugins.sdf.SDFGISettings.NearBudgetPolicy;
import com.jme3.scene.shape.Box;
import com.jme3.util.BufferUtils;
import java.util.List;
import java.util.Properties;
import org.junit.Test;
import static org.junit.Assert.*;

public class SdfGiMeshBudgetTest {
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
