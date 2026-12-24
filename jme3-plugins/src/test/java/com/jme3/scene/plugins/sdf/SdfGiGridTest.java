package com.jme3.scene.plugins.sdf;

import com.jme3.bounding.BoundingBox;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Node;
import java.nio.FloatBuffer;
import java.util.BitSet;
import java.util.Properties;
import org.junit.Test;
import static org.junit.Assert.*;

public class SdfGiGridTest {
    private final FloatBuffer data = FloatBuffer.allocate(8 * SdfGiGrid.COUNT * 4);

    @Test
    public void projectSettingsAreBoundedAndRoundTripIndependently() {
        Properties p = new Properties();
        p.setProperty("depthPrePass", "Auto");
        SDFGISettings source = SDFGISettings.fromProperties(p);
        assertFalse(source.isEnabled());
        assertFalse(source.isHalfResolution());
        assertFalse(source.isFarField());
        assertFalse(new SDFGISettings().isSurfaceCards());
        assertFalse(source.isSurfaceCards());
        assertTrue(source.isAsyncFarField());
        assertTrue(source.isGpuDistanceField());
        assertTrue(source.isVoxelOcclusion());
        assertFalse(source.isSharedVoxelization());
        assertFalse(source.isShaderVoxelization());
        assertFalse(source.isTriangleColor());
        assertFalse(source.isSdfShadows());
        source.setFarField(false);
        source.setSurfaceCards(true);
        source.setAsyncFarField(true);
        source.setGpuDistanceField(true);
        source.setVoxelOcclusion(true);
        source.setVisibilityGridSize(64);
        source.setSharedVoxelization(true);
        source.setSdfShadows(true);
        assertEquals(2f, source.getBaseProbeSpacing(), 0f);
        source.setEnabled(true);
        source.setHalfResolution(true);
        source.setGpuTargetMs(1.2f);
        source.setWorldIndex("GI/World.j3o");
        source.setMaxProbesPerFrame(64);
        source.writeTo(p);
        assertEquals("Auto", p.getProperty("depthPrePass"));
        SDFGISettings copy = new SDFGISettings(SDFGISettings.fromProperties(p));
        source.setMaxProbesPerFrame(32);
        assertEquals(64, copy.getMaxProbesPerFrame());
        assertTrue(copy.isEnabled());
        assertTrue(copy.isHalfResolution());
        assertFalse(copy.isFarField());
        assertTrue(copy.isSurfaceCards());
        assertTrue(copy.isAsyncFarField());
        assertTrue(copy.isGpuDistanceField());
        assertTrue(copy.isVoxelOcclusion());
        assertTrue(copy.isSharedVoxelization());
        assertTrue(copy.useSharedVoxelization());
        copy.setShaderVoxelization(true);
        copy.setTriangleColor(true);
        copy.writeTo(p);
        SDFGISettings shader = new SDFGISettings(SDFGISettings.fromProperties(p));
        assertTrue(shader.isShaderVoxelization());
        assertTrue(shader.isTriangleColor());
        assertTrue(new SDFGISettings(shader).isTriangleColor());
        assertFalse(shader.useSharedVoxelization());
        shader.setShaderVoxelization(false);
        assertTrue(shader.useSharedVoxelization());
        assertTrue(copy.isSdfShadows());
        for (String key : new String[]{"farField", "surfaceCards", "gpuDistanceField", "asyncFarField",
                "voxelOcclusion", "sharedVoxelization", "shaderVoxelization", "sdfShadows"}) {
            Properties invalid = new Properties(p);
            invalid.setProperty("sdfgi." + key, "on");
            assertThrows(IllegalArgumentException.class, () -> SDFGISettings.fromProperties(invalid));
        }
        assertEquals(1.2f, copy.getGpuTargetMs(), 0f);
        assertEquals("GI/World.j3o", copy.getWorldIndex());
        for (String value : new String[]{"", "0", "NaN", "Infinity", "-0.5", "256"}) {
            p.setProperty("sdfgi.baseProbeSpacing", value);
            assertThrows(IllegalArgumentException.class, () -> SDFGISettings.fromProperties(p));
        }
        assertThrows(IllegalArgumentException.class, () -> copy.setWorldIndex("GI/../private"));
        assertThrows(IllegalArgumentException.class, () -> copy.setMaxProbesPerFrame(4097));
        assertThrows(IllegalArgumentException.class, () -> copy.setMaxTraceSteps(0));
        assertThrows(IllegalArgumentException.class, () -> copy.setRaysPerProbe(129));
    }

