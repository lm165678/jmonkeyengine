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
        boolean rollingTrace;
        boolean display;
        int fades;

        @Override
        public void setTextureImage(int unit, TextureImage image) {
            imageCount++;
        }

        @Override
        public void prepareShader(Shader shader) {
            probe = false;
            display = false;
            for (Shader.ShaderSource source : shader.getSources()) {
                if (source.getName().endsWith("SdfGi/FadeProbes.comp")) {
                    display = true;
                    assertEquals(2, imageCount);
                }
                if (source.getName().endsWith("SdfGi/Update.comp")) {
                    probe = true;
                    voxel = source.getDefines().contains("#define VOXEL_IRRADIANCE");
                    rollingTrace = source.getDefines().contains("#define SDFGI_ROLLING_TRACE");
                    assertEquals(voxel ? 2 : 3, imageCount);
                }
            }
        }

        @Override
        public void dispatchCompute(int x, int y, int z) {
            if (display) {
                fades++;
            }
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
    public void rollingTraceAndReceiverRadiusSwitchTogether() {
        TrackingRenderer renderer = new TrackingRenderer();
        renderer.initialize();
        RenderManager manager = new RenderManager(renderer);
        Camera camera = new Camera(64, 64);
        ViewPort view = manager.createMainView("rolling", camera);
        Node root = new Node();
        root.attachChild(new Geometry("mesh", new Box(1f, 1f, 1f)));
        root.updateGeometricState();
        SDFGISettings options = new SDFGISettings();
        options.setEnabled(true);
        options.setGpuDistanceField(true);
        options.setGpuGridSize(128);
        options.setGpuDistanceFieldCascades(2);
        options.setMinCellSize(0.5859375f);
        options.setSharedVoxelization(false);
        options.setSurfaceCards(false);
        options.setFarField(false);
        options.setOpenBoundary(true);
        options.setVoxelOcclusion(true);
        SDFGIAppState state = new SDFGIAppState(root, view, options);
        SdfGiProcessor processor = new SdfGiProcessor(state, root, view, new DesktopAssetManager(true));
        processor.initialize(manager, view);
        Shader receiver = new Shader();
        try {
            for (boolean smooth : new boolean[]{false, true, false}) {
                options.setSmoothDistanceTransition(smooth);
                state.setSettings(options);
                for (int mode : new int[]{0, 7}) {
                    state.setDebugMode(mode);
                    int previous = renderer.updates;
                    processor.postQueue(null);
                    assertTrue(renderer.updates > previous);
                    assertEquals(mode == 0, renderer.voxel);
                    assertEquals(smooth, renderer.rollingTrace);
                    view.getSdfGiLighting().bindForward(renderer, receiver, camera, 0);
                    assertEquals(smooth ? 69.140625f : 0f,
                            receiver.getUniform("m_SdfGiTraceRadius").getValue());
                }
            }
            state.setDebugMode(0);
            options.setSmoothDistanceTransition(true);
            state.setSettings(options);
            processor.postQueue(null);
            assertTrue(renderer.rollingTrace);
            state.setFrozen(true);
            options.setSmoothDistanceTransition(false);
            state.setSettings(options);
            state.setDebugMode(7);
            int previous = renderer.updates;
            processor.postQueue(null);
            assertTrue(renderer.updates > previous);
            assertFalse(renderer.rollingTrace);
            view.getSdfGiLighting().bindForward(renderer, receiver, camera, 0);
            assertEquals(0f, receiver.getUniform("m_SdfGiTraceRadius").getValue());
            state.setFrozen(false);
            state.setDebugMode(0);
            processor.postQueue(null);
            assertTrue(renderer.voxel);
            assertFalse(renderer.rollingTrace);
            view.getSdfGiLighting().bindForward(renderer, receiver, camera, 0);
            assertEquals(0f, receiver.getUniform("m_SdfGiTraceRadius").getValue());
        } finally {
            processor.cleanup();
        }
    }

    @Test
    public void scrollingFadesUntilSettledUnlessFrozenOrHistoryDisabled() {
        checkMotionFade(false);
        checkMotionFade(true);
    }

    private void checkMotionFade(boolean smooth) {
        TrackingRenderer renderer = new TrackingRenderer();
        renderer.initialize();
        RenderManager manager = new RenderManager(renderer);
        Camera camera = new Camera(64, 64);
        ViewPort view = manager.createMainView("scroll", camera);
        Node root = new Node();
        root.attachChild(new Geometry("mesh", new Box(1f, 1f, 1f)));
        root.updateGeometricState();
        SDFGISettings options = new SDFGISettings();
        options.setEnabled(true);
        options.setProbeCascades(1);
        options.setMaxProbesPerFrame(2048);
        options.setGpuDistanceField(true);
        options.setSurfaceCards(false);
        options.setFarField(false);
        options.setOpenBoundary(smooth);
        options.setSmoothDistanceTransition(smooth);
        options.setVoxelOcclusion(true);
        SDFGIAppState state = new SDFGIAppState(root, view, options);
        SdfGiProcessor processor = new SdfGiProcessor(state, root, view, new DesktopAssetManager(true));
        processor.initialize(manager, view);
        try {
            processor.preFrame(0.025f);
            processor.postQueue(null);
            assertEquals(0, renderer.fades);
            assertEquals(smooth, renderer.rollingTrace);
            camera.setLocation(new Vector3f(options.getBaseProbeSpacing(), 0, 0));
            processor.postQueue(null);
            assertEquals(1, renderer.fades);
            state.setFrozen(true);
            processor.postQueue(null);
            assertEquals(1, renderer.fades);
            state.setFrozen(false);
            for (int i = 0; i < 30; i++) {
                processor.postQueue(null);
            }
            // Two update batches, including the final 0.5 s fade at 40 Hz.
            assertEquals(21, renderer.fades);
            options.setHysteresis(0f);
            options.setConvergenceFrames(0);
            state.setSettings(options);
            camera.setLocation(Vector3f.ZERO);
            processor.postQueue(null);
            assertEquals(21, renderer.fades);
            if (smooth) {
                options.setSmoothDistanceTransition(false);
                state.setSettings(options);
                processor.postQueue(null);
                assertFalse(renderer.rollingTrace);
                options.setSmoothDistanceTransition(true);
                state.setSettings(options);
                processor.postQueue(null);
                assertTrue(renderer.rollingTrace);
                options.setOpenBoundary(false);
                state.setSettings(options);
                processor.postQueue(null);
                assertFalse(renderer.rollingTrace);
            }
        } finally {
            processor.cleanup();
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
            assertEquals(1, view.getSdfGiLighting().features());
            assertEquals(3072, renderer.lastGroups);
            state.setFrozen(true);
            processor.postQueue(null);
            assertEquals(1024, renderer.lastGroups);
            assertEquals(0, view.getSdfGiLighting().features());
            int afterSwitch = renderer.updates;
            processor.postQueue(null);
            assertEquals(afterSwitch, renderer.updates);

            state.setFrozen(false);
            state.setVoxelOcclusion(true);
            processor.postQueue(null);
            state.setFrozen(true);
            state.setVoxelOcclusion(false);
            processor.postQueue(null);
            assertFalse(renderer.voxel);
            assertEquals(1, view.getSdfGiLighting().features());
            assertEquals(3072, renderer.lastGroups);
            processor.postQueue(null);
            assertEquals(0, view.getSdfGiLighting().features());
            assertEquals(1024, renderer.lastGroups);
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
        FloatBuffer warmup = FloatBuffer.allocate(size * 4);
        for (int i = 0; i < 8; i++) {
            warmup.clear();
            grid.prepare(warmup, 4096, true);
        }
        assertEquals(size, grid.size());
        int count = 149;
        FloatBuffer jobs = FloatBuffer.allocate(count * 4);
        BitSet visited = new BitSet(size);
        for (int first = 0; first < size; first += count) {
            jobs.clear();
            assertTrue(grid.needsMoments());
            int written = grid.prepareFrozen(jobs, count);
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
                assertEquals(SdfGiGrid.FILL + slot, (int) jobs.get());
                assertFalse(visited.get(slot));
                visited.set(slot);
            }
        }
        assertEquals(size, visited.cardinality());
        assertFalse(grid.needsMoments());
    }

    @Test
    public void frozenSwitchOnlyVisitsResidentSlotsUntilLiveReset() {
        SdfGiGrid grid = new SdfGiGrid(1, 1f);
        grid.move(Vector3f.ZERO);
        FloatBuffer jobs = FloatBuffer.allocate(4 * SdfGiGrid.COUNT);
        grid.prepare(jobs, 19, true);
        grid.reset();
        jobs.clear();
        assertEquals(19, grid.prepareFrozen(jobs, 64));
        assertFalse(grid.needsMoments());
        assertEquals(19, grid.size());
        assertTrue(grid.move(Vector3f.ZERO));
        assertEquals(0, grid.size());
    }

    @Test
    public void liveSwitchFollowsPhysicalSlotsAcrossScrollAndReversal() {
        SdfGiGrid grid = new SdfGiGrid(1, 1f);
        grid.move(Vector3f.ZERO);
        FloatBuffer jobs = FloatBuffer.allocate(4 * SdfGiGrid.COUNT);
        grid.prepare(jobs, SdfGiGrid.COUNT, true);
        jobs.clear();
        grid.prepare(jobs, 256);
        assertTrue(grid.needsMoments());
        jobs.clear();
        grid.prepare(jobs, 256, true);
        BitSet visited = new BitSet();
        // Sixteen full batches and one extra batch for the new X slice.
        for (int frame = 0; frame < 17; frame++) {
            if (frame == 2) {
                grid.move(new Vector3f(-1, 0, 0));
            }
            jobs.clear();
            int groups = grid.prepare(jobs, 256);
            BitSet writers = new BitSet();
            for (int i = 0; i < groups; i++) {
                int flags = (int) jobs.get(i * 4 + 3);
                int slot = flags & 4095;
                assertFalse(writers.get(slot));
                writers.set(slot);
                assertEquals(i >= 256, (flags & SdfGiGrid.CLEAR) != 0);
                visited.set(slot);
            }
            if (!grid.needsMoments()) {
                break;
            }
        }
        assertFalse(grid.needsMoments());
        assertEquals(SdfGiGrid.COUNT, visited.cardinality());
    }
}
