/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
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

import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.texture.FrameBuffer;
import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Objects;

/**
 * Bounded producer/device execution host for an existing OpenGL context.
 * Create on the device thread, safely publish to one producer, and attach its
 * separate Renderer there. This class creates no threads or native contexts.
 * The application owns callbacks, input, presentation and output resize epochs.
 * Native resources and GPU completions are accessed only by the device owner.
 * Every submitted full frame runs the device's post-frame maintenance once;
 * synchronous prefixes do not end a device frame.
 *
 * <p>Two frame slots are retained until GPU completion, rather than only CPU
 * replay completion. A synchronous readback reuses its current frame slot; it
 * never waits for a third slot. Producer waits have a finite ten-second bound.
 * The device must keep pumping while the producer waits. Startup/native imports,
 * unsupported legacy operations and multisample recording remain explicit errors.
 * Stop recording before closing, drain all GPU slots, then close on the device.
 * Context/window loss and platform presentation remain the context host's job.</p>
 *
 * <pre>{@code
 * // 第一步：设备线程已有 GL 上下文，创建流并安全发布给 gameThread。
 * OpenGLRecordingStream stream = new OpenGLRecordingStream(device, gameThread,
 *         outputFramebuffer, width, height, 64L << 20, 2048L << 20);
 * // 第二步：gameThread 取得独立 Renderer，执行场景准备和 FrameGraph 回调。
 * Renderer producerRenderer = stream.attachProducer();
 * stream.beginFrame();
 * // application.update / renderManager.render 使用 producerRenderer。
 * stream.endFrame();
 * // 第三步：设备线程持续泵命令及 GPU 完成状态，呈现由窗口宿主安排。
 * long before = stream.getSubmittedFrameCount();
 * stream.pumpOnce();
 * // 若计数发生变化，宿主可呈现这一个完整帧；同步读回前缀不会增加计数。
 * boolean presentFrame = stream.getSubmittedFrameCount() != before;
 * // 没有消费命令时可调用 awaitWork，提交会唤醒设备，最长等待 1 毫秒。
 * // device: if (!stream.pumpOnce()) { stream.awaitWork(); }
 * // 第四步：gameThread 完成应用清理后停止生产；设备排空再关闭。
 * stream.closeProducer();
 * // device: while (!stream.isIdle()) { stream.pumpOnce(); }
 * // device: stream.close();
 * }</pre>
 */
public final class OpenGLRecordingStream implements AutoCloseable {
    private enum State { IDLE, RECORDING, QUEUED, EXECUTING, GPU_PENDING }

    private static final class Slot {
        State state = State.IDLE;
        RGICommandList commands;
        RGIGpuCompletion completion;
        boolean prefix;
    }

    private final Object monitor = new Object();
    private final Thread deviceThread = Thread.currentThread();
    private final Thread producerThread;
    private final OpenGLDrv driver;
    private final LegacyRecordingPlayback playback;
    private final LegacyRecordingSession session;
    private final LegacyRenderTargets.Output output;
    private final EnumSet<com.jme3.renderer.Caps> caps;
    private final EnumMap<com.jme3.renderer.Limits, Integer> limits;
    private final boolean linearize;
    private final long vertexBudget;
    private final long imageBudget;
    private final Slot[] slots = {new Slot(), new Slot()};
    private final ArrayDeque<Slot> queued = new ArrayDeque<>(2);
    private LegacyRecordingBackend backend;
    private Renderer producerRenderer;
    private Slot active;
    private Throwable failure;
    private boolean producerClosed;
    private boolean closed;
    private boolean pumping;
    private int synchronousPrefixes;
    private int peakOccupiedSlots;
    private long submittedFrames;
    private volatile long completedFrames;