    @Test
    public void sharedVoxelizationFollowsPrerequisitesAndRestoresWithoutEnablingTheView() {
        SDFGISettings options = new SDFGISettings();
        options.setEnabled(true);
        options.setVoxelOcclusion(true);
        options.setVisibilityGridSize(64);
        options.setGpuDistanceField(false);
        options.setSharedVoxelization(true);
        assertFalse(options.useSharedVoxelization());
        options.setGpuDistanceField(true);
        assertTrue(options.useSharedVoxelization());
        options.setSurfaceCards(false);
        assertTrue(options.useSharedVoxelization());
        options.setSurfaceCards(true);
        SDFGIAppState state = new SDFGIAppState(new Node(), new ViewPort("test", new Camera(1, 1)), options);
        state.setEnabled(false);
        state.setVoxelOcclusion(false);
        assertFalse(state.getEffectiveSettings().useSharedVoxelization());
        assertTrue(state.getEffectiveSettings().isSharedVoxelization());
        state.setVoxelOcclusion(true);
        assertTrue(state.getEffectiveSettings().useSharedVoxelization());
        state.setSharedVoxelization(false);
        assertFalse(state.getEffectiveSettings().useSharedVoxelization());
        assertFalse(state.isEnabled());
        state.clearOverrides();
        assertTrue(state.isEnabled());
        assertTrue(state.getEffectiveSettings().useSharedVoxelization());
    }

    @Test
    public void reuseRequiresMatchingAbsoluteAndRelativeRingSlots() {
        Vector3f a = new Vector3f(524288.125f, 0, 0);
        Vector3f b = new Vector3f(524288.75f, 0, 0);
        assertFalse(SdfGiVoxels.containsVisibility(a, b, 0.075f));
        Vector3f step = new Vector3f(-0.6f, 0, 0);
        for (int size : new int[]{64, 128}) {
            int all = size * size * size;
            assertEquals(all, SdfGiVoxels.changedCells(SdfGiVoxels.scroll(a, b, 0.075f, 8, size), size));
            assertEquals(all, SdfGiVoxels.changedCells(SdfGiVoxels.scroll(b, a, 0.075f, 8, size), size));
            Vector3f move = SdfGiVoxels.scroll(Vector3f.ZERO, step, 0.075f, 8, size);
            assertEquals(8 * size * size, SdfGiVoxels.changedCells(move, size));
            assertEquals(size - 8f, SdfGiVoxels.wrap(step, 0.075f, size).x, 0f);
        }
        assertTrue(SdfGiVoxels.containsVisibility(step, Vector3f.ZERO, 0.075f));
    }

    @Test
    public void jumpFloodKeepsTheHaloOnBothSidesOfEachMovingAxis() {
        Vector3f begin = new Vector3f();
        Vector3f end = new Vector3f();
        Vector3f move = new Vector3f(8, -16, 0);
        for (int size : new int[]{64, 128}) {
            int groups = size / 4;
            for (int stride : new int[]{4, 2, 1}) {
                int halo = stride == 1 ? 2 : 3;
                int retained = SdfGiVoxels.retainedGroups(move, stride, size, begin, end);
                assertEquals(new Vector3f(halo, 4 + halo, 0), begin);
                assertEquals(new Vector3f(groups - 2 - halo, groups - halo, groups), end);
                assertEquals((groups - 2 - 2 * halo) * (groups - 4 - 2 * halo) * groups, retained);
                Vector3f teleport = SdfGiVoxels.scroll(Vector3f.ZERO, new Vector3f(-size, 0, 0), 1f, 8, size);
                assertEquals(0, SdfGiVoxels.retainedGroups(teleport, stride, size, begin, end));
                assertEquals(Vector3f.ZERO, begin);
                assertEquals(Vector3f.ZERO, end);
                assertEquals(size * size * size, SdfGiVoxels.changedCells(teleport, size));
            }
        }
        Vector3f half = SdfGiVoxels.scroll(Vector3f.ZERO, new Vector3f(-64, 0, 0), 1f, 8, 128);
        assertEquals(64 * 128 * 128, SdfGiVoxels.changedCells(half, 128));
    }

