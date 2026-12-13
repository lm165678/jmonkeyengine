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
package com.jme3.renderer.rgi;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;

/**
 * Reusable, single-producer storage for draw/dispatch and resource commands.
 * Commands retain their scalar arguments and resources until execution or discard.
 * The recording thread owns the list between {@link #begin()} and {@link #seal()}.
 * A sealed list may execute once on the thread owning the target context. Use a
 * queue or another ownership handoff before reusing a list across threads.
 *
 * <p>Defaults are 64 command slots and a limit of 65,536 commands. Storage grows
 * geometrically up to the configured limit. Ordinary commands do not allocate
 * individual objects. Indirect-draw statistics arrays are copied into reusable
 * per-slot storage. The command limit does not bound those variable-length arrays.
 * Exceeding the command limit leaves previously recorded commands intact. Explicit
 * resource buffer uploads copy remaining source bytes into a reusable direct arena, limited to
 * 16 MiB per batch by default. Its budget is separately configurable. The arena
 * grows on demand and is retained for reuse; superseded arenas are garbage
 * collected. This budget does not include indirect statistics or GPU storage.</p>
 *
 * <p>The retention policy explicitly defines native lifetime. Binding handles
 * must represent stable parameters, not a mutable legacy Shader whose uniforms
 * can change after recording. Resource passes, transitions, bindings, uploads,
 * submit and wait are optional recorded commands. Direct resource creation,
 * readback, destruction and close methods are rejected: perform them explicitly
 * on the device thread outside replay. Prepared {@link RGIReadback} requests are
 * a separate optional command with private result storage and host publication.
 * Prepared texture/buffer uploads retain adapter-owned frozen payloads, whose
 * budgets belong to that adapter rather than this list's upload arena.
 * A recorded wait blocks the executing thread at that point, not the
 * recording thread. Executing a list does not implicitly submit or wait.</p>
 *
 * <p>Explicit resource upload recording requires {@link RGIRecordedResourceRetention} or the explicit
 * caller-owned policy. Each capable provider automatically creates an independent
 * scope for this list. Those uploads cannot overwrite another queued list's retained
 * version. A resource pass opened in a list must also end in that list. A list
 * with only draw-context commands may still execute inside a caller-owned pass.
 * After replay failure, recover any open pass and backend state before later
 * lists. This class does not create a thread or change direct rendering defaults.</p>
 *
 * <pre>{@code
 * // 第一步：选择设备提供的资源持有策略；同一列表可跨帧复用。
 * RGICommandList list = new RGICommandList(retention);
 * // 第二步：在准备线程录制本批绘制，绑定已冻结参数的资源。
 * list.begin();
 * list.RGISetGraphicsPipeline(pipeline);
 * list.RGISetShaderBindings(bindings);
 * list.RGISetVertexInput(input);
 * list.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
 * list.seal();
 * // 第三步：通过队列交给后端所属线程，也可在同线程验证回放。
 * list.execute(device.RGIGetCommandContext());
 * // 第四步：CPU 回放完成后可 begin 复用；GPU 在途资源由设备继续持有。
 * // 若取消尚未执行的批次，调用 list.discard() 释放 CPU 资源引用。
 * }</pre>
 *
 * <pre>{@code
 * // 第一步：在设备线程创建资源，选择支持批内上传的持有策略。
 * RGICommandList list = new RGICommandList(device.RGIGetResourceRetention());
 * // 第二步：录制独占缓冲版本的上传、完整 pass 和显式提交边界。
 * list.begin();
 * list.RGIUpdateBufferResource(vertexBuffer, 0, directBytes);
 * list.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
 * list.RGIBeginResourcePass(target, 0, 0, 0, 1);
 * list.RGISetGraphicsPipeline(pipeline);
 * list.RGISetShaderBindings(bindings);
 * list.RGISetVertexInput(input);
 * list.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
 * list.RGIEndResourcePass();
 * list.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
 * list.RGISubmitResourceCommands();
 * list.RGIWaitResourceCommands();
 * list.seal();
 * // 第三步：在后端线程顺序回放；readback/create/destroy 不会被假装异步录制。
 * list.executeResources(device);
 * device.RGIReadRenderTargetResource(target, pixels);
 * // 第四步：读回后仍需按设备规则销毁资源；取消批次用 discard。
 * }</pre>
 */
public final class RGICommandList implements RGICommandContext, RGICommands {
    /** Lifecycle state; EXECUTED describes CPU command consumption only. */
    public enum State {
        EMPTY, RECORDING, SEALED, EXECUTING, EXECUTED, FAILED
    }

    /**
     * Read-only CPU lifecycle of one recording, independent of list reuse. A
     * successful {@link RGICommandList#begin()} creates one new ticket. Normal
     * transitions are RECORDING, SEALED, EXECUTING, then EXECUTED or FAILED.
     * Tracked replay preflight or budget backpressure may return EXECUTING to
     * SEALED without consuming the batch. Discarding an unexecuted recording
     * produces terminal EMPTY (cancelled), including when hold release throws.
     * Terminal EMPTY, EXECUTED and FAILED never change on subsequent discard or
     * begin calls. A rejected operation does not cancel the recording.
     *
     * <p>Getters are safe on any thread and perform no native work or waiting.
     * This ticket retains neither the command list nor its resources. EXECUTED
     * means commands and CPU hold cleanup completed; it does not mean GPU work
     * completed. Track {@link RGIGpuCompletion} separately for GPU retirement.
     * A consumer must still receive the list through a proper ownership handoff;
     * reading a ticket does not grant permission to mutate or reuse the list.</p>
     *
     * <pre>{@code
     * // 第一步：准备线程 begin，保存本批的独立状态，不用可复用 list 当历史凭据。
     * list.begin();
     * RGICommandList.RecordingStatus batch = list.getRecordingStatus();
     * list.RGIDispatch(1, 1, 1);
     * list.seal();
     * // 第二步：安全发布 list 与 batch；设备线程按原有规则回放。
     * list.execute(device.RGIGetCommandContext());
     * // 第三步：完成 CPU 所有权交接后可回收、复用列表，旧 batch 仍为 EXECUTED。
     * list.discard();
     * list.begin();
     * RGICommandList.RecordingStatus next = list.getRecordingStatus();
     * list.discard(); // next 为 EMPTY，表示该批在执行前取消。
     * // 第四步：依赖链读取 batch.getState()；GPU 资源仍按 GPU completion 协议退休。
     * }</pre>
     */
    public static final class RecordingStatus {
        private volatile State state = State.RECORDING;

        private RecordingStatus() {
        }

        /** @return this recording's current or permanent terminal CPU state */
        public State getState() {
            return state;
        }
    }