    /**
     * Creates two bounded frame slots without initializing application state.
     * Output is caller-owned and must remain unchanged until the stream drains.
     * @param driver initialized GL4.3 device belonging to this thread
     * @param producerThread application thread, distinct from device thread
     * @param outputFramebuffer caller-owned output, or null for native default
     * @param width positive output width
     * @param height positive output height
     * @param vertexBudget maximum live copied vertex bytes
     * @param imageBudget maximum live image bytes including potential mipmaps
     */
    public OpenGLRecordingStream(OpenGLDrv driver, Thread producerThread,
            FrameBuffer outputFramebuffer, int width, int height, long vertexBudget, long imageBudget) {
        this.driver = Objects.requireNonNull(driver, "driver");
        this.producerThread = Objects.requireNonNull(producerThread, "producerThread");
        if (producerThread == deviceThread) {
            throw new IllegalArgumentException("A recording stream requires distinct application and device owners");
        }
        if (width <= 0 || height <= 0 || vertexBudget < 0 || imageBudget < 0
                || !driver.RGIGetCaps().contains(com.jme3.renderer.Caps.OpenGL43)) {
            throw new IllegalArgumentException("Positive output extent, nonnegative budgets and GL4.3 are required");
        }
        this.vertexBudget = vertexBudget;
        this.imageBudget = imageBudget;
        caps = driver.RGIGetCaps().clone();
        limits = new EnumMap<>(driver.RGIGetLimits());
        linearize = driver.RGIIsLinearizeSrgbImages();
        playback = new LegacyRecordingPlayback(driver, vertexBudget, imageBudget, 512);
        session = playback.createRecordingSession(producerThread);
        output = playback.declareCallerOwnedOutput(outputFramebuffer, width, height, 1);
    }

    /** Attaches exactly once on the producer; never replaces the device's facade. */
    public Renderer attachProducer() {
        requireProducer();
        synchronized (monitor) {
            checkOperational();
            if (backend != null) {
                throw new IllegalStateException("The stream already has a producer adapter");
            }
            backend = new LegacyRecordingBackend(session, caps, limits, linearize, vertexBudget, imageBudget);
            backend.setOutputTarget(output);
            backend.setReadbackHost(this::submitPrefix);
            producerRenderer = new GLRenderer(backend);
            return producerRenderer;
        }
    }

    /** Begins a frame, waiting at capacity until a device-retired GPU slot is free. */
    public void beginFrame() {
        requireProducer();
        synchronized (monitor) {
            checkOperational();
            if (backend == null || active != null) {
                throw new IllegalStateException("Attach the producer and finish its previous frame first");
            }
            long deadline = System.nanoTime() + 10_000_000_000L;
            while (active == null) {
                for (Slot slot : slots) {
                    if (slot.state == State.IDLE) {
                        active = slot;
                        slot.state = State.RECORDING;
                        break;
                    }
                }
                if (active == null) {
                    await(deadline);
                    checkOperational();
                }
            }
            if (active.commands == null) {
                active.commands = backend.newCommandList();
            }
            int occupied = 0;
            for (Slot slot : slots) {
                if (slot.state != State.IDLE) {
                    occupied++;
                }
            }
            peakOccupiedSlots = Math.max(peakOccupiedSlots, occupied);
            backend.begin(active.commands);
        }
    }

    /** Seals the current frame and publishes it in FIFO order without waiting for GPU completion. */
    public void endFrame() {
        requireProducer();
        synchronized (monitor) {
            checkOperational();
            requireActive();
            backend.end();
            enqueue(active, false);
            active = null;
        }
    }

    /** Cancels only the producer's current unsubmitted frame. Previously submitted frames remain valid. */
    public void cancelFrame() {
        requireProducer();
        synchronized (monitor) {
            if (active != null) {
                if (active.state != State.RECORDING) {
                    throw new IllegalStateException("Cannot cancel a prefix while its device owns it");
                }
                backend.cancel();
                active.state = State.IDLE;
                active = null;
                monitor.notifyAll();
            }
        }
    }

    private void submitPrefix(RGICommandList prefix) {
        requireProducer();
        synchronized (monitor) {
            checkOperational();
            requireActive();
            Slot slot = active;
            if (slot.commands != prefix) {
                throw new IllegalArgumentException("A synchronous prefix must use the current frame slot");
            }
            enqueue(slot, true);
            long deadline = System.nanoTime() + 10_000_000_000L;
            while (slot.state != State.RECORDING) {
                await(deadline);
                checkOperational();
            }
            synchronousPrefixes++;
        }
    }

    private void enqueue(Slot slot, boolean prefix) {
        slot.prefix = prefix;
        slot.state = State.QUEUED;
        queued.addLast(slot);
        monitor.notifyAll();
    }

