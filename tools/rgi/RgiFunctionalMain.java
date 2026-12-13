/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3tools.rgi;

import com.jme3.app.LegacyApplication;
import com.jme3.app.SimpleApplication;
import com.jme3.input.controls.ActionListener;
import com.jme3.input.lwjgl.SdlInputHost;
import com.jme3.renderer.Caps;
import com.jme3.renderer.rgi.RGICustomPresent;
import com.jme3.renderer.rgi.RGIPresent;
import com.jme3.scene.Geometry;
import com.jme3.system.AppSettings;
import com.jme3.system.DisplayInfo;
import com.jme3.system.Displays;
import com.jme3.system.JmeContext;
import com.jme3.system.JmeCanvasContext;
import com.jme3.system.JmeDesktopSystem;
import com.jme3.system.JmeSystem;
import com.jme3.system.NativeLibraryLoader;
import java.awt.Canvas;
import java.awt.EventQueue;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import javax.swing.JFrame;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.lwjgl.sdl.SDLVideo;

/**
 * Purpose-specific existing-example diagnostics. No blanket screenshot gate.
 * Usage: backend original|window|canvas|offscreen|network|legacy exampleClass [mainArguments].
 * Original and window preserve context types. Window runs the original main in
 * an empty working directory, observing SDL on the application thread. Monitor
 * actions are dispatched directly, without synthesizing OS input.
 * Offscreen/network/legacy explicitly adapt
 * Display to OffscreenSurface and never certify window/presentation/input behavior.
 * Canvas is never adapted. Audio is disabled for these non-audio checks.
 * Backend API operations and inspections execute on the application's owner thread.
 * This tool does not change engine settings or shader assets.
 *
 * <pre>{@code
 * // 第一步：使用与 examples 相同的依赖编译工具和实际例子源码。
 * // 第二步：original 保留入口；offscreen 只验证不依赖窗口的例子功能。
 * // java ... RgiFunctionalMain vulkan network jme3test.network.TestRemoteCall
 * // 第三步：network 验证实际队列场景挂载；legacy 验证示例初始化和更新。
 * // 第四步：检查功能标记和错误日志；窗口/音频/完整交互必须单独验收。
 * // 第五步：在独立空目录验证原生窗口，防止使用或覆盖用户的显示器设置文件。
 * // java ... RgiFunctionalMain vulkan window jme3test.app.TestMonitorApp
 * // java ... RgiFunctionalMain opengl window jme3test.app.TestContextRestart
 * // 第六步：在原例的两个页签之间重新挂载 Canvas，验证每次都继续原生呈现。
 * // java ... RgiFunctionalMain vulkan canvas jme3test.awt.TestCanvas
 * }</pre>
 */
public final class RgiFunctionalMain {
    private static final List<JmeContext> contexts = new ArrayList<>();
    private static volatile boolean reportedError;

