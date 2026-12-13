/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors may
 *   be used to endorse or promote products derived from this software without
 *   specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.font.BitmapText;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.ActionListener;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.lwjgl.LwjglFrameTiming;
import com.jme3.system.lwjgl.LwjglFrameTiming.Phase;
import com.jme3.system.lwjgl.LwjglWindow;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Demonstrates completed-frame wall-clock timing with the existing Unshaded
 * material. Entry: main. Requires the LWJGL3 SDL display backend and OpenGL 3.3;
 * no Vulkan or special GPU timing capability is needed. AWT Canvas is unsupported
 * and fails explicitly. Press T to toggle diagnostics and Escape to exit.
 *
 * <p>Use {@code --verify} for a finite 120-update run, or {@code --frames=N}
 * for a finite verification run of 30 to 1800 updates. Verification requires
 * nonzero completed callback/loop/event samples, then disables timing and checks
 * that its sequence stops growing after the already active frame completes.
 * It exits nonzero on failure or timeout. {@code --hdr} requests native HDR;
 * unavailable HDR follows the existing SDR fallback, with the actual path shown
 * in each sample. Default output is SDR. No SDK is built or started.</p>
 *
 * <pre>{@code
 * // 第一步：编译 examples，将其 runtime classpath 放入环境变量 JME_EXAMPLES_CP。
 * // Java 入口可由 TestChooser/IDE 运行；以下是自动有限帧验证命令。
 * java -cp "$JME_EXAMPLES_CP" jme3test.renderer.TestWindowFrameTiming --verify --frames=120
 * // PowerShell 使用 java -cp "$env:JME_EXAMPLES_CP" ...，Windows 路径分隔符为分号。
 * // 第二步：设备初始化后检查窗口能力，保存原开关并启用计时。
 * LwjglWindow window = (LwjglWindow) application.getContext();
 * if (!window.isFrameTimingSupported()) {
 *     throw new UnsupportedOperationException("SDL window timing is unavailable");
 * }
 * boolean previous = window.isFrameTimingEnabled();
 * window.setFrameTimingEnabled(true);
 * LwjglFrameTiming sample = new LwjglFrameTiming();
 * // 第三步：每次 update 读取上一完整帧，复用 sample，并按 sequence 去重。
 * if (window.copyFrameTiming(sample)) {
 *     long sequence = sample.getSequence();
 *     long swap = sample.getDurationNanos(LwjglFrameTiming.Phase.SWAP);
 * }
 * // 第四步：结束诊断时恢复开关。当前已开始的一帧仍会完成发布。
 * window.setFrameTimingEnabled(previous);
 * }</pre>
 *
 * <p>These are wall-clock intervals, including driver waits, VSync, scheduling
 * and limiting. They are not GPU duration or thread CPU time. FINAL_RESOLVE_BLIT
 * includes HDR_LOCK, HDR_UNLOCK and HDR_PRESENT; do not sum those child phases
 * again. Readback from update belongs to the preceding window-loop iteration.
 * This example validates API behavior, not an FPS or pixel-parity benchmark.</p>
 */
public final class TestWindowFrameTiming extends SimpleApplication {
    private static final Phase[] TOP_LEVEL_PHASES = {Phase.APPLICATION, Phase.FINAL_RESOLVE_BLIT,
        Phase.SWAP, Phase.POST_FRAME, Phase.FRAME_LIMIT, Phase.EVENTS};
    private final LwjglFrameTiming sample = new LwjglFrameTiming();
    private final CountDownLatch finished = new CountDownLatch(1);
    private final boolean verify;
    private final int frameLimit;
    private volatile Throwable verificationFailure;
    private volatile boolean verified;
    private LwjglWindow window;
    private boolean previousTiming;
    private Geometry box;
    private BitmapText label;
    private int updates;
    private int measuredSamples;
    private int disabledAt = -1;
    private int frozenChecks;
    private long frozenSequence;
    private long lastSequence;

    public TestWindowFrameTiming() {
        this(false, 0);
    }

    private TestWindowFrameTiming(boolean verify, int frameLimit) {
        this.verify = verify;
        this.frameLimit = frameLimit;
    }