    @Test
    public void eightLevelsDoNotAliasFreshOrInvalidatedJobs() {
        SdfGiGrid grid = new SdfGiGrid(8, 0.5f);
        grid.move(Vector3f.ZERO);
        BitSet seen = new BitSet();
        for (int frame = 0; frame < 128; frame++) {
            verify(grid, 256);
            for (int job = 0; job < 256; job++) {
                int flags = (int) data.get(job * 4 + 3);
                assertTrue((flags & SdfGiGrid.FRESH) != 0);
                seen.set(flags & (SdfGiGrid.FRESH - 1));
            }
        }
        assertEquals(32768, seen.cardinality());
        grid.move(new Vector3f(130, -65, 92));
        assertTrue(verify(grid, 256) > 256);
    }

    @Test
    public void stationaryGridPairsEverySlotWithinTwoSweeps() {
        SdfGiGrid grid = new SdfGiGrid(3, 0.5f);
        grid.move(Vector3f.ZERO);
        for (int pass = 0; pass < 2; pass++) {
            BitSet seen = new BitSet();
            for (int frame = 0; frame < 48; frame++) {
                verify(grid, 256);
                for (int job = 0; job < 256; job++) {
                    int flags = (int) data.get(job * 4 + 3);
                    assertEquals(pass == 0, (flags & SdfGiGrid.FRESH) != 0);
                    seen.set(flags & (SdfGiGrid.FRESH - 1));
                }
            }
            assertEquals(3 * SdfGiGrid.COUNT, seen.cardinality());
        }
    }

    @Test
    public void rotatingSunCoversVisibleProbesWithoutRestartingOrStarvingTheRest() {
        SdfGiGrid grid = new SdfGiGrid(1, 1f);
        grid.move(Vector3f.ZERO);
        verify(grid, 4096);
        verify(grid, 4096);
        Camera camera = new Camera(640, 640);
        camera.setFrustumPerspective(60, 1f, 0.1f, 100f);
        camera.lookAtDirection(Vector3f.UNIT_Z, Vector3f.UNIT_Y);
        camera.setPlaneState(63);
        BoundingBox room = new BoundingBox(new Vector3f(0, 0, 4), 1f, 1f, 1f);
        int[] visits = new int[SdfGiGrid.COUNT];
        int behind = 0;
        for (int frame = 0; frame < 9; frame++) {
            grid.lightChanged();
            assertEquals(64, verify(grid, 64, camera, room));
            for (int job = 0; job < 64; job++) {
                int flags = (int) data.get(job * 4 + 3);
                assertTrue(flags < SdfGiGrid.FRESH);
                visits[flags]++;
                if (data.get(job * 4 + 2) < -2f) {
                    behind++;
                }
            }
        }
        assertTrue(behind > 0);
        assertEquals(63, camera.getPlaneState());
        // Include the one-cell trilinear footprint outside the room bounds.
        for (int z = 2; z <= 6; z++) {
            for (int y = -2; y <= 2; y++) {
                for (int x = -2; x <= 2; x++) {
                    int slot = SdfGiGrid.slot(x, y, z);
                    assertTrue("unvisited " + slot, visits[slot] > 0);
                }
            }
        }
        // Once the last two passes settle, ordinary traversal covers the
        // entire grid exactly once per 4096 jobs again.
        for (int frame = 0; frame < 20; frame++) {
            verify(grid, 64, camera, room);
        }
        BitSet seen = new BitSet();
        for (int frame = 0; frame < 64; frame++) {
            verify(grid, 64, camera, room);
            for (int job = 0; job < 64; job++) {
                seen.set((int) data.get(job * 4 + 3));
            }
        }
        assertEquals(SdfGiGrid.COUNT, seen.cardinality());
    }

    @Test
    public void everyLongCascadeReceivesRegularAndRelightVisitsAfterWarmup() {
        for (int levels = 5; levels <= 8; levels++) {
            SdfGiGrid grid = new SdfGiGrid(levels, 0.5f);
            grid.move(Vector3f.ZERO);
            for (int frame = 0; frame < 2 * levels; frame++) {
                verify(grid, SdfGiGrid.COUNT);
            }
            verify(grid, levels * 8);
            int[] visits = new int[levels];
            for (int i = 0; i < levels * 8; i++) {
                visits[(int) data.get(i * 4 + 3) / SdfGiGrid.COUNT]++;
            }
            for (int count : visits) {
                assertEquals(8, count);
            }
            Camera camera = new Camera(1280, 720);
            camera.setFrustumPerspective(70, 16f / 9f, 0.1f, 500f);
            grid.lightChanged();
            verify(grid, 256, camera, null);
            BitSet levelsSeen = new BitSet();
            for (int i = 0; i < 192; i++) {
                levelsSeen.set((int) data.get(i * 4 + 3) / SdfGiGrid.COUNT);
            }
            assertEquals(levels, levelsSeen.cardinality());
        }
    }

