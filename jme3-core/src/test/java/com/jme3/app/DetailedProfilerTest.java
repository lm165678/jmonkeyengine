package com.jme3.app;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.font.BitmapText;
import com.jme3.input.InputManager;
import com.jme3.input.dummy.DummyKeyInput;
import com.jme3.input.dummy.DummyMouseInput;
import com.jme3.input.event.MouseButtonEvent;
import com.jme3.input.event.MouseMotionEvent;
import com.jme3.profile.AppStep;
import com.jme3.profile.VpStep;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Spatial;
import org.junit.Test;
import static org.junit.Assert.*;

public class DetailedProfilerTest {
    @Test
    public void metricsAreFrameLocalAndDoNotSplitTimers() {
        class Timers extends com.jme3.system.NullRenderer {
            int queries;

            @Override
            public int[] generateProfilingTasks(int count) {
                return java.util.stream.IntStream.rangeClosed(1, count).toArray();
            }

            @Override
            public void startProfiling(int id) {
                queries++;
            }
        }
        Timers renderer = new Timers();
        DetailedProfiler profiler = new DetailedProfiler();
        assertFalse(new BasicProfiler().acceptsMetrics());
        assertTrue(profiler.acceptsMetrics());
        profiler.setRenderer(renderer);
        profiler.metric("VT/Inactive", "Ignored", 1, "");
        assertTrue(profiler.getMetrics().isEmpty());
        profiler.appStep(AppStep.BeginFrame);
        profiler.beginScope("VT");
        int queries = renderer.queries;
        assertTrue(queries > 0);
        profiler.metric("VT/Main", "Occupancy", 25, "%");
        profiler.metric("VT/Preview", "Occupancy", 4, "%");
        profiler.metric("VT/Main", "Occupancy", 49, "%");
        profiler.metric("VT/Main", "Invalid", Double.NaN, "");
        assertEquals(queries, renderer.queries);
        assertEquals(2, profiler.getStats().size());
        profiler.endScope();
        profiler.appStep(AppStep.EndFrame);
        profiler.metric("VT/Main", "Occupancy", 100, "%");
        assertEquals(2, profiler.getMetrics().size());
        assertEquals(1, profiler.getMetrics().get("VT/Main").size());
        assertEquals(49, profiler.getMetrics().get("VT/Main").get("Occupancy").value, 0);
        assertEquals(4, profiler.getMetrics().get("VT/Preview").get("Occupancy").value, 0);
        profiler.appStep(AppStep.BeginFrame);
        assertTrue(profiler.getMetrics().isEmpty());
        profiler.appStep(AppStep.EndFrame);
    }

    @Test
    public void metricRowsFitNarrowWindowsAndClearOnToggle() {
        SimpleApplication app = new SimpleApplication() {
            @Override
            public void simpleInitApp() {
            }
        };
        app.cam = new Camera(320, 240);
        app.assetManager = new DesktopAssetManager(true);
        class Mouse extends DummyMouseInput {
            Runnable dispatch;

            @Override
            public void update() {
                dispatch.run();
            }
        }
        Mouse mouse = new Mouse();
        DummyKeyInput keyboard = new DummyKeyInput();
        keyboard.initialize();
        mouse.initialize();
        app.inputManager = new InputManager(mouse, keyboard, null, null);
        DetailedProfilerState state = new DetailedProfilerState();
        state.initialize(app.getStateManager(), app);
        DetailedProfiler profiler = (DetailedProfiler) app.getAppProfiler();
        profiler.appStep(AppStep.BeginFrame);
        profiler.metric("VT/Main", "Upload".repeat(20), 1234.5, "MiB/s");
        profiler.metric("VT/Preview", "Miss rate", 12.5, "%");
        for (int i = 0; i < 10; i++) {
            profiler.metric("VT/Preview", "Count " + i, i, "");
        }
        state.update(1.1f);
        state.postRender();
        // Propagate material overrides from the GUI root before laying out the attached UI.
        app.getGuiNode().updateLogicalState(0);
        app.getGuiNode().updateGeometricState();
        BitmapText name = findText(state, "Upload".repeat(20));
        BitmapText reading = findText(state, "1234.50 MiB/s");
        assertEquals(1, name.getLineCount());
        assertTrue(name.getWorldTranslation().x + name.getLineWidth() < reading.getWorldTranslation().x);
        assertTrue(reading.getWorldTranslation().x + reading.getLineWidth() <= 320);
        assertNotNull(findText(state, "12.50%"));
        int y = (int) findText(state, "- VT/Main").getWorldTranslation().y - 5;
        mouse.dispatch = () -> {
            app.inputManager.onMouseButtonEvent(new MouseButtonEvent(0, true, 18, y));
            app.inputManager.onMouseButtonEvent(new MouseButtonEvent(0, false, 18, y));
        };
        app.inputManager.update(0.016f);
        assertNotNull(findText(state, "+ VT/Main"));
        assertEquals(Spatial.CullHint.Always, reading.getCullHint());
        assertNotNull(findText(state, "12.50%"));
        mouse.dispatch = () -> app.inputManager.onMouseMotionEvent(
                new MouseMotionEvent(18, y, 0, 0, -120, -120));
        app.inputManager.update(0.016f);
        assertNotNull(findText(state, "Count 9"));
        assertNotNull(findText(state, "Selected: 0.00ms / 0.00ms"));
        state.setEnabled(false);
        state.setEnabled(true);
        assertTrue(profiler.getMetrics().isEmpty());
        assertNull(name.getParent());
        assertNull(reading.getParent());
        assertNotNull(findText(state, "- Frame"));
    }