    private static final byte PIPELINE = 1;
    private static final byte BINDINGS = 2;
    private static final byte VERTEX_INPUT = 3;
    private static final byte DRAW = 4;
    private static final byte DRAW_INDEXED = 5;
    private static final byte DRAW_INDIRECT = 6;
    private static final byte DISPATCH = 7;
    private static final byte BEGIN_RESOURCE_PASS = 8;
    private static final byte END_RESOURCE_PASS = 9;
    private static final byte TRANSITION = 10;
    private static final byte RESOURCE_PIPELINE = 11;
    private static final byte RESOURCE_TEXTURE = 12;
    private static final byte RESOURCE_VERTEX = 13;
    private static final byte RESOURCE_INDEX = 14;
    private static final byte RESOURCE_DRAW = 15;
    private static final byte SUBMIT = 16;
    private static final byte WAIT = 17;
    private static final byte UPLOAD_BUFFER = 18;
    private static final byte RESOURCE_BARRIER = 19;
    private static final byte RENDER_TARGET = 20;
    private static final byte SCISSOR = 21;
    private static final byte CLEAR_ATTACHMENTS = 22;
    private static final byte COPY_RENDER_TARGET = 23;
    private static final byte TEXTURE_UPLOAD = 24;
    private static final byte READBACK = 25;
    private static final byte BUFFER_UPLOAD = 26;
    private static final byte MAIN_FRAMEBUFFER_SRGB = 27;
    private static final byte BEGIN_PROFILING = 28;
    private static final byte END_PROFILING = 29;
    private static final int PARAMETER_STRIDE = 6;
    private static final int RESOURCE_STRIDE = 3;
    private static final int DEFAULT_UPLOAD_BYTES = 16 * 1024 * 1024;
    private static final RGIAccess[] ACCESS_VALUES = RGIAccess.values();
    private static final RGIIndexType[] INDEX_TYPES = RGIIndexType.values();

    private final RGIResourceRetention retention;
    private final int maxCommands;
    private final int maxUploadBytes;
    private byte[] operations;
    private long[] parameters;
    private RGIResource[] resources;
    private int[][] vertexCounts;
    private int count;
    private ByteBuffer uploadStorage;
    private ByteBuffer uploadView;
    private int uploadBytes;
    private boolean resourceCommandsRequired;
    private boolean deviceCommandsRequired;
    private boolean renderTargetCommandsRequired;
    private boolean textureUploadsRequired;
    private boolean readbacksRequired;
    private boolean bufferUploadsRequired;
    private boolean mainFrameBufferSrgbRequired;
    private boolean profilingQueriesRequired;
    private boolean resourcePassOpen;
    private Thread recordingThread;
    private volatile State state = State.EMPTY;
    private volatile RecordingStatus recordingStatus;

    /**
     * Creates a list with 64 initial command slots and a 65,536-command limit.
     *
     * @param retention native resource lifetime policy (not null)
     */
    public RGICommandList(RGIResourceRetention retention) {
        this(retention, 64, 65_536);
    }

    /**
     * Creates a list with an explicit initial capacity and command limit.
     *
     * @param retention native resource lifetime policy (not null)
     * @param initialCapacity number of slots to preallocate (positive)
     * @param maxCommands maximum commands in one batch (at least initialCapacity)
     */
    public RGICommandList(RGIResourceRetention retention, int initialCapacity, int maxCommands) {
        this(retention, initialCapacity, maxCommands, DEFAULT_UPLOAD_BYTES);
    }

    /**
     * Creates bounded command and upload storage. A zero upload budget disables
     * nonempty uploads. The provider creates an independent scope when supported.
     *
     * @param retention native lifetime policy, optionally supporting recorded writes
     * @param initialCapacity number of command slots to preallocate (positive)
     * @param maxCommands maximum commands per batch (at least initialCapacity)
     * @param maxUploadBytes maximum copied upload bytes per batch (nonnegative)
     */
    public RGICommandList(RGIResourceRetention retention, int initialCapacity,
            int maxCommands, int maxUploadBytes) {
        Objects.requireNonNull(retention, "retention");
        if (initialCapacity < 1 || maxCommands < initialCapacity
                || maxCommands > Integer.MAX_VALUE / PARAMETER_STRIDE || maxUploadBytes < 0) {
            throw new IllegalArgumentException("Invalid command-list capacity");
        }
        if (retention instanceof RGIRecordedResourceRetention) {
            this.retention = Objects.requireNonNull(
                    ((RGIRecordedResourceRetention) retention).openRecordingScope(), "scope");
            if (this.retention == retention) {
                throw new IllegalArgumentException("A command list requires an independent recording scope");
            }
        } else {
            this.retention = retention;
        }
        this.maxCommands = maxCommands;
        this.maxUploadBytes = maxUploadBytes;
        operations = new byte[initialCapacity];
        parameters = new long[initialCapacity * PARAMETER_STRIDE];
        resources = new RGIResource[initialCapacity * RESOURCE_STRIDE];
        vertexCounts = new int[initialCapacity][];
    }

    /**
     * Starts a new batch after construction, discard, or completed execution.
     * Allocates one independent {@link RecordingStatus} ticket per successful
     * begin; ordinary commands still do not allocate individual command objects.
     */
    public synchronized void begin() {
        if (state != State.EMPTY && state != State.EXECUTED && state != State.FAILED) {
            throw new IllegalStateException("Cannot begin while list is " + state);
        }
        RecordingStatus next = new RecordingStatus();
        count = 0;
        uploadBytes = 0;
        resourceCommandsRequired = false;
        deviceCommandsRequired = false;
        renderTargetCommandsRequired = false;
        textureUploadsRequired = false;
        readbacksRequired = false;
        bufferUploadsRequired = false;
        mainFrameBufferSrgbRequired = false;
        profilingQueriesRequired = false;
        resourcePassOpen = false;
        recordingThread = Thread.currentThread();
        recordingStatus = next;
        setState(State.RECORDING);
    }

    /** Seals this batch on its recording thread, publishing its recorded data. */
    public synchronized void seal() {
        requireRecordingThread();
        if (resourcePassOpen) {
            throw new IllegalStateException("End the resource pass before sealing the list");
        }
        recordingThread = null;
        setState(State.SEALED);
    }

    /**
     * Executes a sealed batch once, in recorded order. The caller must own the
     * target's native context. CPU resource holds are released on both success
     * and failure. A partially executed batch cannot be retried. After failure,
     * restore backend state before beginning another batch.
     *
     * @param target the backend command context (not null and not this list)
     */
    public void execute(RGICommandContext target) {
        execute(target, null);
    }