    @Test
    public void visibleStripsKeepSingleWritersAcrossRapidScrollsAndTeleports() {
        SdfGiGrid grid = new SdfGiGrid(5, 0.5f);
        Camera camera = new Camera(1280, 720);
        camera.setFrustumPerspective(60, 16f / 9f, 0.1f, 500f);
        for (int frame = 0; frame < 120; frame++) {
            camera.setLocation(new Vector3f(frame * 0.2f, 0f, frame * 0.5f));
            grid.move(camera.getLocation());
            verify(grid, 256, camera, null);
        }
        grid.move(new Vector3f(-1024, 0, -1024));
        assertEquals(5 * SdfGiGrid.COUNT, verify(grid, 256, camera, null));
    }

    @Test
    public void relightingRespectsScrollPrioritiesAndVariableBudgets() {
        Camera camera = new Camera(1280, 720);
        camera.setFrustumPerspective(60, 16f / 9f, 0.1f, 500f);
        SdfGiGrid grid = new SdfGiGrid(3, 0.5f);
        grid.move(Vector3f.ZERO);
        for (int frame = 0; frame < 6; frame++) {
            verify(grid, 4096);
        }
        camera.setLocation(new Vector3f(-0.1f, 0, 0));
        grid.move(camera.getLocation());
        grid.lightChanged();
        verify(grid, 256, camera, null);
        for (int i = 0; i < 128; i++) {
            assertTrue(((int) data.get(i * 4 + 3) & SdfGiGrid.FRESH) != 0);
        }
        for (int budget : new int[]{1, 17, 256, 4096}) {
            grid.lightChanged();
            verify(grid, budget, camera, null);
        }
        grid.lightChanged();
        assertTrue(grid.move(new Vector3f(8192, 0, -8192)));
        assertEquals(12288, verify(grid, 256, camera, null));
    }

    @Test
    public void visibleStripAndItsComplementPrecedeHiddenCells() {
        SdfGiGrid grid = new SdfGiGrid(2, 0.5f);
        grid.move(Vector3f.ZERO);
        for (int i = 0; i < 4; i++) {
            verify(grid, 4096);
        }
        Camera camera = new Camera(640, 640);
        camera.setFrustumPerspective(50, 1f, 0.1f, 50f);
        camera.setLocation(new Vector3f(0.5f, 0, 0));
        Vector3f target = new Vector3f(4, -1.5f, 0);
        camera.lookAt(target, Vector3f.UNIT_Y);
        BoundingBox bounds = new BoundingBox(target, 0.1f, 0.1f, 0.1f);
        grid.move(camera.getLocation());
        verify(grid, 64, camera, bounds);
        int first = (int) data.get(3);
        assertEquals(4f, data.get(0), 0f);
        assertTrue(data.get(1) < 0f);
        assertTrue((first & SdfGiGrid.SEED) != 0);
        assertTrue((first & SdfGiGrid.FRESH) != 0);
        verify(grid, 64, camera, bounds);
        int second = (int) data.get(3);
        assertEquals(first & (SdfGiGrid.FRESH - 1), second & (SdfGiGrid.FRESH - 1));
        assertTrue((second & SdfGiGrid.SECOND) != 0);
        assertEquals(0, second & SdfGiGrid.FRESH);
    }

