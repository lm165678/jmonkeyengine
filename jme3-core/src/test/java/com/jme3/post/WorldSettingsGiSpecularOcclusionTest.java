package com.jme3.post;

import com.jme3.app.SceneServicesState;
import com.jme3.app.SimpleApplication;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.material.MatParam;
import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.pipeline.PipelineContext;
import com.jme3.renderer.pipeline.RenderPipeline;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.SceneGraphVisitor;
import com.jme3.shader.VarType;
import com.jme3.system.NullRenderer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.function.Consumer;
import org.junit.Test;
import static org.junit.Assert.*;

/** Scene-level shader policy survives persistence without material mutation. */
public class WorldSettingsGiSpecularOcclusionTest {
    @Test
    public void missingFieldDefaultsOffAndExplicitChoicesRoundTrip() throws Exception {
        Node original = new Node("world");
        WorldSettings settings = new WorldSettings();
        original.addControl(settings);
        assertFalse(settings.isGiSpecularOcclusionEnabled());
        // The false serialization default omits this field, as in old scenes.
        assertFalse(roundTrip(original).getControl(WorldSettings.class).isGiSpecularOcclusionEnabled());
        settings.setGiSpecularOcclusionEnabled(true);
        Node loaded = roundTrip(original);
        WorldSettings restored = loaded.getControl(WorldSettings.class);
        assertTrue(restored.isGiSpecularOcclusionEnabled());
        WorldSettings clone = loaded.clone(true).getControl(WorldSettings.class);
        clone.setGiSpecularOcclusionEnabled(false);
        assertTrue(restored.isGiSpecularOcclusionEnabled());
        restored.setGiSpecularOcclusionEnabled(false);
        assertFalse(roundTrip(loaded).getControl(WorldSettings.class).isGiSpecularOcclusionEnabled());
    }

    @Test
    public void attachedSavedSceneAppliesPolicyAndDetachRestoresOff() throws Exception {
        FakeApplication app = new FakeApplication();
        SceneServicesState services = new SceneServicesState();
        services.initialize(app.getStateManager(), app);
        try {
            Node authored = world("saved world", 0, true);
            Node loaded = roundTrip(authored);
            assertFalse(app.getViewPort().isGiSpecularOcclusionEnabled());
            app.getRootNode().attachChild(loaded);
            services.update(0f);
            assertTrue(app.getViewPort().isGiSpecularOcclusionEnabled());
            loaded.getControl(WorldSettings.class).setGiSpecularOcclusionEnabled(false);
            services.update(0f);
            assertFalse(app.getViewPort().isGiSpecularOcclusionEnabled());
            loaded.getControl(WorldSettings.class).setGiSpecularOcclusionEnabled(true);
            services.update(0f);
            assertTrue(app.getViewPort().isGiSpecularOcclusionEnabled());
            loaded.removeFromParent();
            services.update(0f);
            assertFalse(app.getViewPort().isGiSpecularOcclusionEnabled());
        } finally {
            services.cleanup();
        }
    }

    @Test
    public void selectedWorldAndServiceDisableRestoreTheViewport() {
        FakeApplication app = new FakeApplication();
        SceneServicesState services = new SceneServicesState();
        services.initialize(app.getStateManager(), app);
        try {
            Node lower = world("lower priority", 1, true);
            Node higher = world("higher priority", 2, false);
            app.getRootNode().attachChild(lower);
            app.getRootNode().attachChild(higher);
            services.update(0f);
            assertFalse(app.getViewPort().isGiSpecularOcclusionEnabled());
            higher.removeFromParent();
            services.update(0f);
            assertTrue(app.getViewPort().isGiSpecularOcclusionEnabled());
            lower.getControl(WorldSettings.class).setEnabled(false);
            services.update(0f);
            assertFalse(app.getViewPort().isGiSpecularOcclusionEnabled());
            lower.getControl(WorldSettings.class).setEnabled(true);
            services.update(0f);
            assertTrue(app.getViewPort().isGiSpecularOcclusionEnabled());
            services.setEnabled(false);
            assertFalse(app.getViewPort().isGiSpecularOcclusionEnabled());
            services.setEnabled(true);
            services.update(0f);
            assertTrue(app.getViewPort().isGiSpecularOcclusionEnabled());
        } finally {
            services.cleanup();
        }
        assertFalse(app.getViewPort().isGiSpecularOcclusionEnabled());
    }

    @Test
    public void togglingPolicyDoesNotModifyMaterialsOrRescanTheScene() {
        FakeApplication app = new FakeApplication();
        SceneServicesState services = new SceneServicesState();
        services.initialize(app.getStateManager(), app);
        try {
            Node world = world("world", 0, false);
            WorldSettings settings = world.getControl(WorldSettings.class);
            MaterialDef definition = new MaterialDef(null, "source material");
            definition.addMaterialParam(VarType.Float, "AuthoredValue", 0.75f);
            Material material = new Material(definition);
            MatParam authored = material.getParam("AuthoredValue");
            long revision = material.getContentRevision();
            Geometry geometry = new Geometry("receiver");
            geometry.setMaterial(material);
            world.attachChild(geometry);
            app.getRootNode().attachChild(world);
            services.update(0f);
            int scans = app.sceneRoot.scans;
            for (boolean enabled : new boolean[]{true, false, true, false}) {
                settings.setGiSpecularOcclusionEnabled(enabled);
                services.update(0f);
                assertEquals(enabled, app.getViewPort().isGiSpecularOcclusionEnabled());
                assertEquals(scans, app.sceneRoot.scans);
                assertEquals(revision, material.getContentRevision());
                assertEquals(1, material.getParams().size());
                assertSame(authored, material.getParam("AuthoredValue"));
                assertNull(material.getParam("GiSpecularOcclusion"));
                assertTrue(geometry.getWorldMatParamOverrides().isEmpty());
            }
        } finally {
            services.cleanup();
        }
    }

