package com.jme3.terrain.geomipmap;

import com.jme3.math.Vector2f;
import com.jme3.util.clone.Cloner;
import com.jme3.scene.VertexBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Cloned/save-snapshot height data must not alias a live brush. */
public class TerrainCloneHeightIsolationTest {
    @Test
    public void ordinaryCloneDoesNotShareHeights() {
        verify(0);
    }

    @Test
    public void deepCloneDoesNotShareHeights() {
        verify(1);
    }

    @Test
    public void directClonerDoesNotShareHeights() {
        verify(2);
    }

    private void verify(int mode) {
        TerrainQuad source = new TerrainQuad("source", 17, 65, new float[65 * 65]);
        List<TerrainPatch> originals = patches(source);
        for (TerrainPatch patch : originals) {
            float[] uv = new float[patch.getMesh().getVertexCount() * 2];
            for (int i = 0; i < uv.length; i++) {
                uv[i] = i * .001f;
            }
            patch.getMesh().setBuffer(VertexBuffer.Type.TexCoord2, 2, uv);
        }
        TerrainQuad copy = mode == 0 ? source.clone() : mode == 1
                ? (TerrainQuad) source.deepClone() : new Cloner().clone(source);
        List<TerrainPatch> cloned = patches(copy);
        assertEquals(originals.size(), cloned.size());
        for (int i = 0; i < originals.size(); i++) {
            VertexBuffer originalUv = originals.get(i).getMesh().getBuffer(VertexBuffer.Type.TexCoord2);
            VertexBuffer copiedUv = cloned.get(i).getMesh().getBuffer(VertexBuffer.Type.TexCoord2);
            assertNotNull(copiedUv, "Cloning discarded authored UV data");
            assertNotSame(originalUv.getData(), copiedUv.getData());
            java.nio.FloatBuffer originalData = ((java.nio.FloatBuffer) originalUv.getData()).duplicate();
            java.nio.FloatBuffer copiedData = ((java.nio.FloatBuffer) copiedUv.getData()).duplicate();
            originalData.clear();
            copiedData.clear();
            assertEquals(originalData, copiedData);
        }
        source.adjustHeight(List.of(new Vector2f(0, 0)), List.of(3f));
        assertEquals(3, source.getHeight(new Vector2f(0, 0)), 0);
        assertEquals(0, copy.getHeight(new Vector2f(0, 0)), 0);
        copy.adjustHeight(List.of(new Vector2f(1, 1)), List.of(7f));
        assertEquals(0, source.getHeight(new Vector2f(1, 1)), 0);
        assertEquals(7, copy.getHeight(new Vector2f(1, 1)), 0);
    }

    private List<TerrainPatch> patches(TerrainQuad terrain) {
        List<TerrainPatch> patches = new ArrayList<>();
        terrain.depthFirstTraversal(spatial -> {
            if (spatial instanceof TerrainPatch) {
                patches.add((TerrainPatch) spatial);
            }
        });
        return patches;
    }
}