    public static void main(String[] args) throws Exception {
        if (args.length < 3 || !(args[0].equals("opengl") || args[0].equals("vulkan"))) {
            throw new IllegalArgumentException("Expected backend, scope and example class");
        }
        String backend = args[0];
        String scope = args[1];
        if (!Arrays.asList("original", "window", "canvas", "offscreen", "network", "legacy").contains(scope)) {
            throw new IllegalArgumentException("Unknown functional scope " + scope);
        }
        boolean window = scope.equals("window");
        boolean canvas = scope.equals("canvas");
        boolean adapt = !scope.equals("original") && !window && !canvas;
        String natives = System.getProperty("com.jme3.NativeLibraryExtractionFolder");
        if (natives != null) {
            NativeLibraryLoader.setCustomExtractionFolder(natives);
            NativeLibraryLoader.setExtractNativeLibraries(false);
        }
        JmeSystem.setSystemDelegate(new JmeDesktopSystem() {
            @Override
            public boolean showSettingsDialog(AppSettings settings, boolean loadFromRegistry) {
                return true;
            }

            @Override
            public JmeContext newContext(AppSettings original, JmeContext.Type requested) {
                AppSettings selected = new AppSettings(false);
                selected.copyFrom(original);
                if (!canvas) {
                    selected.setRenderer(AppSettings.LWJGL_OPENGL45);
                }
                selected.setAudioRenderer(null);
                selected.setRgiBypass(true);
                JmeContext.Type actualRequest = requested;
                if (adapt && requested == JmeContext.Type.Display) {
                    actualRequest = JmeContext.Type.OffscreenSurface;
                    System.out.println("FUNCTIONAL_ADAPTER Display->OffscreenSurface windowAcceptance=false");
                }
                if (backend.equals("vulkan")) {
                    selected.setRenderer(AppSettings.VULKAN_10);
                }
                if (window) {
                    // TestContextRestart reapplies the same settings object on
                    // each restart. Keep our backend choice across those calls.
                    original.setRenderer(selected.getRenderer());
                    original.setAudioRenderer(null);
                    original.setRgiBypass(true);
                }
                JmeContext context = super.newContext(selected, actualRequest);
                System.out.println("FUNCTIONAL_CONTEXT requested=" + requested + " selected=" + actualRequest
                        + " actual=" + context.getType());
                if (actualRequest != context.getType()) {
                    throw new UnsupportedOperationException("Requested context unsupported: " + actualRequest);
                }
                contexts.add(context);
                return context;
            }
        });
        JmeSystem.setErrorMessageHandler(message -> {
            reportedError = true;
            System.err.println("FUNCTIONAL_ERROR " + message);
        });
        Class<?> example = Class.forName(args[2]);
        if (canvas) {
            verifyCanvas(example, backend);
            return;
        }
        if (scope.equals("legacy")) {
            verifyLegacy(example);
            return;
        }
        if (window) {
            verifyWindow(example, backend, Arrays.copyOfRange(args, 3, args.length));
            return;
        }
        try {
            example.getMethod("main", String[].class).invoke(null, (Object) Arrays.copyOfRange(args, 3, args.length));
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            for (JmeContext context : contexts) {
                context.destroy(true);
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw new IllegalStateException(cause);
        }
        System.out.println("FUNCTIONAL_MAIN_RETURNED " + example.getName());
        if (scope.equals("network")) {
            verifyRemoteAttachment(example);
            System.exit(0);
        }
        // Existing finite GPU verifiers own their assertions and shutdown.
        // Capture capability evidence on the application thread; never infer
        // native feature support from an example successfully using a fallback.
        for (JmeContext context : contexts) {
            if (context.getSystemListener() instanceof LegacyApplication) {
                LegacyApplication app = (LegacyApplication) context.getSystemListener();
                app.enqueue(() -> {
                    System.out.println("FUNCTIONAL_CAPABILITIES bindless=" + app.getRenderer().getCaps().contains(Caps.BindlessTextures)
                            + " indirect=" + app.getRenderer().getCaps().contains(Caps.IndirectDraw)
                            + " indirectCount=" + app.getRenderer().getCaps().contains(Caps.IndirectDrawCount));
                    return null;
                });
            }
        }
    }

    private static void verifyCanvas(Class<?> example, String backend) throws Exception {
        if (!example.getName().equals("jme3test.awt.TestCanvas")) {
            throw new IllegalArgumentException("Canvas assertions are specific to TestCanvas");
        }
        boolean vulkan = backend.equals("vulkan");
        RGIPresent.Backend expected = vulkan ? RGIPresent.Backend.VULKAN : RGIPresent.Backend.OPENGL;
        String[] args = vulkan ? new String[]{"--vulkan"} : new String[0];
        example.getMethod("main", String[].class).invoke(null, (Object) args);
        System.out.println("FUNCTIONAL_MAIN_RETURNED " + example.getName());
        JFrame[] frame = new JFrame[1];
        try {
            JmeCanvasContext first = (JmeCanvasContext) contexts.get(0);
            Canvas component = first.getCanvas();
            EventQueue.invokeAndWait(() -> {
                frame[0] = (JFrame) SwingUtilities.getWindowAncestor(component);
                if (frame[0] == null || !component.isShowing()) {
                    throw new AssertionError("Example did not show a native canvas");
                }
            });
            verifyCanvasFrames(first, expected, "initial");
            canvasAction(frame[0], "Hide Canvas", -1);
            canvasAction(frame[0], "Show Canvas", -1);
            verifyCanvasFrames(first, expected, "show");
            canvasAction(frame[0], "Remove Canvas", -1);
            if (component.isDisplayable()) {
                throw new AssertionError("Removed canvas still owns a peer");
            }
            canvasAction(frame[0], "Add Canvas", -1);
            verifyCanvasFrames(first, expected, "reattach");
            canvasAction(frame[0], "Switch to tab #2", 1);
            verifyCanvasFrames(first, expected, "second-tab");
            canvasAction(frame[0], "Switch to tab #1", 0);
            verifyCanvasFrames(first, expected, "first-tab");
            canvasAction(frame[0], "Stop/Start Canvas", -1);
            if (contexts.size() != 2 || contexts.get(1) == first) {
                throw new AssertionError("Stop/Start did not replace the original canvas context");
            }
            verifyCanvasFrames((JmeCanvasContext) contexts.get(1), expected, "restart");
            // LWJGL Canvas intentionally does not join its render thread on the EDT.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (first.isCreated() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            if (first.isCreated()) {
                throw new AssertionError("Original canvas did not close after replacement");
            }
        } finally {
            EventQueue.invokeAndWait(() -> {
                if (frame[0] != null) {
                    frame[0].dispose();
                }
            });
            for (JmeContext context : contexts) {
                if (context.isCreated()) {
                    context.destroy(true);
                }
            }
        }
        if (reportedError) {
            throw new AssertionError("Canvas reported an application error");
        }
        System.out.println("CANVAS_FUNCTION_PASS " + example.getName() + " backend=" + expected);
    }

