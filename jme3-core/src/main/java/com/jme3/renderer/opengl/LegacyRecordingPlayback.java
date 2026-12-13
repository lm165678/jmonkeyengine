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

import com.jme3.renderer.Caps;
import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.renderer.rgi.RGIReadback;
import com.jme3.renderer.rgi.RGICommandContext;
import com.jme3.renderer.rgi.RGIGraphicsPipeline;
import com.jme3.renderer.rgi.RGIShaderBindings;
import com.jme3.renderer.rgi.RGIVertexInput;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.ShaderBufferBlock;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.Uniform;
import com.jme3.shader.VarType;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Device-thread resolver for LegacyRecordingBackend's immutable command handles.
 * Owns separate Shader/Uniform/VertexBuffer objects and native allocations; source
 * Material/Geometry/Shader/VB objects are never accessed or modified during replay.
 * It invokes the existing OpenGL driver without changing shader text or lighting.
 *
 * <p>Publish an explicit caller-owned output epoch before recording. Offscreen
 * framebuffer binds, clears and rectangle copies execute in order; attachment
 * storage is shared with later sampling without copying producer CPU bytes.
 * Retire/drain old output epochs before changing or deleting their surface.
 * Already-bound clear/draw also reject a retired epoch. The initial
 * slice accepts 2D/3D/cube/array samplers, typed images and named SSBOs. It rejects sampler arrays and
 * invalid numerical values after native reflection. Numerical prefix uploads are
 * materialized from producer history and known seed/default tails; longer arrays
 * are trimmed only in execution storage. It is not a FrameGraph or
 * window executor. Calls, mirror creation and close belong to the constructing
 * device thread. Unsupported instructions fail without executing a fallback.</p>
 *
 * <p>For isolated profiling, set {@code jme3.rgi.reportUniformLayouts=true}
 * before playback creation (default false). Each changed execution layout logs
 * captured and linked-active uniform counts on the device thread. This does not
 * alter shader source, bindings or validation.</p>
 * <pre>{@code
 * // 第一步：仅在独立诊断进程中启用；必须早于创建录制宿主。
 * System.setProperty("jme3.rgi.reportUniformLayouts", "true");
 * // 第二步：运行 TestRGIApplicationThreads，检查 RGI_UNIFORM_LAYOUT 日志。
 * // 第三步：正常性能验收省略该属性，恢复默认关闭状态。
 * }</pre>
 *
 * <p>Mirrors are cached per retained version until successful retirement: by default at most
 * 64 MiB vertex payload, 1024 input versions, 64 program versions and 64 MiB/128 image versions.
 * CPU uploads and recorded GPU attachment allocations have separate identities.
 * Existing external GPU contents cannot be imported through a stale CPU image;
 * cold local allocations may be bound while their unwritten texels remain
 * undefined. Copy/load checks still require full initialization in this history.
 * Up to 2048 cached sampling wrappers share version images, preserving the legacy
 * last-bound wrapper parameters rather than creating independent samplers. Exceeding
 * those limits fails rather than silently dropping a still-queued version. Image
 * constructor budgets also bound the shared live producer registry, combining
 * CPU-backed and initially empty GPU storage; all sessions share these limits.
 * The caller owns sealed lists and must finish their CPU/GPU uses before close.
 * Closing the producer retires its cache leases; sealed lists and GPU uses retain
 * these independent mirrors until completion. Sessions share the driver tracker
 * and playback-wide budgets; no native deletion occurs on the producer thread. A failed batch
 * must not be replayed; restore the ordinary render path and use a new batch.
 * Partially compiled programs remain owned if cleanup fails. Close retries their
 * cleanup; after a close attempt, only further close attempts are allowed.</p>
 *
 * <p>Each newly linked mirror queries its active initial uniform values once,
 * before any recorded draw upload. Missing CPU values restore those immutable
 * link-time defaults, including GLSL initializers, or the explicitly imported
 * native-state seed. Prefix writes retain producer history, never unrelated
 * previous playback values. Default sampler units still require captured texture storage.
 * Default payload uses heap arrays, at most 1 MiB per program (64 MiB with the
 * program-count limit), retained with its mirror and released on close. Bindings
 * without uniform-query support explicitly reject mirror creation. Explicit CPU
 * array prefixes are accepted only through this authoritative history contract.</p>
 *
 * <p>CPU-owned UBO mirrors additionally have a 64 MiB/1024-version device budget.
 * Their named-block layout is validated separately against original reflection;
 * numeric/default capture uses only the default uniform block. Native buffers
 * and their original CPU allocations remain owned across failed uploads/deletes,
 * and close retries unfinished cleanup. Finish GPU uses before closing.</p>
 *
 * <p>Compute binds its own program/resources independently of graphics state.
 * Canonical SSBO allocations have a separate 64 MiB/1024-storage budget; ordered
 * immutable CPU range updates preserve other GPU-written bytes. Typed image views
 * resolve to the same storage as later sampling. Uniform/storage buffer aliases
 * are explicitly rejected until the UBO adapter shares canonical execution storage.
 * Device reflection validates both block namespaces and active image types.
 * Buffer readback requests retain that storage throughout the synchronous prefix
 * and publish private result bytes only after successful native execution.</p>
 *
 * <p>Superseded buffer allocations may be cached after all CPU/GPU holds end,
 * up to 32 entries and 1 MiB within the existing playback allocation budget.
 * Reuse requires the same size/access hints and a complete fresh initialization;
 * the old epoch never becomes valid again. Current-source deletion bypasses this
 * cache. Session close drains idle allocations; context loss abandons their names.</p>
 *
 * <pre>{@code
 * // 第一步：在设备线程建立解析器；普通应用资源在 producer 侧通过 Material 录制。
 * LegacyRecordingPlayback playback = new LegacyRecordingPlayback(driver);
 * LegacyRecordingSession session = playback.createRecordingSession(producerThread);
 * // 第二步：发布 session 和明确输出 epoch；null 源 framebuffer 解析成该 token。
 * LegacyRenderTargets.Output output = playback.declareCallerOwnedOutput(target, width, height, 1);
 * // producer.setOutputTarget(output); 然后录制离屏 bind/clear/copy 与普通 Material。
 * // 第三步：按序消费安全发布的封存列表。
 * driver.RGISetFrameBuffer(target);
 * driver.RGIClearBuffers(true, true, true);
 * RGIGpuCompletion completion = recorded.tryExecuteTrackedResources(driver, playback);
 * // completion == null 时保留封存列表，完成旧工作并 drain 后由调用方重试。
 * // 数组前缀更新保留 producer 历史尾；未写过的元素由明确的初始 seed 决定。
 * // 第四步：poll 到 SUCCEEDED，再 driver.RGIRetireGpuCompletion(completion)。
 * playback.drainRetiredResources();
 * // 输出 resize/unload：先消费旧 epoch 全部列表并完成 GPU，再 retireCallerOwnedOutput(output)。
 * // 退休只释放 token metadata；原生输出仍由调用方拥有并负责销毁。
 * // producer.close() 并安全发布停止后，设备线程方可关闭 session/playback。
 * playback.close();
 * }</pre>
 */