    public static void main(String[] arguments) throws InterruptedException {
        boolean verify = false;
        boolean hdr = false;
        int frames = 120;
        for (String argument : arguments) {
            if ("--verify".equals(argument)) {
                verify = true;
            } else if (argument.startsWith("--frames=")) {
                frames = Integer.parseInt(argument.substring("--frames=".length()));
                verify = true;
            } else if ("--hdr".equals(argument)) {
                hdr = true;
            } else {
                throw new IllegalArgumentException("Unknown argument: " + argument);
            }
        }
        if (frames < 30 || frames > 1800) {
            throw new IllegalArgumentException("Verification frames must be between 30 and 1800");
        }
        TestWindowFrameTiming app = new TestWindowFrameTiming(verify, frames);
        AppSettings settings = new AppSettings(true);
        settings.setTitle("LWJGL3 window frame timing");
        settings.setRenderer(AppSettings.LWJGL_OPENGL33);
        settings.setResolution(800, 450);
        settings.setAudioRenderer(null);
        settings.setVSync(false);
        settings.setFrameRate(60);
        settings.setGammaCorrection(true);
        settings.setHdrDisplayOutput(hdr);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setPauseOnLostFocus(false);
        app.start();
        if (verify) {
            if (!app.finished.await(60, TimeUnit.SECONDS)) {
                System.err.println("WINDOW_FRAME_TIMING_FAILED: timed out");
                app.stop();
                System.exit(1);
            }
            if (!app.verified || app.verificationFailure != null) {
                System.err.println("WINDOW_FRAME_TIMING_FAILED");
                if (app.verificationFailure != null) {
                    app.verificationFailure.printStackTrace();
                }
                System.exit(1);
            }
        }
    }

    @Override
    public void simpleInitApp() {
        if (!(getContext() instanceof LwjglWindow)) {
            throw new UnsupportedOperationException("This example requires an LWJGL3 SDL window");
        }
        window = (LwjglWindow) getContext();
        if (!window.isFrameTimingSupported()) {
            throw new UnsupportedOperationException("This context has no SDL window-loop timing");
        }
        previousTiming = window.isFrameTimingEnabled();
        window.setFrameTimingEnabled(true);
        flyCam.setEnabled(false);
        setDisplayFps(false);
        setDisplayStatView(false);
        cam.setLocation(new Vector3f(0, 0, 6));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        box = new Geometry("Timing sample", new Box(1, 1, 1));
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", new ColorRGBA(0.1f, 0.65f, 0.9f, 1));
        box.setMaterial(material);
        rootNode.attachChild(box);
        label = new BitmapText(guiFont);
        label.setLocalTranslation(12, cam.getHeight() - 12, 0);
        label.setText("Window wall-clock timing; T toggles, Escape exits.\nWaiting for a completed frame...");
        guiNode.attachChild(label);
        inputManager.addMapping("ToggleWindowTiming", new KeyTrigger(KeyInput.KEY_T));
        inputManager.addListener((ActionListener) (name, pressed, tpf) -> {
            if (pressed && !verify) {
                window.setFrameTimingEnabled(!window.isFrameTimingEnabled());
                label.setText("Window timing " + (window.isFrameTimingEnabled() ? "enabled" : "disabled")
                        + "; T toggles, Escape exits.");
            }
        }, "ToggleWindowTiming");
    }

    @Override
    public void simpleUpdate(float tpf) {
        try {
            updates++;
            box.rotate(0.2f * tpf, 0.4f * tpf, 0);
            if (window.copyFrameTiming(sample) && sample.getSequence() != lastSequence) {
                lastSequence = sample.getSequence();
                measuredSamples++;
                if (verify) {
                    validateSample();
                } else if (measuredSamples % 30 == 1) {
                    showSample();
                }
            }
            if (verify) {
                verifyDisableAndFinish();
            }
        } catch (RuntimeException | Error failure) {
            if (!verify) {
                throw failure;
            }
            verificationFailure = failure;
            stop();
        }
    }

