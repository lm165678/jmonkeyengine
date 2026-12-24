package com.jme3.scene.plugins.sdf;

import com.jme3.app.SimpleApplication;
import com.jme3.app.state.AppState;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.post.WorldSettings;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Node;
import com.jme3.system.NullRenderer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Properties;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class SdfGiWorldSettingsTest {
    @Rule
    public final TemporaryFolder project = new TemporaryFolder();

    @Test
    public void manualTraceLimitSurvivesCascadeChangesAndAutomaticMode() {
        SDFGISettings settings = new SDFGISettings();
        assertEquals(32, settings.getMaxTraceSteps());
        assertFalse(settings.isAutomaticTraceSteps());
        settings.setMaxTraceSteps(73);
        settings.setLinkDistanceFieldCascades(true);
        for (int levels = 1; levels <= 8; levels++) {
            settings.setProbeCascades(levels);
            settings.setOpenBoundary(levels % 2 == 1);
            assertEquals(73, settings.getMaxTraceSteps());
        }
        settings.setAutomaticTraceSteps(true);
        Properties values = new Properties();
        new SDFGISettings(settings).writeTo(values);
        SDFGISettings loaded = SDFGISettings.fromProperties(values);
        assertTrue(loaded.isAutomaticTraceSteps());
        values.setProperty("sdfgi.automaticTraceSteps", "false");
        SDFGISettings manual = loaded.withOverrides(values);
        assertFalse(manual.isAutomaticTraceSteps());
        assertEquals(73, manual.getMaxTraceSteps());
    }

    @Test
    public void distanceCascadesRoundTripAndFollowProbeCountOnlyWhenLinked() {
        SDFGISettings settings = SDFGISettings.fromProperties(new Properties());
        assertEquals(2, settings.getEffectiveGpuDistanceFieldCascades());
        settings.setProbeCascades(4);
        settings.setMaxDistance(400f);
        assertEquals(3.125f, settings.getBaseProbeSpacing(), 0f);
        assertEquals(0.390625f, settings.getMinCellSize(), 0f);
        settings.setGpuDistanceFieldCascades(1);
        settings.setLinkDistanceFieldCascades(true);
        settings.setProbeCascades(5);
        assertEquals(800f, settings.getMaxDistance(), 0f);
        settings.setMaxDistance(400f);
        assertEquals(1.5625f, settings.getBaseProbeSpacing(), 0f);
        assertEquals(0.1953125f, settings.getMinCellSize(), 0f);
        assertEquals(5, settings.getEffectiveGpuDistanceFieldCascades());
        Properties project = new Properties();
        new SDFGISettings(settings).writeTo(project);
        SDFGISettings copy = SDFGISettings.fromProperties(project);
        assertEquals(5, copy.getEffectiveGpuDistanceFieldCascades());
        copy.setProbeCascades(8);
        assertEquals(8, copy.getEffectiveGpuDistanceFieldCascades());
        copy.setLinkDistanceFieldCascades(false);
        assertEquals(1, copy.getEffectiveGpuDistanceFieldCascades());
        copy.setGpuDistanceFieldCascades(8);
        assertEquals(8, copy.getEffectiveGpuDistanceFieldCascades());
        for (int invalid : new int[]{0, 9}) {
            assertThrows(IllegalArgumentException.class, () -> copy.setGpuDistanceFieldCascades(invalid));
            assertThrows(IllegalArgumentException.class, () -> copy.setProbeCascades(invalid));
        }
    }

    @Test
    public void cachedOrdersAreInactiveAtOneHitAndRestorable() {
        SDFGISettings defaults = SDFGISettings.fromProperties(new Properties());
        assertTrue(defaults.isCachedBounces());
        assertEquals(0, defaults.cachedOrders());
        Properties local = new Properties();
        local.setProperty("sdfgi.bounceCount", "0");
        SDFGISettings live = defaults.withOverrides(local);
        assertEquals(1, live.cachedOrders());
        for (int hits = 1; hits <= 4; ++hits) {
            live.setBounceCount(hits);
            assertEquals(hits - 1, live.cachedOrders());
        }
        Properties saved = new Properties();
        new SDFGISettings(live).writeTo(saved);
        SDFGISettings restored = SDFGISettings.fromProperties(saved);
        assertEquals(3, restored.cachedOrders());
        restored.setBounceFeedback(0f);
        assertEquals(0, restored.cachedOrders());
        local.setProperty("sdfgi.cachedBounces", "false");
        assertEquals(0, live.withOverrides(local).cachedOrders());
        assertTrue(defaults.isCachedBounces());
        local.setProperty("sdfgi.cachedBounces", "typo");
        assertThrows(IllegalArgumentException.class, () -> defaults.withOverrides(local));
    }

    @Test
    public void linkPreservesManualSpacingAcrossOverridesAndRestoration() {
        SDFGISettings defaults = SDFGISettings.fromProperties(new Properties());
        assertFalse(defaults.isLinkProbeSpacing());
        defaults.setBaseProbeSpacing(3f);
        defaults.setGpuDistanceField(true);
        defaults.setVoxelOcclusion(true);
        defaults.setVisibilityGridSize(64);
        defaults.setMinCellSize(0f);
        defaults.setSharedVoxelization(true);
        assertTrue(defaults.useSharedVoxelization());
        Properties local = new Properties();
        local.setProperty("sdfgi.linkProbeSpacing", "true");
        SDFGISettings options = defaults.withOverrides(local);
        assertEquals(1f, options.getBaseProbeSpacing(), 0f);
        assertFalse(options.useSharedVoxelization());
        options.setMinCellSize(0.5f);
        assertEquals(4f, options.getBaseProbeSpacing(), 0f);
        assertEquals(32f, options.getCascade0Distance(), 0f);
        assertEquals(256f, options.getMaxDistance(), 0f);
        assertThrows(IllegalStateException.class, () -> options.setMaxDistance(128f));
        Properties stored = new Properties();
        new SDFGISettings(options).writeTo(stored);
        SDFGISettings restored = SDFGISettings.fromProperties(stored);
        assertEquals(4f, restored.getBaseProbeSpacing(), 0f);
        assertEquals(3f, restored.getManualProbeSpacing(), 0f);
        restored.setLinkProbeSpacing(false);
        assertTrue(restored.useSharedVoxelization());
        assertEquals(3f, restored.getBaseProbeSpacing(), 0f);
        assertEquals(0.5f, restored.getMinCellSize(), 0f);
    }

    private static final class Game extends SimpleApplication {
        Game(String directory) {
            super(new AppState[0]);
            assetManager = new DesktopAssetManager();
            assetManager.registerLocator(directory, FileLocator.class);
            viewPort = new ViewPort("Main", new Camera(4, 4));
            renderer = new NullRenderer();
            renderer.initialize();
        }

        @Override
        public void simpleInitApp() {
        }

        SDFGIAppState step() {
            stateManager.update(1f / 60f);
            return stateManager.getState(SDFGIAppState.class);
        }
    }

    private static Properties local(String spacing) {
        Properties values = new Properties();
        values.setProperty("sdfgi.baseProbeSpacing", spacing);
        return values;
    }

    private static Node savedScene(Properties values) throws IOException {
        Node scene = new Node("Saved");
        WorldSettings world = new WorldSettings();
        world.setSdfGiOverrides(values);
        scene.addControl(world);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new BinaryExporter().save(scene, bytes);
        return (Node) new BinaryImporter().load(bytes.toByteArray());
    }

    @Test
    public void independentDistanceLayoutValidatesAndRestoresInactiveValues() {
        SDFGISettings options = SDFGISettings.fromProperties(new Properties());
        assertEquals(0.5f, options.getMinCellSize(), 0f);
        assertEquals(128, options.getGpuGridSize());
        options.setGpuDistanceField(false);
        options.setVisibilityGridSize(64);
        for (float value : new float[]{-1f, 0.015f, 65f, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> options.setMinCellSize(value));
        }
        assertThrows(IllegalArgumentException.class, () -> options.setGpuGridSize(96));
        options.setMinCellSize(0.015625f);
        options.setMinCellSize(64f);
        options.setMinCellSize(0.125f);
        options.setGpuGridSize(128);
        assertEquals(0.125f, options.effectiveMinCellSize(), 0f);
        assertEquals(64, options.effectiveGpuGridSize());
        options.setGpuDistanceField(true);
        options.setVoxelOcclusion(true);
        options.setSharedVoxelization(true);
        assertEquals(0f, options.effectiveMinCellSize(), 0f);
        assertEquals(64, options.effectiveGpuGridSize());
        Properties values = new Properties();
        options.writeTo(values);
        SDFGISettings loaded = SDFGISettings.fromProperties(values);
        assertEquals(0.125f, loaded.getMinCellSize(), 0f);
        assertEquals(128, loaded.getGpuGridSize());
        loaded.setSharedVoxelization(false);
        assertEquals(0.125f, loaded.effectiveMinCellSize(), 0f);
        assertEquals(128, loaded.effectiveGpuGridSize());
        assertEquals(2f, loaded.getBaseProbeSpacing(), 0f);
        assertEquals(0.2f, loaded.getNormalBias(), 0f);
    }

    @Test
    public void distanceOverridesSurviveJ3oAndRevertToProjectOnUnload() throws IOException {
        Files.writeString(project.newFolder("Render").toPath().resolve("project.properties"),
                "sdfgi.enabled=true\nsdfgi.gpuDistanceField=true\nsdfgi.minCellSize=0.25\nsdfgi.gpuGridSize=64\n");
        Game game = new Game(project.getRoot().getPath());
        Properties overrides = new Properties();
        overrides.setProperty("sdfgi.minCellSize", "0.125");
        overrides.setProperty("sdfgi.gpuGridSize", "128");
        Node room = savedScene(overrides);
        game.getRootNode().attachChild(room);
        new SDFGIProject().configure(game);
        SDFGIAppState state = game.step();
        SDFGISettings active = state.getEffectiveSettings();
        assertEquals(0.125f, active.effectiveMinCellSize(), 0f);
        assertEquals(128, active.effectiveGpuGridSize());
        overrides.setProperty("sdfgi.minCellSize", "0");
        room.getControl(WorldSettings.class).setSdfGiOverrides(overrides);
        assertEquals(0f, game.step().settings().getMinCellSize(), 0f);
        assertEquals(128, state.settings().getGpuGridSize());
        room.removeFromParent();
        assertEquals(0.25f, game.step().settings().getMinCellSize(), 0f);
        assertEquals(64, state.settings().getGpuGridSize());
        game.getStateManager().cleanup();
    }

    @Test
    public void onlyExplicitKeysSurviveRoundTripAndCloning() throws IOException {
        Properties values = local("0.5");
        values.setProperty("sdfgi.worldIndex", "GI/Room.j3o");
        Node scene = savedScene(values);
        WorldSettings world = scene.getControl(WorldSettings.class);
        assertEquals(values, world.getSdfGiOverrides());
        long version = world.getSdfGiOverridesVersion();
        long postRevision = world.getRevision();
        world.setSdfGiOverrides(values);
        assertEquals(version, world.getSdfGiOverridesVersion());
        values.clear();
        world.getSdfGiOverrides().clear();
        assertEquals(2, world.getSdfGiOverrides().size());
        WorldSettings cloned = scene.clone().getControl(WorldSettings.class);
        world.setSdfGiOverrides(null);
        assertEquals(2, cloned.getSdfGiOverrides().size());
        assertTrue(world.getSdfGiOverrides().isEmpty());
        assertEquals(version + 1, world.getSdfGiOverridesVersion());
        assertEquals(postRevision, world.getRevision());
        assertTrue(savedScene(null).getControl(WorldSettings.class).getSdfGiOverrides().isEmpty());
        values.setProperty("depthPrePass", "Auto");
        assertThrows(IllegalArgumentException.class, () -> world.setSdfGiOverrides(values));
        SDFGISettings baseline = new SDFGISettings();
        assertThrows(IllegalArgumentException.class, () -> baseline.withOverrides(local("NaN")));
        assertEquals(2f, baseline.getBaseProbeSpacing(), 0f);
    }

    @Test
    public void activeWorldSwitchesWithoutAccumulatingOverridesOrResettingEachFrame() throws IOException {
        Files.writeString(project.newFolder("Render").toPath().resolve("project.properties"),
                "sdfgi.enabled=true\nsdfgi.baseProbeSpacing=3\nsdfgi.raysPerProbe=24\n");
        Game game = new Game(project.getRoot().getPath());
        Node room = savedScene(local("0.5"));
        game.getRootNode().attachChild(room);
        new SDFGIProject().configure(game);
        SDFGIAppState state = game.step();
        SDFGISettings active = state.settings();
        assertEquals(0.5f, active.getBaseProbeSpacing(), 0f);
        assertEquals(24, active.getRaysPerProbe());
        WorldSettings world = room.getControl(WorldSettings.class);
        world.setSdfGiOverrides(local("0.5"));
        assertSame(active, game.step().settings());
        world.setSdfGiOverrides(local("0.25"));
        assertEquals(0.25f, game.step().settings().getBaseProbeSpacing(), 0f);
        state.setRaysPerProbe(64);
        assertEquals(64, game.step().settings().getRaysPerProbe());
        state.clearOverrides();
        assertEquals(24, state.settings().getRaysPerProbe());
        assertEquals(0.25f, state.settings().getBaseProbeSpacing(), 0f);
        Properties disabled = local("2");
        disabled.setProperty("sdfgi.enabled", "false");
        world.setSdfGiOverrides(disabled);
        assertFalse(game.step().isEnabled());
        assertTrue(game.getViewPort().getProcessors().isEmpty());
        world.setSdfGiOverrides(null);
        assertTrue(game.step().isEnabled());
        assertEquals(3f, state.settings().getBaseProbeSpacing(), 0f);
        world.setSdfGiOverrides(local("0.25"));
        assertEquals(0.25f, game.step().settings().getBaseProbeSpacing(), 0f);

        Properties wide = local("4");
        wide.setProperty("sdfgi.raysPerProbe", "32");
        Node hall = savedScene(wide);
        hall.getControl(WorldSettings.class).setPriority(10);
        game.getRootNode().attachChild(hall);
        assertEquals(4f, game.step().settings().getBaseProbeSpacing(), 0f);
        assertEquals(32, state.settings().getRaysPerProbe());
        hall.removeFromParent();
        assertEquals(0.25f, game.step().settings().getBaseProbeSpacing(), 0f);
        assertEquals(24, state.settings().getRaysPerProbe());
        world.setEnabled(false);
        assertEquals(3f, game.step().settings().getBaseProbeSpacing(), 0f);
        world.setEnabled(true);
        assertEquals(0.25f, game.step().settings().getBaseProbeSpacing(), 0f);
        game.getSceneServices().setEnabled(false);
        assertEquals(3f, state.settings().getBaseProbeSpacing(), 0f);
        game.getSceneServices().setEnabled(true);
        assertEquals(0.25f, game.step().settings().getBaseProbeSpacing(), 0f);
        room.removeFromParent();
        assertEquals(3f, game.step().settings().getBaseProbeSpacing(), 0f);
        state.setEnabled(false);
        game.getRootNode().attachChild(hall);
        assertFalse(game.step().isEnabled());
        assertTrue(game.getViewPort().getProcessors().isEmpty());
        game.getStateManager().cleanup();
    }

    @Test
    public void manualDisableOfSceneOnlyStateExpiresOnUnload() throws IOException {
        Game game = new Game(project.getRoot().getPath());
        new SDFGIProject().configure(game);
        Properties values = local("0.5");
        values.setProperty("sdfgi.enabled", "true");
        Node room = savedScene(values);
        game.getRootNode().attachChild(room);
        SDFGIAppState state = game.step();
        assertTrue(game.step().isEnabled());
        state.setEnabled(false);

        values.setProperty("sdfgi.baseProbeSpacing", "1");
        room.getControl(WorldSettings.class).setSdfGiOverrides(values);
        assertSame(state, game.step());
        assertFalse(state.isEnabled());
        assertTrue(game.getViewPort().getProcessors().isEmpty());
        room.removeFromParent();
        assertNull(game.step());

        values.setProperty("sdfgi.baseProbeSpacing", "4");
        game.getRootNode().attachChild(savedScene(values));
        assertTrue(game.step().isEnabled());
        assertEquals(4f, game.step().settings().getBaseProbeSpacing(), 0f);
        assertEquals(1, game.getViewPort().getProcessors().size());
        game.getStateManager().cleanup();
    }

    @Test
    public void sceneCanOptInWithoutProjectAndReleaseItsProcessorOnUnload() throws IOException {
        Game game = new Game(project.getRoot().getPath());
        new SDFGIProject().configure(game);
        assertNull(game.step());
        Properties values = local("2");
        values.setProperty("sdfgi.enabled", "true");
        Node scene = savedScene(values);
        game.getRootNode().attachChild(scene);
        assertTrue(game.step().isEnabled());
        assertEquals(2f, game.step().settings().getBaseProbeSpacing(), 0f);
        assertEquals(1, game.getViewPort().getProcessors().size());
        scene.removeFromParent();
        assertNull(game.step());
        assertTrue(game.getViewPort().getProcessors().isEmpty());
        SDFGIAppState manual = new SDFGIAppState(game.getRootNode(), game.getViewPort(), new SDFGISettings());
        game.getStateManager().attach(manual);
        game.getRootNode().attachChild(scene);
        assertSame(manual, game.step());
        assertFalse(manual.isEnabled());
        assertEquals(2f, manual.settings().getBaseProbeSpacing(), 0f);
        game.getStateManager().cleanup();
    }
}
