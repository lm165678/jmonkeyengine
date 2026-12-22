package com.jme3.shadow;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.light.DirectionalLight;
import com.jme3.renderer.*;
import com.jme3.renderer.framegraph.FrameGraph;
import com.jme3.renderer.gpuscene.ShadowCasterBatch;
import com.jme3.renderer.queue.GeometryList;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.scene.instancing.InstancedNode;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Box;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.material.Material;
import java.util.List;
import com.jme3.system.NullRenderer;
import org.junit.Test;
import static org.junit.Assert.*;

public class ShadowManagerTest {
    @Test
    public void cachedShadowChildrenPreserveMixedNodesAndFollowRegrouping() {
        for (boolean gpu : new boolean[]{false, true}) {
            RenderManager manager = new RenderManager(new NullRenderer());
            manager.setGpuSceneEnabled(gpu);
            ViewPort view = new ViewPort("test", new Camera(32, 32));
            InstancedNode plants = new InstancedNode("plants");
            Material material = new Material(new DesktopAssetManager(true),
                    "Common/MatDefs/Misc/Unshaded.j3md");
            material.setBoolean("UseInstancing", true);
            Geometry plant = new Geometry("source", new Box(1, 1, 1));
            plant.setMaterial(material);
            plants.attachChild(plant);
            plants.instance();
            Geometry packet = plants.getInstanceBatch(plant);
            Node mixed = new Node("other");
            plants.attachChild(mixed);
            plants.updateGeometricState();
            view.attachScene(plants);
            ShadowManager shadows = manager.getShadowManager(view);
            shadows.setEnabled(false);
            try (FrameGraph graph = new FrameGraph()) {
                shadows.appendPasses(graph);
                List<Spatial> children = shadows.shadowChildren(plants);
                assertEquals(List.of(packet, mixed), children);
                plant.move(1, 0, 0);
                assertSame(children, shadows.shadowChildren(plants));
                Geometry extra = new Geometry("new", plant.getMesh());
                extra.setMaterial(material);
                plants.attachChild(extra);
                plants.updateGeometricState();
                shadows.appendPasses(graph);
                assertTrue(shadows.shadowChildren(plants).contains(extra));
                plants.instance(extra);
                plants.updateGeometricState();
                shadows.appendPasses(graph);
                assertEquals(List.of(packet, mixed), shadows.shadowChildren(plants));
                mixed.removeFromParent();
                plants.updateGeometricState();
                shadows.appendPasses(graph);
                assertEquals(List.of(packet), shadows.shadowChildren(plants));
            } finally {
                shadows.close();
            }
        }
    }

    @Test
    public void shadowCameraAndBiasChooseDetailWithoutChangingSource() {
        Camera camera = new Camera(512, 512);
        camera.setParallelProjection(true);
        camera.setFrustum(1, 500, -10, 10, 10, -10);
        Box box = new Box(1, 1, 1);
        VertexBuffer index = box.getBuffer(VertexBuffer.Type.Index);
        box.setLodLevels(new VertexBuffer[]{index, index, index});
        Geometry g = new Geometry("test", box);
        g.setLocalTranslation(0, 0, 20);
        g.updateGeometricState();
        assertEquals(0, ShadowManager.shadowLevel(g, camera, ShadowManager.shadowScale(camera, 0)));
        assertEquals(1, ShadowManager.shadowLevel(g, camera, ShadowManager.shadowScale(camera, 1)));
        camera.setFrustum(1, 500, -40, 40, 40, -40);
        assertEquals(2, ShadowManager.shadowLevel(g, camera, ShadowManager.shadowScale(camera, 0)));
        assertEquals(1, ShadowManager.shadowLevel(g, camera, ShadowManager.shadowScale(camera, -1)));
        camera.setFrustumPerspective(90, 1, 1, 500);
        assertEquals(1, ShadowManager.shadowLevel(g, camera, ShadowManager.shadowScale(camera, 0)));
        assertEquals(0, g.getLodLevel());
    }

    @Test
    public void shadowBiasRoundTripsAndIsLocalToTheLight() throws java.io.IOException {
        DirectionalLight sun = new DirectionalLight();
        assertEquals(0f, sun.getShadowSettings().getLodBias(), 0f);
        org.junit.Assert.assertFalse(sun.getShadowSettings().isMeshCameraLod());
        sun.getShadowSettings().setMeshCameraLod(true);
        sun.getShadowSettings().setLodBias(1.5f);
        var bytes = new java.io.ByteArrayOutputStream();
        new com.jme3.export.binary.BinaryExporter().save(sun, bytes);
        var restored = (DirectionalLight) new com.jme3.export.binary.BinaryImporter().load(bytes.toByteArray());
        assertEquals(1.5f, restored.getShadowSettings().getLodBias(), 0f);
        org.junit.Assert.assertTrue(restored.getShadowSettings().isMeshCameraLod());
        restored.getShadowSettings().setLodBias(-1f);
        assertEquals(1.5f, sun.getShadowSettings().getLodBias(), 0f);
        assertThrows(IllegalArgumentException.class, () -> sun.getShadowSettings().setLodBias(Float.NaN));
    }