    private static void canvasAction(JFrame frame, String action, int tab) throws Exception {
        EventQueue.invokeAndWait(() -> {
            JMenu menu = frame.getJMenuBar().getMenu(0);
            for (int i = 0; i < menu.getItemCount(); i++) {
                JMenuItem item = menu.getItem(i);
                if (item != null && action.equals(item.getText())) {
                    item.doClick(0);
                    if (tab >= 0) {
                        JTabbedPane tabs = (JTabbedPane) frame.getContentPane().getComponent(0);
                        tabs.setSelectedIndex(tab);
                    }
                    frame.validate();
                    return;
                }
            }
            throw new AssertionError("No such Canvas action " + action);
        });
    }

    private static void verifyCanvasFrames(JmeCanvasContext context, RGIPresent.Backend expected,
            String label) throws Exception {
        SimpleApplication app = (SimpleApplication) context.getSystemListener();
        AtomicInteger frames = new AtomicInteger();
        RGICustomPresent counter = new RGICustomPresent() {
            @Override
            public Action present(RGIPresent.Frame frame) {
                return Action.NATIVE;
            }

            @Override
            public void afterPresent(RGIPresent.Frame frame, RGIPresent.Outcome outcome) {
                if (outcome == RGIPresent.Outcome.NATIVE_PRESENTED) {
                    frames.incrementAndGet();
                }
            }
        };
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!reportedError && System.nanoTime() < deadline) {
            boolean ready = app.enqueue(() -> {
                RGIPresent output = context.getRGIPresent();
                if (output == null || output.getSurface() == null) {
                    return false;
                }
                if (output.getSurface().backend != expected || context.getType() != JmeContext.Type.Canvas) {
                    throw new AssertionError("Unexpected canvas backend or context type");
                }
                if (output.getCustomPresent() != counter) {
                    output.setCustomPresent(counter);
                }
                if (frames.get() < 3) {
                    return false;
                }
                output.setCustomPresent(null);
                if (app.getRootNode().getChild("box") == null) {
                    throw new AssertionError("TestRenderToTexture scene was not initialized");
                }
                System.out.println("FUNCTIONAL_CANVAS step=" + label + " presents=" + frames.get()
                        + " generation=" + output.getSurface().generation);
                return true;
            }).get(20, TimeUnit.SECONDS);
            if (ready) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("No native Canvas progress after " + label);
    }

