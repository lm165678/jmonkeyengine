package com.jme3.scene.plugins.sdf;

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
    private final FloatBuffer data = FloatBuffer.allocate(3 * 4096 * 4);

    @Test
    public void projectSettingsAreBoundedAndRoundTripIndependently() {
        Properties p = new Properties();
        p.setProperty("depthPrePass", "Auto");
        SDFGISettings source = SDFGISettings.fromProperties(p);
        assertFalse(source.isEnabled());
        assertFalse(source.isHalfResolution());
        assertTrue(source.isFarField());
        assertTrue(source.isSurfaceCards());
        assertFalse(source.isAsyncFarField());
        assertFalse(source.isGpuDistanceField());
        assertFalse(source.isVoxelOcclusion());
        assertFalse(source.isSharedVoxelization());
        assertFalse(source.isSdfShadows());
        source.setFarField(false);
        source.setSurfaceCards(false);
        source.setAsyncFarField(true);
        source.setGpuDistanceField(true);
        source.setVoxelOcclusion(true);
        source.setSharedVoxelization(true);
        source.setSdfShadows(true);
        assertEquals(1f, source.getBaseProbeSpacing(), 0f);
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
        assertFalse(copy.isSurfaceCards());
        assertTrue(copy.isAsyncFarField());
        assertTrue(copy.isGpuDistanceField());
        assertTrue(copy.isVoxelOcclusion());
        assertTrue(copy.isSharedVoxelization());
        assertTrue(copy.useSharedVoxelization());
        assertTrue(copy.isSdfShadows());
        for (String key : new String[]{"farField", "surfaceCards", "gpuDistanceField", "asyncFarField",
                "voxelOcclusion", "sharedVoxelization", "sdfShadows"}) {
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
        assertEquals(64 * 64 * 64, SdfGiVoxels.changedCells(SdfGiVoxels.scroll(a, b, 0.075f, 8)));
        assertEquals(64 * 64 * 64, SdfGiVoxels.changedCells(SdfGiVoxels.scroll(b, a, 0.075f, 8)));
        assertFalse(SdfGiVoxels.containsVisibility(a, b, 0.075f));
        Vector3f step = new Vector3f(-0.6f, 0, 0);
        assertEquals(8 * 64 * 64, SdfGiVoxels.changedCells(SdfGiVoxels.scroll(Vector3f.ZERO, step, 0.075f, 8)));
        assertTrue(SdfGiVoxels.containsVisibility(step, Vector3f.ZERO, 0.075f));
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
                replaced.set(slot);
            }
        }
        assertEquals(4096, replaced.cardinality());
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

    private int verify(SdfGiGrid grid, int count) {
        data.clear();
        int tasks = grid.prepare(data, count);
        assertEquals(tasks * 4, data.position());
        BitSet used = new BitSet();
        for (int i = 0; i < tasks; i++) {
            int flags = (int) data.get(i * 4 + 3);
            int index = flags & 16383;
            assertFalse(used.get(index));
            used.set(index);
            assertTrue(index < grid.origins.length * 4096);
            assertEquals(i >= count, flags >= SdfGiGrid.CLEAR);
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
