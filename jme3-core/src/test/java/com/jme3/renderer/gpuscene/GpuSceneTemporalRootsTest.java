/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.gpuscene;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.material.Material;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.renderer.temporal.TemporalScene;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.scene.shape.Box;
import com.jme3.system.NullRenderer;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class GpuSceneTemporalRootsTest {
    private final DesktopAssetManager assets = new DesktopAssetManager(true);
    private final RenderManager manager = new RenderManager(new NullRenderer() {
        @Override
        public void memoryBarrier(int barriers) {
            // Empty roots have no GPU writes to synchronize.
        }
    });
    private final ViewPort view = manager.createMainView("Multi-root", new Camera(64, 64));

    @Test
    public void outerLayerRecognizesInnerHistoryAcrossDisabledLayer() throws Exception {
        Node models = new Node();
        Geometry ship = new Geometry("Ship", new Box(1, 1, 1));
        ship.setMaterial(new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md"));
        models.attachChild(ship);
        models.updateGeometricState();
        GpuScenePipeline inner = new GpuScenePipeline(assets, models);
        GpuScenePipeline middle = new GpuScenePipeline(assets, new Node(), inner);
        GpuScenePipeline outer = new GpuScenePipeline(assets, new Node(), middle);
        inner.setEnabled(true);
        middle.setEnabled(false);
        outer.setEnabled(true);
        outer.initialize(manager, view);
        try {
            // Register real geometry without issuing a compute dispatch on NullRenderer.
            var collect = GpuScenePipeline.class.getDeclaredMethod("collect", Spatial.class);
            collect.setAccessible(true);
            collect.invoke(inner, models);
            assertTrue(inner.ownsTemporalGeometry(ship));
            assertTrue(outer.ownsTemporalGeometry(ship));
            assertFalse(outer.ownsTemporalGeometry(new Geometry("Fallback", ship.getMesh())));
            inner.setEnabled(false);
            assertFalse(outer.ownsTemporalGeometry(ship));
        } finally {
            outer.cleanup();
        }
    }

    private static final class FallbackRoot extends Node {
        int visits;

        @Override
        public List<Spatial> getChildren() {
            visits++;
            return super.getChildren();
        }
    }

    @Test
    public void captureFallbackOnceEvenWhenLastLayerIsDisabled() {
        Node models = new Node();
        Node debug = new Node();
        FallbackRoot fallback = new FallbackRoot();
        Geometry glass = new Geometry("Glass", new Box(1, 1, 1));
        glass.setMaterial(new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md"));
        glass.setQueueBucket(RenderQueue.Bucket.Transparent);
        fallback.attachChild(glass);
        fallback.updateGeometricState();
        view.attachScene(models);
        view.attachScene(debug);
        view.attachScene(fallback);
        GpuScenePipeline inner = new GpuScenePipeline(assets, models);
        GpuScenePipeline outer = new GpuScenePipeline(assets, debug, inner);
        outer.setEnabled(true);
        manager.setPipeline(view, outer);
        outer.initialize(manager, view);
        try (TemporalScene motion = new TemporalScene(assets, manager, view)) {
            view.setTemporalScene(motion);
            for (boolean enabled : new boolean[]{true, false, true}) {
                inner.setEnabled(enabled);
                fallback.visits = 0;
                outer.render(view.getQueue());
                assertEquals(1, fallback.visits);
            }
        } finally {
            view.setTemporalScene(null);
            outer.cleanup();
        }
    }
}