    @Test
    public void negativeScrollBorrowsOnlyUnwrittenParentsAndNeverAfterTeleport() {
        SdfGiGrid grid = new SdfGiGrid(3, 0.5f);
        grid.move(Vector3f.ZERO);
        for (int i = 0; i < 6; i++) {
            verify(grid, 4096);
        }
        grid.move(new Vector3f(-1.5f, -0.5f, -1f));
        int borrowed = 0;
        int conflicts = 0;
        for (int batch = 0; batch < 4; batch++) {
            int tasks = verify(grid, 1024);
            BitSet busy = new BitSet();
            for (int job = 0; job < tasks; job++) {
                busy.set((int) data.get(job * 4 + 3) & (SdfGiGrid.FRESH - 1));
            }
            for (int job = 0; job < 1024; job++) {
                int flags = (int) data.get(job * 4 + 3);
                int level = (flags & (SdfGiGrid.FRESH - 1)) / SdfGiGrid.COUNT;
                if (level == 2 || (flags & SdfGiGrid.FRESH) == 0) {
                    continue;
                }
                float step = 0.5f * (1 << level);
                int x = Math.round(data.get(job * 4) / step);
                int y = Math.round(data.get(job * 4 + 1) / step);
                int z = Math.round(data.get(job * 4 + 2) / step);
                int start = (level + 1) * SdfGiGrid.COUNT;
                boolean conflict = false;
                for (int i = x >> 1; i <= ((x + 1) >> 1); i++) {
                    for (int j = y >> 1; j <= ((y + 1) >> 1); j++) {
                        for (int k = z >> 1; k <= ((z + 1) >> 1); k++) {
                            conflict |= busy.get(start + SdfGiGrid.slot(i, j, k));
                        }
                    }
                }
                if (conflict) {
                    assertEquals(0, flags & SdfGiGrid.SEED);
                    conflicts++;
                } else if ((flags & SdfGiGrid.SEED) != 0) {
                    int upper = flags >> 19;
                    for (int axis = 0; axis < 3; axis++) {
                        int cell = Math.round(data.get(job * 4 + axis) / step);
                        assertEquals((cell >> 4) & 1, (upper >> axis) & 1);
                    }
                    borrowed++;
                }
            }
        }
        assertTrue(borrowed > 0);
        assertTrue(conflicts > 0);
        grid.move(new Vector3f(64f, 0, 0));
        verify(grid, 128);
        for (int job = 0; job < 128; job++) {
            assertEquals(0, (int) data.get(job * 4 + 3) & SdfGiGrid.SEED);
        }
    }

    @Test
    public void oneWriterPerSlotEvenDuringNegativeScrollAndTeleport() {
        SdfGiGrid grid = new SdfGiGrid(3, 0.5f);
        assertTrue(grid.move(Vector3f.ZERO));
        assertEquals(12288, verify(grid, 256));
        assertEquals(256, grid.size());
        assertFalse(grid.move(new Vector3f(0.49f, 0f, 0f)));
        assertEquals(256, verify(grid, 256));
        assertTrue(grid.move(new Vector3f(-0.1f, 0.7f, -0.5f)));
        assertEquals(-4.5f, grid.origins[0].x, 0f);
        assertTrue(verify(grid, 256) > 256);
        for (int i = 0; i < 160; i++) {
            verify(grid, 256);
        }
        assertEquals(12288, grid.size());
        assertTrue(grid.move(new Vector3f(8192f, 0, -8192f)));
        assertEquals(12288, verify(grid, 1));
        assertEquals(1, grid.size());
    }

    @Test
    public void streamedPagesReplaceProvisionalHistoryOnTheNextVisitOnly() {
        SdfGiGrid grid = new SdfGiGrid(1, 1f);
        grid.move(Vector3f.ZERO);
        verify(grid, 4096);
        grid.discardProvisionalHistory();
        assertEquals(4096, grid.size());
        BitSet replaced = new BitSet();
        for (int batch = 0; batch < 4; batch++) {
            assertEquals(2048, verify(grid, 2048));
            for (int i = 0; i < 2048; i++) {
                int flags = (int) data.get(4 * i + 3);
                int slot = flags & 4095;
                assertEquals(!replaced.get(slot), flags >= SdfGiGrid.FRESH);
                assertEquals(!replaced.get(slot), (flags & SdfGiGrid.SAME_CELL) != 0);
                replaced.set(slot);
            }
        }
        assertEquals(4096, replaced.cardinality());
    }

    @Test
    public void scrollDuringPageRefreshDoesNotFadeFromReassignedTiles() {
        SdfGiGrid grid = new SdfGiGrid(1, 1f);
        grid.move(Vector3f.ZERO);
        verify(grid, 4096);
        grid.discardProvisionalHistory();
        grid.move(Vector3f.UNIT_X);
        verify(grid, 4096);
        for (int i = 0; i < 4096; i++) {
            int flags = (int) data.get(4 * i + 3);
            assertTrue((flags & SdfGiGrid.FRESH) != 0);
            assertEquals(data.get(4 * i) != 8f, (flags & SdfGiGrid.SAME_CELL) != 0);
        }
    }