final class LegacyRecordingPlayback implements RGICommandContext, AutoCloseable {
    private static final boolean REPORT_UNIFORM_LAYOUTS = Boolean.getBoolean("jme3.rgi.reportUniformLayouts");
    private static final long DEFAULT_VERTEX_BYTES = 64 * 1024 * 1024L;
    private final Thread consumer = Thread.currentThread();
    private final OpenGLDrv driver;
    private final long maximumVertexBytes;
    private final IdentityHashMap<LegacyRecordingBackend.Program, ProgramMirror> programs = new IdentityHashMap<>();
    private final IdentityHashMap<LegacyRecordingBackend.Input, LegacyRecordedVertexInput.ExecutionInput> inputs = new IdentityHashMap<>();
    private final IdentityHashMap<LegacyVertexBufferSnapshot, VertexBuffer> vertexBuffers = new IdentityHashMap<>();
    private final IdentityHashMap<LegacyAsyncBufferReadback, AsyncReadback> asyncReadbacks = new IdentityHashMap<>();
    private final Set<Shader> pendingProgramCleanup = new LinkedHashSet<>();
    private final Set<Uniform[]> pendingUniformCleanup = new LinkedHashSet<>();
    private long vertexBytes;
    private final IdentityHashMap<LegacyTextureStorage, Image> images = new IdentityHashMap<>();
    private final IdentityHashMap<LegacyTextureSnapshot<? extends LegacyTextureStorage>, Texture> textures = new IdentityHashMap<>();
    private final IdentityHashMap<LegacyRecordingBackend.Upload, Image> uploadImages = new IdentityHashMap<>();
    private final long maximumImageBytes;
    private final int maximumImageVersions;
    private final IdentityHashMap<LegacyRenderTargets.Output, com.jme3.texture.FrameBuffer> outputs = new IdentityHashMap<>();
    private final IdentityHashMap<LegacyRenderTargets.Layout, com.jme3.texture.FrameBuffer> framebuffers = new IdentityHashMap<>();
    private LegacyRenderTargets.Target boundTarget;
    private long imageBytes;
    private long renderbufferBytes;
    private final IdentityHashMap<LegacyBufferObjectSnapshot, BufferObject> uniformBuffers = new IdentityHashMap<>();
    private final IdentityHashMap<LegacyBufferStorage, BufferObject> storageBuffers = new IdentityHashMap<>();
    private final LegacyBufferStoragePool storagePool;
    private long storageBufferBytes;
    private int maximumImageUnits = -1;
    private long uniformBufferBytes;
    private final java.util.List<LegacyRecordingSession> sessions = new java.util.ArrayList<>();
    private final LegacyRecordingSession.Budget liveBudget;
    private final IdentityHashMap<Shader, LegacyRecordingBackend.Program> pendingProgramVersions = new IdentityHashMap<>();
    private int callbacks;
    private boolean abandoned;
    private boolean closeInProgress;
    private boolean closeRequested;
    private final IdentityHashMap<Uniform[], LegacyRecordingSession> pendingUniformOwners = new IdentityHashMap<>();
    private boolean closing;
    private boolean closed;
    private LegacyRecordingBackend.DrawPipeline pipeline;
    private LegacyRecordingBackend.Bindings bindings;
    private long bindingSequence;
    private Object pipelineEpoch;
    private Object bindingsEpoch;
    private Object inputEpoch;
    private LegacyRecordingBackend.Input input;

    LegacyRecordingPlayback(OpenGLDrv driver) {
        this(driver, DEFAULT_VERTEX_BYTES);
    }

    LegacyRecordingPlayback(OpenGLDrv driver, long maximumVertexBytes) {
        this(driver, maximumVertexBytes, 64 * 1024 * 1024L, 128);
    }

    LegacyRecordingPlayback(OpenGLDrv driver, long maximumVertexBytes,
            long maximumImageBytes, int maximumImageVersions) {
        this.driver = Objects.requireNonNull(driver, "driver");
        storagePool = new LegacyBufferStoragePool(driver);
        if (maximumImageBytes < 0 || maximumImageVersions < 0) {
            throw new IllegalArgumentException("Image budgets must be non-negative");
        }
        this.maximumImageBytes = maximumImageBytes;
        this.maximumImageVersions = maximumImageVersions;
        if (!driver.RGIGetCaps().contains(Caps.OpenGL43) || maximumVertexBytes < 0) {
            throw new IllegalArgumentException("Playback requires GL 4.3 and a non-negative vertex budget");
        }
        this.maximumVertexBytes = maximumVertexBytes;
        liveBudget = new LegacyRecordingSession.Budget(maximumVertexBytes, maximumImageBytes, maximumImageVersions);
    }

    LegacyRecordingSession createRecordingSession(Thread producer) {
        checkConsumer();
        if (sessions.size() >= 8) {
            throw new IllegalStateException("Playback session budget exhausted; close completed sessions first");
        }
        LegacyRecordingSession session = new LegacyRecordingSession(this, driver, producer, liveBudget);
        sessions.add(session);
        return session;
    }

    /** Device-only non-blocking readback pump followed by normal retained-resource cleanup. */
    void drainRetiredResources() {
        checkConsumer();
        checkSessionOwnerIdle();
        callbacks++;
        try {
            pumpAsyncReadbacks();
            for (LegacyRecordingSession session : sessions) {
                session.profiling.poll();
                for (LegacySdsmService service : session.sdsmServices) {
                    service.pollOnDevice(false);
                }
            }
        } finally {
            callbacks--;
        }
        driver.RGIPostFrame();
    }

    private static final class AsyncReadback {
        com.jme3.renderer.BufferReadback nativeRequest;
        ByteBuffer staging;
        byte[] result;

        AsyncReadback(com.jme3.renderer.BufferReadback nativeRequest) {
            this.nativeRequest = nativeRequest;
        }

        void cleanup(boolean abandon) {
            if (nativeRequest != null) {
                if (abandon) {
                    ((GLBufferReadback) nativeRequest).invalidate();
                } else {
                    nativeRequest.close();
                }
                nativeRequest = null;
            }
            if (staging != null) {
                BufferUtils.destroyDirectBuffer(staging);
                staging = null;
            }
        }
    }

    private void pumpAsyncReadbacks() {
        for (var iterator = asyncReadbacks.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            LegacyAsyncBufferReadback request = entry.getKey();
            AsyncReadback pending = entry.getValue();
            try {
                if (request.needsCleanup()) {
                    pending.cleanup(false);
                    iterator.remove();
                } else if (pending.result != null || pending.nativeRequest.isReady()) {
                    if (pending.result == null) {
                        if (pending.staging == null) {
                            pending.staging = BufferUtils.createByteBuffer(request.size);
                        }
                        pending.nativeRequest.read(pending.staging);
                        byte[] result = new byte[request.size];
                        pending.staging.duplicate().get(result);
                        pending.result = result;
                    }
                    pending.cleanup(false);
                    request.publish(pending.result);
                    iterator.remove();
                }
            } catch (RuntimeException | Error failure) {
                request.fail(failure);
                // Retain failed native/staging ownership so the next device pump or close can retry.
                throw failure;
            }
        }
    }

    void checkSessionOwnerIdle() {
        if (Thread.currentThread() != consumer || callbacks != 0) {
            throw new IllegalStateException("Legacy lifecycle requires its idle device owner");
        }
    }

    void sessionClosed(LegacyRecordingSession session) {
        sessions.remove(session);
    }

    private Object requireTracked(LegacyRecordingSession session, com.jme3.renderer.rgi.RGIResource resource) {
        if (session != null) {
            if (!sessions.contains(session)) {
                throw new IllegalArgumentException("Foreign or closed recording session");
            }
            return session.retention.requireTrackedExecution(resource);
        }
        return null;
    }

    void destroySessionResource(LegacyRecordingSession session, com.jme3.renderer.rgi.RGIResource resource) {
        checkSessionOwnerIdle();
        callbacks++;
        try {
            if (!closing && !abandoned && session.canRecycleAllocations() && resource instanceof LegacyBufferStorage) {
                LegacyBufferStorage storage = (LegacyBufferStorage) resource;
                BufferObject buffer = storageBuffers.get(storage);
                if (buffer != null && storagePool.offer(storage, buffer)) {
                    storageBuffers.remove(storage);
                    storageBufferBytes -= storage.byteSize();
                    return;
                }
            }
            destroyVersion(resource, false);
        } finally {
            callbacks--;
        }
    }

    void abandonSessionResource(LegacyRecordingSession session, com.jme3.renderer.rgi.RGIResource resource) {
        checkSessionOwnerIdle();
        abandoned = true;
        callbacks++;
        try {
            destroyVersion(resource, true);
        } finally {
            callbacks--;
        }
    }

