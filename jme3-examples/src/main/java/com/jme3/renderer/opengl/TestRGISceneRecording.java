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
package com.jme3.renderer.opengl;

import com.jme3.app.LostFocusBehavior;
import com.jme3.app.SimpleApplication;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.system.Timer;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

/**
 * Whole-frame recording diagnostic for an existing read-only scene.
 * Requires desktop OpenGL 4.3 and a complete external asset root. It deliberately
 * defaults to plain Forward with GPU Scene disabled; it does not replace the original
 * GPU Scene benchmark or claim an application RGIThread implementation. No shader,
 * scene asset, material, lighting configuration or SDK installation is rewritten.
 *
 * <p>Run twice in fresh processes, with identical dimensions/assets/settings and
 * {@code -Drgi.scene.record=false} then {@code true}. Compare corresponding RGBA
 * files byte for byte. Unsupported renderer operations terminate with a failure,
 * never fall back to direct calls inside a recording. The diagnostic waits for
 * GPU completion each frame; its elapsed time is not a performance result.
 * GI residency/upload and recording live-budget counters accompany each frame.
 * IMAGE and GPU_IMAGE report the same shared pool, not separate allocations.
 * Asynchronous startup may
 * admit different data in the same frame number; compare settled, matching
 * content states before attributing a pixel difference to command execution.
 * For a scene whose initialization produces an initial uniform image, set
 * {@code rgi.scene.nonUniformAfterFrame=1} in both runs and compare frames48
 * onward. All startup pixels and residency counters are still saved. This
 * option does not relax the byte-for-byte comparison or accept blank steady
 * frames; by default every frame must contain nonuniform RGB content.</p>
 *
 * <pre>{@code
 * // 第一步：使用已有完整资产，分别启动 direct 与 record 两个独立进程。
 * // java -Drgi.scene.assets=E:/MyWorks/JmonkeyProjects/TestGame/assets
 * //      -Drgi.scene.model=Scenes/TestScene6.j3o -Drgi.scene.record=false
 * //      -Drgi.scene.output=build/rgi-scene-direct <classpath options>
 * //      com.jme3.renderer.opengl.TestRGISceneRecording
 * // 第二步：相同参数改为 record=true、output=build/rgi-scene-record 后再运行。
 * // 第三步：逐帧比较两个目录的 frame-N.rgba 和日志 SHA-256，任何差异都不通过。
 * // 第四步：检查进程正常退出且打印 RGI_SCENE_RECORDING_PASS。
 * }</pre>
 *
 * <p>Defaults: 640x360, four fixed 1/60-second frames, TestScene6.j3o, direct mode,
 * output build/rgi-scene-recording. Override with rgi.scene.width, height, frames,
 * model, record and output. rgi.scene.path selects a RenderPath enum value and
 * rgi.scene.gpuScene enables GPU Scene; unsupported recording operations fail
 * explicitly, so these switches do not claim that every path is implemented.
 * Recording defaults to a bounded 2048 MiB image budget: TestScene6's async
 * lightmaps, GI and shadow atlases occupy about 1973 MiB after loading.
 * rgi.scene.imageBudgetMiB accepts 16..8192 to change this diagnostic budget.
 * Storage estimates conservatively reserve potential mip levels. This diagnostic
 * does not change the scene's own streaming budgets. rgi.scene.assets is required. There are no interactive
 * controls. The fixed RGIRenderer facade routes the full update/render call and
 * restores the device before completion, readback, window post-frame and cleanup.
 * Synchronous legacy readbacks seal and execute the recorded prefix while the
 * same facade scope is suspended, then resume recording without resetting draw
 * state. The logged readback count verifies that the scene exercised this path.
 * This is a startup-mode diagnostic; runtime native uniform/texture imports are
 * separate work. Producer, route, playback and GL context use the same thread.
 * rgi.scene.dumpThreads optionally logs non-daemon threads after application
 * cleanup and observes native teardown from a daemon thread; it defaults to false.</p>
 *
 * <p>{@code rgi.scene.threaded=true} requires record=true and adds a GameThread
 * for scene update, FrameGraph callbacks and command recording. The native context
 * thread executes sealed prefixes. The two sides use separate Renderer facades;
 * scene-tree ownership is transferred at a quiescent startup boundary with the
 * thread warden still enabled. Input is disabled in this offscreen diagnostic.
 * Initialization still begins on the original thread; each captured frame waits
 * for GPU readback. This validates cross-thread execution, not application-wide
 * Bypass, input/window lifecycle, overlapping frames or performance. Use the same
 * fixed warmup and corresponding direct captures for byte-for-byte comparison.
 * Shutdown sends application cleanup to GameThread before device resource release.</p>
 */
