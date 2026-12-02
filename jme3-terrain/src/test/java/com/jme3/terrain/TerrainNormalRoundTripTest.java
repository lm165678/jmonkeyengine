package com.jme3.terrain;

import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer;
import com.jme3.terrain.geomipmap.TerrainQuad;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Verifies actual normal data, not just height samples, after terrain mesh regeneration. */
public class TerrainNormalRoundTripTest {
    @Test
    public void unitScaleNormalsSurviveReopen() throws Exception {
        checkRoundTrip(Vector3f.UNIT_XYZ);
    }

    @Test
    public void transformedNormalsSurviveReopen() throws Exception {
        checkRoundTrip(new Vector3f(1.5f, 0.7f, 2f));
    }

    @Test
    public void elevatedTerrainNormalsSurviveReopen() throws Exception {
        checkRoundTrip(Vector3f.UNIT_XYZ, 257, 65, 400f);
    }

    @Test
    public void cachedModelClonePreservesNormals() throws Exception {
        checkRoundTrip(Vector3f.UNIT_XYZ, 33, 9, 0f, true);
    }

    private static void checkRoundTrip(Vector3f scale) throws Exception {
        checkRoundTrip(scale, 33, 9, 0f);
    }

    private static void checkRoundTrip(Vector3f scale, int size, int patchSize, float altitude) throws Exception {
        checkRoundTrip(scale, size, patchSize, altitude, false);
    }

    private static void checkRoundTrip(Vector3f scale, int size, int patchSize, float altitude, boolean clone) throws Exception {
        float[] height = new float[size * size];
        for (int z = 0; z < size; z++) {
            for (int x = 0; x < size; x++) {
                height[z * size + x] = altitude + (float) (5 * Math.sin(x * 0.31) * Math.cos(z * 0.23) + x * 0.17);
            }
        }
        TerrainQuad terrain = new TerrainQuad("Curved terrain", patchSize, size, height);
        terrain.setLocalScale(scale);
        Node original = new Node("Scene");
        original.setLocalTranslation(13f, 2f, -7f);
        original.attachChild(terrain);
        original.updateGeometricState();
        terrain.recalculateAllNormals();
        original.updateLogicalState(0f);
        original.updateGeometricState();
        List<float[]> before = normals(original);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(original, output);
        Node restored = clone ? original.clone(false)
                : (Node) BinaryImporter.getInstance().load(new ByteArrayInputStream(output.toByteArray()));
        // Match application update order; controls run before the first geometric update.
        restored.updateLogicalState(0f);
        restored.updateGeometricState();
        List<float[]> after = normals(restored);
        assertEquals(before.size(), after.size());
        for (int patch = 0; patch < before.size(); patch++) {
            assertArrayEquals(before.get(patch), after.get(patch), 1e-6f, "Reopened patch " + patch);
        }
    }

    private static List<float[]> normals(Node scene) {
        List<float[]> result = new ArrayList<>();
        scene.depthFirstTraversal(spatial -> {
            if (spatial instanceof Geometry) {
                FloatBuffer buffer = ((Geometry) spatial).getMesh().getFloatBuffer(VertexBuffer.Type.Normal).duplicate();
                buffer.clear();
                float[] data = new float[buffer.remaining()];
                buffer.get(data);
                result.add(data);
            }
        });
        return result;
    }
}