    @Test
    public void singleLevelWrapKeepsOverlapAndResetsNewSlice() {
        SdfGiGrid grid = new SdfGiGrid(1, 1f);
        grid.move(Vector3f.ZERO);
        verify(grid, 4096);
        grid.move(Vector3f.UNIT_X);
        assertEquals(3840, grid.size());
        verify(grid, 4096);
        int fresh = 0;
        for (int i = 0; i < 4096; i++) {
            if (data.get(4 * i + 3) >= SdfGiGrid.FRESH) {
                fresh++;
                assertEquals(8f, data.get(4 * i), 0f);
            }
        }
        assertEquals(256, fresh);
        grid.reset();
        assertTrue(grid.move(Vector3f.UNIT_X));
        assertEquals(4096, verify(grid, 32));
        assertEquals(32, grid.size());
    }

    @Test
    public void movingLightRefreshesVisibleNearCornersWithoutStarvingOtherLevels() {
        SdfGiGrid grid = new SdfGiGrid(3, 0.5f);
        grid.move(Vector3f.ZERO);
        for (int i = 0; i < 6; i++) {
            verify(grid, 4096);
        }
        Camera camera = new Camera(1280, 720);
        camera.setFrustumPerspective(45, 16f / 9f, 0.01f, 500f);
        camera.lookAtDirection(Vector3f.UNIT_Z, Vector3f.UNIT_Y);
        int[] visits = new int[3 * SdfGiGrid.COUNT];
        for (int frame = 0; frame < 12; frame++) {
            grid.lightChanged();
            grid.trackMovingLight();
            assertEquals(256, verify(grid, 256, camera, null));
            for (int i = 0; i < 256; i++) {
                visits[(int) data.get(i * 4 + 3) & (SdfGiGrid.FRESH - 1)]++;
            }
        }
        assertTrue(visits[SdfGiGrid.slot(0, 0, 1)] >= 3);
        assertTrue(visits[SdfGiGrid.slot(0, 1, 3)] >= 3);
        assertTrue(java.util.Arrays.stream(visits, 8192, 12288).sum() > 0);
        assertEquals(1, verify(grid, 1, camera, null));
    }

    @Test
    public void rotatingSunRefreshesSmallRoomTogetherFromOutside() {
        SdfGiGrid grid = new SdfGiGrid(3, 0.5f);
        grid.move(new Vector3f(-0.04f, 0.91f, -0.35f));
        for (int i = 0; i < 6; i++) {
            verify(grid, 4096);
        }
        Camera camera = new Camera(1280, 720);
        camera.setFrustumPerspective(45f, 16f / 9f, 0.01f, 500f);
        camera.setLocation(new Vector3f(-0.04f, 0.91f, -1.83f));
        camera.lookAtDirection(Vector3f.UNIT_Z, Vector3f.UNIT_Y);
        BoundingBox room = new BoundingBox(new Vector3f(0f, 0.91f, 0.7f), 0.695f, 0.686f, 0.7f);
        for (int frame = 0; frame < 8; frame++) {
            grid.lightChanged();
            grid.trackMovingLight();
            assertEquals(256, verify(grid, 256, camera, room));
            BitSet slots = new BitSet();
            for (int i = 0; i < 256; i++) {
                slots.set((int) data.get(i * 4 + 3) & (SdfGiGrid.FRESH - 1));
            }
            // Include the back wall and its far interpolation corners.
            for (int z = 0; z <= 4; z++) {
                for (int y = 0; y <= 4; y++) {
                    for (int x = -2; x <= 2; x++) {
                        assertTrue(slots.get(SdfGiGrid.slot(x, y, z)));
                    }
                }
            }
            assertTrue(slots.nextSetBit(4096) >= 0);
        }
        assertEquals(1, verify(grid, 1, camera, room));
    }