    /**
     * Replays against both command interfaces of one device. Use this overload
     * for lists containing resource commands. Both interfaces must belong to the
     * same device and be called on that device's owner thread. Missing resource
     * support fails before consuming the list, which remains sealed.
     *
     * @param target graphics/compute context (not null and not this list)
     * @param resourceTarget matching resource commands, or null for draw-only lists
     */
    public void execute(RGICommandContext target, RGICommands resourceTarget) {
        Objects.requireNonNull(target, "target");
        if (target == this || resourceTarget == this) {
            throw new IllegalArgumentException("A command list cannot execute into itself");
        }
        synchronized (this) {
            if (state != State.SEALED) {
                throw new IllegalStateException("Cannot execute while list is " + state);
            }
            if (resourceCommandsRequired && (resourceTarget == null
                    || !resourceTarget.RGISupportsResourceCommands())) {
                throw new UnsupportedOperationException("This list requires resource command replay");
            }
            if (deviceCommandsRequired && !(resourceTarget instanceof RGIInterface)) {
                throw new UnsupportedOperationException("Recorded barriers require the device interface");
            }
            if (textureUploadsRequired && !target.RGISupportsTextureUploads()) {
                throw new UnsupportedOperationException("Playback does not support prepared texture uploads");
            }
            if (readbacksRequired && !target.RGISupportsReadbacks()) {
                throw new UnsupportedOperationException("Playback does not support prepared readbacks");
            }
            if (bufferUploadsRequired && !target.RGISupportsBufferUploads()) {
                throw new UnsupportedOperationException("Playback does not support prepared buffer uploads");
            }
            if (renderTargetCommandsRequired && !target.RGISupportsRenderTargetCommands()) {
                throw new UnsupportedOperationException("This list requires render-target command replay");
            }
            if (mainFrameBufferSrgbRequired && !target.RGISupportsMainFrameBufferSrgb()) {
                throw new UnsupportedOperationException("This list requires main framebuffer sRGB command replay");
            }
            if (profilingQueriesRequired && !target.RGISupportsProfilingQueries()) {
                throw new UnsupportedOperationException("This list requires GPU profiling command replay");
            }
            setState(State.EXECUTING);
        }
        Throwable failure = null;
        try {
            for (int command = 0; command < count; command++) {
                executeCommand(target, resourceTarget, command);
            }
        } catch (RuntimeException | Error exception) {
            failure = exception;
            throw exception;
        } finally {
            try {
                releaseResources();
            } catch (RuntimeException | Error exception) {
                if (failure != null && failure != exception) {
                    failure.addSuppressed(exception);
                } else if (failure == null) {
                    failure = exception;
                    throw exception;
                }
            } finally {
                setState(failure == null ? State.EXECUTED : State.FAILED);
            }
        }
    }

    /**
     * Replays all commands through one device on its owner thread. This named
     * entry point avoids ambiguous overloads for drivers implementing both
     * {@code RGIInterface} and {@code RGICommandContext}.
     *
     * @param device the device that owns every recorded resource
     */
    public void executeResources(RGIInterface device) {
        Objects.requireNonNull(device, "device");
        execute(device.RGIGetCommandContext(), device);
    }

    /**
     * Replays with atomic CPU-to-GPU resource protection on the device thread.
     * Resources and a future completion slot are reserved before the first command.
     * Returns null at the finite GPU budget without consuming or releasing this
     * sealed batch. Unsupported retention is rejected before replay. Existing
     * execute methods do not opt in or create additional GPU reservations.
     *
     * <p>The batch must end any resource passes before its completion boundary.
     * After successful replay, reusable CPU command/upload storage may be reclaimed,
     * but referenced GPU versions stay protected until successful native completion
     * retirement. Partial replay or submission failure quarantines the versions,
     * releases CPU holds and marks this list FAILED. Do not retry such a batch.</p>
     *
     * <pre>{@code
     * // 第一步：使用设备 retention 录制并 seal 完整批次。
     * RGICommandList list = new RGICommandList(device.RGIGetResourceRetention());
     * list.begin();
     * // ... complete resource passes and draws ...
     * list.seal();
     * // 第二步：设备线程预留预算；null 时没有发出任何批内命令，可稍后重试。
     * RGIGpuCompletion token = list.tryExecuteTrackedResources(device);
     * // 第三步：成功回放后 CPU 列表可复用，资源版本仍受 GPU 引用保护。
     * // 设备线程有限查询 token，SUCCEEDED 后 RGIRetireGpuCompletion 才归还资源引用。
     * }</pre>
     * @param device the device that owns all recorded resources
     * @return a completion token, or null when the finite submission budget is full
     */
    public RGIGpuCompletion tryExecuteTrackedResources(RGIInterface device) {
        return tryExecuteTrackedResources(device, null);
    }