    @Test
    public void nestedViewportsAndExceptionsRestorePolicyScope() {
        RenderManager manager = new RenderManager(new NullRenderer());
        ViewPort main = new ViewPort("main", new Camera(16, 16));
        main.setRenderPath(RenderPath.Forward);
        main.setGiSpecularOcclusionEnabled(true);
        ViewPort capture = new ViewPort("capture", new Camera(16, 16));
        capture.setRenderPath(RenderPath.Forward);
        capture.setPipeline(pipeline(current -> assertFalse(current.isGiSpecularOcclusionEnabled())));
        ViewPort deferred = new ViewPort("deferred", new Camera(16, 16));
        deferred.setRenderPath(RenderPath.Deferred);
        deferred.setGiSpecularOcclusionEnabled(true);
        deferred.setPipeline(pipeline(current -> assertFalse(current.isGiSpecularOcclusionEnabled())));
        RuntimeException expected = new IllegalStateException("capture failure");
        ViewPort failingCapture = new ViewPort("failing capture", new Camera(16, 16));
        failingCapture.setPipeline(pipeline(current -> {
            assertFalse(current.isGiSpecularOcclusionEnabled());
            throw expected;
        }));
        main.setPipeline(pipeline(current -> {
            assertTrue(current.isGiSpecularOcclusionEnabled());
            current.renderViewPort(capture, 0f);
            assertTrue(current.isGiSpecularOcclusionEnabled());
            current.renderViewPort(deferred, 0f);
            assertTrue(current.isGiSpecularOcclusionEnabled());
            try {
                current.renderViewPort(failingCapture, 0f);
                fail("Expected nested capture failure");
            } catch (RuntimeException failure) {
                assertSame(expected, failure);
            }
            assertTrue(current.isGiSpecularOcclusionEnabled());
            current.setForcedTechnique("PreShadow");
            assertFalse(current.isGiSpecularOcclusionEnabled());
            current.setForcedTechnique(null);
            assertTrue(current.isGiSpecularOcclusionEnabled());
        }));
        assertFalse(manager.isGiSpecularOcclusionEnabled());
        manager.renderViewPort(main, 0f);
        assertFalse(manager.isGiSpecularOcclusionEnabled());
        main.setPipeline(pipeline(current -> {
            assertTrue(current.isGiSpecularOcclusionEnabled());
            throw expected;
        }));
        try {
            manager.renderViewPort(main, 0f);
            fail("Expected main viewport failure");
        } catch (RuntimeException failure) {
            assertSame(expected, failure);
        }
        assertFalse(manager.isGiSpecularOcclusionEnabled());
    }

    private static Node world(String name, int priority, boolean enabled) {
        Node world = new Node(name);
        WorldSettings settings = new WorldSettings();
        settings.setPriority(priority);
        settings.setGiSpecularOcclusionEnabled(enabled);
        world.addControl(settings);
        return world;
    }

    private static Node roundTrip(Node scene) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(scene, bytes);
        return (Node) BinaryImporter.getInstance().load(new ByteArrayInputStream(bytes.toByteArray()));
    }

    private static RenderPipeline<PipelineContext> pipeline(Consumer<RenderManager> draw) {
        return new RenderPipeline<PipelineContext>() {
            private final PipelineContext context = new PipelineContext() {
                @Override
                public boolean startViewPortRender(RenderManager manager, ViewPort viewport) {
                    return true;
                }

                @Override
                public void endViewPortRender(RenderManager manager, ViewPort viewport) {
                }

                @Override
                public void endContextRenderFrame(RenderManager manager) {
                }
            };

            @Override
            public PipelineContext fetchPipelineContext(RenderManager manager) {
                return context;
            }

            @Override
            public boolean hasRenderedThisFrame() {
                return true;
            }

            @Override
            public void startRenderFrame(RenderManager manager) {
            }

            @Override
            public void pipelineRender(RenderManager manager, PipelineContext context, ViewPort viewport, float tpf) {
                draw.accept(manager);
            }

            @Override
            public void endRenderFrame(RenderManager manager) {
            }
        };
    }

    private static final class CountingNode extends Node {
        int scans;

        @Override
        public void depthFirstTraversal(SceneGraphVisitor visitor, DFSMode mode) {
            scans++;
            super.depthFirstTraversal(visitor, mode);
        }
    }

    private static final class FakeApplication extends SimpleApplication {
        final CountingNode sceneRoot = new CountingNode();
        final Renderer noGpu = new NullRenderer();
        final ViewPort mainView = new ViewPort("test main", new Camera(16, 16));

        @Override
        public Node getRootNode() {
            return sceneRoot;
        }

        @Override
        public Renderer getRenderer() {
            return noGpu;
        }

        @Override
        public ViewPort getViewPort() {
            return mainView;
        }

        @Override
        public void simpleInitApp() {
        }
    }
}