    @Test
    public void smallSunStepsCanPairButLightCutsCannot() {
        float[] old = new float[8 * 12 + 9 * 4];
        old[1] = 1f;
        old[4] = 1f;
        old[11] = -1f;
        old[96] = 0.15f;
        old[99] = 1f;
        float[] next = old.clone();
        next[0] = 0.01f;
        next[96] = 0.151f;
        assertEquals(1, SdfGiProcessor.lightingStep(old, next, 1, 4f, 64, 0f));
        next[0] = 0.075f;
        assertEquals(2, SdfGiProcessor.lightingStep(old, next, 1, 4f, 64, 0f));
        next[0] = 0.125f;
        assertEquals(5, SdfGiProcessor.lightingStep(old, next, 1, 4f, 64, 0f));
        next[0] = 0.5f;
        assertEquals(SdfGiProcessor.LIGHT_CUT, SdfGiProcessor.lightingStep(old, next, 1, 4f, 64, 0f));
        next[0] = 0f;
        next[4] = 0f;
        assertEquals(SdfGiProcessor.LIGHT_CUT, SdfGiProcessor.lightingStep(old, next, 1, 4f, 64, 0f));
        next[4] = 1f;
        next[96] = 0f;
        assertEquals(SdfGiProcessor.LIGHT_CUT, SdfGiProcessor.lightingStep(old, next, 1, 4f, 64, 0f));
        next[96] = old[96];
        next[99] = 1.02f;
        assertEquals(1, SdfGiProcessor.lightingStep(old, next, 1, 4f, 64, 0f));
        next[99] = 0f;
        assertEquals(SdfGiProcessor.LIGHT_CUT, SdfGiProcessor.lightingStep(old, next, 1, 4f, 64, 0f));
    }

    @Test
    public void skyProjectionCanCrossBlackAfterSunStops() {
        float[] before = new float[8 * 12 + 9 * 4];
        before[0] = 1f;
        before[4] = 1f;
        before[11] = -1f;
        before[96] = 0.005f;
        before[99] = 1f;
        float[] after = before.clone();
        // The SH readback can arrive after the last direction change.
        after[96] = 0f;
        assertEquals(1, SdfGiProcessor.lightingStep(before, after, 1, 2f, 64, 0.1f));
        assertEquals(1, SdfGiProcessor.lightingStep(after, before, 1, 2f, 64, 0.1f));
        assertEquals(SdfGiProcessor.LIGHT_CUT, SdfGiProcessor.lightingStep(before, after, 1, 2f, 64, 0f));
        after[96] = 1f;
        assertTrue(SdfGiProcessor.lightingStep(before, after, 1, 2f, 64, 0.1f) > 1);
        after[99] = 0f;
        assertEquals(SdfGiProcessor.LIGHT_CUT, SdfGiProcessor.lightingStep(before, after, 1, 2f, 64, 0.1f));
    }

    @Test
    public void rotationUsesTheFullDirectionAndProbeRayDensity() {
        for (int axis = 0; axis < 3; axis++) {
            float[] before = new float[8 * 12 + 9 * 4];
            before[axis] = 1f;
            before[4] = 1f;
            before[11] = -1f;
            float[] after = before.clone();
            after[axis] = (float) Math.cos(0.1);
            after[(axis + 1) % 3] = (float) Math.sin(0.1);
            int coarse = SdfGiProcessor.lightingStep(before, after, 1, 2f, 32, 0f);
            int fine = SdfGiProcessor.lightingStep(before, after, 1, 2f, 128, 0f);
            assertTrue(coarse < fine);
            assertTrue(fine < SdfGiProcessor.LIGHT_CUT);
            after[4] = 0.89f;
            assertEquals(coarse, SdfGiProcessor.lightingStep(before, after, 1, 2f, 32, 0f));
        }
    }

    @Test
    public void pointLightMotionScalesWithReachAndProbeSpacing() {
        float[] before = new float[8 * 12 + 9 * 4];
        before[3] = 8f;
        before[4] = 1f;
        before[11] = -1f;
        float[] after = before.clone();
        after[0] = 0.1f;
        after[1] = -0.1f;
        after[2] = 0.1f;
        after[3] = 8.2f;
        assertEquals(1, SdfGiProcessor.lightingStep(before, after, 1, 2f, 64, 0f));
        assertEquals(SdfGiProcessor.LIGHT_CUT, SdfGiProcessor.lightingStep(before, after, 1, 0.15f, 64, 0f));
        after[3] = 12f;
        assertEquals(5, SdfGiProcessor.lightingStep(before, after, 1, 2f, 64, 0f));
        after[3] = Float.MAX_VALUE;
        assertEquals(SdfGiProcessor.LIGHT_CUT, SdfGiProcessor.lightingStep(before, after, 1, 2f, 64, 0f));
        before[3] = 0.15f;
        after[3] = before[3];
        assertEquals(SdfGiProcessor.LIGHT_CUT, SdfGiProcessor.lightingStep(before, after, 1, 2f, 64, 0f));
    }