    private BitmapText findText(DetailedProfilerState state, String text) {
        for (Spatial child : state.getUiNode().getChildren()) {
            if (child instanceof BitmapText && text.equals(((BitmapText) child).getText())
                    && child.getCullHint() != Spatial.CullHint.Always) {
                return (BitmapText) child;
            }
        }
        throw new AssertionError("Missing visible text: " + text);
    }

    @Test
    public void delayedGpuSegmentsAreSummedPerFrameEvenWhenPassDisappears() {
        class Timers extends com.jme3.system.NullRenderer {
            int next;
            boolean ready;
            @Override
            public int[] generateProfilingTasks(int count) {
                int[] ids = new int[count];
                for (int i = 0; i < count; i++) {
                    ids[i] = ++next;
                }
                return ids;
            }
            @Override
            public boolean isTaskResultAvailable(int id) {
                return ready;
            }
            @Override
            public long getProfilingTime(int id) {
                assertTrue(ready);
                return 100;
            }
        }
        Timers renderer = new Timers();
        DetailedProfiler profiler = new DetailedProfiler();
        profiler.setRenderer(renderer);
        profiler.appStep(AppStep.BeginFrame);
        profiler.beginScope("Repeated");
        profiler.endScope();
        profiler.beginScope("Repeated");
        profiler.endScope();
        profiler.appStep(AppStep.EndFrame);
        DetailedProfiler.StatLine repeated = profiler.getStats().get("BeginFrame/Repeated");
        profiler.appStep(AppStep.BeginFrame);
        profiler.appStep(AppStep.EndFrame);
        assertEquals(0, repeated.getAverageGpu(), 0);
        renderer.ready = true;
        profiler.appStep(AppStep.BeginFrame);
        assertEquals(200, repeated.getAverageGpu(), 0);
        profiler.appStep(AppStep.EndFrame);
    }
    @Test
    public void scopesRetainPassAndLegacyDetailsAndRestoreViewport() {
        DetailedProfiler profiler = new DetailedProfiler();
        ViewPort viewport = new ViewPort("Main", new Camera(80, 60));
        profiler.appStep(AppStep.BeginFrame);
        profiler.appStep(AppStep.RenderMainViewPorts);
        profiler.vpStep(VpStep.BeginRender, viewport, null);
        profiler.beginScope("FrameGraph");
        profiler.beginScope("Passes/Shadow");
        profiler.vpStep(VpStep.RenderScene, viewport, null);
        profiler.endScope();
        profiler.beginScope("Passes/Lighting");
        profiler.endScope();
        profiler.endScope();
        profiler.appStep(AppStep.EndFrame);
        var data = profiler.getStats();
        String base = "RenderMainViewPorts/Main/BeginRender/FrameGraph";
        assertTrue(data.containsKey(base + "/Passes/Shadow"));
        assertTrue(data.keySet().stream().anyMatch(path -> path.startsWith(base + "/Passes/Shadow/")
                && path.endsWith("RenderScene")));
        assertTrue(data.containsKey(base + "/Passes/Lighting"));
        assertTrue(data.get(base + "/Overhead").getAverageCpu() >= 0);
        assertTrue(profiler.getAverageFrameTime() > 0);
    }
}
