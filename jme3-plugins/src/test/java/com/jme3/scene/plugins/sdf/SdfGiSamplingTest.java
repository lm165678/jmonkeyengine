package com.jme3.scene.plugins.sdf;

import com.jme3.math.Vector3f;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.FloatBuffer;
import java.util.BitSet;
import java.util.Properties;
import org.junit.Test;
import static org.junit.Assert.*;

public class SdfGiSamplingTest {
    @Test
    public void distanceTransitionIsOptInAndIndependentOfProbeHistory() {
        Properties saved = new Properties();
        saved.setProperty("sdfgi.openBoundary", "true");
        SDFGISettings project = SDFGISettings.fromProperties(saved);
        assertFalse(project.isSmoothDistanceTransition());
        project.setSmoothDistanceTransition(true);
        new SDFGISettings(project).writeTo(saved);
        SDFGISettings loaded = SDFGISettings.fromProperties(saved);
        assertTrue(loaded.isSmoothDistanceTransition());
        Properties scene = new Properties();
        scene.setProperty("sdfgi.smoothDistanceTransition", "false");
        SDFGISettings restored = loaded.withOverrides(scene);
        assertFalse(restored.isSmoothDistanceTransition());
        assertTrue(restored.isOpenBoundary());
        assertEquals(project.getHysteresis(), restored.getHysteresis(), 0f);
        assertEquals(project.getConvergenceFrames(), restored.getConvergenceFrames());
        assertTrue(loaded.isSmoothDistanceTransition());
    }

    @Test
    public void openBoundaryDefaultsOffAndCanBeOverriddenPerScene() {
        Properties saved = new Properties();
        assertFalse(SDFGISettings.fromProperties(saved).isOpenBoundary());
        SDFGISettings project = new SDFGISettings();
        assertFalse(project.isOpenBoundary());
        project.setOpenBoundary(true);
        project.writeTo(saved);
        SDFGISettings copy = new SDFGISettings(SDFGISettings.fromProperties(saved));
        assertTrue(copy.isOpenBoundary());
        Properties scene = new Properties();
        scene.setProperty("sdfgi.openBoundary", "false");
        assertFalse(copy.withOverrides(scene).isOpenBoundary());
        assertTrue(copy.isOpenBoundary());
    }

    @Test
    public void matchedSkyIsOptInAndIndependentOfParentModes() {
        Properties saved = new Properties();
        assertFalse(SDFGISettings.fromProperties(saved).isMatchSkyIntensity());
        SDFGISettings original = new SDFGISettings();
        original.setMatchSkyIntensity(true);
        original.setUnifiedSkySH(false);
        new SDFGISettings(original).writeTo(saved);
        SDFGISettings restored = SDFGISettings.fromProperties(saved);
        assertTrue(restored.isMatchSkyIntensity());
        assertFalse(restored.isUnifiedSkySH());
        Properties local = new Properties();
        local.setProperty("sdfgi.matchSkyIntensity", "false");
        assertFalse(restored.withOverrides(local).isMatchSkyIntensity());
        assertTrue(restored.withOverrides(new Properties()).isMatchSkyIntensity());
    }

    @Test
    public void unifiedSkyDefaultsOnAndSceneOverrideCanRestoreSeparateShading() {
        Properties legacy = new Properties();
        assertTrue(SDFGISettings.fromProperties(legacy).isUnifiedSkySH());
        legacy.setProperty("sdfgi.enabled", "true");
        SDFGISettings existing = SDFGISettings.fromProperties(legacy);
        assertFalse(existing.isUnifiedSkySH());
        Properties scene = new Properties();
        scene.setProperty("sdfgi.unifiedSkySH", "true");
        assertTrue(existing.withOverrides(scene).isUnifiedSkySH());
        assertFalse(existing.isUnifiedSkySH());
        SDFGISettings project = new SDFGISettings();
        assertTrue(project.isUnifiedSkySH());
        Properties saved = new Properties();
        project.writeTo(saved);
        SDFGISettings loaded = new SDFGISettings(SDFGISettings.fromProperties(saved));
        assertTrue(loaded.isUnifiedSkySH());
        Properties local = new Properties();
        local.setProperty("sdfgi.unifiedSkySH", "false");
        assertFalse(loaded.withOverrides(local).isUnifiedSkySH());
        assertTrue(loaded.withOverrides(legacy).isUnifiedSkySH());
        project.setUnifiedSkySH(false);
        project.writeTo(saved);
        assertFalse(SDFGISettings.fromProperties(saved).isUnifiedSkySH());
    }