    private void destroyVersion(com.jme3.renderer.rgi.RGIResource resource, boolean abandon) {
        if (resource instanceof LegacySdsmService) {
            LegacySdsmService service = (LegacySdsmService) resource;
            service.destroyOnDevice(abandon);
            service.session.sdsmServices.remove(service);
        } else if (resource instanceof LegacyProfilingQueries.Measurement) {
            LegacyProfilingQueries.Measurement query = (LegacyProfilingQueries.Measurement) resource;
            if (abandon) {
                query.owner.abandonContext();
            }
            query.owner.destroy(query);
        } else if (resource instanceof LegacyReadbackRequest) {
            ((LegacyReadbackRequest) resource).releaseResult();
        } else if (resource instanceof LegacyRecordingBackend.Program) {
            LegacyRecordingBackend.Program version = (LegacyRecordingBackend.Program) resource;
            for (var iterator = pendingProgramVersions.entrySet().iterator(); iterator.hasNext();) {
                var entry = iterator.next();
                if (entry.getValue() == version) {
                    if (abandon) {
                        abandonShader(entry.getKey());
                    } else {
                        deleteOwnedProgram(entry.getKey());
                    }
                    pendingProgramCleanup.remove(entry.getKey());
                    iterator.remove();
                }
            }
            ProgramMirror mirror = programs.get(version);
            if (mirror != null) {
                if (abandon) {
                    abandonShader(mirror.shader);
                } else {
                    deleteOwnedProgram(mirror.shader);
                }
                if (mirror.uniforms != null) {
                    releaseUniforms(mirror.uniforms, version.owner.session);
                    mirror.uniforms = null;
                }
                mirror.shader.getUniformMap().clear();
                mirror.shader.getBufferBlockMap().clear();
                programs.remove(version);
            }
        } else if (resource instanceof LegacyAsyncBufferReadback) {
            LegacyAsyncBufferReadback request = (LegacyAsyncBufferReadback) resource;
            request.destroy();
            AsyncReadback pending = asyncReadbacks.get(request);
            if (pending != null) {
                pending.cleanup(abandon);
                asyncReadbacks.remove(request);
            }
        } else if (resource instanceof LegacyRecordingBackend.Input) {
            LegacyRecordingBackend.Input version = (LegacyRecordingBackend.Input) resource;
            LegacyRecordedVertexInput.ExecutionInput geometry = inputs.get(version);
            if (geometry != null) {
                for (VertexBuffer buffer : geometry.ownedBuffers()) {
                    if (abandon) {
                        buffer.resetObject();
                    } else {
                        driver.RGIDeleteBuffer(buffer);
                    }
                }
                geometry.releaseCpuData();
                inputs.remove(version);
            }
        } else if (resource instanceof LegacyVertexBufferSnapshot) {
            LegacyVertexBufferSnapshot version = (LegacyVertexBufferSnapshot) resource;
            VertexBuffer buffer = vertexBuffers.get(version);
            if (buffer != null) {
                if (abandon) {
                    buffer.resetObject();
                } else {
                    driver.RGIDeleteBuffer(buffer);
                }
                LegacyVertexBufferSnapshot.releaseExecutionData(buffer, LegacyVertexBufferSnapshot.DIRECT_ALLOCATOR);
                vertexBuffers.remove(version);
                vertexBytes -= version.byteSize();
            }
        } else if (resource instanceof LegacyRenderTargets.Layout) {
            LegacyRenderTargets.Layout layout = (LegacyRenderTargets.Layout) resource;
            com.jme3.texture.FrameBuffer framebuffer = framebuffers.get(layout);
            if (framebuffer != null) {
                if (abandon) {
                    framebuffer.resetObject();
                } else {
                    driver.RGIDeleteFrameBuffer(framebuffer);
                }
                framebuffers.remove(layout);
                renderbufferBytes -= layout.renderbufferBytes;
            }
        } else if (resource instanceof LegacyRecordingBackend.Upload) {
            Image upload = uploadImages.get(resource);
            if (upload != null) {
                LegacyTextureRegionSnapshot.releaseExecutionImage(upload);
                uploadImages.remove(resource);
            }
        } else if (resource instanceof LegacyTextureSnapshot) {
            textures.remove(resource);
        } else if (resource instanceof LegacyTextureStorage) {
            LegacyTextureStorage storage = (LegacyTextureStorage) resource;
            Image image = images.get(storage);
            if (image != null) {
                if (abandon) {
                    image.resetObject();
                } else {
                    driver.RGIDeleteImage(image);
                }
                for (int plane = 0; plane < image.getData().size(); plane++) {
                    ByteBuffer data = image.getData(plane);
                    if (data != null) {
                        BufferUtils.destroyDirectBuffer(data);
                        image.getData().set(plane, null);
                    }
                }
                images.remove(storage);
                imageBytes -= imageBytes(storage);
            }
        } else if (resource instanceof LegacyBufferStorage) {
            LegacyBufferStorage storage = (LegacyBufferStorage) resource;
            BufferObject buffer = storageBuffers.get(storage);
            if (buffer != null) {
                if (abandon) {
                    buffer.resetObject();
                } else {
                    driver.RGIDeleteBuffer(buffer);
                }
                LegacyBufferStorage.releaseExecutionData(buffer);
                storageBuffers.remove(storage);
                storageBufferBytes -= storage.byteSize();
            }
        } else if (resource instanceof LegacyBufferObjectSnapshot) {
            LegacyBufferObjectSnapshot storage = (LegacyBufferObjectSnapshot) resource;
            BufferObject buffer = uniformBuffers.get(storage);
            if (buffer != null) {
                if (abandon) {
                    buffer.resetObject();
                } else {
                    driver.RGIDeleteBuffer(buffer);
                }
                LegacyBufferObjectSnapshot.releaseExecutionData(buffer);
                uniformBuffers.remove(storage);
                uniformBufferBytes -= storage.byteSize();
            }
        }
    }

    private void abandonShader(Shader shader) {
        shader.resetObject();
        for (Shader.ShaderSource source : shader.getSources()) {
            source.resetObject();
        }
    }

    void finishSessionCleanup(LegacyRecordingSession session, boolean abandon) {
        checkSessionOwnerIdle();
        callbacks++;
        try {
            finishSessionCleanupInternal(session, abandon);
        } finally {
            callbacks--;
        }
    }

    private void finishSessionCleanupInternal(LegacyRecordingSession session, boolean abandon) {
        storagePool.clear(abandon);
        if (abandon) {
            abandoned = true;
            for (var entry : new java.util.ArrayList<>(programs.keySet())) {
                if (entry.owner.session == session) {
                    destroyVersion(entry, true);
                }
            }
            for (var entry : new java.util.ArrayList<>(inputs.keySet())) {
                if (entry.owner.session == session) {
                    destroyVersion(entry, true);
                }
            }
        }
        for (var iterator = pendingProgramVersions.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            if (entry.getValue().owner.session == session) {
                if (abandon) {
                    abandonShader(entry.getKey());
                } else {
                    deleteOwnedProgram(entry.getKey());
                }
                pendingProgramCleanup.remove(entry.getKey());
                iterator.remove();
            }
        }
        // A session never frees another producer's unfinished upload storage.
        for (var iterator = pendingUniformCleanup.iterator(); iterator.hasNext();) {
            Uniform[] uniforms = iterator.next();
            if (pendingUniformOwners.get(uniforms) == session) {
                LegacyUniformSnapshot.releaseExecutionUniforms(uniforms);
                pendingUniformOwners.remove(uniforms);
                iterator.remove();
            }
        }
        if (!closeRequested && !abandoned && pendingUniformCleanup.isEmpty()) {
            closing = false;
        }
    }

    /**
     * Publishes extent and initial main-framebuffer conversion state from this
     * device thread. Only the immutable token crosses to the producer; the
     * actual output remains device-owned. Drain CPU/GPU uses before retiring an
     * epoch and publish a fresh token after output recreation or state reseeding.
     */
    LegacyRenderTargets.Output declareCallerOwnedOutput(com.jme3.texture.FrameBuffer target, int width, int height, long epoch) {
        checkConsumer();
        checkSessionOwnerIdle();
        if (outputs.size() >= 256) {
            throw new IllegalStateException("Caller-owned output epoch budget exhausted; retire old epochs first");
        }
        LegacyRenderTargets.Output output = new LegacyRenderTargets.Output(width, height, epoch,
                driver.defaultFramebufferMipmaps(), driver.RGIIsMainFrameBufferSrgb());
        outputs.put(output, target);
        return output;
    }

    void retireCallerOwnedOutput(LegacyRenderTargets.Output output) {
        checkConsumer();
        checkSessionOwnerIdle();
        if (!outputs.containsKey(output)) {
            throw new IllegalArgumentException("Foreign output epoch");
        }
        output.active = false;
        outputs.remove(output);
        for (LegacyRecordingSession session : new java.util.ArrayList<>(sessions)) {
            session.retireOutputOnDevice(output);
        }
    }

    @Override
    public boolean RGISupportsTextureUploads() {
        return true;
    }

    @Override
    public void RGIUploadTexture(com.jme3.renderer.rgi.RGITextureUpload handle) {
        checkConsumer();
        if (!(handle instanceof LegacyRecordingBackend.Upload)) {
            throw new IllegalArgumentException("Expected a recorded legacy texture patch");
        }
        LegacyRecordingBackend.Upload upload = (LegacyRecordingBackend.Upload) handle;
        requireTracked(upload.session, upload);
        upload.chain.check(upload.sequence);
        callbacks++;
        try {
            com.jme3.texture.Texture2D destination = (com.jme3.texture.Texture2D) texture(upload.destination);
            Image pixels = uploadImages.get(upload);
            if (pixels == null) {
                pixels = upload.patch.createExecutionImage();
                uploadImages.put(upload, pixels);
            }
            // Every legal UNPACK_ALIGNMENT divides eight. Single-row uploads
            // avoid inherited row padding without changing the driver's GL state.
            long rowBytes = upload.patch.byteSize() / upload.patch.getHeight();
            if (rowBytes % 8 == 0) {
                driver.RGIModifyTexture(destination, pixels, upload.x, upload.y,
                        0, 0, upload.patch.getWidth(), upload.patch.getHeight());
            } else {
                for (int row = 0; row < upload.patch.getHeight(); row++) {
                    driver.RGIModifyTexture(destination, pixels, upload.x, upload.y + row,
                            0, row, upload.patch.getWidth(), 1);
                }
            }
            LegacyTextureRegionSnapshot.releaseExecutionImage(pixels);
            uploadImages.remove(upload);
        } finally {
            callbacks--;
        }
    }