    /**
     * Replays with a device-owned resolving adapter while retaining the real
     * device identity for GPU reservation, submission and completion. The adapter
     * must issue all native work on this device's owner thread/context; it may not
     * submit to another device. Null uses the device's ordinary command context.
     * Resource commands and barriers still execute on device itself.
     *
     * <pre>{@code
     * // 第一步：用同一 device 的 retention 封存含不可变句柄的列表。
     * // 第二步：设备线程用解析器回放；GPU 持有与 fence 仍归真实 device。
     * RGIGpuCompletion token = list.tryExecuteTrackedResources(device, playback);
     * // 第三步：token == null 是预算背压；列表仍封存，可待较早 GPU use 退休后重试。
     * // 完成查询、退休及异常恢复与单参数入口相同。
     * }</pre>
     * @param device device owning the recorded resources and GPU completion
     * @param playback resolving adapter on the same device, or null
     * @return completion token, or null at the finite GPU budget
     */
    public RGIGpuCompletion tryExecuteTrackedResources(RGIInterface device, RGICommandContext playback) {
        Objects.requireNonNull(device, "device");
        if (!(retention instanceof RGIGpuResourceRetention)) {
            throw new UnsupportedOperationException("This retention policy does not protect GPU submissions");
        }
        RGIGpuResourceRetention gpuRetention = (RGIGpuResourceRetention) retention;
        synchronized (this) {
            if (state != State.SEALED) {
                throw new IllegalStateException("Cannot execute while list is " + state);
            }
            // Guard every device/provider callback, including capability preflight.
            setState(State.EXECUTING);
        }
        RGICommandContext target;
        boolean protectedUse;
        try {
            target = playback != null ? playback : Objects.requireNonNull(device.RGIGetCommandContext(), "context");
            if (target == this) {
                throw new IllegalArgumentException("A command list cannot execute into itself");
            }
            if (resourceCommandsRequired && !device.RGISupportsResourceCommands()) {
                throw new UnsupportedOperationException("This list requires resource command replay");
            }
            if (textureUploadsRequired && !target.RGISupportsTextureUploads()) {
                throw new UnsupportedOperationException("Playback does not support prepared texture uploads");
            }
            if (readbacksRequired && !target.RGISupportsReadbacks()) {
                throw new UnsupportedOperationException("Playback does not support prepared readbacks");
            }
            if (bufferUploadsRequired && !target.RGISupportsBufferUploads()) {
                throw new UnsupportedOperationException("Playback does not support prepared buffer uploads");
            }
            if (renderTargetCommandsRequired && !target.RGISupportsRenderTargetCommands()) {
                throw new UnsupportedOperationException("This list requires render-target command replay");
            }
            if (mainFrameBufferSrgbRequired && !target.RGISupportsMainFrameBufferSrgb()) {
                throw new UnsupportedOperationException("This list requires main framebuffer sRGB command replay");
            }
            if (profilingQueriesRequired && !target.RGISupportsProfilingQueries()) {
                throw new UnsupportedOperationException("This list requires GPU profiling command replay");
            }
            protectedUse = gpuRetention.tryBeginGpuUse(device);
        } catch (RuntimeException | Error problem) {
            setState(State.SEALED);
            throw problem;
        }
        if (!protectedUse) {
            setState(State.SEALED);
            return null;
        }
        Throwable failure = null;
        try {
            for (int command = 0; command < count; command++) {
                executeCommand(target, device, command);
            }
            RGIGpuCompletion completion = Objects.requireNonNull(gpuRetention.submitGpuUse(), "completion");
            if (completion.getStatus() == RGIGpuCompletion.Status.FAILED) {
                throw new IllegalStateException("GPU submission completion failed", completion.getFailure());
            }
            return completion;
        } catch (RuntimeException | Error problem) {
            failure = problem;
            try {
                gpuRetention.failGpuUse(problem);
            } catch (RuntimeException | Error cleanup) {
                if (problem != cleanup) {
                    problem.addSuppressed(cleanup);
                }
            }
            throw problem;
        } finally {
            try {
                releaseResources();
            } catch (RuntimeException | Error cleanup) {
                if (failure == null) {
                    failure = cleanup;
                    throw cleanup;
                } else if (failure != cleanup) {
                    failure.addSuppressed(cleanup);
                }
            } finally {
                setState(failure == null ? State.EXECUTED : State.FAILED);
            }
        }
    }

    /**
     * Cancels a batch and releases its CPU resource holds while retaining reusable
     * storage. A recording batch can only be discarded by its producer. A batch
     * currently executing cannot be discarded. An unexecuted recording's ticket
     * becomes EMPTY (cancelled); an already EXECUTED or FAILED ticket is preserved.
     */
    public synchronized void discard() {
        if (state == State.EXECUTING) {
            throw new IllegalStateException("Cannot discard an executing list");
        }
        if (state == State.RECORDING) {
            requireRecordingThread();
        }
        try {
            releaseResources();
        } finally {
            count = 0;
            uploadBytes = 0;
            resourceCommandsRequired = false;
            deviceCommandsRequired = false;
            renderTargetCommandsRequired = false;
            textureUploadsRequired = false;
            readbacksRequired = false;
            bufferUploadsRequired = false;
            mainFrameBufferSrgbRequired = false;
            profilingQueriesRequired = false;
            resourcePassOpen = false;
            recordingThread = null;
            setState(State.EMPTY);
        }
    }

    /** @return current lifecycle state, safe to query from another thread */
    public State getState() {
        return state;
    }

    /**
     * Returns the ticket from the most recent successful {@link #begin()}, or
     * null before the first begin. Capture it on the producer before publishing
     * a batch and keep that reference for dependency tracking. The reference
     * changes at the next begin, while older tickets retain their terminal state.
     * This getter is safe on any thread; reading it concurrently with begin may
     * observe either recording and is not an ownership handoff.
     *
     * @return the latest recording ticket, or null before the first begin
     */
    public RecordingStatus getRecordingStatus() {
        return recordingStatus;
    }

    private void setState(State next) {
        RecordingStatus current = recordingStatus;
        if (current != null && current.state != State.EMPTY
                && current.state != State.EXECUTED && current.state != State.FAILED) {
            current.state = next;
        }
        state = next;
    }

    /** @return recorded command count; query on the owner thread or after sealing */
    public int getCommandCount() {
        return count;
    }

    /** @return copied upload bytes in this batch; query as for getCommandCount */
    public int getUploadByteCount() {
        return uploadBytes;
    }

    /**
     * Indicates support for the recordable subset, not device capabilities.
     * Creation, readback, destruction and close remain execution-side operations.
     */
    @Override
    public boolean RGISupportsResourceCommands() {
        return true;
    }

    /**
     * Copies the remaining bytes now without changing the source position, limit
     * or mark. Only direct sources are accepted, including read-only sources.
     * This command must be outside a recorded resource pass. Native buffer bounds
     * are checked by the device at replay; the list checks nonnegative offsets,
     * overflow and its upload budget. A failure leaves earlier commands intact.
     */
    @Override
    public void RGIUpdateBufferResource(RGIBuffer buffer, long offset, ByteBuffer data) {
        requireOutsideResourcePass();
        Objects.requireNonNull(buffer, "buffer");
        Objects.requireNonNull(data, "data");
        if (!(retention instanceof RGIRecordedResourceRetention)
                && retention != RGIResourceRetention.callerOwned()) {
            throw new UnsupportedOperationException("The retention policy does not support recorded uploads");
        }
        int bytes = data.remaining();
        if (!data.isDirect() || offset < 0 || offset > Long.MAX_VALUE - bytes) {
            throw new IllegalArgumentException("A direct source and a valid byte range are required");
        }
        if (bytes > maxUploadBytes - uploadBytes) {
            throw new IllegalStateException("Command-list upload budget exceeded: " + maxUploadBytes);
        }
        int parameterOffset = reserve();
        ensureUploadStorage(uploadBytes + bytes);
        copyUpload(data, uploadBytes, bytes);
        retain(count * RESOURCE_STRIDE, buffer);
        parameters[parameterOffset] = offset;
        parameters[parameterOffset + 1] = uploadBytes;
        parameters[parameterOffset + 2] = bytes;
        uploadBytes += bytes;
        appendResourceOperation(UPLOAD_BUFFER);
    }