    /**
     * Polls GPU slots and executes at most one queued prefix/frame on the device.
     * False means no CPU list was consumed, including GPU backpressure.
     * This method neither presents a window nor waits for an idle producer.
     * @return whether a list was consumed
     */
    public boolean pumpOnce() {
        requireDevice();
        synchronized (monitor) {
            if (pumping || closed) {
                throw new IllegalStateException("Pump requires an open, idle device owner");
            }
            checkFailure();
            pumping = true;
        }
        try {
            pollCompletions();
            Slot slot;
            boolean fullFrame;
            synchronized (monitor) {
                slot = queued.peekFirst();
                if (slot == null) {
                    return false;
                }
                slot.state = State.EXECUTING;
                fullFrame = !slot.prefix;
            }
            RGIGpuCompletion completion = slot.commands.tryExecuteTrackedResources(driver, playback);
            synchronized (monitor) {
                if (completion == null) {
                    slot.state = State.QUEUED;
                    return false;
                }
                queued.removeFirst();
                slot.completion = completion;
                slot.state = State.GPU_PENDING;
            }
            if (fullFrame) {
                driver.RGIPostFrame();
                submittedFrames++;
            }
            pollCompletions();
            return true;
        } catch (RuntimeException | Error problem) {
            synchronized (monitor) {
                failure = problem;
                queued.clear();
                for (Slot slot : slots) {
                    if (slot.completion == null && (slot.state == State.EXECUTING || slot.state == State.QUEUED)) {
                        try {
                            if (slot.commands.getState() == RGICommandList.State.SEALED) {
                                slot.commands.discard();
                            }
                        } catch (RuntimeException | Error cleanup) {
                            if (cleanup != problem) {
                                problem.addSuppressed(cleanup);
                            }
                        }
                        slot.state = slot == active ? State.RECORDING : State.IDLE;
                    }
                }
                monitor.notifyAll();
            }
            throw problem;
        } finally {
            synchronized (monitor) {
                pumping = false;
                monitor.notifyAll();
            }
        }
    }

    /**
     * Returns the number of full frames consumed by this device, excluding
     * synchronous prefixes. The host can compare before/after pump counts to
     * present once per frame, as shown in the class example. This is a CPU
     * submission counter, not proof of GPU completion. Call on the device owner.
     * @return submitted full-frame count since stream creation
     */
    public long getSubmittedFrameCount() {
        requireDevice();
        return submittedFrames;
    }

    /**
     * Returns successfully GPU-completed full frames, excluding synchronous prefixes.
     * Any thread may read this safely published counter after stream publication;
     * it never waits or polls GL. Only the device pump advances it after observing
     * existing completion signals. Completion may therefore be observed later than
     * actual GPU execution. This is throughput evidence, not display presentation
     * or GPU duration. Sample after warm-up over a sufficiently long interval.
     *
     * <pre>{@code
     * // 第一步：记录起点，设备线程继续正常泵命令，不增加逐帧同步。
     * long completedBefore = stream.getCompletedFrameCount();
     * long startedAt = System.nanoTime();
     * // 第二步：正常运行一段时间，再在同一观察线程采样。
     * long completedAfter = stream.getCompletedFrameCount();
     * double seconds = (System.nanoTime() - startedAt) / 1e9;
     * double completedFps = (completedAfter - completedBefore) / seconds;
     * // 与同一时间窗口的应用帧率对照；不能把它当作显示器呈现帧率。
     * }</pre>
     *
     * @return successful full-frame completion count, retained after close
     */
    public long getCompletedFrameCount() {
        return completedFrames;
    }

    /**
     * Waits for producer work when the queue is empty, for at most one
     * millisecond so platform events can still be polled. Pending GPU slots
     * prevent sleeping: their completion may unblock the producer's next frame.
     * A frame/prefix publication wakes the device immediately. Call only on
     * the idle device owner after pumpOnce returns false; this does not execute
     * commands, poll native state or prove GPU completion. See the class example.
     */
    public void awaitWork() {
        requireDevice();
        synchronized (monitor) {
            if (pumping || closed) {
                throw new IllegalStateException("Work wait requires an open, idle device owner");
            }
            checkFailure();
            for (Slot slot : slots) {
                if (slot.completion != null) {
                    return;
                }
            }
            if (queued.isEmpty() && !producerClosed) {
                try {
                    monitor.wait(1);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Device work wait interrupted", interrupted);
                }
            }
        }
    }