    @Override
    public boolean RGISupportsMainFrameBufferSrgb() {
        return true;
    }

    @Override
    public void RGISetMainFrameBufferSrgb(com.jme3.renderer.rgi.RGIRenderTarget outputEpoch, boolean enabled) {
        checkConsumer();
        if (!(outputEpoch instanceof LegacyRenderTargets.Target)
                || ((LegacyRenderTargets.Target) outputEpoch).output == null) {
            throw new IllegalArgumentException("Expected a recorded caller-owned output epoch");
        }
        callbacks++;
        try {
            // Validate ownership/epoch without changing the current framebuffer.
            framebuffer((LegacyRenderTargets.Target) outputEpoch);
            driver.RGISetMainFrameBufferSrgb(enabled);
        } finally {
            callbacks--;
        }
    }

    @Override
    public boolean RGISupportsRenderTargetCommands() {
        return true;
    }

    @Override
    public boolean RGISupportsProfilingQueries() {
        return true;
    }

    @Override
    public void RGIBeginProfilingQuery(com.jme3.renderer.rgi.RGIProfilingQuery query) {
        checkConsumer();
        LegacyProfilingQueries.Measurement measurement = profilingMeasurement(query);
        measurement.owner.begin(measurement);
    }

    @Override
    public void RGIEndProfilingQuery(com.jme3.renderer.rgi.RGIProfilingQuery query) {
        checkConsumer();
        LegacyProfilingQueries.Measurement measurement = profilingMeasurement(query);
        measurement.owner.end(measurement);
    }

    private LegacyProfilingQueries.Measurement profilingMeasurement(com.jme3.renderer.rgi.RGIProfilingQuery query) {
        if (!(query instanceof LegacyProfilingQueries.Measurement)) {
            throw new IllegalArgumentException("Expected a retained profiling measurement");
        }
        LegacyProfilingQueries.Measurement measurement = (LegacyProfilingQueries.Measurement) query;
        for (LegacyRecordingSession session : sessions) {
            if (session.profiling == measurement.owner) {
                requireTracked(session, measurement);
                return measurement;
            }
        }
        throw new IllegalArgumentException("Foreign profiling measurement");
    }

    @Override
    public boolean RGISupportsReadbacks() {
        return true;
    }

    @Override
    public void RGIReadback(RGIReadback readback) {
        checkConsumer();
        if (readback instanceof LegacySdsmService.Operation) {
            LegacySdsmService.Operation operation = (LegacySdsmService.Operation) readback;
            requireTracked(operation.service.session, operation);
            operation.chain.check(operation.sequence);
            callbacks++;
            try {
                if (operation.depth == null) {
                    operation.service.pollOnDevice(true);
                } else {
                    operation.service.fitOnDevice(driver, operation, texture(operation.depth));
                }
            } finally {
                callbacks--;
            }
            return;
        }
        if (readback instanceof LegacyAsyncBufferReadback.Command) {
            LegacyAsyncBufferReadback request = ((LegacyAsyncBufferReadback.Command) readback).request;
            requireTracked(request.session, readback);
            request.chain.check(request.sequence);
            if (!request.beginExecution()) {
                return;
            }
            callbacks++;
            try {
                AsyncReadback pending = new AsyncReadback(null);
                asyncReadbacks.put(request, pending);
                pending.nativeRequest = driver.RGIRequestBufferReadback(
                        storageBuffer(request.buffer), request.offset, request.size);
            } catch (RuntimeException | Error failure) {
                request.fail(failure);
                throw failure;
            } finally {
                callbacks--;
            }
            return;
        }
        if (!(readback instanceof LegacyReadbackRequest)) {
            throw new IllegalArgumentException("Expected a frozen legacy readback request");
        }
        LegacyReadbackRequest request = (LegacyReadbackRequest) readback;
        requireTracked(request.session, request);
        request.chain.check(request.sequence);
        callbacks++;
        try {
            if (request.buffer == null) {
                request.execute(driver, framebuffer(request.target));
                boundTarget = request.target;
            } else {
                request.executeBuffer(driver, storageBuffer(request.buffer));
            }
        } finally {
            callbacks--;
        }
    }

    private com.jme3.texture.FrameBuffer framebuffer(LegacyRenderTargets.Target target) {
        requireTracked(target.session, target);
        target.chain.check(target.sequence);
        if (target.output != null) {
            if (!target.output.active || !outputs.containsKey(target.output)) {
                throw new IllegalStateException("Caller-owned output epoch is retired or foreign");
            }
            com.jme3.texture.FrameBuffer result = outputs.get(target.output);
            if (result != null && (result.getWidth() != target.width() || result.getHeight() != target.height())) {
                throw new IllegalStateException("Drain old output epochs before resizing their surface");
            }
            return result;
        }
        com.jme3.texture.FrameBuffer result = framebuffers.get(target.layout);
        if (result == null) {
            if (framebuffers.size() >= 256) {
                throw new IllegalStateException("Playback framebuffer-version budget exhausted");
            }
            if (target.layout.renderbufferBytes > 64 * 1024 * 1024L - renderbufferBytes) {
                throw new IllegalStateException("Playback renderbuffer budget exhausted");
            }
            result = target.layout.snapshot.createExecutionFrameBuffer((storage, sampling) ->
                    sampling.createExecutionTexture(this::image));
            result.setMipMapsGenerationHint(target.layout.generateMipmaps);
            framebuffers.put(target.layout, result);
            renderbufferBytes += target.layout.renderbufferBytes;
        }
        return result;
    }

    @Override
    public void RGISetRenderTarget(com.jme3.renderer.rgi.RGIRenderTarget target) {
        checkConsumer();
        if (!(target instanceof LegacyRenderTargets.Target)) {
            throw new IllegalArgumentException("Expected a recorded framebuffer target");
        }
        LegacyRenderTargets.Target recorded = (LegacyRenderTargets.Target) target;
        callbacks++;
        try {
            driver.setRecordedFrameBuffer(framebuffer(recorded));
            boundTarget = recorded;
        } finally {
            callbacks--;
        }
    }

    @Override
    public void RGISetScissor(boolean enabled, int x, int y, int width, int height) {
        checkConsumer();
        if (boundTarget != null) {
            requireTracked(boundTarget.session, boundTarget);
        }
        callbacks++;
        try {
            if (enabled) {
                driver.RGISetClipRect(x, y, width, height);
            } else {
                driver.RGIClearClipRect();
            }
        } finally {
            callbacks--;
        }
    }

