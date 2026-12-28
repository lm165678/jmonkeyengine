package com.jme3.shadow;

import com.jme3.light.PointLight;
import com.jme3.light.SpotLight;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.system.NullRenderer;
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
        assertEquals(64, TiledShadowAtlas.resolution(512, 512, 2f));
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
            assertTrue(slot.tileSize >= 64);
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
        assertFalse(atlas.fit(128, 1L << 20));
        assertEquals(6, atlas.lights.get(0).maps);
        assertFalse(atlas.fit(4096, 64 * 64 * 4));
    }
}