public final class TestRGISceneRecording extends SimpleApplication {
    private final boolean recording = Boolean.getBoolean("rgi.scene.record");
    private final int width = Integer.getInteger("rgi.scene.width", 640);
    private final int height = Integer.getInteger("rgi.scene.height", 360);
    private final int frameCount = Integer.getInteger("rgi.scene.frames", 4);
    private final int nonUniformAfterFrame = Integer.getInteger("rgi.scene.nonUniformAfterFrame", 0);
    private final int imageBudgetMiB = Integer.getInteger("rgi.scene.imageBudgetMiB", 2048);
    private final RenderPath renderPath = RenderPath.valueOf(System.getProperty("rgi.scene.path", "Forward"));
    private final boolean gpuScene = Boolean.getBoolean("rgi.scene.gpuScene");
    private final Path output = Path.of(System.getProperty("rgi.scene.output", "build/rgi-scene-recording"));
    private OpenGLDrv driver;
    private RGIRenderer facade;
    private LegacyRecordingPlayback playback;
    private LegacyRecordingSession recordingSession;
    private LegacyRecordingBackend backend;
    private RGICommandList commands;
    private RGIRenderer.RecordingRoute route;
    private RGIRenderer.RecordingScope frameScope;
    private FrameBuffer target;
    private Texture2D color;
    private int frame;
    private boolean ready;
    private int synchronousReadbacks;
    private final boolean threaded = Boolean.getBoolean("rgi.scene.threaded");
    private final boolean freeRunning = Boolean.getBoolean("rgi.scene.freeRunning");
    private final int captureFromFrame = Integer.getInteger("rgi.scene.captureFromFrame", 0);
    private final Object handoff = new Object();
    private Thread gameThread;
    private OpenGLRecordingStream executionStream;
    private boolean workerReady;
    private boolean frameRequested;
    private boolean frameComplete;
    private boolean destroyRequested;
    private boolean workerStopped;
    private Throwable workerFailure;
    private boolean reportedDeviceThread;