    @Override
    public void RGIBeginResourcePass(RGIRenderTarget target, float red, float green,
            float blue, float alpha) {
        requireOutsideResourcePass();
        Objects.requireNonNull(target, "target");
        int offset = reserve();
        retain(count * RESOURCE_STRIDE, target);
        parameters[offset] = Float.floatToRawIntBits(red);
        parameters[offset + 1] = Float.floatToRawIntBits(green);
        parameters[offset + 2] = Float.floatToRawIntBits(blue);
        parameters[offset + 3] = Float.floatToRawIntBits(alpha);
        appendResourceOperation(BEGIN_RESOURCE_PASS);
        resourcePassOpen = true;
    }

    @Override
    public void RGIEndResourcePass() {
        requireResourcePass();
        reserve();
        appendResourceOperation(END_RESOURCE_PASS);
        resourcePassOpen = false;
    }

    @Override
    public void RGITransitionResource(RGIRenderTarget target, RGIAccess access) {
        requireOutsideResourcePass();
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(access, "access");
        int offset = reserve();
        retain(count * RESOURCE_STRIDE, target);
        parameters[offset] = access.ordinal();
        appendResourceOperation(TRANSITION);
    }

    /**
     * Records shader-write publication to the neutral consumer domains in
     * {@link RGIBarrier}. It preserves command ordering without waiting for the
     * CPU or replacing image-layout transitions. Use {@link #executeResources}
     * to replay this command through the same device as the draws and dispatches.
     *
     * <pre>{@code
     * // 第一步：录制 compute，再声明下一条绘制读取的数据用途。
     * list.RGIDispatch(groups, 1, 1);
     * list.RGIResourceBarrier(RGIBarrier.VERTEX_BUFFER | RGIBarrier.INDIRECT_COMMAND);
     * // 第二步：录制相应绘制，seal 后交给设备所属线程 executeResources。
     * }</pre>
     *
     * @param domains zero, RGIBarrier.ALL, or a combination of neutral domains
     */
    public void RGIResourceBarrier(int domains) {
        requireRecordingThread();
        int knownDomains = RGIBarrier.FRAMEBUFFER | RGIBarrier.SAMPLED_TEXTURE
                | RGIBarrier.STORAGE_IMAGE | RGIBarrier.STORAGE_BUFFER
                | RGIBarrier.VERTEX_BUFFER | RGIBarrier.INDEX_BUFFER
                | RGIBarrier.UNIFORM_BUFFER | RGIBarrier.INDIRECT_COMMAND
                | RGIBarrier.TEXTURE_TRANSFER | RGIBarrier.BUFFER_TRANSFER;
        if (domains != RGIBarrier.ALL && (domains & ~knownDomains) != 0) {
            throw new IllegalArgumentException("Unknown resource barrier domain");
        }
        if (domains == 0) {
            return;
        }
        int offset = reserve();
        parameters[offset] = domains;
        appendResourceOperation(RESOURCE_BARRIER);
        deviceCommandsRequired = true;
    }

    @Override
    public void RGIBindPipelineResource(RGIPipeline pipeline) {
        requireResourcePass();
        appendResource(RESOURCE_PIPELINE, Objects.requireNonNull(pipeline, "pipeline"));
    }

    @Override
    public void RGIBindTextureResource(RGITexture texture) {
        requireResourcePass();
        appendResource(RESOURCE_TEXTURE, Objects.requireNonNull(texture, "texture"));
    }

    @Override
    public void RGIBindVertexBufferResource(RGIBuffer buffer, long byteOffset) {
        requireResourcePass();
        Objects.requireNonNull(buffer, "buffer");
        if (byteOffset < 0) {
            throw new IllegalArgumentException("Negative vertex-buffer offset");
        }
        int offset = reserve();
        retain(count * RESOURCE_STRIDE, buffer);
        parameters[offset] = byteOffset;
        appendResourceOperation(RESOURCE_VERTEX);
    }

    @Override
    public void RGIBindIndexBufferResource(RGIBuffer buffer, long byteOffset, RGIIndexType type) {
        requireResourcePass();
        Objects.requireNonNull(buffer, "buffer");
        Objects.requireNonNull(type, "type");
        if (byteOffset < 0 || byteOffset % type.byteSize != 0) {
            throw new IllegalArgumentException("Invalid index-buffer offset");
        }
        int offset = reserve();
        retain(count * RESOURCE_STRIDE, buffer);
        parameters[offset] = byteOffset;
        parameters[offset + 1] = type.ordinal();
        appendResourceOperation(RESOURCE_INDEX);
    }

    @Override
    public void RGIDrawIndexedResource(int indexCount, int instanceCount, int firstIndex,
            int baseVertex, int firstInstance) {
        requireResourcePass();
        int offset = reserve();
        parameters[offset] = indexCount;
        parameters[offset + 1] = instanceCount;
        parameters[offset + 2] = firstIndex;
        parameters[offset + 3] = baseVertex;
        parameters[offset + 4] = firstInstance;
        appendResourceOperation(RESOURCE_DRAW);
    }

    @Override
    public void RGISubmitResourceCommands() {
        requireOutsideResourcePass();
        reserve();
        appendResourceOperation(SUBMIT);
    }

    @Override
    public void RGIWaitResourceCommands() {
        requireOutsideResourcePass();
        reserve();
        appendResourceOperation(WAIT);
    }

    @Override
    public RGIBuffer RGICreateBufferResource(RGIBuffer.Descriptor descriptor, ByteBuffer data) {
        throw executionSideOnly();
    }

    @Override
    public RGITexture RGICreateTextureResource(RGITexture.Descriptor descriptor, ByteBuffer data) {
        throw executionSideOnly();
    }

    @Override
    public RGIRenderTarget RGICreateRenderTargetResource(RGIRenderTarget.Descriptor descriptor) {
        throw executionSideOnly();
    }

    @Override
    public RGIPipeline RGICreatePipelineResource(RGIPipeline.Descriptor descriptor) {
        throw executionSideOnly();
    }

    @Override
    public void RGIReadRenderTargetResource(RGIRenderTarget target, ByteBuffer destination) {
        throw executionSideOnly();
    }

    @Override
    public void RGIDestroyResource(RGIResource resource) {
        throw executionSideOnly();
    }

    @Override
    public void RGICloseResourceCommands() {
        throw executionSideOnly();
    }

    private UnsupportedOperationException executionSideOnly() {
        return new UnsupportedOperationException(
                "Resource creation, readback, destruction and close must run directly on the device thread");
    }

    private void requireResourcePass() {
        requireRecordingThread();
        if (!resourcePassOpen) {
            throw new IllegalStateException("Begin a resource pass in this list first");
        }
    }

    private void requireOutsideResourcePass() {
        requireRecordingThread();
        if (resourcePassOpen) {
            throw new IllegalStateException("End the resource pass before this command");
        }
    }

