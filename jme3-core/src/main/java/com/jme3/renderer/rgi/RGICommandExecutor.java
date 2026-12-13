/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 *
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
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Bounded, single-producer/single-consumer ownership transfer for recorded RGI
 * commands. The consumer pumps this queue on an existing device/context thread;
 * this class never creates a thread, moves a native context, runs arbitrary Java
 * tasks, or changes the engine's direct-rendering default.
 *
 * <p>Each acquired {@link Batch} has its own one-use handle. Command-list storage
 * is pooled, but one handle is allocated per acquisition: this is not a
 * zero-allocation queue. The capacity includes recording, queued, executing and
 * completed batches until the producer explicitly recycles them. It bounds CPU
 * batches, not GPU frames in flight. GPU completion, resource-version selection,
 * native deletion, presentation and context recovery remain device/host duties.
 * The per-list upload budget does not bound indirect statistics arrays.</p>
 *
 * <p>Only the designated producer records, submits, cancels and recycles. Only
 * the designated consumer pumps. Backend calls and retention callbacks run
 * outside the queue monitor. A failed replay poisons the executor, cancels later
 * queued batches and exposes the original failure. It is never retried. The
 * producer must cancel any still-recording batch and recycle terminal handles;
 * recover the backend before creating another executor. Retention must support
 * producer/consumer release as specified by {@link RGIResourceRetention}.</p>
 *
 * <p>Retention callbacks must not reenter recording or producer lifecycle methods
 * while a command is being recorded. Such reentry is rejected before mutating
 * storage, including close/cancel/submit from within retain. Status queries are
 * allowed. The guard does not hold a lock across the callback.</p>
 *
 * <p>{@link #close()} requests graceful drain and cancels unsubmitted recording
 * batches on the producer. Continue pumping already submitted batches, then
 * await drain and recycle their handles. Close never closes the device or waits
 * for the GPU. Closing requires the producer; pumping and aborting require the
 * consumer. Same-thread mode is allowed for development, but blocking waits for
 * work that only that same thread can execute are rejected.</p>
 *
 * <pre>{@code
 * // 第一步：在宿主建立设备线程后传入明确的两端线程和设备接口。
 * // 下列 context/retention 应先在设备线程取得，再安全发布给准备线程。
 * RGICommandExecutor executor = new RGICommandExecutor(
 *         gameThread, rgiThread, context, device, retention, 2);
 *
 * // 第二步：准备线程取得批次，只通过 Batch 录制稳定的 RGI 参数。
 * RGICommandExecutor.Batch batch = executor.tryAcquire();
 * if (batch == null) {
 *     // 先等待并 recycle 前一个批次；不要无限追加未回收的批次。
 *     throw new IllegalStateException("Recycle a completed batch first");
 * }
 * batch.RGISetGraphicsPipeline(pipeline);
 * batch.RGISetShaderBindings(bindings);
 * batch.RGISetVertexInput(input);
 * batch.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
 * executor.submit(batch);
 *
 * // 第三步：设备所属线程在现有上下文中消费；不在这里运行 FrameGraph 回调。
 * executor.pump(2); // 此行运行在 rgiThread，示例按职责分段。
 *
 * // 第四步：准备线程等待 CPU 消费完成并回收；这不是 GPU fence。
 * if (!executor.awaitCompletion(batch, 1, TimeUnit.SECONDS)) {
 *     throw new IllegalStateException("Consumer did not finish in time");
 * }
 * executor.throwIfFailed();
 * executor.recycle(batch);
 *
 * // 第五步：准备线程关闭入口，设备线程继续 pump，准备线程等待排空。
 * executor.close();
 * // 宿主继续在 rgiThread 调用 pump，直到 executor.isDrained()。
 * if (!executor.awaitDrained(1, TimeUnit.SECONDS)) {
 *     throw new IllegalStateException("Keep the device thread alive until drained");
 * }
 * // 回收所有终态句柄，然后设备线程按其 API 等待 GPU 并销毁资源/上下文。
 * // 取消后恢复 direct 模式须由宿主处理；本类不会切换 Bypass。
 * }</pre>
 */
public final class RGICommandExecutor implements AutoCloseable {
    /** A terminal state remains unchanged even after the handle is recycled. */
    public enum State {
        RECORDING, QUEUED, EXECUTING, CANCELLING, SUCCEEDED, CANCELLED, FAILED
    }

    /** Immutable command-storage budgets; upload arenas grow on demand. */
    public static final class Limits {
        private final int batches;
        private final int initialCommands;
        private final int maxCommands;
        private final int maxUploadBytes;

        /** Uses 64 initial slots, 65,536 commands and 16 MiB uploads per batch. */
        public Limits(int batches) {
            this(batches, 64, 65_536, 16 * 1024 * 1024);
        }

        /**
         * @param batches maximum outstanding CPU batches, positive
         * @param initialCommands initial command capacity per list, positive
         * @param maxCommands maximum commands per list, at least initialCommands
         * @param maxUploadBytes copied upload budget per list, nonnegative
         */
        public Limits(int batches, int initialCommands, int maxCommands, int maxUploadBytes) {
            if (batches < 1 || initialCommands < 1 || maxCommands < initialCommands
                    || maxCommands > Integer.MAX_VALUE / 6 || maxUploadBytes < 0) {
                throw new IllegalArgumentException("Invalid executor storage limits");
            }
            this.batches = batches;
            this.initialCommands = initialCommands;
            this.maxCommands = maxCommands;
            this.maxUploadBytes = maxUploadBytes;
        }
    }

    private static final class Slot {
        final RGICommandList commands;
        Batch batch;

        Slot(RGICommandList commands) {
            this.commands = commands;
        }
    }

    private final Object monitor = new Object();
    private final Thread producer;
    private final Thread consumer;
    private final RGICommandContext target;
    private final RGICommands resourceTarget;
    private final Slot[] slots;
    private final ArrayDeque<Slot> available;
    private final ArrayDeque<Batch> queued;
    private Batch executing;
    private int cancelling;
    private long nextSequence;
    private boolean recordingCommand;
    private volatile boolean closed;
    private volatile Throwable failure;

    /**
     * Creates bounded storage using the default per-list budgets.
     * Both target interfaces must belong to the same device, whose native context
     * is already owned by consumer. No target methods are invoked here.
     *
     * @param producer recording/recycling thread, not null
     * @param consumer native execution thread, not null
     * @param target native draw/dispatch target, not a recorder
     * @param resourceTarget matching resource target, or null for draw-only batches
     * @param retention policy preserving each recorded resource version
     * @param batches maximum outstanding CPU batches, positive
     */
    public RGICommandExecutor(Thread producer, Thread consumer, RGICommandContext target,
            RGICommands resourceTarget, RGIResourceRetention retention, int batches) {
        this(producer, consumer, target, resourceTarget, retention, new Limits(batches));
    }

    /** Creates storage with explicit limits; all other rules match the shorter constructor. */
    public RGICommandExecutor(Thread producer, Thread consumer, RGICommandContext target,
            RGICommands resourceTarget, RGIResourceRetention retention, Limits limits) {
        this.producer = Objects.requireNonNull(producer, "producer");
        this.consumer = Objects.requireNonNull(consumer, "consumer");
        this.target = Objects.requireNonNull(target, "target");
        Objects.requireNonNull(retention, "retention");
        Objects.requireNonNull(limits, "limits");
        if (target instanceof RGICommandList || target instanceof Batch
                || resourceTarget instanceof RGICommandList || resourceTarget instanceof Batch) {
            throw new IllegalArgumentException("An executor requires native targets, not recorders");
        }
        this.resourceTarget = resourceTarget;
        slots = new Slot[limits.batches];
        available = new ArrayDeque<>(limits.batches);
        queued = new ArrayDeque<>(limits.batches);
        for (int index = 0; index < limits.batches; index++) {
            Slot slot = new Slot(new RGICommandList(retention, limits.initialCommands,
                    limits.maxCommands, limits.maxUploadBytes));
            slots[index] = slot;
            available.addLast(slot);
        }
    }

    /** Returns a recording handle, or null at capacity. Only the producer may call this. */
    public Batch tryAcquire() {
        requireProducer();
        Slot slot;
        Batch batch;
        synchronized (monitor) {
            requireAccepting();
            slot = available.peekFirst();
            if (slot == null) {
                return null;
            }
            batch = new Batch(this, slot, ++nextSequence);
            available.removeFirst();
            slot.batch = batch;
        }
        slot.commands.begin();
        return batch;
    }

    /** Seals and publishes a recording batch in FIFO order on the producer thread. */
    public void submit(Batch batch) {
        requireProducer();
        requireBatch(batch);
        synchronized (monitor) {
            requireAccepting();
            requireState(batch, State.RECORDING);
        }
        batch.slot.commands.seal();
        synchronized (monitor) {
            // Consumer failure can occur while the producer seals. Keep this
            // batch producer-owned so cancel() can discard its sealed storage.
            requireAccepting();
            batch.state = State.QUEUED;
            queued.addLast(batch);
            monitor.notifyAll();
        }
    }

    /** Cancels an unsubmitted producer-owned batch, releasing its CPU holds. */
    public void cancel(Batch batch) {
        requireProducer();
        requireBatch(batch);
        synchronized (monitor) {
            requireState(batch, State.RECORDING);
            markCancelling(batch);
        }
        Throwable problem = discardBatch(batch, null);
        if (problem != null) {
            cancelAfterFailure(problem);
            rethrow(problem);
        }
    }

    /**
     * Returns terminal storage to the pool on the producer. The old handle keeps
     * its own terminal state/failure and can never record or submit again.
     */
    public void recycle(Batch batch) {
        requireProducer();
        requireBatch(batch);
        synchronized (monitor) {
            if (!isTerminal(batch.state) || batch.recycled) {
                throw new IllegalStateException("Recycle requires an unrecycled terminal batch");
            }
            Slot slot = batch.slot;
            slot.batch = null;
            batch.slot = null;
            batch.recycled = true;
            available.addLast(slot);
            monitor.notifyAll();
        }
    }

    /**
     * Executes at most one submitted batch on the consumer. Returns false if
     * empty. On failure, cancels later queued batches and rethrows the original
     * exception/error. This call does not implicitly submit or wait for the GPU.
     */
    public boolean pumpOnce() {
        requireConsumer();
        Batch batch;
        synchronized (monitor) {
            if (executing != null) {
                throw new IllegalStateException("Recursive pumping is not allowed");
            }
            throwIfFailed();
            batch = queued.pollFirst();
            if (batch == null) {
                return false;
            }
            executing = batch;
            batch.state = State.EXECUTING;
        }
        Throwable problem = null;
        try {
            batch.slot.commands.execute(target, resourceTarget);
        } catch (RuntimeException | Error exception) {
            problem = exception;
            // Preflight rejection leaves a list sealed and still holding resources.
            if (batch.slot.commands.getState() == RGICommandList.State.SEALED) {
                try {
                    batch.slot.commands.discard();
                } catch (RuntimeException | Error cleanup) {
                    addSuppressed(problem, cleanup);
                }
            }
        }
        synchronized (monitor) {
            batch.failure = problem;
            batch.state = problem == null ? State.SUCCEEDED : State.FAILED;
            executing = null;
            if (problem != null) {
                rememberFailure(problem);
            }
            monitor.notifyAll();
        }
        if (problem != null) {
            cancelAfterFailure(problem);
            rethrow(problem);
        }
        return true;
    }

    /** Pumps up to maxBatches available batches, with no idle waiting. */
    public int pump(int maxBatches) {
        requireConsumer();
        if (maxBatches < 1) {
            throw new IllegalArgumentException("maxBatches must be positive");
        }
        int completed = 0;
        while (completed < maxBatches && pumpOnce()) {
            completed++;
        }
        return completed;
    }

    /**
     * Waits for queued CPU work on the consumer without executing it. Returns
     * false on timeout or a closed, empty queue. Submission, close and failure
     * wake this wait; failure is thrown through throwIfFailed(). Hosts with an
     * event/presentation loop may instead call pump without waiting. Do not block
     * such a host past its own event deadlines. Same-thread idle waits are rejected.
     */
    public boolean awaitWork(long timeout, TimeUnit unit) throws InterruptedException {
        requireConsumer();
        long remaining = timeoutNanos(timeout, unit);
        synchronized (monitor) {
            if (executing != null) {
                throw new IllegalStateException("Cannot await work recursively during execution");
            }
            throwIfFailed();
            while (queued.isEmpty()) {
                if (closed || remaining <= 0) {
                    return false;
                }
                requireCanWait();
                remaining = waitNanos(remaining);
                throwIfFailed();
            }
            return true;
        }
    }

    /**
     * Stops consumption after host-detected context/device loss. Consumer only;
     * cannot interrupt an executing backend call. Cancels queued CPU batches
     * without calling native destroy/close. Recording batches still need producer
     * cancel/close. Recovery requires a new executor and recovered device.
     */
    public void abort(Throwable cause) {
        requireConsumer();
        Objects.requireNonNull(cause, "cause");
        synchronized (monitor) {
            if (executing != null) {
                throw new IllegalStateException("Cannot abort recursively during execution");
            }
            rememberFailure(cause);
        }
        cancelAfterFailure(cause);
    }

    /**
     * Requests graceful close on the producer, cancelling unsubmitted batches.
     * Submitted work must still be pumped by the consumer. This nonblocking call
     * never invokes native destruction or closes either target interface.
     */
    @Override
    public void close() {
        requireProducer();
        Batch[] pending = new Batch[slots.length];
        int count = 0;
        synchronized (monitor) {
            closed = true;
            for (Slot slot : slots) {
                Batch batch = slot.batch;
                if (batch != null && batch.state == State.RECORDING) {
                    markCancelling(batch);
                    pending[count++] = batch;
                }
            }
            monitor.notifyAll();
        }
        Throwable problem = null;
        for (int index = 0; index < count; index++) {
            Throwable cleanup = discardBatch(pending[index], null);
            if (cleanup != null) {
                if (problem == null) {
                    problem = cleanup;
                } else {
                    addSuppressed(problem, cleanup);
                }
            }
        }
        if (problem != null) {
            cancelAfterFailure(problem);
            rethrow(problem);
        }
    }

    /** @return whether acquisition/submission has closed, including execution failure */
    public boolean isClosed() {
        return closed;
    }

    /**
     * @return true when no queued, executing or cancelling batch remains;
     * recording batches and unrecycled terminal handles do not count as submitted work
     */
    public boolean isDrained() {
        synchronized (monitor) {
            return drained();
        }
    }

    /** @return outstanding CPU handles, including completed but unrecycled ones */
    public int getOutstandingBatchCount() {
        synchronized (monitor) {
            return slots.length - available.size();
        }
    }

    /** @return the first executor failure, or null; no automatic recovery is attempted */
    public Throwable getFailure() {
        return failure;
    }

    /** Throws an IllegalStateException whose cause is the first execution/cleanup failure. */
    public void throwIfFailed() {
        Throwable problem = failure;
        if (problem != null) {
            throw new IllegalStateException("RGI command executor failed; recover the backend", problem);
        }
    }

    /**
     * Waits for this batch's CPU terminal state. True also includes cancelled or
     * failed batches: inspect state and failure before recycling. Producer only.
     */
    public boolean awaitCompletion(Batch batch, long timeout, TimeUnit unit)
            throws InterruptedException {
        requireProducer();
        requireBatch(batch);
        long remaining = timeoutNanos(timeout, unit);
        synchronized (monitor) {
            if (batch.state == State.RECORDING) {
                throw new IllegalStateException("Submit or cancel before awaiting completion");
            }
            while (!isTerminal(batch.state)) {
                if (remaining <= 0) {
                    return false;
                }
                requireCanWait();
                remaining = waitNanos(remaining);
            }
            return true;
        }
    }

    /**
     * Waits for submitted work and cancellation to drain, returning false on
     * timeout. Does not close admission or wait for GPU completion. Producer only.
     */
    public boolean awaitDrained(long timeout, TimeUnit unit) throws InterruptedException {
        requireProducer();
        long remaining = timeoutNanos(timeout, unit);
        synchronized (monitor) {
            while (!drained()) {
                if (remaining <= 0) {
                    return false;
                }
                requireCanWait();
                remaining = waitNanos(remaining);
            }
            return true;
        }
    }

    private boolean drained() {
        return queued.isEmpty() && executing == null && cancelling == 0;
    }

    private void markCancelling(Batch batch) {
        batch.state = State.CANCELLING;
        cancelling++;
    }

    private Throwable discardBatch(Batch batch, Throwable cause) {
        Throwable problem = null;
        try {
            batch.slot.commands.discard();
        } catch (RuntimeException | Error exception) {
            problem = exception;
        }
        synchronized (monitor) {
            batch.failure = problem != null ? problem : cause;
            batch.state = problem == null ? State.CANCELLED : State.FAILED;
            cancelling--;
            if (problem != null) {
                rememberFailure(problem);
            }
            monitor.notifyAll();
        }
        return problem;
    }

    private void cancelAfterFailure(Throwable cause) {
        Batch[] pending = new Batch[slots.length];
        int count = 0;
        synchronized (monitor) {
            rememberFailure(cause);
            Batch batch;
            while ((batch = queued.pollFirst()) != null) {
                markCancelling(batch);
                pending[count++] = batch;
            }
            monitor.notifyAll();
        }
        for (int index = 0; index < count; index++) {
            Throwable cleanup = discardBatch(pending[index], cause);
            if (cleanup != null) {
                addSuppressed(cause, cleanup);
            }
        }
    }

    private void rememberFailure(Throwable cause) {
        if (failure == null) {
            failure = cause;
        }
        closed = true;
    }

    private void requireAccepting() {
        throwIfFailed();
        if (closed) {
            throw new IllegalStateException("RGI command executor is closed");
        }
    }

    private void requireBatch(Batch batch) {
        Objects.requireNonNull(batch, "batch");
        if (batch.owner != this) {
            throw new IllegalArgumentException("Batch belongs to another executor");
        }
    }

    private static void requireState(Batch batch, State expected) {
        if (batch.state != expected || batch.recycled) {
            throw new IllegalStateException("Batch must be " + expected);
        }
    }

    private void requireProducer() {
        if (Thread.currentThread() != producer) {
            throw new IllegalStateException("Operation requires the designated producer thread");
        }
        if (recordingCommand) {
            throw new IllegalStateException("Cannot reenter producer operations while recording a command");
        }
    }

    private void requireConsumer() {
        if (Thread.currentThread() != consumer) {
            throw new IllegalStateException("Operation requires the designated consumer thread");
        }
        if (producer == consumer && recordingCommand) {
            throw new IllegalStateException("Cannot consume recursively while recording a command");
        }
    }

    private void requireCanWait() {
        if (producer == consumer) {
            throw new IllegalStateException("A same-thread executor cannot block waiting for itself");
        }
    }

    private static long timeoutNanos(long timeout, TimeUnit unit) {
        Objects.requireNonNull(unit, "unit");
        if (timeout < 0) {
            throw new IllegalArgumentException("Negative timeout");
        }
        return unit.toNanos(timeout);
    }

    private long waitNanos(long remaining) throws InterruptedException {
        long start = System.nanoTime();
        monitor.wait(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
        return remaining - (System.nanoTime() - start);
    }

    private static boolean isTerminal(State state) {
        return state == State.SUCCEEDED || state == State.CANCELLED || state == State.FAILED;
    }

    private static void addSuppressed(Throwable primary, Throwable additional) {
        if (primary != additional) {
            primary.addSuppressed(additional);
        }
    }

    private static void rethrow(Throwable cause) {
        if (cause instanceof Error) {
            throw (Error) cause;
        }
        throw (RuntimeException) cause;
    }

    /**
     * One producer lease of private reusable command storage. No raw command list
     * is exposed. Recording methods require the producer and RECORDING state.
     * A recycled handle keeps its terminal result but can never be reused.
     * Only the recordable subset is available; native creation/readback/destruction
     * and close are unsupported even when the producer also owns the device.
     */
    public static final class Batch implements RGICommandContext, RGICommands {
        private final RGICommandExecutor owner;
        private final long sequence;
        private Slot slot;
        private volatile State state = State.RECORDING;
        private volatile Throwable failure;
        private volatile boolean recycled;

        private Batch(RGICommandExecutor owner, Slot slot, long sequence) {
            this.owner = owner;
            this.slot = slot;
            this.sequence = sequence;
        }

        /** @return acquisition order, starting at one for this executor */
        public long getSequence() {
            return sequence;
        }

        /** @return safely published lifecycle state, unchanged by later slot reuse */
        public State getState() {
            return state;
        }

        /** @return execution failure or cancellation cause, or null */
        public Throwable getFailure() {
            return failure;
        }

        /** @return whether the producer returned this handle's storage to its executor */
        public boolean isRecycled() {
            return recycled;
        }

        private RGICommandList beginRecordingCommand() {
            owner.requireProducer();
            requireState(this, State.RECORDING);
            owner.requireAccepting();
            owner.recordingCommand = true;
            return slot.commands;
        }

        private void endRecordingCommand() {
            owner.recordingCommand = false;
        }

        /** Indicates recordable commands, not native device capabilities. */
        @Override
        public boolean RGISupportsResourceCommands() {
            return true;
        }

        @Override
        public boolean RGISupportsProfilingQueries() {
            return true;
        }

        @Override
        public void RGIBeginProfilingQuery(RGIProfilingQuery query) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIBeginProfilingQuery(query);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGIEndProfilingQuery(RGIProfilingQuery query) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIEndProfilingQuery(query);
            } finally {
                endRecordingCommand();
            }
        }

        /** Indicates recording support; playback must support this output command. */
        @Override
        public boolean RGISupportsMainFrameBufferSrgb() {
            return true;
        }

        @Override
        public void RGISetMainFrameBufferSrgb(RGIRenderTarget outputEpoch, boolean enabled) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGISetMainFrameBufferSrgb(outputEpoch, enabled);
            } finally {
                endRecordingCommand();
            }
        }

        /** Records neutral resource publication domains; see RGICommandList.RGIResourceBarrier. */
        public void RGIResourceBarrier(int domains) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIResourceBarrier(domains);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGISetGraphicsPipeline(RGIGraphicsPipeline pipeline) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGISetGraphicsPipeline(pipeline);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGISetShaderBindings(RGIShaderBindings bindings) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGISetShaderBindings(bindings);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGISetVertexInput(RGIVertexInput input) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGISetVertexInput(input);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGIDrawPrimitive(int firstVertex, int vertexCount, int instanceCount) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIDrawPrimitive(firstVertex, vertexCount, instanceCount);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGIDrawIndexedPrimitive(int firstIndex, int indexCount, int baseVertex,
                int instanceCount, int firstInstance, int maxVertex) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIDrawIndexedPrimitive(firstIndex, indexCount, baseVertex,
                        instanceCount, firstInstance, maxVertex);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGIDrawIndexedIndirect(RGIBuffer commands, long byteOffset, int drawCount,
                RGIBuffer countBuffer, long countOffset, RGIBuffer statisticsSource,
                int[] sourceVertexCounts, int maxVertex) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIDrawIndexedIndirect(commands, byteOffset, drawCount,
                        countBuffer, countOffset, statisticsSource, sourceVertexCounts, maxVertex);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGIDispatch(int x, int y, int z) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIDispatch(x, y, z);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGIUpdateBufferResource(RGIBuffer buffer, long offset, ByteBuffer data) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIUpdateBufferResource(buffer, offset, data);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGIBeginResourcePass(RGIRenderTarget target, float red, float green,
                float blue, float alpha) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIBeginResourcePass(target, red, green, blue, alpha);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGIEndResourcePass() {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIEndResourcePass();
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGITransitionResource(RGIRenderTarget target, RGIAccess access) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGITransitionResource(target, access);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGIBindPipelineResource(RGIPipeline pipeline) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIBindPipelineResource(pipeline);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGIBindTextureResource(RGITexture texture) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIBindTextureResource(texture);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGIBindVertexBufferResource(RGIBuffer buffer, long offset) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIBindVertexBufferResource(buffer, offset);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGIBindIndexBufferResource(RGIBuffer buffer, long offset, RGIIndexType type) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIBindIndexBufferResource(buffer, offset, type);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGIDrawIndexedResource(int indexCount, int instanceCount, int firstIndex,
                int baseVertex, int firstInstance) {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIDrawIndexedResource(indexCount, instanceCount, firstIndex,
                        baseVertex, firstInstance);
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGISubmitResourceCommands() {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGISubmitResourceCommands();
            } finally {
                endRecordingCommand();
            }
        }

        @Override
        public void RGIWaitResourceCommands() {
            RGICommandList list = beginRecordingCommand();
            try {
                list.RGIWaitResourceCommands();
            } finally {
                endRecordingCommand();
            }
        }
    }
}
