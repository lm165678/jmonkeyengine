package com.jme3.post;

import com.jme3.app.SceneServicesState;
import com.jme3.app.SimpleApplication;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.material.MatParam;
import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.material.TechniqueDef;
import com.jme3.math.Vector2f;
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
import com.jme3.shader.Shader;
import com.jme3.shader.Uniform;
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
        assertRange(settings, 0.1f, 0.3f);
        // The false serialization default omits this field, as in old scenes.
        WorldSettings missingFields = roundTrip(original).getControl(WorldSettings.class);
        assertFalse(missingFields.isGiSpecularOcclusionEnabled());
        assertRange(missingFields, 0.1f, 0.3f);
        settings.setGiSpecularOcclusionEnabled(true);
        settings.setGiSpecularOcclusionRoughnessRange(0.4f, 0.8f);
        Node loaded = roundTrip(original);
        WorldSettings restored = loaded.getControl(WorldSettings.class);
        assertTrue(restored.isGiSpecularOcclusionEnabled());
        assertRange(restored, 0.4f, 0.8f);
        WorldSettings clone = loaded.clone(true).getControl(WorldSettings.class);
        clone.setGiSpecularOcclusionEnabled(false);
        clone.setGiSpecularOcclusionRoughnessRange(0.2f, 0.6f);
        assertTrue(restored.isGiSpecularOcclusionEnabled());
        assertRange(restored, 0.4f, 0.8f);
        restored.setGiSpecularOcclusionEnabled(false);
        WorldSettings disabled = roundTrip(loaded).getControl(WorldSettings.class);
        assertFalse(disabled.isGiSpecularOcclusionEnabled());
        assertRange(disabled, 0.4f, 0.8f);
    }

    @Test
    public void invalidRoughnessRangesDoNotPartiallyChangeEitherPolicy() {
        WorldSettings world = new WorldSettings();
        ViewPort view = new ViewPort("policy", new Camera(16, 16));
        world.setGiSpecularOcclusionRoughnessRange(0.2f, 0.7f);
        view.setGiSpecularOcclusionRoughnessRange(0.2f, 0.7f);
        float[][] invalid = {{Float.NaN, 0.3f}, {0.1f, Float.NaN},
            {Float.NEGATIVE_INFINITY, 0.3f}, {0.1f, Float.POSITIVE_INFINITY},
            {-0.01f, 0.3f}, {0.1f, 1.01f}, {0.4f, 0.2f}, {0.3f, 0.3f}, {1f, 1f}};
        for (float[] range : invalid) {
            try {
                world.setGiSpecularOcclusionRoughnessRange(range[0], range[1]);
                fail("WorldSettings accepted an invalid roughness range");
            } catch (IllegalArgumentException expected) {
                assertRange(world, 0.2f, 0.7f);
            }
            try {
                view.setGiSpecularOcclusionRoughnessRange(range[0], range[1]);
                fail("ViewPort accepted an invalid roughness range");
            } catch (IllegalArgumentException expected) {
                assertRange(view, 0.2f, 0.7f);
            }
        }
        world.setGiSpecularOcclusionRoughnessRange(0f, 1f);
        view.setGiSpecularOcclusionRoughnessRange(0f, 1f);
        assertRange(world, 0f, 1f);
        assertRange(view, 0f, 1f);
    }

    @Test
    public void attachedSavedSceneAppliesPolicyAndDetachRestoresOff() throws Exception {
        FakeApplication app = new FakeApplication();
        SceneServicesState services = new SceneServicesState();
        services.initialize(app.getStateManager(), app);
        try {
            Node authored = world("saved world", 0, true);
            authored.getControl(WorldSettings.class).setGiSpecularOcclusionRoughnessRange(0.4f, 0.8f);
            Node loaded = roundTrip(authored);
            assertFalse(app.getViewPort().isGiSpecularOcclusionEnabled());
            app.getRootNode().attachChild(loaded);
            services.update(0f);
            assertTrue(app.getViewPort().isGiSpecularOcclusionEnabled());
            assertRange(app.getViewPort(), 0.4f, 0.8f);
            loaded.getControl(WorldSettings.class).setGiSpecularOcclusionEnabled(false);
            loaded.getControl(WorldSettings.class).setGiSpecularOcclusionRoughnessRange(0.2f, 0.6f);
            services.update(0f);
            assertFalse(app.getViewPort().isGiSpecularOcclusionEnabled());
            assertRange(app.getViewPort(), 0.2f, 0.6f);
            loaded.getControl(WorldSettings.class).setGiSpecularOcclusionEnabled(true);
            services.update(0f);
            assertTrue(app.getViewPort().isGiSpecularOcclusionEnabled());
            assertRange(app.getViewPort(), 0.2f, 0.6f);
            loaded.removeFromParent();
            services.update(0f);
            assertFalse(app.getViewPort().isGiSpecularOcclusionEnabled());
            assertRange(app.getViewPort(), 0.1f, 0.3f);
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
                settings.setGiSpecularOcclusionRoughnessRange(enabled ? 0.4f : 0.2f, 0.8f);
                services.update(0f);
                assertEquals(enabled, app.getViewPort().isGiSpecularOcclusionEnabled());
                assertRange(app.getViewPort(), enabled ? 0.4f : 0.2f, 0.8f);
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
    public void everyRenderPathUsesTheSameViewportPolicyAndRoughness() {
        RenderManager manager = new RenderManager(new NullRenderer());
        for (RenderPath defaultPath : RenderPath.values()) {
            if (defaultPath == RenderPath.Inherit) {
                continue;
            }
            manager.setRenderPath(defaultPath);
            ViewPort view = new ViewPort("policy", new Camera(16, 16));
            assertEquals(RenderPath.Inherit, view.getRenderPath());
            view.setGiSpecularOcclusionEnabled(true);
            view.setGiSpecularOcclusionRoughnessRange(0.2f, 0.6f);
            view.setPipeline(pipeline(current -> {
                for (RenderPath viewportPath : RenderPath.values()) {
                    view.setRenderPath(viewportPath);
                    assertTrue(defaultPath + "/" + viewportPath,
                            current.isGiSpecularOcclusionEnabled());
                    Shader shader = new Shader();
                    current.bindGiSpecularOcclusion(shader);
                    assertEquals(new Vector2f(0.2f, 0.6f),
                            shader.getUniform("g_GiSpecularOcclusionRoughness").getValue());
                    view.setGiSpecularOcclusionEnabled(false);
                    assertFalse(current.isGiSpecularOcclusionEnabled());
                    Shader disabled = new Shader();
                    current.bindGiSpecularOcclusion(disabled);
                    assertTrue(disabled.getUniformMap().isEmpty());
                    view.setGiSpecularOcclusionEnabled(true);
                }
            }));
            manager.renderViewPort(view, 0f);
            assertFalse(manager.isGiSpecularOcclusionEnabled());
        }
    }

    @Test
    public void viewportRoughnessSurvivesMaterialResetAndOnlyChangesWhenNeeded() throws Exception {
        java.lang.reflect.Method reset = Material.class.getDeclaredMethod("resetUniformsNotSetByCurrent", Shader.class);
        reset.setAccessible(true);
        Material material = new Material(new MaterialDef(null, "reset"));
        RenderManager manager = new RenderManager(new NullRenderer());
        ViewPort view = new ViewPort("policy", new Camera(16, 16));
        view.setGiSpecularOcclusionEnabled(true);
        view.setGiSpecularOcclusionRoughnessRange(0.2f, 0.6f);
        view.setPipeline(pipeline(current -> {
            Shader shader = new Shader();
            current.bindGiSpecularOcclusion(shader);
            Uniform range = shader.getUniform("g_GiSpecularOcclusionRoughness");
            Uniform control = shader.getUniform("m_ResetControl");
            control.setValue(VarType.Vector2, new Vector2f(0.2f, 0.6f));
            range.clearUpdateNeeded();
            control.clearUpdateNeeded();
            range.clearSetByCurrentMaterial();
            control.clearSetByCurrentMaterial();
            try {
                reset.invoke(material, shader);
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
            assertEquals(new Vector2f(0.2f, 0.6f), range.getValue());
            assertFalse(range.isUpdateNeeded());
            assertEquals(Vector2f.ZERO, control.getValue());
            assertTrue(control.isUpdateNeeded());
            current.bindGiSpecularOcclusion(shader);
            assertFalse(range.isUpdateNeeded());
            view.setGiSpecularOcclusionRoughnessRange(0.4f, 0.8f);
            current.bindGiSpecularOcclusion(shader);
            assertEquals(new Vector2f(0.4f, 0.8f), range.getValue());
            assertTrue(range.isUpdateNeeded());
            assertNull(shader.getUniformMap().get("m_GiSpecularOcclusionRoughness"));
        }));
        manager.renderViewPort(view, 0f);
    }

    @Test
    public void nativeGBufferUsesPolicyWhileCapturesAndForcedMaterialsDoNot() {
        RenderManager manager = new RenderManager(new NullRenderer());
        ViewPort view = new ViewPort("deferred", new Camera(16, 16));
        view.setRenderPath(RenderPath.TiledDeferredGPU);
        view.setGiSpecularOcclusionEnabled(true);
        view.setGiSpecularOcclusionRoughnessRange(0.4f, 0.8f);
        Material forced = new Material(new MaterialDef(null, "capture"));
        view.setPipeline(pipeline(current -> {
            try {
                current.setForcedTechnique(TechniqueDef.G_BUFFER);
                assertTrue(current.isGiSpecularOcclusionEnabled());
                Shader shader = new Shader();
                current.bindGiSpecularOcclusion(shader);
                assertEquals(new Vector2f(0.4f, 0.8f),
                        shader.getUniform("g_GiSpecularOcclusionRoughness").getValue());
                for (String technique : new String[]{"PreShadow", "SurfaceCapture",
                        TechniqueDef.PRE_NORMAL_PASS, "PostShadow", "Glow"}) {
                    current.setForcedTechnique(technique);
                    assertFalse(technique, current.isGiSpecularOcclusionEnabled());
                    Shader capture = new Shader();
                    current.bindGiSpecularOcclusion(capture);
                    assertTrue(capture.getUniformMap().isEmpty());
                }
                current.setForcedTechnique(TechniqueDef.G_BUFFER);
                current.setForcedMaterial(forced);
                assertFalse(current.isGiSpecularOcclusionEnabled());
                current.setForcedTechnique(null);
                assertFalse(current.isGiSpecularOcclusionEnabled());
                current.setForcedMaterial(null);
                assertTrue(current.isGiSpecularOcclusionEnabled());
            } finally {
                current.setForcedTechnique(null);
                current.setForcedMaterial(null);
            }
        }));
        manager.renderViewPort(view, 0f);
        assertFalse(manager.isGiSpecularOcclusionEnabled());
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
        deferred.setPipeline(pipeline(current -> assertTrue(current.isGiSpecularOcclusionEnabled())));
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

    private static void assertRange(WorldSettings world, float start, float end) {
        assertEquals(start, world.getGiSpecularOcclusionRoughnessStart(), 0f);
        assertEquals(end, world.getGiSpecularOcclusionRoughnessEnd(), 0f);
    }

    private static void assertRange(ViewPort view, float start, float end) {
        assertEquals(start, view.getGiSpecularOcclusionRoughnessStart(), 0f);
        assertEquals(end, view.getGiSpecularOcclusionRoughnessEnd(), 0f);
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
