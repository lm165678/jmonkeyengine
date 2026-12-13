/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3tools.rgi;

import com.jme3.app.SimpleApplication;
import com.jme3.app.state.AbstractAppState;
import com.jme3.font.BitmapText;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.system.JmeDesktopSystem;
import com.jme3.system.JmeSystem;
import com.jme3.system.awt.AwtPanelsContext;
import java.awt.EventQueue;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import jme3test.awt.TestAwtPanels;
import jme3test.collision.TestRayCasting;
import jme3test.post.TestRenderToMemory;

/**
 * Check the actual example-owned CPU images in an isolated JVM with a desktop.
 * No desktop screen capture or performance measurements. Uses the original AWT
 * main and the original update logic with a fixed step for the other two examples.
 * Use panels-fixed to isolate GUI rendering from live FPS and renderer counters.
 * <pre>{@code
 * // 第一步：使用引擎和示例的运行时 classpath 编译本工具。
 * // 第二步：分别在独立目录运行 RgiSwingOutputCheck opengl memory 和 vulkan memory。
 * // 第三步：对 ray 和 panels 重复上一步。检查两次输出及正常退出。
 * // 第四步：另开进程运行 panels-fixed，用固定文字复测第二块面板。
 * }</pre>
 */
public final class RgiSwingOutputCheck {
    private static Object field(Class<?> owner, Object instance, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }

    private static int[] capture(Object owner, Class<?> type, String field, String name, int frame) throws Exception {
        BufferedImage image = (BufferedImage) field(type, owner, field);
        int w = image.getWidth();
        int h = image.getHeight();
        int[] pixels = image.getRGB(0, 0, w, h, null, 0, w);
        if (Arrays.stream(pixels).allMatch(pixel -> (pixel & 0xffffff) == (pixels[0] & 0xffffff))) {
            throw new AssertionError("Uniform image " + name);
        }
        ImageIO.write(image, "png", Path.of(name + "-" + frame + ".png").toFile());
        System.out.println("SWING_IMAGE " + name + " " + frame + " " + w + "x" + h);
        return pixels;
    }

    public static void main(String[] args) throws Exception {
        String scenario = args[1];
        boolean vk = args[0].equals("vulkan");
        if (!vk && !args[0].equals("opengl")) {
            throw new IllegalArgumentException(args[0]);
        }
        boolean fixedHud = scenario.equals("panels-fixed");
        boolean panels = scenario.equals("panels") || fixedHud;
        CompletableFuture<Void> done = new CompletableFuture<>();
        JmeSystem.setErrorMessageHandler(message -> done.completeExceptionally(new AssertionError(message)));
        JmeSystem.setSystemDelegate(new JmeDesktopSystem() {
            @Override
            public JmeContext newContext(AppSettings requested, JmeContext.Type kind) {
                AppSettings settings = new AppSettings(false);
                settings.copyFrom(requested);
                settings.setAudioRenderer(null);
                settings.setRgiBypass(true);
                if (!settings.getRenderer().endsWith(AwtPanelsContext.class.getName())) {
                    settings.setRenderer(vk ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL45);
                }
                JmeContext context = super.newContext(settings, kind);
                System.out.println("SWING_CONTEXT " + context.getClass().getName());
                return context;
            }
        });
        SimpleApplication app;
        if (panels) {
            TestAwtPanels.main(new String[0]);
            app = (SimpleApplication) field(TestAwtPanels.class, null, "app");
        } else if (scenario.equals("memory")) {
            app = new TestRenderToMemory() {
                @Override
                public void simpleUpdate(float tpf) {
                    super.simpleUpdate(1f / 60);
                }
            };
        } else if (scenario.equals("ray")) {
            app = new TestRayCasting() {
                @Override
                public void simpleUpdate(float tpf) {
                    super.simpleUpdate(1f / 60);
                }
            };
        } else {
            throw new IllegalArgumentException(scenario);
        }
        app.setPauseOnLostFocus(false);
        app.getStateManager().attach(new AbstractAppState() {
            private int frame;
            private int[] initial;

            @Override
            public void update(float tpf) {
                if (frame == 0 && fixedHud) {
                    app.setDisplayFps(false);
                    app.setDisplayStatView(false);
                    BitmapText text = new BitmapText(app.getAssetManager().loadFont("Interface/Fonts/Default.fnt"));
                    text.setText("RGI dual panel");
                    text.setLocalTranslation(30, 90, 0);
                    app.getGuiNode().attachChild(text);
                }
            }

            @Override
            public void postRender() {
                frame++;
                if (frame != 15 && frame != 45) {
                    return;
                }
                try {
                    int[] pixels;
                    if (panels) {
                        Object main = field(TestAwtPanels.class, null, "panel");
                        Object gui = field(TestAwtPanels.class, null, "panel2");
                        pixels = capture(main, main.getClass(), "img", "scene", frame);
                        capture(gui, gui.getClass(), "img", "gui", frame);
                    } else if (scenario.equals("memory")) {
                        pixels = capture(app, TestRenderToMemory.class, "image", scenario, frame);
                    } else {
                        Object tracer = field(TestRayCasting.class, app, "tracer");
                        pixels = capture(tracer, tracer.getClass(), "image", scenario, frame);
                    }
                    if (frame == 15) {
                        initial = pixels;
                    } else if (!panels && Arrays.equals(initial, pixels)) {
                        throw new AssertionError("No image change for " + scenario);
                    } else {
                        done.complete(null);
                    }
                } catch (Throwable failure) {
                    done.completeExceptionally(failure);
                }
            }
        });
        try {
            if (!panels) {
                app.setShowSettings(false);
                AppSettings settings = new AppSettings(true);
                if (scenario.equals("memory")) {
                    settings.setResolution(1, 1);
                }
                app.setSettings(settings);
                app.start(scenario.equals("memory") ? JmeContext.Type.OffscreenSurface : JmeContext.Type.Display);
            }
            done.get(75, TimeUnit.SECONDS);
        } finally {
            app.stop(true);
            EventQueue.invokeAndWait(() -> {
                for (Window window : Window.getWindows()) {
                    window.dispose();
                }
            });
        }
        System.out.println("SWING_EXAMPLE_PASS " + args[0] + " " + scenario);
    }
}
