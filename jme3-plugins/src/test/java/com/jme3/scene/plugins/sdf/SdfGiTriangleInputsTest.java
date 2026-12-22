package com.jme3.scene.plugins.sdf;

import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import org.junit.Test;
import static org.junit.Assert.*;

public class SdfGiTriangleInputsTest {
    @Test
    public void instancesSharePayloadAndKeepIndependentRangesAcrossPages() {
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{
            1, 0, 0, 0, 1, 0, 0, 0, 1, 1, 1, 1
        });
        mesh.setBuffer(VertexBuffer.Type.Index, 3, new int[]{0, 1, 2, 2, 3, 0});
        Geometry first = new Geometry("first", mesh);
        Geometry second = new Geometry("second", mesh);
        second.setLocalScale(-1, 1, 1);
        second.setLocalTranslation(3, 4, 5);
        first.updateGeometricState();
        second.updateGeometricState();
        SdfGiTriangleInputs inputs = new SdfGiTriangleInputs();
        float[] tint = {0xff8040, 0, 1};
        SdfGiMeshBudget.Entry a = new SdfGiMeshBudget.Entry(first, Vector3f.ZERO);
        SdfGiMeshBudget.Entry b = new SdfGiMeshBudget.Entry(second, Vector3f.ZERO);
        int stride = SdfGiTriangleInputs.STRIDE;
        assertEquals(0, inputs.add(a, 1, 1, false, tint, null, null, 0, false, false));
        assertEquals(stride, inputs.add(b, 0, 2, true, tint, null, null, 0, true, false));
        assertEquals(2, inputs.rangeCount());
        // One reserved null word, six indices, twelve position components.
        assertEquals(4 * (2 * stride + 1 + 6 + 12), inputs.upload());
        IntBuffer data = inputs.source.getData().duplicate().order(ByteOrder.nativeOrder()).asIntBuffer();
        assertEquals(1, data.get(1));
        assertEquals(1, data.get(stride));
        assertEquals(0, data.get(stride + 1));
        assertEquals(data.get(2), data.get(stride + 2));
        assertEquals(data.get(3), data.get(stride + 3));
        assertEquals(0, data.get(4));
        assertEquals(7, data.get(stride + 11));
        assertEquals(Float.floatToIntBits(3f), data.get(stride + 16));
        assertEquals(2, data.get(2 * stride + data.get(2) + 3));
        assertEquals(Float.floatToIntBits(1f), data.get(2 * stride + data.get(3)));
        assertEquals(0, inputs.rangeCount());
        assertEquals(0, inputs.add(a, 0, 1, false, tint, null, null, 0, false, false));
        assertEquals(4 * (stride + 1 + 6 + 12), inputs.upload());
    }
}