    private void appendResourceOperation(byte operation) {
        operations[count++] = operation;
        resourceCommandsRequired = true;
    }

    private void ensureUploadStorage(int required) {
        if (uploadStorage == null || uploadStorage.capacity() < required) {
            int previousCapacity = uploadStorage == null ? 0 : uploadStorage.capacity();
            int capacity = (int) Math.min(maxUploadBytes,
                    Math.max(required, Math.max(4096L, (long) previousCapacity * 2)));
            ByteBuffer grown = ByteBuffer.allocateDirect(capacity);
            if (uploadStorage != null) {
                uploadStorage.clear();
                uploadStorage.limit(uploadBytes);
                grown.put(uploadStorage);
            }
            ByteBuffer view = grown.asReadOnlyBuffer();
            uploadStorage = grown;
            uploadView = view;
        }
        uploadStorage.clear();
    }

    private void copyUpload(ByteBuffer source, int destination, int bytes) {
        // Absolute access preserves the caller's position, limit and mark, without
        // creating a temporary buffer view for each upload. Match byte order so
        // word copies preserve the raw bytes for either source endianness.
        uploadStorage.order(source.order());
        int sourcePosition = source.position();
        int copied = 0;
        for (; copied <= bytes - Long.BYTES; copied += Long.BYTES) {
            uploadStorage.putLong(destination + copied, source.getLong(sourcePosition + copied));
        }
        for (; copied < bytes; copied++) {
            uploadStorage.put(destination + copied, source.get(sourcePosition + copied));
        }
    }

    @Override
    public void RGISetGraphicsPipeline(RGIGraphicsPipeline pipeline) {
        appendResource(PIPELINE, Objects.requireNonNull(pipeline, "pipeline"));
    }

    @Override
    public boolean RGISupportsTextureUploads() {
        return true;
    }

    @Override
    public boolean RGISupportsReadbacks() {
        return true;
    }

    @Override
    public boolean RGISupportsBufferUploads() {
        return true;
    }

    @Override
    public void RGIUploadBuffer(RGIBufferUpload upload) {
        requireOutsideResourcePass();
        Objects.requireNonNull(upload, "upload");
        reserve();
        retain(count * RESOURCE_STRIDE, upload);
        operations[count++] = BUFFER_UPLOAD;
        bufferUploadsRequired = true;
    }

    @Override
    public void RGIReadback(RGIReadback request) {
        requireOutsideResourcePass();
        Objects.requireNonNull(request, "request");
        reserve();
        retain(count * RESOURCE_STRIDE, request);
        operations[count++] = READBACK;
        readbacksRequired = true;
    }

    @Override
    public void RGIUploadTexture(RGITextureUpload upload) {
        requireOutsideResourcePass();
        Objects.requireNonNull(upload, "upload");
        reserve();
        retain(count * RESOURCE_STRIDE, upload);
        operations[count++] = TEXTURE_UPLOAD;
        textureUploadsRequired = true;
    }

    /** Indicates recording support; device support is checked before replay. */
    @Override
    public boolean RGISupportsProfilingQueries() {
        return true;
    }

    @Override
    public void RGIBeginProfilingQuery(RGIProfilingQuery query) {
        recordProfilingQuery(query, BEGIN_PROFILING);
    }

    @Override
    public void RGIEndProfilingQuery(RGIProfilingQuery query) {
        recordProfilingQuery(query, END_PROFILING);
    }

    private void recordProfilingQuery(RGIProfilingQuery query, byte operation) {
        Objects.requireNonNull(query, "query");
        reserve();
        retain(count * RESOURCE_STRIDE, query);
        operations[count++] = operation;
        profilingQueriesRequired = true;
    }

    /** Indicates recording support; device support is checked before replay. */
    @Override
    public boolean RGISupportsMainFrameBufferSrgb() {
        return true;
    }

    @Override
    public void RGISetMainFrameBufferSrgb(RGIRenderTarget outputEpoch, boolean enabled) {
        requireOutsideResourcePass();
        Objects.requireNonNull(outputEpoch, "outputEpoch");
        int offset = reserve();
        retain(count * RESOURCE_STRIDE, outputEpoch);
        parameters[offset] = enabled ? 1 : 0;
        operations[count++] = MAIN_FRAMEBUFFER_SRGB;
        mainFrameBufferSrgbRequired = true;
    }

    /** Indicates recording support; device support is checked before replay. */
    @Override
    public boolean RGISupportsRenderTargetCommands() {
        return true;
    }

    /** Target commands are separate from, and cannot nest inside, resource passes. */
    @Override
    public void RGISetRenderTarget(RGIRenderTarget target) {
        requireOutsideResourcePass();
        reserve();
        retain(count * RESOURCE_STRIDE, target);
        operations[count++] = RENDER_TARGET;
        renderTargetCommandsRequired = true;
    }

    @Override
    public void RGISetScissor(boolean enabled, int x, int y, int width, int height) {
        requireOutsideResourcePass();
        checkScissorSize(width, height);
        int offset = reserve();
        parameters[offset] = enabled ? 1 : 0;
        parameters[offset + 1] = packInts(x, y);
        parameters[offset + 2] = packInts(width, height);
        operations[count++] = SCISSOR;
        renderTargetCommandsRequired = true;
    }

    @Override
    public void RGIClearAttachments(int mask, float red, float green, float blue, float alpha,
            boolean scissor, int x, int y, int width, int height) {
        requireOutsideResourcePass();
        checkScissorSize(width, height);
        if ((mask & ~(COLOR_ATTACHMENT | DEPTH_ATTACHMENT | STENCIL_ATTACHMENT)) != 0
                || !Float.isFinite(red) || !Float.isFinite(green) || !Float.isFinite(blue) || !Float.isFinite(alpha)) {
            throw new IllegalArgumentException("Invalid attachment mask or non-finite clear color");
        }
        int offset = reserve();
        parameters[offset] = mask | (scissor ? 8 : 0);
        parameters[offset + 1] = packInts(Float.floatToRawIntBits(red), Float.floatToRawIntBits(green));
        parameters[offset + 2] = packInts(Float.floatToRawIntBits(blue), Float.floatToRawIntBits(alpha));
        parameters[offset + 3] = packInts(x, y);
        parameters[offset + 4] = packInts(width, height);
        operations[count++] = CLEAR_ATTACHMENTS;
        renderTargetCommandsRequired = true;
    }

