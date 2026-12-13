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

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.material.TechniqueDef;
import com.jme3.light.DirectionalLight;
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Caps;
import com.jme3.renderer.Limits;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.renderer.rgi.RGIResourceRetention;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.Texture;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Native verification of ordinary Material/J3MD drawing through the internal
 * CPU recording adapter. Shared {@code Unshaded.j3md} A/B/A draws are compared
 * byte-for-byte with direct rendering. Tests mutate material values, transforms
 * and vertex bytes after sealing, reuse unchanged mesh snapshots, capture a new
 * mesh revision, publish from a separate producer and restore direct rendering.
 * Direct/record transitions explicitly import the current native program state;
 * a cold recording instead starts from link-time initial values. Failed/discarded
 * history requires a new producer/seed before dependent recording can continue.
 * CubeMap/3D/array cases reuse existing reflect.j3md, tex3D.j3md and
 * UnshadedArray.j3md; the example supplies cube faces, volume slices and layers
 * as CPU data without changing any shader source. These cases repeat source
 * deletion/version A/B/A/direct restoration and publish raw RGBA SHA-256.
 * CPU-owned ColorMap uploads additionally verify texture version A/B/A, deletion
 * of source native storage, static copy reuse and ordinary Material restoration.
 * Existing shader assets and shader logic are not changed.
 *
 * <p>Entry: {@link #main(String[])}; OpenGL 4.3 is required. No input controls.
 * This offscreen diagnostic exits automatically; errors exit with status one.
 * Producer execution and cleanup share a ten-second deadline. A producer that
 * remains alive causes a fatal nonzero exit before any shared/native teardown.
 * Run with the jme3-examples runtime classpath and native libraries:</p>
 * <pre>{@code
 * java -ea -Drgi.debug=true -cp "<jme3-examples runtime classpath>" com.jme3.renderer.opengl.TestRGILegacyRecording --verify
 * }</pre>
 * <p>{@code rgi.recording.width/height} default to 160/112 (minimum 32).
 * {@code rgi.recording.output} defaults to {@code build/rgi-legacy-recording}.
 * Captures are raw RGBA with SHA-256 printed for each stage. The optional
 * {@code rgi.debug} flag enables native GL error checking, default off.</p>
 *
 * <pre>{@code
 * // 第一步：执行线程取得设备能力，发布其副本；普通应用继续使用 Material/J3MD。
 * LegacyRecordingSession session = playback.createRecordingSession(producerThread);
 * // 准备线程创建独占的前端与 RenderManager，不在这里调用任何 GL。
 * LegacyRecordingBackend front = new LegacyRecordingBackend(
 *         session, caps, limits, false, 8L * 1024 * 1024, 64L * 1024 * 1024);
 * RenderManager producer = new RenderManager(new RGIRenderer(front));
 * RGICommandList commands = front.newCommandList();
 * // 数值数组前缀由 producer 累积；已有 native shader 必须先显式导入设备侧 seed。
 * // 超长数组只在执行副本裁剪；取消/失败后建立新的 producer 与 seed。
 * // 可选：material.setTexture("ColorMap", cpuOwnedTexture2D); 默认保留普通 J3MD 声明。
 * // 初始像素与采样状态在生产线程冻结；录制的 FBO/patch 写入共享该执行存储。
 * // 第二步：普通 renderGeometry 经过 RGI 前端，捕获本次参数和网格版本。
 * front.begin(commands);
 * producer.setCamera(camera, false);
 * producer.renderGeometry(geometry);
 * front.end();
 * // 第三步：安全发布封存列表；执行线程独占 GL 上下文、固定目标和镜像资源。
 * RGIGpuCompletion completion = commands.tryExecuteTrackedResources(driver, playback);
 * // 第四步：poll/retire completion，drainRetiredResources；front 在准备线程关闭。
 * // 完成全部已发布批次且 producer 停止后，执行线程关闭 playback。
 * // caller-owned 输出由明确 epoch token 指定；离屏 framebuffer/clear/copy 录入列表。
 * }</pre>
 *
 * <p>This verifies an internal numerical/CPU-owned sampled-texture/vertex-input slice,
 * Existing Lighting.j3md additionally exercises packed single-pass light arrays.
 * Ordered two-pass framebuffer rendering, scissored color/depth copy and MRT
 * clear-to-sampling reuse Unshaded.j3md without shader edits. Frozen RGB odd-row
 * and RGBA32F patches verify source mutation/deletion, FBO aliasing and recovery.
 * Six cube-face synchronous readbacks and a readback between draws verify prefix
 * execution, retained target views, result publication and pending-state resume.
 * Existing VersionCompute.j3md checks ordered SSBO writes, synchronous buffer
 * readback and partial CPU updates that preserve GPU-produced bytes.
 * Two asynchronous snapshots capture42 then43 from one GPU buffer; later writes
 * and poisoned CPU shadow bytes cannot alter the earlier snapshot. Nonblocking
 * readiness, finite completion and destination position/limit are checked.
 * An image binding and a different ColorMap share unit zero to verify their
 * independent namespaces, exact replay pixels and subsequent direct recovery.
 * One Texture bound to two sampler slots verifies that changing only slot zero's
 * filter preserves slot one's older snapshot and the final native sampling order.
 * CPU image revision updates through slot zero must also reach slot one's shared
 * allocation, while geometry drawn before that update retains its old pixels.
 * Explicit vertex preload without a draw freezes CPU bytes; deleting its source
 * before playback preserves the old draw, and a later preload observes unnotified
 * NIO edits through a new retained version. Its native handle remains private.
 * A recorded GPU timer surrounds the original draw sequence. Its result stays
 * unavailable until device replay/poll, and the timed pixels match direct output.
 * Explicit vertex preload without a draw freezes CPU bytes; deleting its source
 * before playback preserves the old draw, and a later preload observes unnotified
 * NIO edits through a new retained version. Its native handle remains private.
 * Existing TestUBO.j3md/TestUBO.Lights verify two real std140 structures, source
 * mutation/deletion, old/new/old replay and UBO/direct recovery after mirror close.
 * This is not a complete threaded application, FrameGraph recording or FPS acceptance.
 * Imported external GPU contents, integer/multisample samplers and sampler arrays remain outside this
 * adapter. Session lists retain logical versions through CPU/GPU completion;
 * playback owns native mirrors. The framebuffer is held externally through readback and
 * GPU completion. Producer and consumer do not concurrently access Material,
 * Geometry or source buffers: thread join establishes publication and ownership
 * transfer. Performance requires separate preparation/GPU/presentation timings
 * following the Windows P0 baseline.</p>
 */
public final class TestRGILegacyRecording extends SimpleApplication {
    private LegacyRenderTargets.Output outputTarget;
    private LegacyRecordingSession workerSession;
    private Texture2D sampled;
    private byte[] textureReference;
    private DirectionalLight diagnosticLight;
    private boolean fixedTextureMaterial;
    private Material uboMaterial;
    private byte[] uboReference;
    private final java.util.List<com.jme3.shader.bufferobject.BufferObject> uniformBufferSources = new java.util.ArrayList<>();
    private final java.util.List<Texture> dimensionalSources = new java.util.ArrayList<>();
    private Thread deviceThread;
    private final java.util.Map<com.jme3.shader.Shader, LegacyRecordingBackend.UniformSeed> publishedSeeds = new java.util.IdentityHashMap<>();
    private static final long VERTEX_BUDGET = 8L * 1024 * 1024;
    private final int width = Integer.getInteger("rgi.recording.width", 160);
    private final int height = Integer.getInteger("rgi.recording.height", 112);
    private final Path output = Path.of(System.getProperty("rgi.recording.output", "build/rgi-legacy-recording"));
    private final ColorRGBA materialColor = new ColorRGBA();
    private OpenGLDrv driver;
    private LegacyRecordingBackend frontend;
    private LegacyRecordingPlayback playback;
    private RenderManager producer;
    private Camera captureCamera;
    private FrameBuffer target;
    private Texture2D color;
    private Mesh mesh;
    private Material material;
    private Geometry first;
    private Geometry second;
    private EnumSet<Caps> caps;
    private EnumMap<Limits, Integer> limits;
    private Thread recordingProducer;

    public static void main(String[] args) {
        for (String argument : args) {
            if (!"--verify".equals(argument)) {
                throw new IllegalArgumentException("Only --verify is supported");
            }
        }
        TestRGILegacyRecording app = new TestRGILegacyRecording();
        if (app.width < 32 || app.height < 32) {
            throw new IllegalArgumentException("Capture dimensions must be at least 32 pixels");
        }
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setGraphicsDebug(Boolean.getBoolean("rgi.debug"));
        settings.setResolution(app.width, app.height);
        settings.setAudioRenderer(null);
        settings.setGammaCorrection(false);
        settings.setGpuSceneEnabled(false);
        settings.setSamples(0);
        settings.setVSync(false);
        settings.setFrameRate(-1);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        Throwable failure = null;
        try {
            initializeFixture();
            verifyRecording();
        } catch (Throwable problem) {
            failure = problem;
        } finally {
            try {
                releaseFixture();
            } catch (Throwable cleanup) {
                if (failure == null) {
                    failure = cleanup;
                } else if (failure != cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
        }
        if (failure == null) {
            System.out.println("RGI_LEGACY_RECORDING_PASS width=" + width + " height=" + height);
            stop();
        } else {
            handleError("RGI legacy Material recording failed", failure);
        }
    }

    @Override
    public void handleError(String message, Throwable failure) {
        System.err.println(message);
        if (failure != null) {
            failure.printStackTrace();
        }
        System.exit(1);
    }

    private void initializeFixture() throws Exception {
        deviceThread = Thread.currentThread();
        getSceneServices().setEnabled(false);
        setDisplayFps(false);
        setDisplayStatView(false);
        flyCam.setEnabled(false);
        if (!(renderer instanceof RGIRenderer)
                || !(((RGIRenderer) renderer).getRGI() instanceof OpenGLDrv)
                || !renderer.getCaps().contains(Caps.OpenGL43)) {
            throw new UnsupportedOperationException("Requires the OpenGL 4.3 RGI backend");
        }
        driver = (OpenGLDrv) ((RGIRenderer) renderer).getRGI();
        caps = EnumSet.copyOf(renderer.getCaps());
        limits = new EnumMap<>(renderer.getLimits());
        playback = new LegacyRecordingPlayback(driver);
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        frontend = new LegacyRecordingBackend(session, caps, limits, false, VERTEX_BUDGET, 64 * 1024 * 1024L);
        producer = new RenderManager(new RGIRenderer(frontend));
        producer.setRenderPath(RenderPath.Forward);
        renderManager.setRenderPath(RenderPath.Forward);
        color = new Texture2D(width, height, Image.Format.RGBA8);
        target = new FrameBuffer(width, height, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(color));
        target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
        outputTarget = playback.declareCallerOwnedOutput(target, width, height, 1);
        frontend.setOutputTarget(outputTarget);
        captureCamera = new Camera(width, height);
        captureCamera.setParallelProjection(true);
        captureCamera.setFrustum(0.1f, 10, -2, 2, 1.4f, -1.4f);
        captureCamera.setLocation(new Vector3f(0, 0, 3));
        captureCamera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        mesh = new Quad(1, 1);
        mesh.setDynamic();
        material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.getAdditionalRenderState().setDepthTest(false);
        material.getAdditionalRenderState().setDepthWrite(false);
        material.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
        first = new Geometry("A: shared material and mesh", mesh);
        second = new Geometry("B: shared material and mesh", mesh);
        first.setMaterial(material);
        second.setMaterial(material);
        restoreSource();
        Files.createDirectories(output);
    }

    private void restoreSource() {
        setPositions(new float[]{0, 0, 0, 1, 0, 0, 1, 1, 0, 0, 1, 0});
        first.setLocalTranslation(-1.3f, -0.4f, 0);
        first.setLocalScale(0.75f, 0.8f, 1);
        second.setLocalTranslation(0.5f, -0.5f, 0);
        second.setLocalScale(0.6f, 1, 1);
        first.updateGeometricState();
        second.updateGeometricState();
    }

    private void mutateSource() {
        setPositions(new float[]{0, 0, 0, 0.55f, 0.15f, 0, 0.4f, 1, 0, 0.1f, 0.8f, 0});
        first.setLocalTranslation(-0.7f, -0.25f, 0);
        first.setLocalScale(1.25f, 0.6f, 1);
        second.setLocalTranslation(0.25f, -0.75f, 0);
        second.setLocalScale(1, 0.8f, 1);
        first.updateGeometricState();
        second.updateGeometricState();
        material.setColor("Color", ColorRGBA.Green);
    }

    private void setPositions(float[] values) {
        VertexBuffer position = mesh.getBuffer(VertexBuffer.Type.Position);
        FloatBuffer buffer = (FloatBuffer) position.getData();
        buffer.clear();
        buffer.put(values).flip();
        position.updateData(buffer);
        mesh.updateBound();
    }

    private void beginTarget() {
        renderer.setFrameBuffer(target);
        renderer.setViewPort(0, 0, width, height);
        renderer.clearClipRect();
        renderer.setBackgroundColor(ColorRGBA.Black);
        renderer.clearBuffers(true, true, false);
        renderManager.setCamera(captureCamera, false);
    }

    private void draw(RenderManager manager, Geometry geometry, ColorRGBA value) {
        materialColor.set(value);
        if (diagnosticLight == null && !fixedTextureMaterial) {
            material.setColor("Color", materialColor);
        } else if (diagnosticLight != null) {
            diagnosticLight.setColor(materialColor);
        }
        manager.renderGeometry(geometry);
    }

    private void drawSequence(RenderManager manager, ColorRGBA a, ColorRGBA b) {
        draw(manager, first, a);
        draw(manager, second, b);
        draw(manager, first, a);
    }

    private byte[] directFrame(ColorRGBA a, ColorRGBA b) {
        beginTarget();
        drawSequence(renderManager, a, b);
        return readPixels();
    }

    private RGICommandList record(LegacyRecordingBackend backend, RenderManager manager,
            ColorRGBA a, ColorRGBA b) {
        // Direct-to-recording is an explicit ownership boundary. Cold startup
        // needs no source program; this fixture imports its already-used program.
        com.jme3.material.Technique technique = material.getActiveTechnique();
        com.jme3.shader.Shader shader = technique.getDef().getShader(assetManager, caps, technique.getDynamicDefines());
        if (shader.getId() >= 0) {
            LegacyRecordingBackend.UniformSeed seed;
            if (Thread.currentThread() == deviceThread) {
                seed = playback.captureUniformSeed(shader);
                publishedSeeds.put(shader, seed);
            } else {
                seed = publishedSeeds.get(shader);
                if (seed == null) {
                    throw new IllegalStateException("Publish the native-state seed before starting the producer");
                }
            }
            backend.importUniformSeed(shader, seed);
        }
        RGICommandList commands = backend.newCommandList();
        backend.begin(commands);
        try {
            manager.setCamera(captureCamera, false);
            drawSequence(manager, a, b);
            backend.end();
            return commands;
        } catch (RuntimeException | Error failure) {
            try {
                backend.cancel();
            } catch (RuntimeException | Error cleanup) {
                mergeFailure(failure, cleanup);
            }
            try {
                commands.discard();
            } catch (RuntimeException | Error cleanup) {
                mergeFailure(failure, cleanup);
            }
            throw failure;
        }
    }

    private byte[] replay(RGICommandList commands) {
        beginTarget();
        com.jme3.renderer.rgi.RGIGpuCompletion completion = commands.tryExecuteTrackedResources(driver, playback);
        if (completion == null) {
            throw new IllegalStateException("Diagnostic GPU submission budget exhausted before playback");
        }
        byte[] result = readPixels();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (driver.RGIPollGpuCompletion(completion) == com.jme3.renderer.rgi.RGIGpuCompletion.Status.PENDING) {
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("Recorded GPU submission exceeded its finite completion deadline");
            }
            driver.RGIWaitGpuCompletion(completion, 1_000_000L);
        }
        if (completion.getStatus() != com.jme3.renderer.rgi.RGIGpuCompletion.Status.SUCCEEDED) {
            throw new AssertionError("Recorded GPU submission failed");
        }
        driver.RGIRetireGpuCompletion(completion);
        playback.drainRetiredResources();
        return result;
    }

    private void verifyRecording() throws Exception {
        byte[] reference = directFrame(ColorRGBA.Red, ColorRGBA.Blue);
        requireDistinctGeometry(reference);
        save("direct", reference);
        RGICommandList firstBatch = record(frontend, producer, ColorRGBA.Red, ColorRGBA.Blue);
        long firstVersions = frontend.capturedVertexVersions();
        long firstBytes = frontend.capturedVertexBytes();
        if (firstVersions != 1 || firstBytes <= 0) {
            throw new AssertionError("A/B/A must share one immutable vertex-input version: " + firstVersions);
        }
        RGICommandList repeatBatch = record(frontend, producer, ColorRGBA.Red, ColorRGBA.Blue);
        if (frontend.capturedVertexVersions() != firstVersions
                || frontend.capturedVertexBytes() != firstBytes) {
            throw new AssertionError("Unchanged source buffers were recopied on repeated draws");
        }
        mutateSource();
        byte[] changed = directFrame(ColorRGBA.Green, ColorRGBA.Yellow);
        requireDifferent("changed-source-control", reference, changed);
        compare("recorded-after-source-mutation", reference, replay(firstBatch));
        compare("reused-static-snapshot", reference, replay(repeatBatch));

        RGICommandList changedBatch = record(frontend, producer, ColorRGBA.Green, ColorRGBA.Yellow);
        if (frontend.capturedVertexVersions() != firstVersions + 1) {
            throw new AssertionError("Changed mesh revision must create exactly one new input version");
        }
        restoreSource();
        compare("direct-restored-source", reference, directFrame(ColorRGBA.Red, ColorRGBA.Blue));
        compare("recorded-dynamic-mesh-version", changed, replay(changedBatch));
        compare("direct-after-recording", reference, directFrame(ColorRGBA.Red, ColorRGBA.Blue));
        verifyProducerThread(reference);
        verifyRecordedProfiling(reference);
        verifyVertexPreloadAndDeletion(reference);
        verifyTextures();
        verifyLightingArrays();
        verifyTextureDimensions();
        verifyUniformBuffers();
        verifyRecordedPasses();
        verifyRecordedMrtClear();
        verifyTexturePatches();
        verifySynchronousReadbacks();
        verifyComputeBuffers();
        verifyAsynchronousBufferReadbacks();
        verifyMultiSlotSamplerState();
        verifySharedImageRevisionPropagation();
        verifyImageSamplerIsolation();
        verifyRecordedSdsm();

        frontend.close();
        frontend = null;
        driver.RGIWaitResourceCommands();
        playback.close();
        playback = null;
        restoreSource();
        verifyUniformBuffersAfterClose();
        compare("texture-direct-after-playback-close", textureReference, directFrame(ColorRGBA.Red, ColorRGBA.Blue));
        material.clearParam("ColorMap");
        compare("direct-after-playback-close", reference, directFrame(ColorRGBA.Red, ColorRGBA.Blue));
        System.out.println("RGI_LEGACY_RECORDING_CACHE firstVersions=" + firstVersions
                + " firstBytes=" + firstBytes + " repeatedDrawCopies=0");
    }

    private void verifyRecordedSdsm() throws Exception {
        ByteBuffer data = BufferUtils.createByteBuffer(128 * 64 * 4);
        for (int index = 0; index < 128 * 64; index++) {
            data.putFloat(0.2f + 0.6f * index / (128 * 64));
        }
        data.flip();
        Texture2D directDepth = new Texture2D(new Image(Image.Format.Depth32F, 128, 64,
                data, ColorSpace.Linear));
        Texture2D recordedDepth = new Texture2D(new Image(Image.Format.Depth32F, 128, 64,
                data.duplicate(), ColorSpace.Linear));
        directDepth.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        recordedDepth.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        com.jme3.renderer.rgi.RGISdsmFitter direct = driver.RGICreateSdsmFitter(assetManager);
        com.jme3.renderer.rgi.RGISdsmFitter recorded = frontend.RGICreateSdsmFitter(assetManager);
        RGICommandList commands = frontend.newCommandList();
        try {
            com.jme3.math.Matrix4f matrix = new com.jme3.math.Matrix4f();
            direct.RGIFit(directDepth, 4, matrix.clone(), 0.1f, 100f);
            com.jme3.shadow.SdsmFitter.SplitFitResult reference = direct.RGIGetResult(true);
            driver.RGIInvalidateState();
            frontend.setReadbackHost(this::executeReadbackPrefix);
            frontend.begin(commands);
            recorded.RGIFit(recordedDepth, 4, matrix, 0.1f, 100f);
            matrix.m00 = 17;
            com.jme3.shadow.SdsmFitter.SplitFitResult actual = recorded.RGIGetResult(true);
            frontend.end();
            executeReadbackPrefix(commands);
            if (reference == null || actual == null || !reference.toString().equals(actual.toString())) {
                throw new AssertionError("Recorded SDSM result differs: " + reference + " / " + actual);
            }
            System.out.println("RGI_LEGACY_SDSM_EQUAL " + actual);
        } finally {
            frontend.cancel();
            frontend.setReadbackHost(null);
            commands.discard();
            recorded.RGICleanup();
            direct.RGICleanup();
            playback.drainRetiredResources();
            driver.RGIDeleteImage(directDepth.getImage());
            driver.RGIInvalidateState();
            BufferUtils.destroyDirectBuffer(data);
        }
    }

    private void verifyRecordedProfiling(byte[] reference) throws Exception {
        int[] tasks = frontend.RGIGenerateProfilingTasks(1);
        RGICommandList commands = frontend.newCommandList();
        try {
            frontend.begin(commands);
            producer.setCamera(captureCamera, false);
            frontend.RGIStartProfiling(tasks[0]);
            drawSequence(producer, ColorRGBA.Red, ColorRGBA.Blue);
            frontend.RGIStopProfiling();
            frontend.end();
            if (frontend.RGIIsTaskResultAvailable(tasks[0])) {
                throw new AssertionError("Unexecuted profiling query reported ready");
            }
            compare("profiled-recorded-draw", reference, replay(commands));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!frontend.RGIIsTaskResultAvailable(tasks[0])) {
                if (System.nanoTime() >= deadline) {
                    throw new AssertionError("Recorded profiling query timed out");
                }
                playback.drainRetiredResources();
                Thread.sleep(1);
            }
            long nanoseconds = frontend.RGIGetProfilingTime(tasks[0]);
            if (nanoseconds < 0 || frontend.RGIIsProfilingActive()) {
                throw new AssertionError("Invalid recorded profiling result/state");
            }
            System.out.println("RGI_LEGACY_PROFILING_PASS nanoseconds=" + nanoseconds);
        } finally {
            frontend.cancel();
            commands.discard();
            frontend.RGIDeleteProfilingTasks(tasks);
            playback.drainRetiredResources();
        }
    }

    private void verifyVertexPreloadAndDeletion(byte[] reference) throws Exception {
        Mesh originalMesh = mesh;
        Mesh directControl = null;
        mesh = originalMesh.deepClone();
        first.setMesh(mesh);
        second.setMesh(mesh);
        try {
            VertexBuffer positions = mesh.getBuffer(VertexBuffer.Type.Position);
            if (positions.getId() != -1) {
                throw new AssertionError("Recorded preload requires an independently owned CPU source");
            }
            RGICommandList preload = frontend.newCommandList();
            frontend.begin(preload);
            frontend.RGIUpdateBufferData(positions);
            frontend.end();

            // The producer changes raw bytes after sealing, without notifying a
            // new revision. Both the queued upload and its cached draw stay old.
            FloatBuffer source = (FloatBuffer) positions.getData();
            source.put(3, 0.35f);
            replay(preload);
            RGICommandList oldDraw = record(frontend, producer, ColorRGBA.Red, ColorRGBA.Blue);
            RGICommandList deletion = frontend.newCommandList();
            frontend.begin(deletion);
            // Disposal of an ID-less source must retire its recorded versions,
            // while the already sealed draw still owns the original upload.
            positions.dispose();
            frontend.end();
            compare("vertex-preload-deleted-before-replay", reference, replay(oldDraw));
            replay(deletion);

            // An explicit preload is itself the update notification. It must
            // publish the raw edit above and create a fresh retained version.
            RGICommandList changedUpload = frontend.newCommandList();
            frontend.begin(changedUpload);
            frontend.RGIUpdateBufferData(positions);
            frontend.end();
            replay(changedUpload);
            RGICommandList changedDraw = record(frontend, producer, ColorRGBA.Red, ColorRGBA.Blue);
            directControl = mesh.deepClone();
            first.setMesh(directControl);
            second.setMesh(directControl);
            byte[] changedReference = directFrame(ColorRGBA.Red, ColorRGBA.Blue);
            first.setMesh(mesh);
            second.setMesh(mesh);
            requireDifferent("vertex-preload-change-control", reference, changedReference);
            compare("vertex-preload-recreated-source", changedReference, replay(changedDraw));
            if (positions.getId() != -1) {
                throw new AssertionError("Native preload mutated the producer's vertex buffer handle");
            }
        } finally {
            if (directControl != null) {
                for (VertexBuffer buffer : directControl.getBufferList()) {
                    driver.RGIDeleteBuffer(buffer);
                }
            }
            mesh = originalMesh;
            first.setMesh(mesh);
            second.setMesh(mesh);
            restoreSource();
        }
    }

    private void verifyMultiSlotSamplerState() throws Exception {
        Material original = material;
        boolean originalFixed = fixedTextureMaterial;
        ByteBuffer pixels = BufferUtils.createByteBuffer(16);
        pixels.put(new byte[]{(byte) 255, 0, 0, (byte) 255,
            0, (byte) 255, 0, (byte) 255,
            0, 0, (byte) 255, (byte) 255,
            (byte) 255, (byte) 255, (byte) 255, (byte) 255}).flip();
        Texture2D shared = new Texture2D(new Image(Image.Format.RGBA8, 2, 2,
                pixels, ColorSpace.Linear));
        shared.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        shared.setMagFilter(Texture.MagFilter.Nearest);
        shared.setWrap(Texture.WrapMode.EdgeClamp);
        RGICommandList commands = null;
        try {
            material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
            material.setColor("Color", ColorRGBA.White);
            material.setTexture("ColorMap", shared);
            first.setMaterial(material);
            second.setMaterial(material);
            fixedTextureMaterial = true;

            // 第一步：同一 Texture 的 Nearest 快照占用两个槽位，且先捕获完整 CPU 基线。
            frontend.RGISetTexture(0, shared);
            frontend.RGISetTexture(1, shared);
            renderer.setTexture(0, shared);
            renderer.setTexture(1, shared);
            byte[] nearest = directFrame(ColorRGBA.White, ColorRGBA.White);

            // 第二步：只重绑槽位 0；槽位 1 继续引用旧快照，最后一次参数设置应为 Bilinear。
            shared.setMagFilter(Texture.MagFilter.Bilinear);
            renderer.setTexture(0, shared);
            byte[] reference = directFrame(ColorRGBA.White, ColorRGBA.White);
            save("sampler-multislot-bilinear-direct", reference);
            requireDifferent("sampler-multislot-nearest-control", reference, nearest);
            frontend.RGISetTexture(0, shared);
            commands = record(frontend, producer, ColorRGBA.White, ColorRGBA.White);
            compare("sampler-multislot-bilinear-replay", reference, replay(commands));

            // 第三步：恢复 direct 并重复相同的 0、1、0 绑定顺序，验证普通绘制继续一致。
            shared.setMagFilter(Texture.MagFilter.Nearest);
            renderer.setTexture(0, shared);
            renderer.setTexture(1, shared);
            shared.setMagFilter(Texture.MagFilter.Bilinear);
            renderer.setTexture(0, shared);
            compare("sampler-multislot-bilinear-direct-restored", reference,
                    directFrame(ColorRGBA.White, ColorRGBA.White));
        } finally {
            frontend.cancel();
            if (commands != null && commands.getState() == RGICommandList.State.SEALED) {
                commands.discard();
            }
            material = original;
            fixedTextureMaterial = originalFixed;
            first.setMaterial(material);
            second.setMaterial(material);
            renderer.deleteImage(shared.getImage());
            BufferUtils.destroyDirectBuffer(pixels);
        }
    }

    private void verifySharedImageRevisionPropagation() throws Exception {
        Material original = material;
        boolean originalFixed = fixedTextureMaterial;
        ByteBuffer pixels = BufferUtils.createByteBuffer(16);
        Texture2D shared = new Texture2D(new Image(Image.Format.RGBA8, 2, 2,
                pixels, ColorSpace.Linear));
        shared.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        shared.setMagFilter(Texture.MagFilter.Nearest);
        RGICommandList commands = null;
        byte[] reference = null;
        try {
            material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
            material.setColor("Color", ColorRGBA.White);
            material.setTexture("ColorMap", shared);
            first.setMaterial(material);
            second.setMaterial(material);
            fixedTextureMaterial = true;
            for (int phase = 0; phase < 3; phase++) {
                // 第一步：direct、record、恢复 direct 均从相同红色 CPU 基线开始。
                pixels.clear();
                for (int texel = 0; texel < 4; texel++) {
                    pixels.put((byte) 224).put((byte) 16).put((byte) 32).put((byte) 255);
                }
                pixels.flip();
                shared.getImage().setUpdateNeeded();
                RenderManager manager = phase == 1 ? producer : renderManager;
                com.jme3.renderer.Renderer activeRenderer = manager.getRenderer();
                if (phase == 1) {
                    seedMaterial(frontend, material);
                    commands = frontend.newCommandList();
                    frontend.begin(commands);
                    producer.setCamera(captureCamera, false);
                    frontend.RGISetFrameBuffer(null);
                    frontend.RGISetViewPort(0, 0, width, height);
                    frontend.RGIClearClipRect();
                    frontend.RGISetBackgroundColor(ColorRGBA.Black);
                    frontend.RGIClearBuffers(true, true, false);
                } else {
                    beginTarget();
                }

                // 第二步：旧色绘制保留在左侧，右侧的普通 Material 绘制准备网格变换。
                draw(manager, first, ColorRGBA.White);
                draw(manager, second, ColorRGBA.White);
                activeRenderer.setTexture(1, shared);
                byte[] oldControl = phase == 0 ? readPixels() : null;

                // 第三步：只通过槽位 0 上传新 CPU revision，槽位 1 仍指向同一 Image。
                pixels.clear();
                for (int texel = 0; texel < 4; texel++) {
                    pixels.put((byte) 16).put((byte) 192).put((byte) 240).put((byte) 255);
                }
                pixels.flip();
                shared.getImage().setUpdateNeeded();
                activeRenderer.setTexture(0, shared);
                var technique = material.getActiveTechnique();
                var shader = technique.getDef().getShader(assetManager, caps, technique.getDynamicDefines());
                shader.getUniform("m_ColorMap").setValue(com.jme3.shader.VarType.Int, 1);
                activeRenderer.prepareShader(shader);
                activeRenderer.renderMesh(second.getMesh(), 0, 1, null);

                // 第四步：不再次调用 Material.render，避免其把 sampler 重置为槽位 0。
                if (phase == 1) {
                    frontend.end();
                    compare("shared-image-revision-replay", reference, replay(commands));
                } else if (phase == 0) {
                    reference = readPixels();
                    save("shared-image-revision-direct", reference);
                    requireDifferent("shared-image-old-revision-control", reference, oldControl);
                    int oldLeft = 0;
                    int newRight = 0;
                    for (int offset = 0; offset < reference.length; offset += 4) {
                        int x = offset / 4 % width;
                        int red = reference[offset] & 255;
                        int green = reference[offset + 1] & 255;
                        int blue = reference[offset + 2] & 255;
                        if (x < width / 2 && red > 128 && green < 64 && blue < 64) {
                            oldLeft++;
                        }
                        if (x > width / 2 && red < 64 && green > 128 && blue > 128) {
                            newRight++;
                        }
                    }
                    if (oldLeft < 16 || newRight < 16) {
                        throw new AssertionError("Expected old left pixels and new right pixels: "
                                + oldLeft + "/" + newRight);
                    }
                } else {
                    compare("shared-image-revision-direct-restored", reference, readPixels());
                }
            }
        } finally {
            frontend.cancel();
            if (commands != null && commands.getState() == RGICommandList.State.SEALED) {
                commands.discard();
            }
            material = original;
            fixedTextureMaterial = originalFixed;
            first.setMaterial(material);
            second.setMaterial(material);
            renderer.deleteImage(shared.getImage());
            BufferUtils.destroyDirectBuffer(pixels);
        }
    }

    private void verifyImageSamplerIsolation() throws Exception {
        Material original = material;
        boolean originalFixed = fixedTextureMaterial;
        ByteBuffer imageBytes = BufferUtils.createByteBuffer(4);
        ByteBuffer sampledBytes = BufferUtils.createByteBuffer(4);
        imageBytes.put(new byte[]{(byte) 255, 0, 0, (byte) 255}).flip();
        sampledBytes.put(new byte[]{0, 0, (byte) 255, (byte) 255}).flip();
        Texture2D imageTexture = new Texture2D(new Image(Image.Format.RGBA8, 1, 1,
                imageBytes, ColorSpace.Linear));
        Texture2D samplerTexture = new Texture2D(new Image(Image.Format.RGBA8, 1, 1,
                sampledBytes, ColorSpace.Linear));
        imageTexture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        imageTexture.setMagFilter(Texture.MagFilter.Nearest);
        samplerTexture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        samplerTexture.setMagFilter(Texture.MagFilter.Nearest);
        RGICommandList commands = null;
        try {
            // 第一步：在 direct 创建 native ID 前捕获两个独立的完整 CPU 基线。
            frontend.RGISetTexture(0, imageTexture);
            frontend.RGISetTexture(0, samplerTexture);
            material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
            material.setColor("Color", ColorRGBA.White);
            material.setTexture("ColorMap", imageTexture);
            first.setMaterial(material);
            second.setMaterial(material);
            fixedTextureMaterial = true;
            byte[] wrongTexture = directFrame(ColorRGBA.White, ColorRGBA.White);

            // 第二步：image unit 0 绑定红色 A，随后普通 Material 将 sampler 0 绑定蓝色 B。
            material.setTexture("ColorMap", samplerTexture);
            renderer.setTextureImage(0, new com.jme3.texture.TextureImage(imageTexture,
                    com.jme3.texture.TextureImage.Access.ReadOnly));
            byte[] reference = directFrame(ColorRGBA.White, ColorRGBA.White);
            save("image-sampler-independent-direct", reference);
            requireDifferent("image-sampler-wrong-texture-control", reference, wrongTexture);

            // 第三步：录制相同的独立绑定；旧 image 状态不能覆盖后来的 ColorMap。
            frontend.RGISetTextureImage(0, new com.jme3.texture.TextureImage(imageTexture,
                    com.jme3.texture.TextureImage.Access.ReadOnly));
            commands = record(frontend, producer, ColorRGBA.White, ColorRGBA.White);
            compare("image-sampler-independent-replay", reference, replay(commands));

            // 第四步：回到 direct 重做同一序列，确认回放没有污染后续普通材质绘制。
            renderer.setTextureImage(0, new com.jme3.texture.TextureImage(imageTexture,
                    com.jme3.texture.TextureImage.Access.ReadOnly));
            compare("image-sampler-independent-direct-restored", reference,
                    directFrame(ColorRGBA.White, ColorRGBA.White));
        } finally {
            frontend.cancel();
            if (commands != null && commands.getState() == RGICommandList.State.SEALED) {
                commands.discard();
            }
            material = original;
            fixedTextureMaterial = originalFixed;
            first.setMaterial(material);
            second.setMaterial(material);
            renderer.deleteImage(imageTexture.getImage());
            renderer.deleteImage(samplerTexture.getImage());
            BufferUtils.destroyDirectBuffer(imageBytes);
            BufferUtils.destroyDirectBuffer(sampledBytes);
        }
    }

    private void verifySynchronousReadbacks() throws Exception {
        Material previous = material;
        Material plain = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        plain.getAdditionalRenderState().setDepthTest(false);
        plain.getAdditionalRenderState().setDepthWrite(false);
        plain.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
        TextureCubeMap cube = new TextureCubeMap(8, 8, Image.Format.RGBA8);
        cube.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        FrameBuffer[] faces = new FrameBuffer[6];
        byte[][] expected = new byte[6][];
        ColorRGBA[] faceColors = {ColorRGBA.Red, ColorRGBA.Green, ColorRGBA.Blue,
                ColorRGBA.Yellow, ColorRGBA.Cyan, ColorRGBA.Magenta};
        ByteBuffer pixels = BufferUtils.createByteBuffer(Math.max(width * height * 4, 8 * 8 * 4));
        int[] boundaries = {0};
        RGICommandList list = frontend.newCommandList();
        try {
            for (int face = 0; face < faces.length; face++) {
                faces[face] = new FrameBuffer(8, 8, 1);
                faces[face].addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(cube, TextureCubeMap.Face.values()[face]));
                faces[face].setMipMapsGenerationHint(false);
                renderer.setFrameBuffer(faces[face]);
                renderer.setViewPort(0, 0, 8, 8);
                renderer.clearClipRect();
                renderer.setBackgroundColor(faceColors[face]);
                renderer.clearBuffers(true, false, false);
                pixels.clear().limit(8 * 8 * 4);
                renderer.readFrameBufferWithFormat(faces[face], pixels, Image.Format.RGBA8);
                expected[face] = copyPixels(pixels, 8 * 8 * 4);
                if (face > 0 && java.util.Arrays.equals(expected[face - 1], expected[face])) {
                    throw new AssertionError("Distinct cube-face controls unexpectedly match");
                }
            }
            frontend.setReadbackHost(prefix -> {
                executeReadbackPrefix(prefix);
                boundaries[0]++;
            });
            frontend.begin(list);
            frontend.RGIClearClipRect();
            for (int face = 0; face < faces.length; face++) {
                frontend.RGISetFrameBuffer(faces[face]);
                frontend.RGISetViewPort(0, 0, 8, 8);
                frontend.RGISetBackgroundColor(faceColors[face]);
                frontend.RGIClearBuffers(true, false, false);
                pixels.clear().limit(8 * 8 * 4);
                frontend.RGIReadFrameBufferWithFormat(faces[face], pixels, Image.Format.RGBA8);
                if (!java.util.Arrays.equals(expected[face], copyPixels(pixels, 8 * 8 * 4))) {
                    throw new AssertionError("Recorded cube-face readback differs at face " + face);
                }
            }
            frontend.end();
            executeReadbackPrefix(list);

            useMaterial(plain);
            beginTarget();
            draw(renderManager, first, ColorRGBA.Red);
            byte[] expectedDraw = readPixels();
            renderer.clearBuffers(true, false, false);
            driver.RGIGetCommandContext().RGIDrawIndexedPrimitive(0, 6, 0, 1, 0, 4);
            compare("readback-direct-pending-state", expectedDraw, readPixels());
            seedMaterial(frontend, plain);
            frontend.begin(list);
            frontend.RGISetFrameBuffer(null);
            frontend.RGISetViewPort(0, 0, width, height);
            frontend.RGIClearClipRect();
            frontend.RGISetBackgroundColor(ColorRGBA.Black);
            frontend.RGIClearBuffers(true, true, false);
            producer.setCamera(captureCamera, false);
            draw(producer, first, ColorRGBA.Red);
            pixels.clear().limit(width * height * 4);
            frontend.RGIReadFrameBuffer(null, pixels);
            compare("readback-synchronous-result", expectedDraw, copyPixels(pixels, width * height * 4));
            frontend.RGIClearBuffers(true, false, false);
            frontend.RGIGetCommandContext().RGIDrawIndexedPrimitive(0, 6, 0, 1, 0, 4);
            frontend.end();
            executeReadbackPrefix(list);
            compare("readback-resumed-pending-state", expectedDraw, readPixels());
            if (boundaries[0] != 7) {
                throw new AssertionError("Expected seven synchronous readback boundaries: " + boundaries[0]);
            }
            System.out.println("RGI_LEGACY_READBACK_EQUAL faces=6 resumedDraws=1 boundaries=" + boundaries[0]);
        } finally {
            frontend.cancel();
            list.discard();
            frontend.setReadbackHost(null);
            useMaterial(previous);
            renderer.setFrameBuffer(target);
            for (FrameBuffer face : faces) {
                if (face != null) {
                    driver.RGIDeleteFrameBuffer(face);
                }
            }
            driver.RGIDeleteImage(cube.getImage());
            BufferUtils.destroyDirectBuffer(pixels);
        }
    }

    private static byte[] copyPixels(ByteBuffer source, int length) {
        byte[] copy = new byte[length];
        source.duplicate().position(0).limit(length).get(copy);
        return copy;
    }

    private void executeReadbackPrefix(RGICommandList prefix) {
        com.jme3.renderer.rgi.RGIGpuCompletion completion = prefix.tryExecuteTrackedResources(driver, playback);
        if (completion == null) {
            throw new IllegalStateException("Synchronous diagnostic exhausted GPU submission budget");
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (driver.RGIPollGpuCompletion(completion) == com.jme3.renderer.rgi.RGIGpuCompletion.Status.PENDING) {
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("Readback prefix exceeded its completion deadline");
            }
            driver.RGIWaitGpuCompletion(completion, 1_000_000L);
        }
        if (completion.getStatus() != com.jme3.renderer.rgi.RGIGpuCompletion.Status.SUCCEEDED) {
            throw new AssertionError("Readback prefix failed", completion.getFailure());
        }
        driver.RGIRetireGpuCompletion(completion);
        playback.drainRetiredResources();
    }

    private void verifyComputeBuffers() throws Exception {
        Material compute = new Material(assetManager, "Materials/FrameGraph/VersionCompute.j3md");
        com.jme3.shader.bufferobject.BufferObject direct = computeValues();
        com.jme3.shader.bufferobject.BufferObject recorded = computeValues();
        RGICommandList list = frontend.newCommandList();
        try {
            byte[][] expected = computeSequence(renderManager, compute, direct);
            seedMaterial(frontend, compute);
            frontend.setReadbackHost(this::executeReadbackPrefix);
            frontend.begin(list);
            byte[][] actual = computeSequence(producer, compute, recorded);
            frontend.end();
            executeReadbackPrefix(list);
            for (int step = 0; step < expected.length; step++) {
                Files.write(output.resolve("compute-direct-" + step + ".bin"), expected[step]);
                Files.write(output.resolve("compute-recorded-" + step + ".bin"), actual[step]);
                if (!Arrays.equals(expected[step], actual[step])) {
                    throw new AssertionError("Recorded SSBO bytes differ after compute step " + step);
                }
            }
            System.out.println("RGI_LEGACY_COMPUTE_EQUAL first=42 partialUpdate=43 preservedTail=9,13");
        } finally {
            frontend.cancel();
            list.discard();
            frontend.setReadbackHost(null);
            driver.RGIDeleteBuffer(direct);
            driver.RGIDeleteBuffer(recorded);
            BufferUtils.destroyDirectBuffer(direct.getData());
            BufferUtils.destroyDirectBuffer(recorded.getData());
        }
    }

    private void verifyAsynchronousBufferReadbacks() throws Exception {
        Material compute = new Material(assetManager, "Materials/FrameGraph/VersionCompute.j3md");
        com.jme3.shader.bufferobject.BufferObject direct = computeValues();
        com.jme3.shader.bufferobject.BufferObject recorded = computeValues();
        RGICommandList commands = frontend.newCommandList();
        com.jme3.renderer.BufferReadback[] requests = null;
        try {
            byte[][] expected;
            requests = requestComputeSnapshots(renderManager, compute, direct);
            expected = collectComputeSnapshots(requests, false);
            requests = null;
            seedMaterial(frontend, compute);
            frontend.begin(commands);
            requests = requestComputeSnapshots(producer, compute, recorded);
            frontend.end();
            for (com.jme3.renderer.BufferReadback request : requests) {
                if (request.isReady()) {
                    throw new AssertionError("Unexecuted asynchronous readback reported ready");
                }
            }
            // GPU snapshots must come from the ordered compute results, not
            // from the producer's subsequently modified CPU buffer shadow.
            recorded.getData().putInt(0, 999);
            executeReadbackPrefix(commands);
            byte[][] actual = collectComputeSnapshots(requests, true);
            requests = null;
            for (int step = 0; step < expected.length; step++) {
                Files.write(output.resolve("async-compute-direct-" + step + ".bin"), expected[step]);
                Files.write(output.resolve("async-compute-recorded-" + step + ".bin"), actual[step]);
                if (!Arrays.equals(expected[step], actual[step])) {
                    throw new AssertionError("Asynchronous compute snapshot differs at step " + step);
                }
            }
            System.out.println("RGI_LEGACY_ASYNC_READBACK_EQUAL snapshots=42,43 unchangedTail=7,9,13");
        } finally {
            frontend.cancel();
            if (requests != null) {
                for (com.jme3.renderer.BufferReadback request : requests) {
                    request.close();
                }
            }
            commands.discard();
            playback.drainRetiredResources();
            driver.RGIDeleteBuffer(direct);
            BufferUtils.destroyDirectBuffer(direct.getData());
            BufferUtils.destroyDirectBuffer(recorded.getData());
        }
    }

    private static com.jme3.renderer.BufferReadback[] requestComputeSnapshots(RenderManager manager,
            Material compute, com.jme3.shader.bufferobject.BufferObject values) {
        compute.setShaderStorageBufferObject("Values", values);
        compute.setBoolean("Increment", false);
        compute.dispatchCompute(manager, 1, 1, 1);
        compute.setBoolean("Increment", true);
        manager.getRenderer().resourceBarrier(com.jme3.renderer.rgi.RGIBarrier.STORAGE_BUFFER);
        compute.dispatchCompute(manager, 1, 1, 1);
        com.jme3.renderer.BufferReadback first = manager.getRenderer().requestBufferReadback(values, 0, 16);
        try {
            manager.getRenderer().resourceBarrier(com.jme3.renderer.rgi.RGIBarrier.STORAGE_BUFFER);
            compute.dispatchCompute(manager, 1, 1, 1);
            com.jme3.renderer.BufferReadback second = manager.getRenderer().requestBufferReadback(values, 0, 16);
            return new com.jme3.renderer.BufferReadback[]{first, second};
        } catch (RuntimeException | Error failure) {
            first.close();
            throw failure;
        }
    }

    private byte[][] collectComputeSnapshots(com.jme3.renderer.BufferReadback[] requests,
            boolean recorded) throws Exception {
        ByteBuffer result = BufferUtils.createByteBuffer(24);
        byte[][] values = new byte[requests.length][];
        try {
            for (int index = 0; index < requests.length; index++) {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!requests[index].isReady()) {
                    if (System.nanoTime() >= deadline) {
                        throw new AssertionError("Asynchronous buffer snapshot timed out");
                    }
                    if (recorded) {
                        playback.drainRetiredResources();
                    }
                    Thread.sleep(1);
                }
                result.clear();
                result.position(4).limit(20);
                requests[index].read(result);
                if (result.position() != 4 || result.limit() != 20
                        || result.getInt(4) != 42 + index || result.getInt(8) != 7
                        || result.getInt(12) != 9 || result.getInt(16) != 13) {
                    throw new AssertionError("Asynchronous snapshot changed its values or destination range");
                }
                values[index] = new byte[16];
                result.duplicate().get(values[index]);
            }
            return values;
        } finally {
            for (com.jme3.renderer.BufferReadback request : requests) {
                request.close();
            }
            BufferUtils.destroyDirectBuffer(result);
        }
    }

    private static com.jme3.shader.bufferobject.BufferObject computeValues() {
        com.jme3.shader.bufferobject.BufferObject values = com.jme3.renderer.framegraph.PackedBufferData.create(0);
        com.jme3.renderer.framegraph.PackedBufferData.set(values, new int[]{0, 7, 9, 13});
        values.setRegions(Arrays.asList(new com.jme3.shader.bufferobject.BufferRegion(0, 3),
                new com.jme3.shader.bufferobject.BufferRegion(4, 7),
                new com.jme3.shader.bufferobject.BufferRegion(8, 11),
                new com.jme3.shader.bufferobject.BufferRegion(12, 15)));
        return values;
    }

    private static byte[][] computeSequence(RenderManager manager, Material compute,
            com.jme3.shader.bufferobject.BufferObject values) {
        com.jme3.renderer.Renderer renderer = manager.getRenderer();
        ByteBuffer result = BufferUtils.createByteBuffer(16);
        try {
            compute.setShaderStorageBufferObject("Values", values);
            compute.setBoolean("Increment", false);
            compute.dispatchCompute(manager, 1, 1, 1);
            renderer.resourceBarrier(com.jme3.renderer.rgi.RGIBarrier.STORAGE_BUFFER);
            compute.setBoolean("Increment", true);
            compute.dispatchCompute(manager, 1, 1, 1);
            renderer.resourceBarrier(com.jme3.renderer.rgi.RGIBarrier.BUFFER_TRANSFER);
            renderer.readBufferData(values, 0, result);
            if (result.getInt(0) != 42 || result.getInt(4) != 7
                    || result.getInt(8) != 9 || result.getInt(12) != 13) {
                throw new AssertionError("Compute result must be [42,7,9,13]");
            }
            byte[] firstRead = copyPixels(result, 16);
            // The CPU's first word is still zero; only the second word is dirty.
            // Re-uploading the whole CPU shadow here would erase the GPU's 42.
            com.jme3.shader.bufferobject.BufferRegion region = values.getRegion(1);
            region.getData().putInt(0, 123);
            region.markDirty();
            values.setUpdateNeeded(false);
            compute.dispatchCompute(manager, 1, 1, 1);
            renderer.resourceBarrier(com.jme3.renderer.rgi.RGIBarrier.BUFFER_TRANSFER);
            result.clear();
            renderer.readBufferData(values, 0, result);
            if (result.getInt(0) != 43 || result.getInt(4) != 123
                    || result.getInt(8) != 9 || result.getInt(12) != 13) {
                throw new AssertionError("A partial CPU update must preserve GPU writes and the untouched tail");
            }
            return new byte[][]{firstRead, copyPixels(result, 16)};
        } finally {
            BufferUtils.destroyDirectBuffer(result);
        }
    }

    private void useMaterial(Material value) {
        material = value;
        first.setMaterial(value);
        second.setMaterial(value);
    }

    private void seedMaterial(LegacyRecordingBackend backend, Material value) {
        com.jme3.material.Technique technique = value.getActiveTechnique();
        com.jme3.shader.Shader shader = technique.getDef().getShader(assetManager, caps, technique.getDynamicDefines());
        if (shader.getId() >= 0) {
            backend.importUniformSeed(shader, playback.captureUniformSeed(shader));
        }
    }

    private byte[] directPassFrame(FrameBuffer a, FrameBuffer b, Material paint, Material display) {
        beginTarget();
        renderer.setFrameBuffer(a);
        renderer.setBackgroundColor(ColorRGBA.Black);
        renderer.clearClipRect();
        renderer.clearBuffers(true, true, false);
        useMaterial(paint);
        drawSequence(renderManager, ColorRGBA.Red, ColorRGBA.Blue);
        renderer.setFrameBuffer(b);
        renderer.setBackgroundColor(ColorRGBA.Black);
        renderer.clearBuffers(true, true, false);
        renderer.setClipRect(width / 4, height / 4, width / 2, height / 2);
        renderer.copyFrameBuffer(a, b, true, true);
        renderer.clearClipRect();
        useMaterial(display);
        beginTarget();
        drawSequence(renderManager, ColorRGBA.White, ColorRGBA.White);
        return readPixels();
    }

    private void verifyRecordedPasses() throws Exception {
        Material original = material;
        Texture2D aTexture = new Texture2D(width, height, Image.Format.RGBA8);
        Texture2D bTexture = new Texture2D(width, height, Image.Format.RGBA8);
        aTexture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        bTexture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        aTexture.setMagFilter(Texture.MagFilter.Nearest);
        bTexture.setMagFilter(Texture.MagFilter.Nearest);
        FrameBuffer a = new FrameBuffer(width, height, 1);
        FrameBuffer b = new FrameBuffer(width, height, 1);
        a.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(aTexture));
        b.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(bTexture));
        a.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
        b.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
        a.setMipMapsGenerationHint(false);
        b.setMipMapsGenerationHint(false);
        Material display = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        display.setTexture("ColorMap", bTexture);
        display.getAdditionalRenderState().setDepthTest(false);
        display.getAdditionalRenderState().setDepthWrite(false);
        display.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
        try {
            byte[] reference = directPassFrame(a, b, original, display);
            int colored = 0;
            for (int pixel = 0; pixel < reference.length; pixel += 4) {
                if ((reference[pixel] & 255) != 0 || (reference[pixel + 1] & 255) != 0 || (reference[pixel + 2] & 255) != 0) {
                    colored++;
                }
            }
            if (colored < 16) {
                throw new AssertionError("Two-pass reference must contain sampled colored geometry");
            }
            save("passes-direct", reference);
            seedMaterial(frontend, original);
            seedMaterial(frontend, display);
            RGICommandList commands = frontend.newCommandList();
            frontend.begin(commands);
            try {
                producer.setCamera(captureCamera, false);
                frontend.RGISetFrameBuffer(a);
                frontend.RGISetBackgroundColor(ColorRGBA.Black);
                frontend.RGIClearClipRect();
                frontend.RGIClearBuffers(true, true, false);
                useMaterial(original);
                drawSequence(producer, ColorRGBA.Red, ColorRGBA.Blue);
                frontend.RGISetFrameBuffer(b);
                frontend.RGIClearBuffers(true, true, false);
                frontend.RGISetClipRect(width / 4, height / 4, width / 2, height / 2);
                frontend.RGICopyFrameBuffer(a, b, true, true);
                frontend.RGIClearClipRect();
                frontend.RGISetFrameBuffer(null);
                frontend.RGIClearBuffers(true, true, false);
                useMaterial(display);
                drawSequence(producer, ColorRGBA.White, ColorRGBA.White);
                frontend.end();
            } catch (RuntimeException | Error failure) {
                frontend.cancel();
                throw failure;
            }
            driver.RGIDeleteFrameBuffer(a);
            driver.RGIDeleteFrameBuffer(b);
            driver.RGIDeleteImage(aTexture.getImage());
            driver.RGIDeleteImage(bTexture.getImage());
            compare("passes-replay-after-source-delete", reference, replay(commands));
            compare("passes-direct-recovery", reference, directPassFrame(a, b, original, display));
        } finally {
            useMaterial(original);
            renderer.clearClipRect();
            renderer.setFrameBuffer(target);
            driver.RGIDeleteFrameBuffer(a);
            driver.RGIDeleteFrameBuffer(b);
            driver.RGIDeleteImage(aTexture.getImage());
            driver.RGIDeleteImage(bTexture.getImage());
        }
        compare("texture-after-pass-replay", textureReference, directFrame(ColorRGBA.Red, ColorRGBA.Blue));
    }

    private void verifyRecordedMrtClear() throws Exception {
        Material original = material;
        Texture2D firstColor = new Texture2D(width, height, Image.Format.RGBA8);
        Texture2D secondColor = new Texture2D(width, height, Image.Format.RGBA8);
        firstColor.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        secondColor.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        FrameBuffer mrt = new FrameBuffer(width, height, 1);
        mrt.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(firstColor));
        mrt.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(secondColor));
        mrt.setMultiTarget(true);
        mrt.setMipMapsGenerationHint(false);
        Material display = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        display.setTexture("ColorMap", secondColor);
        display.getAdditionalRenderState().setDepthTest(false);
        display.getAdditionalRenderState().setDepthWrite(false);
        display.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
        ColorRGBA value = new ColorRGBA(0.5f, 0.25f, 0.75f, 1);
        try {
            beginTarget();
            renderer.setFrameBuffer(mrt);
            renderer.setBackgroundColor(value);
            renderer.clearBuffers(true, false, false);
            useMaterial(display);
            beginTarget();
            drawSequence(renderManager, ColorRGBA.White, ColorRGBA.White);
            byte[] reference = readPixels();
            int cleared = 0;
            for (int pixel = 0; pixel < reference.length; pixel += 4) {
                if (Math.abs((reference[pixel] & 255) - 128) <= 1
                        && Math.abs((reference[pixel + 1] & 255) - 64) <= 1
                        && Math.abs((reference[pixel + 2] & 255) - 191) <= 1) {
                    cleared++;
                }
            }
            if (cleared < 16) {
                throw new AssertionError("MRT reference must contain the expected second-attachment clear color");
            }
            save("mrt-clear-direct", reference);
            seedMaterial(frontend, display);
            RGICommandList commands = frontend.newCommandList();
            frontend.begin(commands);
            try {
                producer.setCamera(captureCamera, false);
                frontend.RGISetFrameBuffer(mrt);
                frontend.RGIClearClipRect();
                frontend.RGISetBackgroundColor(value);
                frontend.RGIClearBuffers(true, false, false);
                frontend.RGISetFrameBuffer(null);
                frontend.RGISetBackgroundColor(ColorRGBA.Black);
                frontend.RGIClearBuffers(true, true, false);
                drawSequence(producer, ColorRGBA.White, ColorRGBA.White);
                frontend.end();
            } catch (RuntimeException | Error failure) {
                frontend.cancel();
                throw failure;
            }
            driver.RGIDeleteFrameBuffer(mrt);
            driver.RGIDeleteImage(firstColor.getImage());
            driver.RGIDeleteImage(secondColor.getImage());
            compare("mrt-clear-second-attachment-replay", reference, replay(commands));
        } finally {
            useMaterial(original);
            renderer.setFrameBuffer(target);
            driver.RGIDeleteFrameBuffer(mrt);
            driver.RGIDeleteImage(firstColor.getImage());
            driver.RGIDeleteImage(secondColor.getImage());
        }
        compare("texture-after-mrt-replay", textureReference, directFrame(ColorRGBA.Red, ColorRGBA.Blue));
    }

    private void verifyUniformBuffers() throws Exception {
        Material original = material;
        jme3test.material.TestUBO.Lights firstStruct = new jme3test.material.TestUBO.Lights();
        jme3test.material.TestUBO.Lights secondStruct = new jme3test.material.TestUBO.Lights();
        secondStruct.test8.setValue(999999);
        secondStruct.test13.setValue(111);
        com.jme3.util.struct.StructStd140BufferObject firstBuffer = new com.jme3.util.struct.StructStd140BufferObject(firstStruct);
        com.jme3.util.struct.StructStd140BufferObject secondBuffer = new com.jme3.util.struct.StructStd140BufferObject(secondStruct);
        uniformBufferSources.add(firstBuffer);
        uniformBufferSources.add(secondBuffer);
        material = new Material(assetManager, "jme3test/ubo/TestUBO.j3md");
        material.setUniformBufferObject("TestStruct1", firstBuffer);
        material.setUniformBufferObject("TestStruct2", secondBuffer);
        material.getAdditionalRenderState().setDepthTest(false);
        material.getAdditionalRenderState().setDepthWrite(false);
        material.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
        fixedTextureMaterial = true;
        first.setMaterial(material);
        second.setMaterial(material);
        try {
            byte[] reference = directFrame(ColorRGBA.White, ColorRGBA.White);
            boolean green = false;
            for (int pixel = 0; pixel < reference.length; pixel += 4) {
                green |= (reference[pixel] & 255) < 8 && (reference[pixel + 1] & 255) > 240;
            }
            if (!green) {
                throw new AssertionError("Existing TestUBO std140 struct checks must produce visible green pixels");
            }
            save("ubo-direct-valid-structs", reference);
            uboMaterial = material;
            uboReference = reference;
            long versions = frontend.capturedBufferVersions();
            RGICommandList old = record(frontend, producer, ColorRGBA.White, ColorRGBA.White);
            RGICommandList repeat = record(frontend, producer, ColorRGBA.White, ColorRGBA.White);
            if (frontend.capturedBufferVersions() != versions + 2) {
                throw new AssertionError("Static UBO payloads must be captured once each across repeated draws");
            }
            secondStruct.test8.setValue(444);
            secondStruct.test13.setValue(555);
            secondBuffer.update(secondStruct);
            byte[] changed = directFrame(ColorRGBA.White, ColorRGBA.White);
            requireDifferent("ubo-mutated-struct-control", reference, changed);
            boolean red = false;
            for (int pixel = 0; pixel < changed.length; pixel += 4) {
                red |= (changed[pixel] & 255) > 240 && (changed[pixel + 1] & 255) < 8;
            }
            if (!red) {
                throw new AssertionError("Changed TestUBO structures must trigger the existing red failure branch");
            }
            RGICommandList newer = record(frontend, producer, ColorRGBA.White, ColorRGBA.White);
            if (frontend.capturedBufferVersions() != versions + 3) {
                throw new AssertionError("A changed UBO revision must create exactly one new storage version");
            }
            driver.RGIDeleteBuffer(firstBuffer);
            driver.RGIDeleteBuffer(secondBuffer);
            compare("ubo-old-after-source-delete", reference, replay(old));
            compare("ubo-new-version", changed, replay(newer));
            compare("ubo-old-again", reference, replay(repeat));
            secondStruct.test8.setValue(999999);
            secondStruct.test13.setValue(111);
            secondBuffer.update(secondStruct);
            compare("ubo-direct-restored", reference, directFrame(ColorRGBA.White, ColorRGBA.White));
        } finally {
            fixedTextureMaterial = false;
            material = original;
            first.setMaterial(original);
            second.setMaterial(original);
        }
        compare("texture-after-ubo-replay", textureReference, directFrame(ColorRGBA.Red, ColorRGBA.Blue));
    }

    private void verifyUniformBuffersAfterClose() throws Exception {
        Material original = material;
        material = uboMaterial;
        first.setMaterial(material);
        second.setMaterial(material);
        fixedTextureMaterial = true;
        try {
            compare("ubo-direct-after-playback-close", uboReference, directFrame(ColorRGBA.White, ColorRGBA.White));
        } finally {
            fixedTextureMaterial = false;
            material = original;
            first.setMaterial(original);
            second.setMaterial(original);
        }
    }

    private void verifyTextureDimensions() throws Exception {
        Material original = material;
        fixedTextureMaterial = true;
        try {
            for (Texture.Type type : new Texture.Type[]{Texture.Type.CubeMap,
                    Texture.Type.ThreeDimensional, Texture.Type.TwoDimensionalArray}) {
                Texture texture = createDimensionalTexture(type);
                dimensionalSources.add(texture);
                String tag = "texture-" + type;
                if (type == Texture.Type.CubeMap) {
                    material = new Material(assetManager, "Common/MatDefs/Misc/reflect.j3md");
                    material.setTexture("CubeMap", texture);
                } else {
                    mesh.clearBuffer(VertexBuffer.Type.TexCoord);
                    mesh.setBuffer(VertexBuffer.Type.TexCoord, 3,
                            new float[]{0, 0, 0, 1, 0, 1, 1, 1, 1, 0, 1, 0});
                    material = new Material(assetManager, type == Texture.Type.ThreeDimensional
                            ? "jme3test/texture/tex3D.j3md" : "jme3test/texture/UnshadedArray.j3md");
                    material.setTexture(type == Texture.Type.ThreeDimensional ? "Texture" : "ColorMap", texture);
                }
                material.getAdditionalRenderState().setDepthTest(false);
                material.getAdditionalRenderState().setDepthWrite(false);
                material.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
                first.setMaterial(material);
                second.setMaterial(material);
                byte[] reference = directFrame(ColorRGBA.White, ColorRGBA.White);
                boolean visible = false;
                for (int pixel = 0; pixel < reference.length; pixel += 4) {
                    visible |= (reference[pixel] & 255) > 16 || (reference[pixel + 1] & 255) > 16;
                }
                if (!visible) {
                    throw new AssertionError(tag + " fixture must contain visible sampled pixels");
                }
                save(tag + "-direct", reference);
                RGICommandList old = record(frontend, producer, ColorRGBA.White, ColorRGBA.White);
                RGICommandList repeat = record(frontend, producer, ColorRGBA.White, ColorRGBA.White);
                for (ByteBuffer data : texture.getImage().getData()) {
                    for (int offset = 0; offset < data.capacity(); offset += 4) {
                        data.put(offset, (byte) 0);
                        data.put(offset + 1, (byte) 255);
                    }
                }
                texture.getImage().setUpdateNeeded();
                byte[] changed = directFrame(ColorRGBA.White, ColorRGBA.White);
                requireDifferent(tag + "-mutated-control", reference, changed);
                RGICommandList newer = record(frontend, producer, ColorRGBA.White, ColorRGBA.White);
                renderer.deleteImage(texture.getImage());
                compare(tag + "-old-after-source-delete", reference, replay(old));
                compare(tag + "-new-version", changed, replay(newer));
                compare(tag + "-old-again", reference, replay(repeat));
                compare(tag + "-direct-restored", changed, directFrame(ColorRGBA.White, ColorRGBA.White));
            }
        } finally {
            fixedTextureMaterial = false;
            material = original;
            first.setMaterial(original);
            second.setMaterial(original);
            mesh.clearBuffer(VertexBuffer.Type.TexCoord);
            mesh.setBuffer(VertexBuffer.Type.TexCoord, 2, new float[]{0, 0, 1, 0, 1, 1, 0, 1});
        }
        compare("texture-after-dimensional-replay", textureReference, directFrame(ColorRGBA.Red, ColorRGBA.Blue));
    }

    private static Texture createDimensionalTexture(Texture.Type type) {
        int planes = type == Texture.Type.CubeMap ? 6 : type == Texture.Type.TwoDimensionalArray ? 2 : 1;
        java.util.ArrayList<ByteBuffer> data = new java.util.ArrayList<>();
        for (int plane = 0; plane < planes; plane++) {
            ByteBuffer bytes = BufferUtils.createByteBuffer(type == Texture.Type.ThreeDimensional ? 32 : 16);
            while (bytes.hasRemaining()) {
                bytes.put((byte) 255).put((byte) (64 + plane * 16)).put((byte) 32).put((byte) 255);
            }
            bytes.flip();
            data.add(bytes);
        }
        Image image = new Image(Image.Format.RGBA8, 2, 2, type == Texture.Type.ThreeDimensional ? 2 : 0,
                data, ColorSpace.Linear);
        Texture texture;
        if (type == Texture.Type.CubeMap) {
            texture = new com.jme3.texture.TextureCubeMap(image);
        } else if (type == Texture.Type.ThreeDimensional) {
            texture = new com.jme3.texture.Texture3D(image);
        } else {
            texture = new com.jme3.texture.TextureArray();
            texture.setImage(image);
        }
        texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        texture.setMagFilter(Texture.MagFilter.Nearest);
        return texture;
    }

    private void verifyLightingArrays() throws Exception {
        Material original = material;
        DirectionalLight light = new DirectionalLight();
        light.setDirection(new Vector3f(0, 0, -1));
        material = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        material.setBoolean("UseMaterialColors", true);
        material.setBoolean("EnvironmentLighting", false);
        material.setColor("Diffuse", ColorRGBA.White);
        material.setColor("Ambient", ColorRGBA.Black);
        material.setColor("Specular", ColorRGBA.Black);
        material.setFloat("Shininess", 16);
        material.getAdditionalRenderState().setDepthTest(false);
        material.getAdditionalRenderState().setDepthWrite(false);
        material.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
        renderManager.setPreferredLightMode(TechniqueDef.LightMode.SinglePass);
        producer.setPreferredLightMode(TechniqueDef.LightMode.SinglePass);
        renderManager.setSinglePassLightBatchSize(2);
        producer.setSinglePassLightBatchSize(2);
        first.setMaterial(material);
        second.setMaterial(material);
        first.addLight(light);
        second.addLight(light);
        first.updateGeometricState();
        second.updateGeometricState();
        diagnosticLight = light;
        try {
            byte[] reference = directFrame(ColorRGBA.Red, ColorRGBA.Blue);
            requireDistinctGeometry(reference);
            save("lighting-arrays-direct", reference);
            RGICommandList recorded = record(frontend, producer, ColorRGBA.Red, ColorRGBA.Blue);
            light.setDirection(new Vector3f(0, 0, 1));
            requireDifferent("lighting-arrays-mutated-control", reference,
                    directFrame(ColorRGBA.Green, ColorRGBA.Yellow));
            compare("lighting-arrays-replay", reference, replay(recorded));
            light.setDirection(new Vector3f(0, 0, -1));
            compare("lighting-arrays-direct-restored", reference, directFrame(ColorRGBA.Red, ColorRGBA.Blue));
        } finally {
            diagnosticLight = null;
            first.removeLight(light);
            second.removeLight(light);
            material = original;
            first.setMaterial(original);
            second.setMaterial(original);
            first.updateGeometricState();
            second.updateGeometricState();
        }
        compare("texture-after-lighting-replay", textureReference, directFrame(ColorRGBA.Red, ColorRGBA.Blue));
    }

    private void verifyTexturePatches() throws Exception {
        Material original = material;
        try {
            for (Image.Format format : new Image.Format[]{Image.Format.RGB8, Image.Format.RGBA32F}) {
                int components = format == Image.Format.RGB8 ? 3 : 4;
                int componentBytes = format == Image.Format.RGB8 ? 1 : 4;
                ByteBuffer baseline = BufferUtils.createByteBuffer(4 * 4 * components * componentBytes);
                ByteBuffer patchBytes = BufferUtils.createByteBuffer(4 * 2 * components * componentBytes);
                for (int pixel = 0; pixel < 16; pixel++) {
                    for (int component = 0; component < components; component++) {
                        if (componentBytes == 1) {
                            baseline.put((byte) 32);
                        } else {
                            baseline.putFloat(component == 3 ? 1f : 0.125f);
                        }
                    }
                }
                baseline.flip();
                for (int pixel = 0; pixel < 8; pixel++) {
                    for (int component = 0; component < components; component++) {
                        if (componentBytes == 1) {
                            patchBytes.put((byte) (component == pixel % 3 ? 255 : 48));
                        } else {
                            patchBytes.putFloat(component == 3 || component == pixel % 3 ? 1f : 0.2f);
                        }
                    }
                }
                patchBytes.flip();
                byte[] savedPatch = new byte[patchBytes.remaining()];
                patchBytes.duplicate().get(savedPatch);
                Texture2D destination = new Texture2D(new Image(format, 4, 4, baseline, ColorSpace.Linear));
                destination.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
                destination.setMagFilter(Texture.MagFilter.Nearest);
                Image source = new Image(format, 4, 2, patchBytes, ColorSpace.Linear);
                FrameBuffer alias = new FrameBuffer(4, 4, 1);
                alias.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(destination));
                material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
                material.setTexture("ColorMap", destination);
                first.setMaterial(material);
                second.setMaterial(material);
                fixedTextureMaterial = true;
                RGICommandList commands = null;
                try {
                    // Freeze the complete CPU baseline before the direct path owns a native ID.
                    frontend.RGISetTexture(0, destination);
                    byte[] plain = directFrame(ColorRGBA.White, ColorRGBA.White);
                    byte[] reference = directTexturePatchFrame(destination, source, alias);
                    String tag = "patch-" + format;
                    save(tag + "-plain", plain);
                    requireDifferent(tag + "-control", plain, reference);
                    save(tag + "-direct", reference);
                    var technique = material.getActiveTechnique();
                    var shader = technique.getDef().getShader(assetManager, caps, technique.getDynamicDefines());
                    frontend.importUniformSeed(shader, playback.captureUniformSeed(shader));
                    commands = frontend.newCommandList();
                    frontend.begin(commands);
                    producer.setCamera(captureCamera, false);
                    frontend.RGISetViewPort(0, 0, width, height);
                    draw(producer, first, ColorRGBA.White);
                    try {
                        frontend.RGIModifyTexture(destination, source, 4, 1, 1, 0, 3, 2);
                        throw new AssertionError("Out-of-bounds texture patch was accepted");
                    } catch (IllegalArgumentException expected) {
                        // Rectangle validation must fail before publishing storage writes.
                    }
                    frontend.RGIModifyTexture(destination, source, 1, 1, 1, 0, 3, 2);
                    // A later framebuffer view must attach the very same patched allocation.
                    frontend.RGISetFrameBuffer(alias);
                    frontend.RGISetFrameBuffer(null);
                    frontend.RGISetViewPort(0, 0, width, height);
                    drawSequence(producer, ColorRGBA.White, ColorRGBA.White);
                    frontend.end();
                    for (int i = 0; i < patchBytes.limit(); i++) {
                        patchBytes.put(i, (byte) 0);
                    }
                    renderer.deleteImage(destination.getImage());
                    compare(tag + "-source-mutated-deleted", reference, replay(commands));
                    patchBytes.clear();
                    patchBytes.put(savedPatch).flip();
                    compare(tag + "-direct-recovery", reference, directTexturePatchFrame(destination, source, alias));
                } finally {
                    frontend.cancel();
                    if (commands != null && commands.getState() == RGICommandList.State.SEALED) {
                        commands.discard();
                    }
                    renderer.deleteFrameBuffer(alias);
                    renderer.deleteImage(destination.getImage());
                    BufferUtils.destroyDirectBuffer(baseline);
                    BufferUtils.destroyDirectBuffer(patchBytes);
                }
            }
        } finally {
            fixedTextureMaterial = false;
            material = original;
            first.setMaterial(material);
            second.setMaterial(material);
        }
        compare("texture-after-patch-replay", textureReference, directFrame(ColorRGBA.Red, ColorRGBA.Blue));
    }

    private byte[] directTexturePatchFrame(Texture2D destination, Image source, FrameBuffer alias) {
        beginTarget();
        draw(renderManager, first, ColorRGBA.White);
        renderer.modifyTexture(destination, source, 1, 1, 1, 0, 3, 2);
        renderer.setFrameBuffer(alias);
        renderer.setFrameBuffer(target);
        renderer.setViewPort(0, 0, width, height);
        drawSequence(renderManager, ColorRGBA.White, ColorRGBA.White);
        return readPixels();
    }

    private void verifyTextures() throws Exception {
        ByteBuffer data = BufferUtils.createByteBuffer(16);
        data.put(new byte[]{-1, -1, -1, -1, 64, -1, -1, -1,
                -1, 64, -1, -1, -1, -1, 64, -1}).flip();
        sampled = new Texture2D(new Image(Image.Format.RGBA8, 2, 2, data, ColorSpace.Linear));
        sampled.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        sampled.setMagFilter(Texture.MagFilter.Nearest);
        material.setTexture("ColorMap", sampled);
        byte[] reference = directFrame(ColorRGBA.Red, ColorRGBA.Blue);
        save("texture-direct-a", reference);
        long versions = frontend.capturedImageVersions();
        RGICommandList old = record(frontend, producer, ColorRGBA.Red, ColorRGBA.Blue);
        RGICommandList repeat = record(frontend, producer, ColorRGBA.Red, ColorRGBA.Blue);
        if (frontend.capturedImageVersions() != versions + 1 || frontend.capturedImageBytes() != 16) {
            throw new AssertionError("Static texture bytes must be copied once across repeated A/B/A draws");
        }
        data.put(0, (byte) 0);
        data.put(1, (byte) 0);
        data.put(2, (byte) 0);
        sampled.getImage().setUpdateNeeded();
        sampled.setWrap(Texture.WrapMode.Repeat);
        byte[] changed = directFrame(ColorRGBA.Red, ColorRGBA.Blue);
        requireDifferent("texture-mutated-control", reference, changed);
        RGICommandList newer = record(frontend, producer, ColorRGBA.Red, ColorRGBA.Blue);
        if (frontend.capturedImageVersions() != versions + 2) {
            throw new AssertionError("Changed CPU texture revision must create one new version");
        }
        // Delete the source native ID: neither queued version may borrow it.
        renderer.deleteImage(sampled.getImage());
        compare("texture-old-after-source-delete", reference, replay(old));
        compare("texture-new-version", changed, replay(newer));
        compare("texture-old-again", reference, replay(repeat));
        compare("texture-direct-restored-new", changed, directFrame(ColorRGBA.Red, ColorRGBA.Blue));
        Texture2D lightMap = (Texture2D) sampled.clone();
        lightMap.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        lightMap.setMagFilter(Texture.MagFilter.Bilinear);
        material.setTexture("LightMap", lightMap);
        byte[] sharedImage = directFrame(ColorRGBA.Red, ColorRGBA.Blue);
        save("texture-shared-wrappers-direct", sharedImage);
        RGICommandList wrappers = record(frontend, producer, ColorRGBA.Red, ColorRGBA.Blue);
        lightMap.setMagFilter(Texture.MagFilter.Nearest);
        compare("texture-shared-wrappers-replay", sharedImage, replay(wrappers));
        lightMap.setMagFilter(Texture.MagFilter.Bilinear);
        compare("texture-shared-wrappers-restored", sharedImage, directFrame(ColorRGBA.Red, ColorRGBA.Blue));
        material.clearParam("LightMap");
        textureReference = changed;
    }

    private void verifyProducerThread(byte[] reference) throws Exception {
        AtomicReference<RGICommandList> published = new AtomicReference<>();
        AtomicReference<Throwable> failed = new AtomicReference<>();
        long consumerThread = Thread.currentThread().getId();
        Thread worker = new Thread(() -> {
            try (LegacyRecordingBackend backend = new LegacyRecordingBackend(workerSession, caps, limits, false, VERTEX_BUDGET, 64 * 1024 * 1024L)) {
                backend.setOutputTarget(outputTarget);
                RenderManager manager = new RenderManager(new RGIRenderer(backend));
                manager.setRenderPath(RenderPath.Forward);
                published.set(record(backend, manager, ColorRGBA.Red, ColorRGBA.Blue));
                // Force later CPU shader/matrix state, not just Material's pending parameters.
                mutateSource();
                RGICommandList later = record(backend, manager, ColorRGBA.Green, ColorRGBA.Yellow);
                later.discard();
                if (backend.capturedVertexVersions() != 2) {
                    throw new AssertionError("Worker did not capture distinct original/changed mesh versions");
                }
                System.out.println("RGI_LEGACY_RECORDING_THREADS producer=" + Thread.currentThread().getId()
                        + " consumer=" + consumerThread);
            } catch (Throwable problem) {
                failed.set(problem);
            }
        }, "RGI-Material-Producer-Test");
        workerSession = playback.createRecordingSession(worker);
        recordingProducer = worker;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        Throwable primary = null;
        try {
            worker.start();
            while (worker.isAlive()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new AssertionError("Material producer exceeded its finite deadline");
                }
                worker.join(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
            }
            if (failed.get() != null) {
                throw new AssertionError("Producer thread failed", failed.get());
            }
            if (published.get() == null) {
                throw new AssertionError("Producer did not publish a command list");
            }
        } catch (Exception | Error problem) {
            primary = problem;
            throw problem;
        } finally {
            Throwable cleanup = stopProducer(worker, deadline, primary);
            recordingProducer = null;
            if (primary != null || cleanup != null) {
                if (published.get() != null) {
                    try {
                        published.get().discard();
                    } catch (RuntimeException | Error problem) {
                        cleanup = mergeFailure(cleanup, problem);
                    }
                }
                if (primary != null) {
                    mergeFailure(primary, cleanup);
                } else if (cleanup instanceof Error) {
                    throw (Error) cleanup;
                } else if (cleanup != null) {
                    throw (Exception) cleanup;
                }
            }
        }
        requireDifferent("worker-mutated-source-control", reference,
                directFrame(ColorRGBA.Green, ColorRGBA.Yellow));
        compare("worker-published-after-owner-close", reference, replay(published.get()));
        restoreSource();
        compare("direct-after-worker-replay", reference, directFrame(ColorRGBA.Red, ColorRGBA.Blue));
    }

    private static Throwable stopProducer(Thread worker, long deadline, Throwable primary) {
        if (worker.isAlive()) {
            worker.interrupt();
        }
        boolean interrupted = Thread.interrupted() || primary instanceof InterruptedException;
        Throwable cleanup = null;
        while (worker.isAlive()) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                break;
            }
            try {
                worker.join(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
            } catch (InterruptedException problem) {
                interrupted = true;
                cleanup = mergeFailure(cleanup, problem);
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        if (worker.isAlive()) {
            fatalLiveProducer(primary, cleanup);
        }
        return cleanup;
    }

    private static Throwable mergeFailure(Throwable primary, Throwable additional) {
        if (primary == null) {
            return additional;
        }
        if (additional != null && primary != additional) {
            primary.addSuppressed(additional);
        }
        return primary;
    }

    private static void fatalLiveProducer(Throwable primary, Throwable cleanup) {
        AssertionError fatal = new AssertionError(
                "FATAL: Material producer is still alive; refusing concurrent resource teardown");
        mergeFailure(fatal, primary);
        mergeFailure(fatal, cleanup);
        fatal.printStackTrace(System.err);
        System.err.flush();
        System.exit(2);
        throw fatal;
    }

    private byte[] readPixels() {
        // Legacy readback uses the current viewport even when a framebuffer is supplied.
        renderer.setViewPort(0, 0, width, height);
        ByteBuffer pixels = BufferUtils.createByteBuffer(Math.multiplyExact(Math.multiplyExact(width, height), 4));
        try {
            renderer.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA8);
            byte[] result = new byte[pixels.capacity()];
            pixels.clear();
            pixels.get(result);
            return result;
        } finally {
            BufferUtils.destroyDirectBuffer(pixels);
        }
    }

    private void requireDistinctGeometry(byte[] pixels) {
        int red = 0;
        int blue = 0;
        int background = 0;
        for (int offset = 0; offset < pixels.length; offset += 4) {
            int r = pixels[offset] & 255;
            int g = pixels[offset + 1] & 255;
            int b = pixels[offset + 2] & 255;
            int x = offset / 4 % width;
            if (r > 240 && g < 8 && b < 8 && x < width / 2) {
                red++;
            }
            if (b > 240 && r < 8 && g < 8 && x > width / 2) {
                blue++;
            }
            if (r == 0 && g == 0 && b == 0) {
                background++;
            }
        }
        if (red < 16 || blue < 16 || background < 16) {
            throw new AssertionError("Expected left red/right blue quads and background: "
                    + red + "/" + blue + "/" + background);
        }
    }

    private void requireDifferent(String name, byte[] original, byte[] changed) throws Exception {
        save(name, changed);
        if (Arrays.equals(original, changed)) {
            throw new AssertionError(name + " did not change the control image");
        }
    }

    private void compare(String name, byte[] expected, byte[] actual) throws Exception {
        save(name, actual);
        if (!Arrays.equals(expected, actual)) {
            int differences = 0;
            int firstDifference = -1;
            for (int i = 0; i < expected.length; i++) {
                if (expected[i] != actual[i]) {
                    if (firstDifference < 0) {
                        firstDifference = i;
                    }
                    differences++;
                }
            }
            throw new AssertionError(name + ": differing bytes=" + differences + ", first=" + firstDifference);
        }
        System.out.println("RGI_LEGACY_RECORDING_EQUAL stage=" + name);
    }

    private void save(String name, byte[] pixels) throws Exception {
        Files.write(output.resolve(name + ".rgba"), pixels);
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(pixels);
        StringBuilder text = new StringBuilder(hash.length * 2);
        for (byte value : hash) {
            text.append(Character.forDigit((value >>> 4) & 15, 16));
            text.append(Character.forDigit(value & 15, 16));
        }
        System.out.println("RGI_LEGACY_RECORDING_CAPTURE stage=" + name + " width=" + width
                + " height=" + height + " sha256=" + text);
    }

    private void releaseFixture() {
        if (recordingProducer != null && recordingProducer.isAlive()) {
            fatalLiveProducer(null, null);
        }
        if (frontend != null) {
            frontend.cancel();
            frontend.close();
            frontend = null;
        }
        if (driver != null) {
            driver.RGIWaitResourceCommands();
            if (playback != null) {
                playback.close();
                playback = null;
            }
        }
        if (renderer != null) {
            renderer.setFrameBuffer(null);
            renderManager.setCamera(cam, false);
            if (target != null) {
                renderer.deleteFrameBuffer(target);
            }
            if (color != null) {
                renderer.deleteImage(color.getImage());
            }
            for (com.jme3.shader.bufferobject.BufferObject buffer : uniformBufferSources) {
                driver.RGIDeleteBuffer(buffer);
                BufferUtils.destroyDirectBuffer(buffer.getData());
            }
            uniformBufferSources.clear();
            for (Texture texture : dimensionalSources) {
                renderer.deleteImage(texture.getImage());
                for (ByteBuffer data : texture.getImage().getData()) {
                    if (data != null) {
                        BufferUtils.destroyDirectBuffer(data);
                    }
                }
            }
            dimensionalSources.clear();
            if (sampled != null) {
                renderer.deleteImage(sampled.getImage());
                for (ByteBuffer data : sampled.getImage().getData()) {
                    BufferUtils.destroyDirectBuffer(data);
                }
                sampled = null;
            }
            if (mesh != null) {
                for (VertexBuffer buffer : mesh.getBufferList().getArray()) {
                    if (buffer.getId() >= 0) {
                        renderer.deleteBuffer(buffer);
                    }
                }
            }
        }
    }
}