    public static void main(String[] args) {
        if (args.length != 0) {
            throw new IllegalArgumentException("Configure this diagnostic through rgi.scene system properties");
        }
        TestRGISceneRecording app = new TestRGISceneRecording();
        if (app.threaded && !app.recording) {
            throw new IllegalArgumentException("Threaded diagnostic requires recording=true");
        }
        if (app.freeRunning && !app.threaded || app.captureFromFrame < 0 || app.captureFromFrame >= app.frameCount) {
            throw new IllegalArgumentException("Free-running requires threaded mode; capture must start within the run");
        }
        if (app.width < 32 || app.height < 32 || app.frameCount < 1 || app.frameCount > 300) {
            throw new IllegalArgumentException("Positive dimensions >=32 and 1..300 frames are required");
        }
        if (app.imageBudgetMiB < 16 || app.imageBudgetMiB > 8192) {
            throw new IllegalArgumentException("Image budget must be between 16 and 8192 MiB");
        }
        if (app.nonUniformAfterFrame < 0 || app.nonUniformAfterFrame >= app.frameCount) {
            throw new IllegalArgumentException("Nonuniform validation must start within the captured frames");
        }
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setResolution(app.width, app.height);
        settings.setAudioRenderer(null);
        if (app.threaded) {
            settings.setUseInput(false);
        }
        settings.setGammaCorrection(true);
        settings.setGpuSceneEnabled(app.gpuScene);
        settings.setSamples(0);
        settings.setVSync(false);
        settings.setFrameRate(-1);
        settings.setGraphicsDebug(Boolean.getBoolean("rgi.debug"));
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setLostFocusBehavior(LostFocusBehavior.Disabled);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        try {
            String assetRoot = System.getProperty("rgi.scene.assets");
            if (assetRoot == null || !Files.isDirectory(Path.of(assetRoot))) {
                throw new IllegalArgumentException("Set rgi.scene.assets to the complete scene asset root");
            }
            Files.createDirectories(output);
            facade = (RGIRenderer) renderer;
            driver = (OpenGLDrv) facade.getRGI();
            assetManager.registerLocator(assetRoot, FileLocator.class);
            rootNode.attachChild(assetManager.loadModel(System.getProperty("rgi.scene.model", "Scenes/TestScene6.j3o")));
            renderManager.setRenderPath(renderPath);
            setDisplayFps(false);
            setDisplayStatView(false);
            if (flyCam != null) {
                flyCam.setEnabled(false);
            }
            setTimer(new FixedTimer());
            color = new Texture2D(width, height, Image.Format.RGBA8);
            target = new FrameBuffer(width, height, 1);
            target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(color));
            target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
            target.setMipMapsGenerationHint(false);
            renderer.setMainFrameBufferOverride(target);
            if (recording) {
                long imageBudget = imageBudgetMiB * 1024 * 1024L;
                if (threaded) {
                    com.jme3.app.DebugKeysAppState debugKeys = stateManager.getState(com.jme3.app.DebugKeysAppState.class);
                    if (debugKeys != null) {
                        stateManager.detach(debugKeys);
                    }
                    initializeWorker(imageBudget);
                    ready = true;
                    return;
                }
                playback = new LegacyRecordingPlayback(driver, 64 * 1024 * 1024L,
                        imageBudget, 512);
                recordingSession = playback.createRecordingSession(Thread.currentThread());
                backend = new LegacyRecordingBackend(recordingSession, driver.RGIGetCaps(), driver.RGIGetLimits(),
                        driver.RGIIsLinearizeSrgbImages(), 64 * 1024 * 1024L, imageBudget);
                backend.setOutputTarget(playback.declareCallerOwnedOutput(target, width, height, 1));
                commands = backend.newCommandList();
                route = facade.createRecordingRoute(backend);
                backend.setReadbackHost(prefix -> {
                    if (frameScope == null) {
                        throw new IllegalStateException("A synchronous readback requires an active frame scope");
                    }
                    try (RGIRenderer.RecordingSuspension ignored = frameScope.suspend()) {
                        executeAndWait(prefix);
                    }
                    synchronousReadbacks++;
                });
            }
            ready = true;
        } catch (Exception failure) {
            handleError("Scene recording initialization failed", failure);
        }
    }

    @Override
    public void update() {
        if (!ready || frame >= frameCount) {
            return;
        }
        try {
            if (threaded) {
                driveWorker(false);
                if (frame == frameCount) {
                    stop();
                }
                return;
            }
            if (recording) {
                backend.begin(commands);
                try (RGIRenderer.RecordingScope scope = route.open()) {
                    frameScope = scope;
                    super.update();
                } catch (RuntimeException | Error failure) {
                    backend.cancel();
                    throw failure;
                } finally {
                    frameScope = null;
                }
                backend.end();
                executeAndWait(commands);
            } else {
                super.update();
            }
            saveFrame();
            frame++;
            if (frame == frameCount) {
                stop();
            }
        } catch (Throwable failure) {
            handleError("Whole-frame recording failed at frame " + frame, failure);
        }
    }

    private void executeAndWait(RGICommandList prefix) {
        if (threaded && !reportedDeviceThread) {
            System.out.println("RGI_SCENE_THREAD role=device name=" + Thread.currentThread().getName());
            reportedDeviceThread = true;
        }
        RGIGpuCompletion completion = prefix.tryExecuteTrackedResources(driver, playback);
        if (completion == null) {
            throw new IllegalStateException("Single-frame diagnostic unexpectedly exhausted GPU submissions");
        }
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (completion.getStatus() == RGIGpuCompletion.Status.PENDING && System.nanoTime() < deadline) {
            driver.RGIWaitGpuCompletion(completion, 1_000_000L);
        }
        if (completion.getStatus() != RGIGpuCompletion.Status.SUCCEEDED) {
            throw new IllegalStateException("Recorded prefix did not complete successfully", completion.getFailure());
        }
        driver.RGIRetireGpuCompletion(completion);
        playback.drainRetiredResources();
    }

    private void saveFrame() throws Exception {
        ByteBuffer pixels = BufferUtils.createByteBuffer(Math.multiplyExact(Math.multiplyExact(width, height), 4));
        try {
            renderer.readFrameBufferWithFormat(threaded ? null : target, pixels, Image.Format.RGBA8);
            if (threaded) {
                synchronousReadbacks = executionStream.synchronousPrefixes();
            }
            byte[] bytes = new byte[pixels.capacity()];
            pixels.clear();
            pixels.get(bytes);
            boolean varied = false;
            for (int i = 4; i < bytes.length; i += 4) {
                if (bytes[i] != bytes[0] || bytes[i + 1] != bytes[1] || bytes[i + 2] != bytes[2]) {
                    varied = true;
                    break;
                }
            }
            Files.write(output.resolve("frame-" + frame + ".rgba"), bytes);
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder sha = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                sha.append(Character.forDigit((value >>> 4) & 15, 16));
                sha.append(Character.forDigit(value & 15, 16));
            }
            System.out.println("RGI_SCENE_FRAME record=" + recording + " frame=" + frame
                    + " width=" + width + " height=" + height + " readbacks=" + synchronousReadbacks + " sha256=" + sha);
            com.jme3.environment.gi.GiProbeStreamer gi = getSceneServices().getGiStreamer();
            String residency = gi == null ? "gi.present=false\n" : "gi.present=true\n"
                    + "gi.pending=" + gi.getPendingCount() + "\n"
                    + "gi.resident=" + gi.getResidentCount() + "\n"
                    + "gi.published=" + gi.getPublishedCount() + "\n"
                    + "gi.uploadedBytes=" + gi.getUploadedBytes() + "\n"
                    + "gi.atlasBytes=" + gi.getAtlasBytes() + "\n"
                    + "gi.failures=" + gi.getFailures().size() + "\n";
            StringBuilder resources = new StringBuilder();
            if (recordingSession != null) {
                // CPU-backed and initially empty images share one budget pool.
                for (LegacyRecordingSession.Kind kind : LegacyRecordingSession.Kind.values()) {
                    resources.append("recording.").append(kind).append(".bytes=")
                            .append(recordingSession.used(kind)).append('\n');
                    resources.append("recording.").append(kind).append(".count=")
                            .append(recordingSession.count(kind)).append('\n');
                }
                resources.append("recording.cumulativeCpuImageBytes=")
                        .append(backend.capturedImageBytes()).append('\n');
                resources.append("recording.cumulativeCpuImageVersions=")
                        .append(backend.capturedImageVersions()).append('\n');
                resources.append("recording.cumulativeCpuVertexBytes=")
                        .append(backend.capturedVertexBytes()).append('\n');
                resources.append("recording.cumulativeCpuVertexBufferVersions=")
                        .append(backend.capturedVertexBufferVersions()).append('\n');
            }
            Files.writeString(output.resolve("frame-" + frame + ".properties"),
                    "frame=" + frame + "\nsha256=" + sha + "\nreadbacks=" + synchronousReadbacks
                            + "\npath=" + renderPath + "\ngpuScene=" + gpuScene
                            + "\nimage.varied=" + varied + "\n" + residency + resources);
            if (!varied && frame >= nonUniformAfterFrame) {
                throw new IllegalStateException("Scene diagnostic captured a uniform image at frame " + frame);
            }
        } finally {
            BufferUtils.destroyDirectBuffer(pixels);
        }
    }

    @Override
    public void destroy() {
        if (threaded && gameThread != null) {
            try {
                driveWorker(true);
                gameThread.join(5000);
                if (gameThread.isAlive()) {
                    throw new IllegalStateException("GameThread did not stop after cleanup");
                }
                executionStream.close();
                driver.RGISetMainFrameBufferOverride(null);
                driver.RGISetFrameBuffer(null);
                driver.RGIDeleteFrameBuffer(target);
                driver.RGIDeleteImage(color.getImage());
                System.out.println("RGI_THREADED_SCENE_PASS frames=" + frame
                        + " peakOccupiedSlots=" + executionStream.getPeakOccupiedFrameSlots());
            } catch (Exception failure) {
                handleError("Threaded scene cleanup failed", failure);
            }
            return;
        }
        try {
            if (backend != null) {
                backend.close();
            }
            if (route != null) {
                route.close();
            }
            if (playback != null) {
                playback.close();
            }
            if (driver != null) {
                driver.RGISetMainFrameBufferOverride(null);
                driver.RGISetFrameBuffer(null);
                if (target != null) {
                    driver.RGIDeleteFrameBuffer(target);
                }
                if (color != null) {
                    driver.RGIDeleteImage(color.getImage());
                }
            }
        } finally {
            super.destroy();
        }
        if (ready && frame == frameCount) {
            System.out.println("RGI_SCENE_RECORDING_PASS record=" + recording + " frames=" + frame);
        }
        if (Boolean.getBoolean("rgi.scene.dumpThreads")) {
            Thread.getAllStackTraces().forEach((thread, stack) -> {
                if (!thread.isDaemon()) {
                    System.out.println("RGI_SCENE_EXIT_THREAD name=" + thread.getName()
                            + " state=" + thread.getState() + " id=" + thread.getId());
                    for (StackTraceElement element : stack) {
                        System.out.println("  at " + element);
                    }
                }
            });
            Thread contextOwner = Thread.currentThread();
            Thread observer = new Thread(() -> {
                try {
                    for (int attempt = 0; attempt < 5; attempt++) {
                        Thread.sleep(1000);
                        System.out.println("RGI_SCENE_EXIT_OBSERVER ownerAlive=" + contextOwner.isAlive()
                                + " state=" + contextOwner.getState());
                        for (StackTraceElement element : contextOwner.getStackTrace()) {
                            System.out.println("  at " + element);
                        }
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }, "RGI exit diagnostic");
            observer.setDaemon(true);
            observer.start();
        }
    }

    private void initializeWorker(long imageBudget) throws InterruptedException {
        gameThread = new Thread(this::runWorker, "RGI GameThread");
        executionStream = new OpenGLRecordingStream(driver, gameThread, target, width, height,
                64 * 1024 * 1024L, imageBudget);
        recordingSession = executionStream.recordingSession();
        System.out.println("RGI_SCENE_THREAD role=device name=" + Thread.currentThread().getName());
        assert com.jme3.scene.threadwarden.SceneGraphThreadWarden.transferOwnership(rootNode, gameThread);
        assert com.jme3.scene.threadwarden.SceneGraphThreadWarden.transferOwnership(guiNode, gameThread);
        gameThread.start();
        synchronized (handoff) {
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (!workerReady && workerFailure == null) {
                awaitHandoff(deadline);
            }
            checkWorker();
        }
    }

    private void runWorker() {
        try {
            renderer = executionStream.attachProducer();
            backend = executionStream.producerBackend();
            com.jme3.renderer.Camera guiCamera = guiViewPort.getCamera();
            com.jme3.math.ColorRGBA background = viewPort.getBackgroundColor().clone();
            renderManager = new com.jme3.renderer.RenderManager(renderer);
            renderManager.setTimer(timer);
            renderManager.configureGpuScene(assetManager, settings);
            viewPort = renderManager.createMainView("Default", cam);
            viewPort.setClearFlags(true, true, true);
            viewPort.setBackgroundColor(background);
            viewPort.attachScene(rootNode);
            guiViewPort = renderManager.createPostView("Gui Default", guiCamera);
            guiViewPort.attachScene(guiNode);
            renderManager.setRenderPath(renderPath);
            System.out.println("RGI_SCENE_THREAD role=producer name=" + Thread.currentThread().getName());
            synchronized (handoff) {
                workerReady = true;
                handoff.notifyAll();
            }
            while (true) {
                boolean destroying;
                synchronized (handoff) {
                    while (!frameRequested && !destroyRequested && (!freeRunning || frame == 0 || frame >= frameCount)) {
                        handoff.wait();
                    }
                    destroying = destroyRequested;
                    frameRequested = false;
                }
                executionStream.beginFrame();
                if (destroying) {
                    super.destroy();
                } else {
                    super.update();
                    if (frame >= captureFromFrame) {
                        saveFrame();
                    }
                    frame++;
                }
                executionStream.endFrame();
                if (destroying) {
                    executionStream.closeProducer();
                }
                synchronized (handoff) {
                    frameComplete = !freeRunning || frame == frameCount || destroying;
                    workerStopped = destroying;
                    handoff.notifyAll();
                }
                if (destroying) {
                    return;
                }
            }
        } catch (Throwable failure) {
            synchronized (handoff) {
                workerFailure = failure;
                workerStopped = true;
                handoff.notifyAll();
            }
        }
    }

    private void driveWorker(boolean destroying) throws InterruptedException {
        synchronized (handoff) {
            checkWorker();
            frameComplete = false;
            destroyRequested = destroying;
            frameRequested = !destroying;
            handoff.notifyAll();
        }
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (true) {
            synchronized (handoff) {
                checkWorker();
                if ((frameComplete || workerStopped) && executionStream.isIdle()) {
                    return;
                }
            }
            try {
                executionStream.pumpOnce();
            } catch (RuntimeException | Error failure) {
                synchronized (handoff) {
                    workerFailure = failure;
                    handoff.notifyAll();
                }
                throw failure;
            }
            if (System.nanoTime() >= deadline) {
                throw new IllegalStateException("Timed out waiting for the threaded frame to drain");
            }
            Thread.yield();
        }
    }

    private void awaitHandoff(long deadline) throws InterruptedException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw new IllegalStateException("Timed out waiting for diagnostic thread handoff");
        }
        handoff.wait(Math.max(1, Math.min(100, remaining / 1_000_000L)));
    }

    private void checkWorker() {
        if (workerFailure != null) {
            throw new IllegalStateException("GameThread/device diagnostic failed", workerFailure);
        }
    }

    @Override
    public void handleError(String message, Throwable failure) {
        System.err.println(message);
        if (recordingSession != null) {
            System.err.println("RGI_SCENE_IMAGE_BUDGET used="
                    + recordingSession.used(LegacyRecordingSession.Kind.IMAGE)
                    + " count=" + recordingSession.count(LegacyRecordingSession.Kind.IMAGE)
                    + " remaining=" + recordingSession.remaining(LegacyRecordingSession.Kind.IMAGE));
            System.err.println("RGI_SCENE_VERTEX_BUDGET used="
                    + recordingSession.used(LegacyRecordingSession.Kind.VERTEX_BUFFER)
                    + " count=" + recordingSession.count(LegacyRecordingSession.Kind.VERTEX_BUFFER)
                    + " remaining=" + recordingSession.remaining(LegacyRecordingSession.Kind.VERTEX_BUFFER)
                    + " layouts=" + recordingSession.count(LegacyRecordingSession.Kind.INPUT));
            System.err.println("RGI_SCENE_BUFFER_BUDGET used="
                    + recordingSession.used(LegacyRecordingSession.Kind.STORAGE_BUFFER)
                    + " count=" + recordingSession.count(LegacyRecordingSession.Kind.STORAGE_BUFFER));
        }
        if (failure != null) {
            failure.printStackTrace();
        }
        System.exit(2);
    }

    private static final class FixedTimer extends Timer {
        private long ticks;

        @Override
        public long getTime() {
            return ticks;
        }

        @Override
        public long getResolution() {
            return 60;
        }

        @Override
        public float getFrameRate() {
            return 60;
        }

        @Override
        public float getTimePerFrame() {
            return 1f / 60f;
        }

        @Override
        public void update() {
            ticks++;
        }

        @Override
        public void reset() {
            ticks = 0;
        }
    }
}