    private void pollCompletions() {
        for (Slot slot : slots) {
            RGIGpuCompletion completion;
            synchronized (monitor) {
                completion = slot.completion;
            }
            if (completion == null) {
                continue;
            }
            RGIGpuCompletion.Status status = driver.RGIPollGpuCompletion(completion);
            if (status == RGIGpuCompletion.Status.PENDING) {
                continue;
            }
            driver.RGIRetireGpuCompletion(completion);
            synchronized (monitor) {
                if (!slot.prefix && status == RGIGpuCompletion.Status.SUCCEEDED) {
                    completedFrames++;
                }
                slot.completion = null;
                slot.state = slot.prefix ? State.RECORDING : State.IDLE;
                monitor.notifyAll();
            }
            if (status != RGIGpuCompletion.Status.SUCCEEDED) {
                throw new IllegalStateException("Recorded frame GPU submission failed", completion.getFailure());
            }
        }
        playback.drainRetiredResources();
    }

    /** @return whether all frames/prefixes have been consumed and retired by the GPU */
    public boolean isIdle() {
        synchronized (monitor) {
            if (active != null || !queued.isEmpty() || pumping) {
                return false;
            }
            for (Slot slot : slots) {
                if (slot.state != State.IDLE) {
                    return false;
                }
            }
            return true;
        }
    }

    /** @return the safely published fatal submission failure, or null */
    public Throwable getFailure() {
        synchronized (monitor) {
            return failure;
        }
    }

    /** @return peak occupied CPU/GPU frame slots; never greater than two */
    public int getPeakOccupiedFrameSlots() {
        synchronized (monitor) {
            return peakOccupiedSlots;
        }
    }

    /** Continues device retirement after a fatal CPU submission failure; records no new work. */
    public void drainGpuCompletions() {
        requireDevice();
        synchronized (monitor) {
            if (closed || pumping) {
                throw new IllegalStateException("Retirement requires an open idle device owner");
            }
            pumping = true;
        }
        try {
            pollCompletions();
        } finally {
            synchronized (monitor) {
                pumping = false;
                monitor.notifyAll();
            }
        }
    }

    /** Stops producer handles after application cleanup; queued frames must still be pumped. */
    public void closeProducer() {
        requireProducer();
        synchronized (monitor) {
            if (!producerClosed) {
                cancelFrame();
                if (backend != null) {
                    backend.close();
                } else {
                    session.producerStopped();
                }
                producerClosed = true;
                monitor.notifyAll();
            }
        }
    }

    /** Closes native resources on the device after producer stop and complete GPU drain. */
    @Override
    public void close() {
        requireDevice();
        synchronized (monitor) {
            if (closed) {
                return;
            }
            if (!producerClosed || !isIdle()) {
                throw new IllegalStateException("Stop the producer and drain every GPU slot before closing");
            }
            playback.close();
            closed = true;
        }
    }

    LegacyRecordingBackend producerBackend() {
        requireProducer();
        return backend;
    }

    LegacyRecordingSession recordingSession() {
        return session;
    }

    int synchronousPrefixes() {
        requireProducer();
        return synchronousPrefixes;
    }

    private void requireActive() {
        if (active == null || active.state != State.RECORDING) {
            throw new IllegalStateException("A producer-owned frame is required");
        }
    }

    private void requireProducer() {
        if (Thread.currentThread() != producerThread) {
            throw new IllegalStateException("This operation belongs to the stream producer");
        }
    }

    private void requireDevice() {
        if (Thread.currentThread() != deviceThread) {
            throw new IllegalStateException("This operation belongs to the native device owner");
        }
    }

    private void checkOperational() {
        checkFailure();
        if (closed || producerClosed) {
            throw new IllegalStateException("Recording stream is closed");
        }
    }

    private void checkFailure() {
        if (failure != null) {
            throw new IllegalStateException("Recording stream failed", failure);
        }
    }

    private void await(long deadline) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw new IllegalStateException("Timed out waiting for the device to retire a recording slot");
        }
        try {
            monitor.wait(Math.max(1, Math.min(100, remaining / 1_000_000L)));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Recording producer was interrupted", interrupted);
        }
    }
}