    private void validateSample() {
        if (sample.getTotalNanos() <= 0 || sample.getDurationNanos(Phase.APPLICATION) <= 0
                || sample.getInvocationCount(Phase.APPLICATION) != 1
                || sample.getInvocationCount(Phase.EVENTS) < 2
                || sample.getDurationNanos(Phase.EVENTS) <= 0
                || sample.getInvocationCount(Phase.POST_FRAME) != 1
                || sample.getInvocationCount(Phase.FRAME_LIMIT) != 1) {
            throw new AssertionError("Incomplete or empty completed-frame timing sample");
        }
        long topLevel = 0;
        for (Phase phase : TOP_LEVEL_PHASES) {
            if (sample.getDurationNanos(phase) < 0) {
                throw new AssertionError("Negative timing duration: " + phase);
            }
            topLevel += sample.getDurationNanos(phase);
        }
        if (topLevel > sample.getTotalNanos()) {
            throw new AssertionError("Top-level timing intervals overlap");
        }
        if (sample.isHdrPresented()) {
            if (sample.getInvocationCount(Phase.HDR_PRESENT) != 1
                    || sample.getDurationNanos(Phase.HDR_PRESENT) <= 0) {
                throw new AssertionError("HDR presentation timing is missing");
            }
        } else if (sample.getInvocationCount(Phase.SWAP) != 1
                || sample.getDurationNanos(Phase.SWAP) <= 0) {
            throw new AssertionError("SDR swap timing is missing");
        }
    }

    private void verifyDisableAndFinish() {
        if (disabledAt < 0 && updates >= frameLimit / 3) {
            if (measuredSamples < 3) {
                throw new AssertionError("Did not receive enough completed timing samples");
            }
            showSample();
            window.setFrameTimingEnabled(false);
            disabledAt = updates;
        } else if (disabledAt >= 0 && updates == disabledAt + 1) {
            // The frame in progress when disabling may publish once more.
            frozenSequence = sample.getSequence();
        } else if (disabledAt >= 0 && updates > disabledAt + 1) {
            if (window.isFrameTimingEnabled() || sample.getSequence() != frozenSequence) {
                throw new AssertionError("Disabled frame timing continued to publish samples");
            }
            frozenChecks++;
        }
        if (updates >= frameLimit) {
            if (frozenChecks < 5) {
                throw new AssertionError("Insufficient disabled-frame observations");
            }
            verified = true;
            System.out.println("WINDOW_FRAME_TIMING_OK samples=" + measuredSamples
                    + " disabledChecks=" + frozenChecks + " lastSequence=" + frozenSequence);
            stop();
        }
    }

    private void showSample() {
        String text = String.format(Locale.ROOT,
                "Wall-clock sample %d (%s); T toggles, Escape exits.\n"
                + "Loop %.3f ms | callback %.3f ms | final resolve/blit %.3f ms\n"
                + "Swap %.3f ms | postFrame %.3f ms | limit %.3f ms | events %.3f ms\n"
                + "HDR children: lock %.3f ms | unlock %.3f ms | present %.3f ms",
                sample.getSequence(), sample.isHdrPresented() ? "HDR" : "SDR",
                sample.getTotalNanos() / 1e6, millis(Phase.APPLICATION), millis(Phase.FINAL_RESOLVE_BLIT),
                millis(Phase.SWAP), millis(Phase.POST_FRAME), millis(Phase.FRAME_LIMIT), millis(Phase.EVENTS),
                millis(Phase.HDR_LOCK), millis(Phase.HDR_UNLOCK), millis(Phase.HDR_PRESENT));
        label.setText(text);
        if (verify) {
            System.out.println(text);
        }
    }

    private double millis(Phase phase) {
        return sample.getDurationNanos(phase) / 1e6;
    }

    @Override
    public void handleError(String message, Throwable failure) {
        if (verify) {
            verificationFailure = failure == null ? new IllegalStateException(message) : failure;
            stop();
        } else {
            super.handleError(message, failure);
        }
    }

    @Override
    public void destroy() {
        try {
            if (window != null && window.isFrameTimingSupported()) {
                window.setFrameTimingEnabled(previousTiming);
            }
            super.destroy();
        } catch (RuntimeException | Error failure) {
            verificationFailure = failure;
            throw failure;
        } finally {
            finished.countDown();
        }
    }
}