    private static void verifyWindow(Class<?> example, String backend, String[] arguments) throws Exception {
        boolean monitor = example.getName().equals("jme3test.app.TestMonitorApp");
        if (!monitor && !example.getName().equals("jme3test.app.TestContextRestart")) {
            throw new IllegalArgumentException("Window assertions are not defined for " + example.getName());
        }
        Path preferences = Path.of("TestMonitorApp.prefs");
        if (monitor && Files.exists(preferences)) {
            throw new IllegalStateException("Use an isolated working directory without " + preferences);
        }
        RGIPresent.Backend expected = backend.equals("vulkan") ? RGIPresent.Backend.VULKAN : RGIPresent.Backend.OPENGL;
        Logger logger = Logger.getLogger(example.getName());
        RestartObserver observer = new RestartObserver(expected);
        if (!monitor) {
            logger.addHandler(observer);
        }
        try {
            example.getMethod("main", String[].class).invoke(null, (Object) arguments);
            System.out.println("FUNCTIONAL_MAIN_RETURNED " + example.getName());
            if (contexts.size() != 1 || contexts.get(0).getType() != JmeContext.Type.Display) {
                throw new AssertionError("Expected a single native Display");
            }
            JmeContext context = contexts.get(0);
            if (monitor) {
                SimpleApplication app = (SimpleApplication) context.getSystemListener();
                app.enqueue(() -> {
                    verifyMonitor(app, expected, preferences);
                    return null;
                }).get(45, TimeUnit.SECONDS);
                app.stop(true);
            } else {
                // The original main requests a nonblocking stop after both restarts.
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                while (context.isCreated() && System.nanoTime() < deadline) {
                    Thread.sleep(20);
                }
                if (!observer.restored) {
                    throw new AssertionError("Missing fullscreen -> 500x400 windowed reshape sequence");
                }
            }
            if (context.isCreated() || reportedError) {
                throw new AssertionError("Window failed to shut down cleanly");
            }
        } finally {
            logger.removeHandler(observer);
            for (JmeContext context : contexts) {
                if (context.isCreated()) {
                    context.destroy(true);
                }
            }
        }
        System.out.println("WINDOW_FUNCTION_PASS " + example.getName() + " backend=" + expected);
    }

    private static boolean isFullscreen(JmeContext context, RGIPresent.Backend expected) {
        long handle = ((SdlInputHost) context).getWindowHandle();
        if (handle == 0 || context.getRGIPresent() == null || context.getRGIPresent().getSurface().backend != expected) {
            throw new AssertionError("Missing native window or wrong backend");
        }
        return (SDLVideo.SDL_GetWindowFlags(handle) & SDLVideo.SDL_WINDOW_FULLSCREEN) != 0;
    }

    private static void verifyMonitor(SimpleApplication app, RGIPresent.Backend expected, Path preferences)
            throws Exception {
        JmeContext context = app.getContext();
        Displays displays = context.getDisplays();
        int primary = context.getPrimaryDisplay();
        if (displays.size() == 0 || primary < 0 || primary >= displays.size() || !displays.get(primary).isPrimary()
                || !isFullscreen(context, expected)) {
            throw new AssertionError("No valid primary display or initial fullscreen mode");
        }
        for (int i = 0; i < displays.size(); i++) {
            DisplayInfo display = displays.get(i);
            if (display.getName() == null || display.getName().isBlank() || display.getWidth() <= 0
                    || display.getHeight() <= 0 || display.getDisplay() == 0) {
                throw new AssertionError("Invalid display metadata at " + i);
            }
        }
        int next = (app.getSettings().getDisplay() + 1) % displays.size();
        ActionListener actions = (ActionListener) app;
        actions.onAction("down", true, 0f);
        actions.onAction("fullscreen", true, 0f);
        AppSettings saved = new AppSettings(false);
        try (var stream = Files.newInputStream(preferences)) {
            saved.load(stream);
        }
        if (saved.getDisplay() != next || saved.isFullscreen() || app.getSettings().getDisplay() != next
                || app.getSettings().isFullscreen()) {
            throw new AssertionError("Display selection or fullscreen toggle did not persist");
        }
        System.out.println("FUNCTIONAL_DISPLAYS count=" + displays.size() + " primary=" + primary
                + " savedIndex=" + next + " savedFullscreen=false");
    }

    /** Observe the example's own reshape callbacks without replacing its listener. */
    private static final class RestartObserver extends Handler {
        private final RGIPresent.Backend expected;
        private boolean fullscreen;
        private volatile boolean restored;