    @Test
    public void spotLightCanMoveTurnResizeAndAdjustBothConeEdges() {
        float[] before = new float[8 * 12 + 9 * 4];
        before[3] = 5f;
        before[4] = 1f;
        before[7] = (float) Math.cos(0.1);
        before[9] = -1f;
        before[11] = (float) Math.cos(0.3);
        float[] after = before.clone();
        after[2] = 0.05f;
        after[3] = 4.9f;
        after[7] = (float) Math.cos(0.11);
        after[9] = (float) -Math.cos(0.02);
        after[10] = (float) Math.sin(0.02);
        after[11] = (float) Math.cos(0.31);
        assertEquals(1, SdfGiProcessor.lightingStep(before, after, 1, 1f, 64, 0f));
        after[11] = (float) Math.cos(0.7);
        assertEquals(SdfGiProcessor.LIGHT_CUT, SdfGiProcessor.lightingStep(before, after, 1, 1f, 64, 0f));
        after[11] = before[11];
        after[7] = (float) Math.cos(0.25);
        assertTrue(SdfGiProcessor.lightingStep(before, after, 1, 1f, 64, 0f) > 1);
        after[7] = before[7];
        after[9] = 0f;
        after[10] = 1f;
        assertEquals(SdfGiProcessor.LIGHT_CUT, SdfGiProcessor.lightingStep(before, after, 1, 1f, 64, 0f));
    }

    @Test
    public void provisionalBlendingNeverAppliesToNewOccupants() {
        SdfGiGrid grid = new SdfGiGrid(1, 1f);
        grid.move(Vector3f.ZERO);
        verify(grid, 4096);
        grid.trackMovingLight();
        grid.discardProvisionalHistory();
        grid.move(Vector3f.UNIT_X);
        verify(grid, 4096);
        int blended = 0;
        for (int i = 0; i < 4096; i++) {
            int flags = (int) data.get(i * 4 + 3);
            if ((flags & SdfGiGrid.PROVISIONAL) != 0) {
                assertTrue((flags & SdfGiGrid.FRESH) != 0);
                assertTrue(data.get(i * 4) < 8f);
                blended++;
            }
        }
        assertEquals(3840, blended);
    }

    private int verify(SdfGiGrid grid, int count) {
        return verify(grid, count, null, null);
    }

    private int verify(SdfGiGrid grid, int count, Camera camera, BoundingBox bounds) {
        data.clear();
        int tasks = grid.prepare(data, count, false, camera, bounds);
        assertEquals(tasks * 4, data.position());
        BitSet used = new BitSet();
        for (int i = 0; i < tasks; i++) {
            int flags = (int) data.get(i * 4 + 3);
            int index = flags & (SdfGiGrid.FRESH - 1);
            assertFalse(used.get(index));
            used.set(index);
            assertTrue(index < grid.origins.length * 4096);
            assertEquals(i >= count, (flags & SdfGiGrid.CLEAR) != 0);
            if (i < count) {
                int level = index / 4096;
                float step = (1 << level) * (grid.origins.length == 1 ? 1f : .5f);
                for (int axis = 0; axis < 3; axis++) {
                    float world = data.get(4 * i + axis);
                    float local = (world - grid.origins[level].get(axis)) / step;
                    assertTrue(local >= 0 && local < 16);
                    assertEquals((index >> (4 * axis)) & 15, Math.round(world / step) & 15);
                }
            }
        }
        return tasks;
    }

    @Test
    public void feedbackHasHysteresisAndNeverExceedsTheConfiguredMaximum() {
        assertEquals(100, SdfGiBudget.adjust(100, 256, 1f, 0.99f));
        assertEquals(80, SdfGiBudget.adjust(100, 256, 1f, 1.5f));
        assertEquals(112, SdfGiBudget.adjust(100, 256, 1f, 0.5f));
        assertEquals(64, SdfGiBudget.adjust(100, 64, 1f, 0.5f));
        assertEquals(1, SdfGiBudget.adjust(1, 256, 1f, 8f));
    }
}
