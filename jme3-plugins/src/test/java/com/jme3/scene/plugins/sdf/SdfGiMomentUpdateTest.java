package com.jme3.scene.plugins.sdf;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import com.jme3.shader.Shader;
import com.jme3.system.NullRenderer;
import com.jme3.texture.TextureImage;
import java.nio.FloatBuffer;
import java.util.BitSet;
import org.junit.Test;
import static org.junit.Assert.*;

public class SdfGiMomentUpdateTest {
    private static final class TrackingRenderer extends NullRenderer {
        int imageCount;
        int updates;
        int lastGroups;
        boolean probe;
        boolean voxel;

        @Override
        public void setTextureImage(int unit, TextureImage image) {
            imageCount++;
        }

        @Override
        public void prepareShader(Shader shader) {
            probe = false;
            for (Shader.ShaderSource source : shader.getSources()) {
                if (source.getName().endsWith("SdfGi/Update.comp")) {
                    probe = true;
                    voxel = source.getDefines().contains("#define VOXEL_IRRADIANCE");
                    assertEquals(voxel ? 2 : 3, imageCount);
                }
            }
        }

        @Override
        public void dispatchCompute(int x, int y, int z) {
            if (probe) {
                updates++;
                lastGroups = x;
            }
            imageCount = 0;
        }

        @Override
        public void resourceBarrier(int domains) {
        }
    }

    @Test
    public void voxelReceiverOmitsMomentImageAndFrozenDistancesRespectBudget() {
        TrackingRenderer renderer = new TrackingRenderer();
        renderer.initialize();
        RenderManager manager = new RenderManager(renderer);
        ViewPort view = manager.createMainView("moments", new Camera(64, 64));
        Node root = new Node();
        root.attachChild(new Geometry("mesh", new Box(1f, 1f, 1f)));
        root.updateGeometricState();
        SDFGISettings options = new SDFGISettings();
        options.setEnabled(true);
        options.setProbeCascades(1);
        options.setMaxProbesPerFrame(3072);
        options.setGpuDistanceField(true);
        options.setSurfaceCards(false);
        options.setFarField(false);
        options.setVoxelOcclusion(true);
        SDFGIAppState state = new SDFGIAppState(root, view, options);
        SdfGiProcessor processor = new SdfGiProcessor(state, root, view, new DesktopAssetManager(true));
        processor.initialize(manager, view);
        try {
            for (int mode : new int[]{0, 5, 6, 8}) {
                state.setDebugMode(mode);
                processor.postQueue(null);
                assertTrue(renderer.voxel);
                assertEquals(1, view.getSdfGiLighting().features());
            }
            int updates = renderer.updates;
            state.setFrozen(true);
            state.setDebugMode(7);
            processor.postQueue(null);
            assertFalse(renderer.voxel);
            assertEquals(0, view.getSdfGiLighting().features());
            assertEquals(3072, renderer.lastGroups);
            processor.postQueue(null);
            assertEquals(1024, renderer.lastGroups);
            processor.postQueue(null);
            assertEquals(updates + 2, renderer.updates);
            state.setDebugMode(0);
            processor.postQueue(null);
            assertEquals(1, view.getSdfGiLighting().features());
            assertEquals(updates + 2, renderer.updates);
            state.setFrozen(false);
            processor.postQueue(null);
            assertTrue(renderer.voxel);
            state.setVoxelOcclusion(false);
            processor.postQueue(null);
            assertFalse(renderer.voxel);
            assertEquals(0, view.getSdfGiLighting().features());
        } finally {
            processor.cleanup();
        }
        assertNull(view.getSdfGiLighting());
    }

    @Test
    public void frozenSweepVisitsEachToroidalSlotOnceAcrossNegativeOrigins() {
        SdfGiGrid grid = new SdfGiGrid(3, 0.75f);
        grid.move(new Vector3f(-8192f, 1f, -0.5f));
        int size = 3 * SdfGiGrid.COUNT;
        int count = 149;
        FloatBuffer jobs = FloatBuffer.allocate(count * 4);
        BitSet visited = new BitSet(size);
        for (int first = 0; first < size; first += count) {
            jobs.clear();
            int written = SdfGiProcessor.prepareFrozen(jobs, grid.origins, 0.75f, first, count);
            assertEquals(Math.min(size - first, count), written);
            jobs.flip();
            for (int i = first; i < first + written; i++) {
                int level = i / SdfGiGrid.COUNT;
                float step = 0.75f * (1 << level);
                Vector3f position = new Vector3f(jobs.get(), jobs.get(), jobs.get());
                Vector3f local = position.subtract(grid.origins[level]).divideLocal(step);
                for (int axis = 0; axis < 3; axis++) {
                    assertTrue(local.get(axis) >= 0f && local.get(axis) < SdfGiGrid.SIDE);
                }
                int slot = level * SdfGiGrid.COUNT + SdfGiGrid.slot(Math.round(position.x / step),
                        Math.round(position.y / step), Math.round(position.z / step));
                assertEquals(65536 + slot, (int) jobs.get());
                assertFalse(visited.get(slot));
                visited.set(slot);
            }
        }
        assertEquals(size, visited.cardinality());
    }
}