        RestartObserver(RGIPresent.Backend expected) {
            this.expected = expected;
        }

        @Override
        public void publish(LogRecord record) {
            if (!"reshape".equals(record.getSourceMethodName())) {
                return;
            }
            Object[] values = record.getParameters();
            int width = (int) values[0];
            int height = (int) values[1];
            boolean current = isFullscreen(contexts.get(0), expected);
            System.out.println("FUNCTIONAL_RESHAPE width=" + width + " height=" + height + " fullscreen=" + current);
            if (current && width > 0 && height > 0) {
                fullscreen = true;
            } else if (fullscreen && !current && width == 500 && height == 400) {
                restored = true;
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    private static void verifyRemoteAttachment(Class<?> example) throws Exception {
        if (!example.getName().equals("jme3test.network.TestRemoteCall")) {
            throw new IllegalArgumentException("Network inspection is defined only for TestRemoteCall");
        }
        java.lang.reflect.Field field = example.getDeclaredField("serverApp");
        field.setAccessible(true);
        SimpleApplication app = (SimpleApplication) field.get(null);
        try {
            int children = app.enqueue(() -> {
                int count = app.getRootNode().getQuantity();
                if (count < 1 || app.getRootNode().getChild(0).getKey() == null
                        || !app.getRootNode().getChild(0).getKey().getName().equals("Models/Oto/Oto.j3o")) {
                    throw new AssertionError("Remote call did not enqueue the requested model attachment");
                }
                return count;
            }).get(60, TimeUnit.SECONDS);
            System.out.println("REMOTE_CALL_FUNCTION_PASS attached=" + children);
        } finally {
            app.stop(true);
        }
    }

    private static void verifyLegacy(Class<?> example) throws Exception {
        LegacyApplication app = example.asSubclass(LegacyApplication.class).getConstructor().newInstance();
        AppSettings settings = new AppSettings(true);
        settings.setResolution(320, 240);
        settings.setAudioRenderer(null);
        app.setSettings(settings);
        try {
            app.start(JmeContext.Type.OffscreenSurface);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            boolean initialized = false;
            while (!initialized && System.nanoTime() < deadline) {
                initialized = app.enqueue(() -> {
                    if (example.getName().endsWith("TestAppStates")) {
                        jme3test.app.state.RootNodeState state = app.getStateManager()
                                .getState(jme3test.app.state.RootNodeState.class);
                        return state != null && state.isInitialized();
                    }
                    return !app.getViewPort().getScenes().isEmpty();
                }).get(60, TimeUnit.SECONDS);
                if (!initialized) {
                    Thread.sleep(20);
                }
            }
            if (!initialized) {
                throw new AssertionError("Example initialization did not complete");
            }
            app.enqueue(() -> {
                if (app.getViewPort().getScenes().isEmpty()) {
                    throw new AssertionError("Example attached no scene");
                }
                if (example.getName().endsWith("TestAppStates")) {
                    Object state = app.getStateManager().getState(jme3test.app.state.RootNodeState.class);
                    if (state == null || !((jme3test.app.state.RootNodeState) state).isInitialized()
                            || ((jme3test.app.state.RootNodeState) state).getRootNode().getQuantity() != 1
                            || app.getGuiViewPort().getProcessors().isEmpty()) {
                        throw new AssertionError("AppState scene or Nifty processor was not initialized");
                    }
                }
                return null;
            }).get(60, TimeUnit.SECONDS);
            // Inspections straddle actual updates rather than recursively queuing
            // work into the same processTasks call. No FPS result is inferred.
            Thread.sleep(300);
            app.enqueue(() -> {
                if (example.getName().endsWith("TestBareBonesApp")) {
                    Geometry box = (Geometry) app.getViewPort().getScenes().get(0);
                    if (box.getWorldBound() == null || box.getWorldRotation().isIdentity()) {
                        throw new AssertionError("Bare-bones scene did not receive transform updates");
                    }
                }
                System.out.println("LEGACY_FUNCTION_PASS " + example.getName());
                return null;
            }).get(60, TimeUnit.SECONDS);
        } finally {
            app.stop(true);
        }
        if (app.getContext().isCreated()) {
            throw new AssertionError("Legacy context did not destroy");
        }
    }
}
