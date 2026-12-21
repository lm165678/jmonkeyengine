package com.jme3.renderer.gpuscene;

import com.jme3.scene.Geometry;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Box;
import com.jme3.util.TangentBinormalGenerator;
import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.*;

public class MeshDrawPlanAttributesTest {
    @Test
    public void sharedCullRebasesVisibilityButKeepsLocalMeshOffsets() {
        Box mesh = new Box(1, 1, 1);
        VertexBuffer indices = mesh.getBuffer(VertexBuffer.Type.Index);
        mesh.setLodLevels(new VertexBuffer[]{indices, indices});
        Geometry source = new Geometry("two levels", mesh);
        try (MeshDrawPlan plan = new MeshDrawPlan(java.util.Arrays.asList(source, source), 2, true)) {
            int[] draws = new int[12];
            int[] ranges = new int[8];
            plan.writeVisibilityLayout(draws, ranges, 1, 2, 6);
            assertArrayEquals(new int[]{0, 0, 0, 0, 36, 0, 0, 6, 36, 36, 0, 8}, draws);
            assertArrayEquals(new int[]{0, 0, 0, 0, 1, 2, 1, 2}, ranges);
            assertEquals(0, plan.drawData[3]);
            assertEquals(0, plan.instanceData[0]);
        }
    }

    @Test
    public void visibilityReuseRequiresAnIdenticalViewAndStaticPolicy() {
        var inputs = new GpuScenePipeline.VisibilityInputs();
        var camera = new com.jme3.renderer.Camera(128, 64);
        assertFalse(inputs.update(camera, 64, true, 0, 0, true));
        assertTrue(inputs.update(camera, 64, true, 0, 0, true));
        camera.setLocation(new com.jme3.math.Vector3f(1, 2, 3));
        assertFalse(inputs.update(camera, 64, true, 0, 0, true));
        camera.lookAtDirection(com.jme3.math.Vector3f.UNIT_X, com.jme3.math.Vector3f.UNIT_Y);
        assertFalse(inputs.update(camera, 64, true, 0, 0, true));
        camera.setFrustumPerspective(40, 2, .1f, 200);
        assertFalse(inputs.update(camera, 64, true, 0, 0, true));
        assertFalse(inputs.update(camera, 32, true, 0, 0, true));
        assertFalse(inputs.update(camera, 32, false, 0, 0, true));
        assertFalse(inputs.update(camera, 32, false, 10, 0, true));
        assertFalse(inputs.update(camera, 32, false, 10, 1, true));
        assertTrue(inputs.update(camera, 32, false, 10, 1, true));
        assertFalse(inputs.update(camera, 32, false, 10, 1, false));
        assertFalse(inputs.update(camera, 32, false, 10, 1, true));
    }

    @Test
    public void shapePackingPreservesAddedTangentBufferWithoutOwningIt() {
        Box box = new Box(1, 1, 1);
        TangentBinormalGenerator.generate(box);
        VertexBuffer tangent = box.getBuffer(VertexBuffer.Type.Tangent);
        VertexBuffer indices = box.getBuffer(VertexBuffer.Type.Index);
        Geometry geometry = new Geometry("normal mapped shape", box);
        try (MeshDrawPlan plan = new MeshDrawPlan(Collections.singletonList(geometry), 1, true)) {
            assertSame(tangent, plan.packed.getBuffer(VertexBuffer.Type.Tangent));
            assertSame(box.getBuffer(VertexBuffer.Type.Position), plan.packed.getBuffer(VertexBuffer.Type.Position));
            assertNotSame(indices, plan.packed.getBuffer(VertexBuffer.Type.Index));
            assertEquals(box.getVertexCount(), plan.packed.getVertexCount());
        }
        assertSame(tangent, box.getBuffer(VertexBuffer.Type.Tangent));
        assertSame(indices, box.getBuffer(VertexBuffer.Type.Index));
    }
}