    @Test
    public void previewRestorationReusesCasterBuffersAndCloseRetiresImportsOnce() {
        DesktopAssetManager assets = new DesktopAssetManager(true);
        Material material = new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md");
        Box mesh = new Box(1, 1, 1);
        Geometry first = new Geometry("first", mesh);
        Geometry second = new Geometry("second", mesh);
        first.setMaterial(material);
        second.setMaterial(material);
        first.updateGeometricState();
        second.updateGeometricState();
        List<Geometry> casters = List.of(first, second);
        int[] deletes = new int[2];
        RenderManager manager = new RenderManager(new NullRenderer() {
            @Override
            public void deleteBuffer(VertexBuffer buffer) {
                assertNotSame(mesh.getBuffer(buffer.getBufferType()), buffer);
                deletes[0]++;
            }

            @Override
            public void deleteBuffer(BufferObject buffer) {
                deletes[1]++;
            }
        }) {
            @Override
            public void renderGeometry(Geometry packet) {
                // Buffer lifetime does not depend on shader compilation.
            }
        };
        ShadowCasterBatch batch = new ShadowCasterBatch(assets, casters);
        first.setMaterial(material.clone());
        assertFalse(batch.matchesCatalog(assets, casters));
        first.setMaterial(material);
        assertTrue(batch.matchesCatalog(assets, casters));
        GeometryList visible = new GeometryList(null);
        visible.add(first);
        visible.add(second);
        assertEquals(2, batch.draw(manager, visible, new GeometryList(null)));
        material.setFloat("AlphaDiscardThreshold", 0.5f);
        assertFalse(batch.matchesCatalog(assets, casters));
        batch.close();
        batch.close();
        assertArrayEquals(new int[]{3, 2}, deletes);
    }

    @Test
    public void noCastersSkipShadowWorkAndShadowModeChangesInvalidateCache() {
        RenderManager manager = new RenderManager(new NullRenderer() {
            @Override
            public java.util.EnumSet<Caps> getCaps() {
                return java.util.EnumSet.of(Caps.FloatTexture, Caps.FloatColorBufferRGBA);
            }
        });
        ViewPort view = new ViewPort("test", new Camera(32, 32));
        com.jme3.scene.Node root = new com.jme3.scene.Node();
        com.jme3.scene.Geometry geometry = new com.jme3.scene.Geometry("caster",
                new com.jme3.scene.shape.Box(1, 1, 1));
        geometry.setMaterial(new com.jme3.material.Material(new DesktopAssetManager(true),
                "Common/MatDefs/Misc/Unshaded.j3md"));
        root.attachChild(geometry);
        for (int i = 0; i < 65; i++) {
            root.addLight(new DirectionalLight());
        }
        root.updateGeometricState();
        view.attachScene(root);
        ShadowManager shadows = manager.getShadowManager(view);
        try (FrameGraph graph = new FrameGraph()) {
            shadows.appendPasses(graph);
            root.setShadowMode(com.jme3.renderer.queue.RenderQueue.ShadowMode.CastAndReceive);
            try {
                shadows.appendPasses(graph);
                fail("Casting geometry must restore normal shadow budget enforcement");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("64 active lights"));
            }
            root.setShadowMode(com.jme3.renderer.queue.RenderQueue.ShadowMode.Off);
            shadows.appendPasses(graph);
        } finally {
            shadows.close();
        }
    }

    @Test
    public void settingsBelongToLightIdentityAndViewport() {
        RenderManager manager = new RenderManager(new NullRenderer());
        ViewPort main = new ViewPort("main", new Camera(32, 32));
        ViewPort reflection = new ViewPort("reflection", new Camera(32, 32));
        DirectionalLight a = new DirectionalLight();
        DirectionalLight b = new DirectionalLight();
        a.setName("same-name");
        b.setName("same-name");
        ShadowManager shadows = manager.getShadowManager(main);
        assertTrue(shadows.isEnabled());
        assertSame(shadows.getSettings(a), shadows.getSettings(a));
        shadows.getSettings(a).setEnabled(false);
        assertTrue(shadows.getSettings(b).isEnabled());
        assertTrue(manager.getShadowManager(reflection).getSettings(a).isEnabled());
        assertTrue(a.isCastShadow());
        manager.cleanupRenderPaths();
    }

    @Test
    public void unsupportedHardwareHasQueryableFallback() {
        RenderManager manager = new RenderManager(new NullRenderer() {
            @Override
            public java.util.EnumSet<Caps> getCaps() {
                return java.util.EnumSet.noneOf(Caps.class);
            }
        });
        ShadowManager shadows = manager.getShadowManager(new ViewPort("test", new Camera(32, 32)));
        try (FrameGraph graph = new FrameGraph()) {
            shadows.appendPasses(graph);
            assertNotNull(shadows.getFallbackReason());
        }
        manager.cleanupRenderPaths();
    }

    @Test
    public void legacyRendererHonorsSceneShadowGate() {
        DirectionalLight light = new DirectionalLight();
        DirectionalLightShadowRenderer renderer = new DirectionalLightShadowRenderer(new DesktopAssetManager(true), 64, 1);
        renderer.setLight(light);
        Camera camera = new Camera(32, 32);
        assertTrue(renderer.checkCulling(camera));
        light.setCastShadow(false);
        assertFalse(renderer.checkCulling(camera));
        light.setCastShadow(true);
        assertTrue(renderer.checkCulling(camera));
        light.setEnabled(false);
        assertFalse(renderer.checkCulling(camera));
    }
}