    @Override
    public void RGICopyRenderTarget(RGIRenderTarget source, RGIRenderTarget destination,
            int sx0, int sy0, int sx1, int sy1, int dx0, int dy0, int dx1, int dy1, int mask) {
        requireOutsideResourcePass();
        if ((mask & ~(COLOR_ATTACHMENT | DEPTH_ATTACHMENT)) != 0) {
            throw new IllegalArgumentException("Copy supports color and depth attachments");
        }
        int offset = reserve();
        int resourceOffset = count * RESOURCE_STRIDE;
        try {
            retain(resourceOffset, source);
            retain(resourceOffset + 1, destination);
        } catch (RuntimeException | Error failure) {
            try {
                releaseResources(resourceOffset, resourceOffset + RESOURCE_STRIDE);
            } catch (RuntimeException | Error cleanup) {
                if (failure != cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
        parameters[offset] = packInts(sx0, sy0);
        parameters[offset + 1] = packInts(sx1, sy1);
        parameters[offset + 2] = packInts(dx0, dy0);
        parameters[offset + 3] = packInts(dx1, dy1);
        parameters[offset + 4] = mask;
        operations[count++] = COPY_RENDER_TARGET;
        renderTargetCommandsRequired = true;
    }

    private static void checkScissorSize(int width, int height) {
        if (width < 0 || height < 0) {
            throw new IllegalArgumentException("Scissor dimensions must be nonnegative");
        }
    }

    private static long packInts(int high, int low) {
        return ((long) high << 32) | (low & 0xffffffffL);
    }

    private static int highInt(long pair) {
        return (int) (pair >>> 32);
    }

    @Override
    public void RGISetShaderBindings(RGIShaderBindings bindings) {
        appendResource(BINDINGS, bindings);
    }

    @Override
    public void RGISetVertexInput(RGIVertexInput input) {
        appendResource(VERTEX_INPUT, Objects.requireNonNull(input, "input"));
    }

    @Override
    public void RGIDrawPrimitive(int firstVertex, int vertexCount, int instanceCount) {
        int offset = reserve();
        parameters[offset] = firstVertex;
        parameters[offset + 1] = vertexCount;
        parameters[offset + 2] = instanceCount;
        operations[count++] = DRAW;
    }

    @Override
    public void RGIDrawIndexedPrimitive(int firstIndex, int indexCount, int baseVertex,
            int instanceCount, int firstInstance, int maxVertex) {
        int offset = reserve();
        parameters[offset] = firstIndex;
        parameters[offset + 1] = indexCount;
        parameters[offset + 2] = baseVertex;
        parameters[offset + 3] = instanceCount;
        parameters[offset + 4] = firstInstance;
        parameters[offset + 5] = maxVertex;
        operations[count++] = DRAW_INDEXED;
    }

    @Override
    public void RGIDrawIndexedIndirect(RGIBuffer commands, long byteOffset, int drawCount,
            RGIBuffer countBuffer, long countOffset, RGIBuffer statisticsSource,
            int[] sourceVertexCounts, int maxVertex) {
        Objects.requireNonNull(commands, "commands");
        int offset = reserve();
        if (sourceVertexCounts == null) {
            vertexCounts[count] = null;
        } else {
            int[] snapshot = vertexCounts[count];
            if (snapshot == null || snapshot.length != sourceVertexCounts.length) {
                snapshot = new int[sourceVertexCounts.length];
                vertexCounts[count] = snapshot;
            }
            System.arraycopy(sourceVertexCounts, 0, snapshot, 0, snapshot.length);
        }
        int resourceOffset = count * RESOURCE_STRIDE;
        try {
            retain(resourceOffset, commands);
            retain(resourceOffset + 1, countBuffer);
            retain(resourceOffset + 2, statisticsSource);
        } catch (RuntimeException | Error failure) {
            try {
                releaseResources(resourceOffset, resourceOffset + RESOURCE_STRIDE);
            } catch (RuntimeException | Error cleanup) {
                if (failure != cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
        parameters[offset] = byteOffset;
        parameters[offset + 1] = drawCount;
        parameters[offset + 2] = countOffset;
        parameters[offset + 3] = maxVertex;
        operations[count++] = DRAW_INDIRECT;
    }

    @Override
    public void RGIDispatch(int x, int y, int z) {
        int offset = reserve();
        parameters[offset] = x;
        parameters[offset + 1] = y;
        parameters[offset + 2] = z;
        operations[count++] = DISPATCH;
    }

    private void appendResource(byte operation, RGIResource resource) {
        reserve();
        retain(count * RESOURCE_STRIDE, resource);
        operations[count++] = operation;
        if (operation >= BEGIN_RESOURCE_PASS) {
            resourceCommandsRequired = true;
        }
    }

    private void retain(int slot, RGIResource resource) {
        if (resource != null) {
            retention.retain(resource);
            resources[slot] = resource;
        }
    }

    private int reserve() {
        requireRecordingThread();
        if (count == maxCommands) {
            throw new IllegalStateException("Command-list limit reached: " + maxCommands);
        }
        if (count == operations.length) {
            int capacity = (int) Math.min(maxCommands, (long) operations.length * 2);
            byte[] grownOperations = Arrays.copyOf(operations, capacity);
            long[] grownParameters = Arrays.copyOf(parameters, capacity * PARAMETER_STRIDE);
            RGIResource[] grownResources = Arrays.copyOf(resources, capacity * RESOURCE_STRIDE);
            int[][] grownCounts = Arrays.copyOf(vertexCounts, capacity);
            operations = grownOperations;
            parameters = grownParameters;
            resources = grownResources;
            vertexCounts = grownCounts;
        }
        return count * PARAMETER_STRIDE;
    }

    private void requireRecordingThread() {
        if (state != State.RECORDING || recordingThread != Thread.currentThread()) {
            throw new IllegalStateException("Commands require the active recording thread");
        }
    }

    private void executeCommand(RGICommandContext target, RGICommands resourceTarget, int command) {
        int offset = command * PARAMETER_STRIDE;
        int resourceOffset = command * RESOURCE_STRIDE;
        switch (operations[command]) {
            case BEGIN_PROFILING:
                target.RGIBeginProfilingQuery((RGIProfilingQuery) resources[resourceOffset]);
                break;
            case END_PROFILING:
                target.RGIEndProfilingQuery((RGIProfilingQuery) resources[resourceOffset]);
                break;
            case MAIN_FRAMEBUFFER_SRGB:
                target.RGISetMainFrameBufferSrgb((RGIRenderTarget) resources[resourceOffset], parameters[offset] != 0);
                break;
            case BUFFER_UPLOAD:
                target.RGIUploadBuffer((RGIBufferUpload) resources[resourceOffset]);
                break;
            case READBACK:
                target.RGIReadback((RGIReadback) resources[resourceOffset]);
                break;
            case TEXTURE_UPLOAD:
                target.RGIUploadTexture((RGITextureUpload) resources[resourceOffset]);
                break;
            case RENDER_TARGET:
                target.RGISetRenderTarget((RGIRenderTarget) resources[resourceOffset]);
                break;
            case SCISSOR:
                target.RGISetScissor(parameters[offset] != 0,
                        highInt(parameters[offset + 1]), (int) parameters[offset + 1],
                        highInt(parameters[offset + 2]), (int) parameters[offset + 2]);
                break;
            case CLEAR_ATTACHMENTS:
                target.RGIClearAttachments((int) parameters[offset] & 7,
                        Float.intBitsToFloat(highInt(parameters[offset + 1])),
                        Float.intBitsToFloat((int) parameters[offset + 1]),
                        Float.intBitsToFloat(highInt(parameters[offset + 2])),
                        Float.intBitsToFloat((int) parameters[offset + 2]),
                        (parameters[offset] & 8) != 0,
                        highInt(parameters[offset + 3]), (int) parameters[offset + 3],
                        highInt(parameters[offset + 4]), (int) parameters[offset + 4]);
                break;
            case COPY_RENDER_TARGET:
                target.RGICopyRenderTarget((RGIRenderTarget) resources[resourceOffset],
                        (RGIRenderTarget) resources[resourceOffset + 1],
                        highInt(parameters[offset]), (int) parameters[offset],
                        highInt(parameters[offset + 1]), (int) parameters[offset + 1],
                        highInt(parameters[offset + 2]), (int) parameters[offset + 2],
                        highInt(parameters[offset + 3]), (int) parameters[offset + 3], (int) parameters[offset + 4]);
                break;
            case PIPELINE:
                target.RGISetGraphicsPipeline((RGIGraphicsPipeline) resources[resourceOffset]);
                break;
            case BINDINGS:
                target.RGISetShaderBindings((RGIShaderBindings) resources[resourceOffset]);
                break;
            case VERTEX_INPUT:
                target.RGISetVertexInput((RGIVertexInput) resources[resourceOffset]);
                break;
            case DRAW:
                target.RGIDrawPrimitive((int) parameters[offset], (int) parameters[offset + 1],
                        (int) parameters[offset + 2]);
                break;
            case DRAW_INDEXED:
                target.RGIDrawIndexedPrimitive((int) parameters[offset], (int) parameters[offset + 1],
                        (int) parameters[offset + 2], (int) parameters[offset + 3],
                        (int) parameters[offset + 4], (int) parameters[offset + 5]);
                break;
            case DRAW_INDIRECT:
                target.RGIDrawIndexedIndirect((RGIBuffer) resources[resourceOffset], parameters[offset],
                        (int) parameters[offset + 1], (RGIBuffer) resources[resourceOffset + 1],
                        parameters[offset + 2], (RGIBuffer) resources[resourceOffset + 2],
                        vertexCounts[command], (int) parameters[offset + 3]);
                break;
            case DISPATCH:
                target.RGIDispatch((int) parameters[offset], (int) parameters[offset + 1],
                        (int) parameters[offset + 2]);
                break;
            case BEGIN_RESOURCE_PASS:
                resourceTarget.RGIBeginResourcePass((RGIRenderTarget) resources[resourceOffset],
                        Float.intBitsToFloat((int) parameters[offset]),
                        Float.intBitsToFloat((int) parameters[offset + 1]),
                        Float.intBitsToFloat((int) parameters[offset + 2]),
                        Float.intBitsToFloat((int) parameters[offset + 3]));
                break;
            case END_RESOURCE_PASS:
                resourceTarget.RGIEndResourcePass();
                break;
            case TRANSITION:
                resourceTarget.RGITransitionResource((RGIRenderTarget) resources[resourceOffset],
                        ACCESS_VALUES[(int) parameters[offset]]);
                break;
            case RESOURCE_PIPELINE:
                resourceTarget.RGIBindPipelineResource((RGIPipeline) resources[resourceOffset]);
                break;
            case RESOURCE_TEXTURE:
                resourceTarget.RGIBindTextureResource((RGITexture) resources[resourceOffset]);
                break;
            case RESOURCE_VERTEX:
                resourceTarget.RGIBindVertexBufferResource((RGIBuffer) resources[resourceOffset],
                        parameters[offset]);
                break;
            case RESOURCE_INDEX:
                resourceTarget.RGIBindIndexBufferResource((RGIBuffer) resources[resourceOffset],
                        parameters[offset], INDEX_TYPES[(int) parameters[offset + 1]]);
                break;
            case RESOURCE_DRAW:
                resourceTarget.RGIDrawIndexedResource((int) parameters[offset],
                        (int) parameters[offset + 1], (int) parameters[offset + 2],
                        (int) parameters[offset + 3], (int) parameters[offset + 4]);
                break;
            case SUBMIT:
                resourceTarget.RGISubmitResourceCommands();
                break;
            case WAIT:
                resourceTarget.RGIWaitResourceCommands();
                break;
            case UPLOAD_BUFFER:
                uploadView.clear();
                uploadView.position((int) parameters[offset + 1]);
                uploadView.limit((int) (parameters[offset + 1] + parameters[offset + 2]));
                RGIBuffer buffer = (RGIBuffer) resources[resourceOffset];
                if (retention instanceof RGIRecordedResourceRetention) {
                    ((RGIRecordedResourceRetention) retention).updateBuffer(
                            resourceTarget, buffer, parameters[offset], uploadView);
                } else {
                    resourceTarget.RGIUpdateBufferResource(buffer, parameters[offset], uploadView);
                }
                break;
            case RESOURCE_BARRIER:
                ((RGIInterface) resourceTarget).RGIResourceBarrier((int) parameters[offset]);
                break;
            default:
                throw new IllegalStateException("Invalid recorded command");
        }
    }

    private void releaseResources() {
        if (retention instanceof RGIRecordedResourceRetention
                && ((RGIRecordedResourceRetention) retention).tryReleaseRecordingScope()) {
            Arrays.fill(resources, 0, count * RESOURCE_STRIDE, null);
            return;
        }
        releaseResources(0, count * RESOURCE_STRIDE);
    }

    private void releaseResources(int from, int to) {
        Throwable failure = null;
        for (int slot = from; slot < to; slot++) {
            RGIResource resource = resources[slot];
            resources[slot] = null;
            if (resource != null) {
                try {
                    retention.release(resource);
                } catch (RuntimeException | Error exception) {
                    if (failure == null) {
                        failure = exception;
                    } else if (failure != exception) {
                        failure.addSuppressed(exception);
                    }
                }
            }
        }
        if (failure instanceof RuntimeException) {
            throw (RuntimeException) failure;
        }
        if (failure instanceof Error) {
            throw (Error) failure;
        }
    }
}