    @Test
    public void independentGridsAndCoverageRoundTrip() {
        SDFGISettings options = new SDFGISettings();
        assertTrue(options.isUseOcclusion());
        assertEquals(6, options.getPropagationCells());
        assertEquals(128, options.getVisibilityGridSize());
        assertTrue(options.isHalfJumpFlood());
        assertTrue(options.isHalfVisibility());
        assertEquals(1, options.getBounceCount());
        options.setVisibilityGridSize(64);
        assertEquals(256, options.updateBudget());
        options.setGpuDistanceField(true);
        options.setGpuGridSize(128);
        options.setProbeCascades(4);
        options.setMaxDistance(204.8f);
        assertEquals(0.2f, options.getMinCellSize(), 1e-6f);
        assertEquals(12.8f, options.getCascade0Distance(), 1e-6f);
        options.setVoxelOcclusion(true);
        options.setHalfJumpFlood(true);
        options.setSharedVoxelization(true);
        assertFalse(options.useHalfJumpFlood());
        options.setVisibilityGridSize(128);
        options.setHalfVisibility(true);
        assertFalse(options.useSharedVoxelization());
        options.setPropagationCells(0);
        options.setUpdateFrames(16);
        options.setConvergenceFrames(30);
        options.setProbeBias(0.2f);
        options.setYScale(0.75f);
        options.setBounceFeedback(0.33f);
        options.setBounceCount(2);
        options.setReadSkyLight(false);
        options.setUseOcclusion(false);
        Properties values = new Properties();
        options.writeTo(values);
        SDFGISettings copy = new SDFGISettings(SDFGISettings.fromProperties(values));
        Properties saved = new Properties();
        copy.writeTo(saved);
        assertEquals(values, saved);
        assertTrue(copy.useHalfJumpFlood());
        assertEquals(204.8f, copy.getMaxDistance(), 1e-5f);
        assertEquals(1024, copy.updateBudget());
        assertThrows(IllegalArgumentException.class, () -> options.setPropagationCells(1));
        assertThrows(IllegalArgumentException.class, () -> options.setVisibilityGridSize(96));
        assertThrows(IllegalArgumentException.class, () -> options.setYScale(Float.NaN));
        assertThrows(IllegalArgumentException.class, () -> options.setUpdateFrames(17));
    }

    @Test
    public void fixedFrameCycleCoversAllPhysicalSlotsDuringScroll() {
        int count = 4 * SdfGiGrid.COUNT;
        SdfGiGrid grid = new SdfGiGrid(4, 1f, 0.75f, true);
        FloatBuffer buffer = FloatBuffer.allocate(count * 4);
        BitSet seen = new BitSet();
        for (int frame = 0; frame < 16; ++frame) {
            grid.move(new Vector3f(-frame * 0.3f, 2f, 1f));
            buffer.clear();
            int records = grid.prepare(buffer, count / 16, true);
            assertTrue(records <= count);
            for (int i = 0; i < count / 16; i++) {
                int slot = (int) buffer.get(i * 4 + 3) & (SdfGiGrid.FRESH - 1);
                assertFalse(seen.get(slot));
                seen.set(slot);
                int y = Math.round(buffer.get(i * 4 + 1) / (0.75f * (1 << (slot >> 12))));
                assertEquals((slot >> 4) & 15, y & 15);
            }
        }
        assertEquals(count, seen.cardinality());
    }

    @Test
    public void compressedAlbedoAndEmissionUseLinearColorAndAlpha() {
        Mesh triangle = new Mesh();
        triangle.setBuffer(VertexBuffer.Type.Position, 3, new float[9]);
        triangle.setBuffer(VertexBuffer.Type.TexCoord, 2, new float[6]);
        byte[] block = new byte[16];
        block[0] = (byte) 128;
        block[9] = (byte) 248;
        Texture2D texture = new Texture2D(new Image(Image.Format.DXT5, 4, 4,
                BufferUtils.createByteBuffer(block), ColorSpace.sRGB));
        VertexBuffer uv = triangle.getBuffer(VertexBuffer.Type.TexCoord);
        SdfGiAlbedo diffuse = SdfGiAlbedo.create(texture, uv);
        SdfGiAlbedo emission = SdfGiAlbedo.create(texture, uv, 2f);
        assertEquals(255, diffuse.triangle(triangle.getIndicesAsList(), 0, 0xffffff));
        assertEquals(64, emission.triangle(triangle.getIndicesAsList(), 0, 0xffffff));
        assertNull(SdfGiAlbedo.create(texture, null));
    }
}
