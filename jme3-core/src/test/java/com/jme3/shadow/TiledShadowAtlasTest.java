package com.jme3.shadow;

import com.jme3.light.PointLight;
import com.jme3.light.SpotLight;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.system.NullRenderer;
import com.jme3.texture.Image;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class TiledShadowAtlasTest {
    private static ShadowManager.Slot tile(int faces, int size) {
        ShadowManager.Slot slot = new ShadowManager.Slot();
        slot.light = faces == 6 ? new PointLight() : new SpotLight();
        slot.maps = faces;
        slot.tileSize = size;
        slot.x = new int[faces];
        slot.y = new int[faces];
        return slot;
    }

    @Test
    public void requestsAreViewportLocalAndDefaultOff() {
        RenderManager manager = new RenderManager(new NullRenderer());
        ShadowManager a = manager.getShadowManager(new ViewPort("a", new Camera(32, 32)));
        ShadowManager b = manager.getShadowManager(new ViewPort("b", new Camera(32, 32)));
        assertFalse(a.isTileBasedShadowsEnabled());
        a.setTileBasedShadowsEnabled(true);
        assertTrue(a.isTileBasedShadowsEnabled());
        assertFalse(a.isTileBasedShadowsActive());
        assertFalse(b.isTileBasedShadowsEnabled());
        assertFalse(b.usedCrossLightDraw());
        a.close();
        b.close();
    }

    @Test
    public void resolutionHasHysteresisAndPreservesUserMaximum() {
        assertEquals(512, TiledShadowAtlas.resolution(512, 512, 250f));
        assertEquals(256, TiledShadowAtlas.resolution(512, 256, 250f));
        assertEquals(512, TiledShadowAtlas.resolution(512, 256, 300f));
        assertEquals(32, TiledShadowAtlas.resolution(512, 512, 2f));
        assertEquals(32, TiledShadowAtlas.resolution(512, 32, 34f));
        assertEquals(64, TiledShadowAtlas.resolution(512, 64, 34f));
        assertEquals(300, TiledShadowAtlas.resolution(300, 0, 3000f));
    }

    @Test
    public void mixedFacesDoNotOverlapOrExceedBudget() {
        TiledShadowAtlas atlas = new TiledShadowAtlas();
        for (int i = 0; i < 128; i++) {
            atlas.lights.add(tile(i % 3 == 0 ? 1 : 6, i % 2 == 0 ? 512 : 384));
        }
        assertTrue(atlas.fit(4096, 32L << 20));
        assertTrue(atlas.size.x * atlas.size.y * 4 <= 32L << 20);
        List<int[]> boxes = new ArrayList<>();
        for (ShadowManager.Slot slot : atlas.lights) {
            assertTrue(slot.tileSize >= 32);
            for (int i = 0; i < slot.maps; i++) {
                int x = slot.x[i];
                int y = slot.y[i];
                int endX = x + slot.tileSize;
                int endY = y + slot.tileSize;
                assertTrue(x >= 0 && y >= 0 && endX <= atlas.size.x && endY <= atlas.size.y);
                for (int[] b : boxes) {
                    assertTrue(x >= b[2] || y >= b[3] || endX <= b[0] || endY <= b[1]);
                }
                boxes.add(new int[]{x, y, endX, endY});
            }
        }
    }

    @Test
    public void rejectImpossibleLayoutsWithoutDroppingFaces() {
        TiledShadowAtlas atlas = new TiledShadowAtlas();
        atlas.lights.add(tile(6, 512));
        assertFalse(atlas.fit(64, 1L << 20));
        assertEquals(6, atlas.lights.get(0).maps);
        assertFalse(atlas.fit(4096, 64 * 64 * 4));
    }

    @Test
    public void tetrahedronUsesOneTileForFourProjectionsAndCanRevert() {
        TiledShadowAtlas atlas = new TiledShadowAtlas();
        ShadowManager.Slot point = tile(6, 512);
        atlas.lights.add(point);
        atlas.format = Image.Format.Depth16;
        point.tetrahedral = true;
        assertEquals(4, point.projections());
        assertEquals(1, point.tiles());
        assertTrue(atlas.fit(512, 512 * 512 * 2));
        assertEquals(512, point.tileSize);
        point.tetrahedral = false;
        assertEquals(6, point.projections());
        assertEquals(6, point.tiles());
        assertFalse(atlas.pack(512, 512 * 512 * 2));
        assertTrue(atlas.fit(512, 512 * 512 * 2));
        assertTrue(point.tileSize < 512);
    }

    @Test
    public void tetrahedralSeamsProtectAllTentTapsIncludingTies() {
        PointLight point = new PointLight();
        point.setRadius(24f);
        point.setPosition(new Vector3f(4f, -2f, 7f));
        Matrix4f matrix = new Matrix4f();
        for (int size : new int[]{32, 63, 512}) {
            for (int radius = 0; radius <= 2; radius++) {
                for (int face = 0; face < 4; face++) {
                    TetrahedralShadowProjection.project(matrix, point, face, size, radius);
                    for (int x = -4; x <= 4; x++) {
                        for (int y = -4; y <= 4; y++) {
                            for (int z = -4; z <= 4; z++) {
                                int[] dots = {x + y + z, x - y - z, -x + y - z, -x - y + z};
                                int max = Math.max(Math.max(dots[0], dots[1]), Math.max(dots[2], dots[3]));
                                if (max == 0 || dots[face] < max) {
                                    continue;
                                }
                                Vector4f p = matrix.mult(new Vector4f(4 + x, -2 + y, 7 + z, 1));
                                assertTrue(p.w > Math.abs(p.z));
                                float u = p.x / p.w * size / 2;
                                float v = p.y / p.w * size / 2;
                                float axial = face < 2 ? v : u;
                                float lateral = face < 2 ? u : v;
                                float distance = (face % 2 == 0 ? axial : -axial) - Math.abs(lateral);
                                assertTrue(distance >= 2 * (radius + 1));
                                assertTrue(Math.abs(axial) + radius + 1 <= size / 2f);
                            }
                        }
                    }
                }
            }
        }
    }
}