    @Override
    public void RGIClearAttachments(int mask, float r, float g, float b, float a,
            boolean scissor, int x, int y, int width, int height) {
        checkConsumer();
        if (boundTarget == null) {
            throw new IllegalStateException("Bind a recorded target before clearing");
        }
        callbacks++;
        try {
            framebuffer(boundTarget);
            RGISetScissor(scissor, x, y, width, height);
            driver.RGISetBackgroundColor(new com.jme3.math.ColorRGBA(r, g, b, a));
            driver.RGIClearBuffers((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0);
        } finally {
            callbacks--;
        }
    }

    @Override
    public void RGICopyRenderTarget(com.jme3.renderer.rgi.RGIRenderTarget source,
            com.jme3.renderer.rgi.RGIRenderTarget destination,
            int sx0, int sy0, int sx1, int sy1, int dx0, int dy0, int dx1, int dy1, int mask) {
        checkConsumer();
        if (!(source instanceof LegacyRenderTargets.Target) || !(destination instanceof LegacyRenderTargets.Target)) {
            throw new IllegalArgumentException("Expected recorded copy targets");
        }
        callbacks++;
        try {
            driver.copyFrameBufferRegions(framebuffer((LegacyRenderTargets.Target) source),
                    framebuffer((LegacyRenderTargets.Target) destination), sx0, sy0, sx1, sy1, dx0, dy0, dx1, dy1, mask);
        } finally {
            callbacks--;
        }
    }

    private void checkConsumer() {
        if (Thread.currentThread() != consumer || closing || closed || abandoned) {
            throw new IllegalStateException("Playback belongs to its active device thread");
        }
    }

    @Override
    public void RGISetGraphicsPipeline(RGIGraphicsPipeline pipeline) {
        checkConsumer();
        if (!(pipeline instanceof LegacyRecordingBackend.DrawPipeline)) {
            throw new IllegalArgumentException("Expected a frozen legacy draw pipeline");
        }
        LegacyRecordingBackend.DrawPipeline frozen = (LegacyRecordingBackend.DrawPipeline) pipeline;
        Object epoch = requireTracked(frozen.owner.session, pipeline);
        this.pipeline = frozen;
        pipelineEpoch = epoch;
    }

    @Override
    public void RGISetShaderBindings(RGIShaderBindings bindings) {
        checkConsumer();
        LegacyRecordingBackend.Bindings frozen;
        long sequence;
        if (bindings instanceof LegacyRecordingBackend.DrawBindings) {
            LegacyRecordingBackend.DrawBindings draw = (LegacyRecordingBackend.DrawBindings) bindings;
            frozen = draw.snapshot;
            sequence = draw.sequence;
        } else if (bindings instanceof LegacyRecordingBackend.Bindings) {
            frozen = (LegacyRecordingBackend.Bindings) bindings;
            sequence = frozen.sequence;
        } else {
            throw new IllegalArgumentException("Expected frozen legacy numerical bindings");
        }
        Object epoch = requireTracked(frozen.owner.session, bindings);
        this.bindings = frozen;
        bindingsEpoch = epoch;
        bindingSequence = sequence;
    }

    @Override
    public void RGISetVertexInput(RGIVertexInput input) {
        checkConsumer();
        if (!(input instanceof LegacyRecordingBackend.Input)) {
            throw new IllegalArgumentException("Expected a frozen legacy vertex input");
        }
        LegacyRecordingBackend.Input frozen = (LegacyRecordingBackend.Input) input;
        Object epoch = requireTracked(frozen.owner.session, input);
        this.input = frozen;
        inputEpoch = epoch;
    }

    /**
     * Captures a direct-to-recording transition on the device owner, never from
     * a producer draw. Stop direct updates, capture the complete current active
     * default-block uniform state, then safely publish this heap-only seed to
     * the producer. The source program must remain the same linked version until
     * import. Buffer and texture storage are not imported, including active SSBO
     * blocks; ordinary Material bindings supply fresh recorded resource versions.
     * Existing native buffers still require an explicit storage import and are
     * rejected by the recording buffer adapter.
     * Cold startup needs no seed or source native program.
     * <pre>{@code
     * // 第一步：设备线程在 direct 路径暂停后捕获完整参数状态。
     * LegacyRecordingBackend.UniformSeed seed = playback.captureUniformSeed(sourceShader);
     * // 第二步：安全发布 seed 和源 Shader 的独占所有权。
     * backend.importUniformSeed(sourceShader, seed);
     * // SSBO/纹理资源不随 seed 迁移；在普通 Material 上绑定新的 CPU 基线资源后再录制。
     * // 第三步：producer 正常录制 Material；重新切换或链失败后建立新 seed。
     * }</pre>
     */
    LegacyRecordingBackend.UniformSeed captureUniformSeed(Shader source) {
        checkConsumer();
        if (source.getId() < 0 || source.isUpdateNeeded()) {
            throw new IllegalArgumentException("Seed requires the current successfully linked native program");
        }
        GLProgramReflection layout = GLProgramReflection.capture(driver.RGIGetGl4(), source.getId());
        for (GLProgramReflection.UniformInfo uniform : layout.defaultBlockUniforms().uniforms()) {
            expectedType(uniform);
        }
        return new LegacyRecordingBackend.UniformSeed(source, driver.RGIIsLinearizeSrgbImages(),
                LegacyUniformSnapshot.captureInitial(driver.RGIGetGl4(), source.getId(), layout.defaultBlockUniforms(), 1024 * 1024L));
    }

    private ProgramMirror program(LegacyRecordingBackend.Program version) {
        ProgramMirror mirror = programs.get(version);
        if (mirror == null) {
            if (version.linearizeSrgb != driver.RGIIsLinearizeSrgbImages()) {
                throw new IllegalStateException("Recorded and executing shader color-space settings differ");
            }
            if (programs.size() + pendingProgramCleanup.size() >= 64) {
                throw new IllegalStateException("Legacy playback program-version budget exhausted");
            }
            Shader owned = version.source.createShader();
            pendingProgramCleanup.add(owned);
            pendingProgramVersions.put(owned, version);
            try {
                driver.RGISetShader(owned);
                GLProgramReflection layout = GLProgramReflection.capture(driver.RGIGetGl4(), owned.getId());
                for (GLProgramReflection.UniformInfo uniform : layout.defaultBlockUniforms().uniforms()) {
                    expectedType(uniform);
                }
                LegacyUniformSnapshot defaults = LegacyUniformSnapshot.captureInitial(driver.RGIGetGl4(),
                        owned.getId(), layout.defaultBlockUniforms(), 1024 * 1024L);
                mirror = new ProgramMirror(owned, layout, version.seed.overPrefixes(defaults),
                        new LegacyUniformBufferBindings.Layout(driver.RGIGetGl4(), owned.getId(), true),
                        new LegacyStorageBufferBindings.Layout(driver.RGIGetGl4(), owned.getId()));
                programs.put(version, mirror);
                java.util.HashSet<String> activeNames = new java.util.HashSet<>();
                for (GLProgramReflection.UniformInfo uniform : mirror.defaultLayout.uniforms()) {
                    activeNames.add(baseName(uniform));
                }
                version.activeUniformNames = java.util.Collections.unmodifiableSet(activeNames);
                version.samplerSelection = LegacyTextureUnitSelection.capture(mirror.defaultLayout, mirror.initialValues);
                version.imageSelection = LegacyTextureUnitSelection.captureImages(mirror.defaultLayout, mirror.initialValues);
                pendingProgramCleanup.remove(owned);
                pendingProgramVersions.remove(owned);
            } catch (RuntimeException | Error failure) {
                try {
                    deleteOwnedProgram(owned);
                    pendingProgramCleanup.remove(owned);
                pendingProgramVersions.remove(owned);
                } catch (RuntimeException | Error cleanup) {
                    if (failure != cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                }
                throw failure;
            }
        }
        return mirror;
    }

    private LegacyRecordedVertexInput.ExecutionInput input(LegacyRecordingBackend.Input version) {
        LegacyRecordedVertexInput.ExecutionInput result = inputs.get(version);
        if (result == null) {
            if (inputs.size() >= 1024) {
                throw new IllegalStateException("Legacy playback vertex-version budget exhausted");
            }
            result = version.snapshot.createSharedExecutionInput(this::sharedVertexStorage, driver, this::vertexBuffer);
            inputs.put(version, result);
        }
        return result;
    }

    private VertexBuffer vertexBuffer(LegacyVertexBufferSnapshot version) {
        VertexBuffer result = vertexBuffers.get(version);
        if (result == null) {
            if (vertexBuffers.size() >= 4096 || version.byteSize() > maximumVertexBytes - vertexBytes) {
                throw new IllegalStateException("Legacy playback shared vertex budget exhausted: newBytes="
                        + version.byteSize() + ", residentBytes=" + vertexBytes + ", buffers=" + vertexBuffers.size());
            }
            result = version.createExecutionBuffer();
            vertexBuffers.put(version, result);
            vertexBytes += version.byteSize();
        }
        return result;
    }

    private BufferObject sharedVertexStorage(LegacyBufferStorage storage) {
        BufferObject execution = storageBuffer(storage);
        if (execution.getId() < 0 || execution.isUpdateNeeded()) {
            throw new IllegalStateException("Shared vertex storage needs an earlier recorded initialization");
        }
        return execution;
    }

    private void setup() {
        setup(false);
    }

    private void setup(boolean compute) {
        checkConsumer();
        if (bindings == null || compute != bindings.program.source.isComputeOnly()
                || !compute && (pipeline == null || input == null || pipeline.program != bindings.program
                || pipeline.owner != bindings.owner || pipeline.owner != input.owner)) {
            throw new IllegalStateException("Recorded draw state is incomplete or belongs to different producers");
        }
        if (bindings.owner.session != null) {
            if (!compute && (pipelineEpoch != bindingsEpoch || inputEpoch != bindingsEpoch)) {
                throw new IllegalStateException("Recorded draw bindings must belong to the same execution scope");
            }
            bindings.owner.session.retention.requireExecutionEpoch(bindingsEpoch);
        }
        bindings.owner.uniformChain.check(bindingSequence);
        if (!compute) {
            if (boundTarget == null) {
                throw new IllegalStateException("Bind a recorded target before drawing");
            }
            framebuffer(boundTarget);
        }
        ProgramMirror mirror = program(bindings.program);
        mirror.blockLayout.validate(bindings.uniformBuffers);
        mirror.storageLayout.validate(bindings.storageBuffers);
        for (LegacyStorageBufferBindings.Entry<LegacyBufferStorage> entry : bindings.storageBuffers.entries()) {
            if (entry.binding >= com.jme3.renderer.RenderContext.maxBufferObjectUnits) {
                throw new IllegalArgumentException("Recorded SSBO binding exceeds the legacy driver slot capacity");
            }
        }
        for (LegacyUniformBufferBindings.Entry entry : bindings.uniformBuffers.entries()) {
            if (entry.binding >= com.jme3.renderer.RenderContext.maxBufferObjectUnits) {
                throw new IllegalArgumentException("Recorded UBO binding exceeds the legacy driver slot capacity");
            }
        }
        if (mirror.prefixPlan == null || !mirror.prefixPlan.matches(bindings.uniforms)) {
            mirror.prefixPlan = bindings.uniforms.planOverPrefixes(mirror.initialValues);
        }
        if (!mirror.prefixPlan.restoreOwnedIfCompatible(bindings.uniforms, mirror.uniforms)) {
            LegacyUniformSnapshot values = mirror.prefixPlan.apply(bindings.uniforms);
            Uniform[] execution = values.createExecutionUniforms();
            ExecutionUniformPlan validation;
            try {
                validation = new ExecutionUniformPlan(execution, mirror.defaultLayout);
                validation.validate();
            } catch (RuntimeException | Error failure) {
                try {
                    releaseUniforms(execution);
                } catch (RuntimeException | Error cleanup) {
                    if (failure != cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                }
                throw failure;
            }
            Uniform[] previous = mirror.uniforms;
            mirror.shader.getUniformMap().clear();
            for (Uniform uniform : execution) {
                mirror.shader.getUniformMap().put(uniform.getName(), uniform);
            }
            mirror.uniforms = execution;
            mirror.validation = validation;
            if (REPORT_UNIFORM_LAYOUTS) {
                System.out.println("RGI_UNIFORM_LAYOUT program=" + mirror.shader.getId()
                        + " captured=" + bindings.uniforms.size() + " execution=" + execution.length
                        + " active=" + validation.active.length + " thread=" + Thread.currentThread().getName());
            }
            if (previous != null) {
                releaseUniforms(previous, bindings.owner.session);
            }
        }
        mirror.validation.validate();
        // Sampler integers identify resources; linked reflection validates their storage.
        for (int i = 0; i < mirror.validation.layout.length; i++) {
            GLProgramReflection.UniformInfo active = mirror.validation.layout[i];
            Uniform uniform = mirror.validation.active[i];
            if (sampledTexture(active.type)) {
                validateSampler(active.type, uniform.getValue(), bindings.textures);
            } else if (LegacyImageBindings.supportedNativeType(active.type)) {
                Object value = uniform.getValue();
                LegacyRecordingBackend.ImageBinding image = value instanceof Integer
                        ? bindings.images.get((Integer) value) : null;
                if (image == null) {
                    throw new IllegalArgumentException("Missing active recorded image unit: " + active.name);
                }
                image.view.validateNativeType(active.type);
            }
        }
        for (LegacyRecordingBackend.ImageBinding image : bindings.images.values()) {
            if (image.view.unit() >= maximumImageUnits()) {
                throw new IllegalArgumentException("Recorded image binding exceeds native image-unit capacity");
            }
            try {
                driver.RGISetTextureImage(image.view.unit(),
                        image.view.createExecutionTextureImage(storage -> texture(image.texture)));
            } catch (com.jme3.renderer.TextureUnitException failure) {
                throw new IllegalArgumentException("Recorded image unit is unavailable", failure);
            }
        }
        // Image binding also touches texture sampling state. Restore the exact
        // captured final wrapper order after all independent image-unit binds.
        // Preserve the legacy binding order for shared-image sampling wrappers.
        // These wrappers update one native texture, without independent sampler objects.
        for (var entry : bindings.playbackTextures.entrySet()) {
            Texture texture = texture(entry.getValue());
            try {
                driver.RGISetTexture(entry.getKey(), texture);
            } catch (com.jme3.renderer.TextureUnitException failure) {
                throw new IllegalArgumentException("Recorded texture unit is unavailable", failure);
            }
        }
        mirror.shader.getBufferBlockMap().clear();
        for (LegacyUniformBufferBindings.Entry entry : bindings.uniformBuffers.entries()) {
            BufferObject buffer = uniformBuffer(entry.storage);
            buffer.setBinding(entry.binding);
            ShaderBufferBlock block = mirror.shader.getBufferBlock(entry.name);
            block.setBufferObject(ShaderBufferBlock.BufferType.UniformBufferObject, buffer);
            int location = mirror.blockLayout.blockIndex(entry.name);
            block.setLocation(location);
            if (location < 0) {
                block.clearUpdateNeeded();
            }
        }
        for (LegacyStorageBufferBindings.Entry<LegacyBufferStorage> entry : bindings.storageBuffers.entries()) {
            BufferObject buffer = storageBuffer(entry.storage);
            buffer.setBinding(entry.binding);
            ShaderBufferBlock block = mirror.shader.getBufferBlock(entry.name);
            block.setBufferObject(ShaderBufferBlock.BufferType.ShaderStorageBufferObject, buffer);
            int location = mirror.storageLayout.blockIndex(entry.name);
            block.setLocation(location);
            if (location < 0) {
                block.clearUpdateNeeded();
            }
        }
        if (compute) {
            driver.RGISetShaderBindings(driver.RGILegacyShaderBindings(mirror.shader));
            return;
        }
        LegacyRecordedVertexInput.ExecutionInput geometry = input(input);
        driver.RGISetViewPort(pipeline.x, pipeline.y, pipeline.width, pipeline.height);
        if (pipeline.clipped) {
            driver.RGISetClipRect(pipeline.clipX, pipeline.clipY, pipeline.clipWidth, pipeline.clipHeight);
        } else {
            driver.RGIClearClipRect();
        }
        driver.RGISetDepthRange(pipeline.depthStart, pipeline.depthEnd);
        driver.RGILegacyDrawState(pipeline.lineWidth);
        driver.RGISetGraphicsPipeline(driver.RGILegacyPipeline(mirror.shader, pipeline.state,
                pipeline.topology, pipeline.patchVertices, null));
        driver.RGISetShaderBindings(driver.RGILegacyShaderBindings(mirror.shader));
        driver.RGISetVertexInput(driver.RGILegacyVertexInput(geometry.attributes, geometry.interleaved,
                geometry.instances, geometry.indices));
    }

    private BufferObject uniformBuffer(LegacyBufferObjectSnapshot snapshot) {
        BufferObject result = uniformBuffers.get(snapshot);
        if (result == null) {
            if (uniformBuffers.size() >= 1024 || snapshot.byteSize() > 64 * 1024 * 1024L - uniformBufferBytes) {
                throw new IllegalStateException("Playback uniform-buffer version budget exhausted");
            }
            result = snapshot.createExecutionBuffer();
            // Retain CPU/native ownership before any upload, including failures.
            uniformBuffers.put(snapshot, result);
            uniformBufferBytes += snapshot.byteSize();
        }
        return result;
    }

    private BufferObject storageBuffer(LegacyBufferStorage storage) {
        BufferObject result = storageBuffers.get(storage);
        if (result == null) {
            storagePool.makeRoom(storage.byteSize(), storageBufferBytes, storageBuffers.size());
            if (storageBuffers.size() + storagePool.size() >= 1024
                    || storage.byteSize() > 64 * 1024 * 1024L - storageBufferBytes - storagePool.byteSize()) {
                throw new IllegalStateException("Playback storage-buffer budget exhausted");
            }
            result = storagePool.take(storage);
            if (result == null) {
                result = storage.createExecutionBuffer();
            }
            storageBuffers.put(storage, result);
            storageBufferBytes += storage.byteSize();
        }
        return result;
    }

    private int maximumImageUnits() {
        if (maximumImageUnits < 0) {
            ByteBuffer allocation = BufferUtils.createByteBuffer(Integer.BYTES);
            try {
                java.nio.IntBuffer value = allocation.asIntBuffer();
                value.put(0, -1);
                driver.RGIGetGl4().glGetInteger(0x8F38, value); // GL_MAX_IMAGE_UNITS
                if (value.get(0) <= 0) {
                    throw new IllegalStateException("Missing native image-unit capability");
                }
                maximumImageUnits = value.get(0);
            } finally {
                BufferUtils.destroyDirectBuffer(allocation);
            }
        }
        return maximumImageUnits;
    }

    private Texture texture(LegacyTextureSnapshot<? extends LegacyTextureStorage> snapshot) {
        Texture result = textures.get(snapshot);
        if (result == null) {
            if (textures.size() >= 2048) {
                throw new IllegalStateException("Legacy playback sampling-wrapper budget exhausted");
            }
            result = snapshot.createExecutionTexture(this::image);
            textures.put(snapshot, result);
        }
        return result;
    }

    private static long imageBytes(LegacyTextureStorage storage) {
        return storage instanceof LegacyRenderTargets.Storage ? ((LegacyRenderTargets.Storage) storage).estimatedBytes
                : storage.imageSnapshot().byteSize();
    }

    private Image image(LegacyTextureStorage version) {
        Image result = images.get(version);
        if (result == null) {
            if (images.size() >= maximumImageVersions || imageBytes(version) > maximumImageBytes - imageBytes) {
                throw new IllegalStateException("Legacy playback image-version budget exhausted");
            }
            result = version.imageSnapshot().createExecutionImage();
            // Own CPU/native storage before the first upload, including failed uploads.
            images.put(version, result);
            imageBytes += imageBytes(version);
        }
        return result;
    }

    static void validateSampler(int nativeType, Object unitValue,
            Map<Integer, ? extends LegacyTextureSnapshot<? extends LegacyTextureStorage>> textures) {
        if (!sampledTexture(nativeType) || !(unitValue instanceof Integer)) {
            throw new IllegalArgumentException("Expected a supported sampler and integer texture unit");
        }
        LegacyTextureSnapshot<? extends LegacyTextureStorage> frozen = textures.get((Integer) unitValue);
        if (frozen == null || frozen.type != LegacyUniformSnapshot.samplerType(nativeType)) {
            throw new IllegalArgumentException("Missing or mismatched active recorded texture unit: " + unitValue);
        }
        boolean shadow = LegacyUniformSnapshot.shadowSampler(nativeType);
        if (shadow != (frozen.shadowCompareMode() != Texture.ShadowCompareMode.Off)
                || shadow && !frozen.version.imageSnapshot().format().isDepthFormat()) {
            throw new IllegalArgumentException("Active sampler comparison mode/texture format mismatch");
        }
    }

    private static boolean sampledTexture(int nativeType) {
        return LegacyUniformSnapshot.samplerType(nativeType) != null;
    }

    @Override
    public void RGIDrawPrimitive(int firstVertex, int vertexCount, int instanceCount) {
        callbacks++;
        try {
            setup();
            driver.RGIDrawPrimitive(firstVertex, vertexCount, instanceCount);
        } finally {
            callbacks--;
        }
    }

    @Override
    public void RGIDrawIndexedPrimitive(int firstIndex, int indexCount, int baseVertex,
            int instanceCount, int firstInstance, int maxVertex) {
        callbacks++;
        try {
            setup();
            driver.RGIDrawIndexedPrimitive(firstIndex, indexCount, baseVertex, instanceCount, firstInstance, maxVertex);
        } finally {
            callbacks--;
        }
    }

    @Override
    public void RGIDrawIndexedIndirect(RGIBuffer commands, long byteOffset, int drawCount,
            RGIBuffer countBuffer, long countOffset, RGIBuffer statisticsSource,
            int[] sourceVertexCounts, int maxVertex) {
        checkConsumer();
        if (bindings == null) {
            throw new IllegalStateException("Indirect draws require recorded bindings");
        }
        LegacyBufferStorage commandStorage = indirectStorage(commands, false);
        LegacyBufferStorage countStorage = indirectStorage(countBuffer, true);
        LegacyBufferStorage statisticsStorage = indirectStorage(statisticsSource, true);
        LegacyRecordingBackend.validateIndirectRange(commandStorage, byteOffset, drawCount,
                countStorage, countOffset, statisticsStorage, sourceVertexCounts, maxVertex);
        if (countStorage != null && !driver.RGIGetCaps().contains(Caps.IndirectDrawCount)) {
            throw new UnsupportedOperationException("Indirect count unavailable on the execution device");
        }
        if (drawCount == 0) {
            return;
        }
        callbacks++;
        try {
            setup();
            driver.RGIDrawIndexedIndirect(indirectBuffer(commandStorage), byteOffset, drawCount,
                    indirectBuffer(countStorage), countOffset, indirectBuffer(statisticsStorage), sourceVertexCounts, maxVertex);
        } finally {
            callbacks--;
        }
    }

    private LegacyBufferStorage indirectStorage(RGIBuffer resource, boolean optional) {
        if (resource == null && optional) {
            return null;
        }
        if (!(resource instanceof LegacyBufferStorage)) {
            throw new IllegalArgumentException("Expected recorded canonical indirect storage");
        }
        requireTracked(bindings.owner.session, resource);
        return (LegacyBufferStorage) resource;
    }

    private RGIBuffer indirectBuffer(LegacyBufferStorage storage) {
        if (storage == null) {
            return null;
        }
        BufferObject execution = storageBuffer(storage);
        if (execution.getId() < 0 || execution.isUpdateNeeded()) {
            throw new IllegalStateException("Indirect storage must be initialized by an earlier recorded upload");
        }
        return driver.RGILegacyBuffer(execution);
    }

    @Override
    public void RGIDispatch(int x, int y, int z) {
        callbacks++;
        try {
            setup(true);
            driver.RGIDispatch(x, y, z);
        } finally {
            callbacks--;
        }
    }

    @Override
    public boolean RGISupportsBufferUploads() {
        checkConsumer();
        return true;
    }

    @Override
    public void RGIUploadBuffer(com.jme3.renderer.rgi.RGIBufferUpload request) {
        checkConsumer();
        if (request instanceof LegacyVertexUpload) {
            uploadVertexBuffer((LegacyVertexUpload) request);
            return;
        }
        if (!(request instanceof LegacyRecordingBackend.BufferUpload)) {
            throw new IllegalArgumentException("Expected a frozen legacy buffer upload");
        }
        LegacyRecordingBackend.BufferUpload upload = (LegacyRecordingBackend.BufferUpload) request;
        requireTracked(upload.session, upload);
        upload.chain.check(upload.sequence);
        callbacks++;
        try {
            BufferObject execution = storageBuffer(upload.snapshot.storage());
            upload.snapshot.applyToExecutionBuffer(execution);
            driver.RGIUpdateShaderStorageBufferObjectData(execution);
        } finally {
            callbacks--;
        }
    }

    private void uploadVertexBuffer(LegacyVertexUpload upload) {
        requireTracked(upload.session, upload);
        upload.chain.check(upload.sequence);
        callbacks++;
        try {
            VertexBuffer execution = vertexBuffer(upload.snapshot);
            if (execution.getId() < 0 || execution.isUpdateNeeded()) {
                driver.RGIUpdateBufferData(execution);
            }
        } finally {
            callbacks--;
        }
    }

    @Override
    public void close() {
        if (Thread.currentThread() != consumer) {
            throw new IllegalStateException("Only the device thread may close playback");
        }
        if (closeInProgress || callbacks != 0) {
            throw new IllegalStateException("Recursive legacy playback close is not allowed");
        }
        if (closed) {
            return;
        }
        closeInProgress = true;
        try {
            closeInternal();
        } finally {
            closeInProgress = false;
        }
    }

    private void closeInternal() {
        checkSessionOwnerIdle();
        for (LegacyRecordingSession session : new java.util.ArrayList<>(sessions)) {
            session.checkCanClose();
            session.retention.checkCanCloseGpuUses();
        }
        closeRequested = true;
        closing = true;
        for (LegacyRecordingSession session : new java.util.ArrayList<>(sessions)) {
            session.closeOnDevice();
        }
        callbacks++;
        try {
            closeDiagnosticResources();
        } finally {
            callbacks--;
        }
    }

    private void closeDiagnosticResources() {
        storagePool.clear(abandoned);
        for (var iterator = asyncReadbacks.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            entry.getKey().destroy();
            entry.getValue().cleanup(abandoned);
            iterator.remove();
        }
        for (var iterator = uploadImages.values().iterator(); iterator.hasNext();) {
            LegacyTextureRegionSnapshot.releaseExecutionImage(iterator.next());
            iterator.remove();
        }
        // Successful deletions remain absent if a native cleanup failure requires a retry.
        for (var iterator = inputs.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            for (VertexBuffer buffer : entry.getValue().ownedBuffers()) {
                driver.RGIDeleteBuffer(buffer);
            }
            entry.getValue().releaseCpuData();
            iterator.remove();
        }
        for (var iterator = vertexBuffers.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            driver.RGIDeleteBuffer(entry.getValue());
            LegacyVertexBufferSnapshot.releaseExecutionData(entry.getValue(), LegacyVertexBufferSnapshot.DIRECT_ALLOCATOR);
            vertexBytes -= entry.getKey().byteSize();
            iterator.remove();
        }
        for (var iterator = framebuffers.values().iterator(); iterator.hasNext();) {
            driver.RGIDeleteFrameBuffer(iterator.next());
            iterator.remove();
        }
        for (var iterator = images.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            Image image = entry.getValue();
            driver.RGIDeleteImage(image);
            for (int plane = 0; plane < image.getData().size(); plane++) {
                ByteBuffer data = image.getData(plane);
                if (data != null) {
                    BufferUtils.destroyDirectBuffer(data);
                    image.getData().set(plane, null);
                }
            }
            imageBytes -= imageBytes(entry.getKey());
            iterator.remove();
        }
        for (var iterator = uniformBuffers.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            driver.RGIDeleteBuffer(entry.getValue());
            LegacyBufferObjectSnapshot.releaseExecutionData(entry.getValue());
            uniformBufferBytes -= entry.getKey().byteSize();
            iterator.remove();
        }
        for (var iterator = storageBuffers.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            driver.RGIDeleteBuffer(entry.getValue());
            LegacyBufferStorage.releaseExecutionData(entry.getValue());
            storageBufferBytes -= entry.getKey().byteSize();
            iterator.remove();
        }
        for (var iterator = pendingProgramCleanup.iterator(); iterator.hasNext();) {
            deleteOwnedProgram(iterator.next());
            iterator.remove();
        }
        for (var iterator = programs.values().iterator(); iterator.hasNext();) {
            ProgramMirror mirror = iterator.next();
            deleteOwnedProgram(mirror.shader);
            if (mirror.uniforms != null) {
                releaseUniforms(mirror.uniforms);
                mirror.uniforms = null;
                mirror.shader.getUniformMap().clear();
            }
            iterator.remove();
        }
        for (var iterator = pendingUniformCleanup.iterator(); iterator.hasNext();) {
            LegacyUniformSnapshot.releaseExecutionUniforms(iterator.next());
            iterator.remove();
        }
        pipeline = null;
        bindings = null;
        pipelineEpoch = null;
        bindingsEpoch = null;
        inputEpoch = null;
        input = null;
        textures.clear();
        outputs.clear();
        boundTarget = null;
        closed = true;
    }

    private void releaseUniforms(Uniform[] uniforms) {
        releaseUniforms(uniforms, pipeline == null ? null : pipeline.owner.session);
    }

    private void releaseUniforms(Uniform[] uniforms, LegacyRecordingSession owner) {
        pendingUniformCleanup.add(uniforms);
        pendingUniformOwners.put(uniforms, owner);
        try {
            LegacyUniformSnapshot.releaseExecutionUniforms(uniforms);
            pendingUniformCleanup.remove(uniforms);
            pendingUniformOwners.remove(uniforms);
        } catch (RuntimeException | Error failure) {
            closing = true;
            throw failure;
        }
    }

    private void deleteOwnedProgram(Shader owned) {
        // A failed compile may allocate a stage that was never attached. Deleting
        // stages first avoids detach of an unattached shader; attached stages stay
        // alive in GL until program deletion. Keep each ID until its delete returns.
        Throwable failure = null;
        for (Shader.ShaderSource source : owned.getSources()) {
            if (source.getId() >= 0) {
                try {
                    driver.RGIDeleteShaderSource(source);
                } catch (RuntimeException | Error cleanup) {
                    if (failure == null) {
                        failure = cleanup;
                    } else if (failure != cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                }
            }
        }
        // Do not call the ordinary deletion path while a failed stage still has
        // its ID: that path would try to detach it even if compilation never did.
        if (failure instanceof Error) {
            throw (Error) failure;
        }
        if (failure != null) {
            throw (RuntimeException) failure;
        }
        if (owned.getId() >= 0) {
            driver.RGIDeleteShader(owned);
        }
    }

    private static String baseName(GLProgramReflection.UniformInfo uniform) {
        return uniform.name.endsWith("[0]")
                ? uniform.name.substring(0, uniform.name.length() - 3) : uniform.name;
    }

    private static VarType expectedType(GLProgramReflection.UniformInfo uniform) {
        String base = baseName(uniform);
        boolean array = uniform.arraySize > 1 || !base.equals(uniform.name);
        if (base.indexOf('[') >= 0 || uniform.arraySize < 1
                || uniform.location < 0 || uniform.isBlockMember()) {
            throw new UnsupportedOperationException("Unsupported active recorded uniform: " + uniform.name);
        }
        if (sampledTexture(uniform.type) || LegacyImageBindings.supportedNativeType(uniform.type)) {
            if (array) {
                throw new UnsupportedOperationException("Recorded sampler arrays are not implemented: " + uniform.name);
            }
            return VarType.Int;
        }
        return LegacyUniformSnapshot.numericalType(uniform.type, array, uniform.name);
    }

    /** Validate every draw: restored lengths can change despite a stable name/type layout. */
    static void validateExecutionUniforms(Uniform[] execution, GLProgramReflection layout) {
        new ExecutionUniformPlan(execution, layout).validate();
    }

    /** Name/type mapping is fixed; restored array spans are still checked on every draw. */
    private static final class ExecutionUniformPlan {
        final GLProgramReflection.UniformInfo[] layout;
        final Uniform[] active;
        final VarType[] types;
        final int[] spans;

        ExecutionUniformPlan(Uniform[] execution, GLProgramReflection reflection) {
            Map<String, Uniform> names = new java.util.HashMap<>();
            for (Uniform uniform : execution) {
                names.put(uniform.getName(), uniform);
            }
            layout = reflection.uniforms().toArray(new GLProgramReflection.UniformInfo[0]);
            active = new Uniform[layout.length];
            types = new VarType[layout.length];
            spans = new int[layout.length];
            for (int i = 0; i < layout.length; i++) {
                GLProgramReflection.UniformInfo info = layout[i];
                String base = baseName(info);
                Uniform uniform = names.get(base);
                Uniform alias = names.get(info.name);
                if (uniform != null && alias != null && uniform != alias) {
                    throw new IllegalArgumentException("Multiple CPU values alias active uniform: " + info.name);
                }
                active[i] = uniform == null ? alias : uniform;
                types[i] = expectedType(info);
                if (info.arraySize > 1 || !base.equals(info.name)) {
                    int components = types[i] == VarType.IntArray ? 1 : LegacyUniformSnapshot.packedComponents(types[i]);
                    spans[i] = Math.multiplyExact(info.arraySize, components);
                }
            }
        }

        void validate() {
            for (int i = 0; i < active.length; i++) {
                Uniform uniform = active[i];
                GLProgramReflection.UniformInfo info = layout[i];
                if (uniform == null || uniform.getVarType() != types[i]
                        || uniform.hasTextureHandle() || uniform.isBindlessSampler()) {
                    throw new IllegalArgumentException("Missing or mismatched active value: " + info.name);
                }
                if (spans[i] != 0) {
                    java.nio.Buffer data = types[i] == VarType.IntArray
                            ? (java.nio.IntBuffer) uniform.getValue() : uniform.getMultiData();
                    if (data == null || data.remaining() < spans[i]) {
                        throw new IllegalArgumentException("Recorded array does not cover active span: " + info.name);
                    }
                    data.limit(data.position() + spans[i]);
                }
                uniform.setLocation(info.location);
            }
        }
    }

    private static final class ProgramMirror {
        final Shader shader;
        final GLProgramReflection layout;
        final GLProgramReflection defaultLayout;
        final LegacyUniformBufferBindings.Layout blockLayout;
        final LegacyStorageBufferBindings.Layout storageLayout;
        // Link defaults plus the immutable import seed are constant per version.
        final LegacyUniformSnapshot initialValues;
        LegacyUniformSnapshot.PrefixPlan prefixPlan;
        ExecutionUniformPlan validation;
        Uniform[] uniforms;

        ProgramMirror(Shader shader, GLProgramReflection layout, LegacyUniformSnapshot initialValues,
                LegacyUniformBufferBindings.Layout blockLayout, LegacyStorageBufferBindings.Layout storageLayout) {
            this.shader = shader;
            this.layout = layout;
            this.defaultLayout = layout.defaultBlockUniforms();
            this.blockLayout = blockLayout;
            this.storageLayout = storageLayout;
            this.initialValues = initialValues;
        }
    }
}
