package com.jme3.vt;

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.profile.AppProfiler;
import com.jme3.renderer.BufferReadback;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.framegraph.FrameGraph;
import com.jme3.renderer.framegraph.ResourceAccess;
import com.jme3.shader.bufferobject.BufferObject;
import java.util.ArrayDeque;

/** The CPU path reads per-page flags. Compute reduces 32 flags to one word. */
final class Feedback {
    // Keep phase and request data aligned identically on both backends.
    private static final int HEADER_BYTES = 16;
    private int phase;
    final BufferObject flags = new BufferObject();
    private final BufferObject bits = new BufferObject();
    private final ArrayDeque<BufferReadback> pending = new ArrayDeque<>();
    private final Renderer renderer;
    private final Material compact;
    private static final int SLOTS = 3;
    static final int MAX_REQUESTS = 8192;
    private final ArrayDeque<BufferReadback> recycled = new ArrayDeque<>(SLOTS);
    private final ArrayDeque<FeedbackDecoder.Batch> available = new ArrayDeque<>(SLOTS);
    private final ArrayDeque<FeedbackDecoder.Batch> submitted = new ArrayDeque<>(SLOTS);
    private final java.util.concurrent.ExecutorService worker =
            java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "VT feedback");
                thread.setDaemon(true);
                return thread;
            });
    private final int bytes;
    private long snapshots;
    private long reuses;
    private final int words;

    Feedback(Renderer renderer, AssetManager assets, int pages, boolean compute, FeedbackDecoder decoder, float lodBias) {
        this.renderer = renderer;
        words = (pages + 31) / 32;
        flags.initializeEmpty(HEADER_BYTES + words * 128);
        flags.getData().putFloat(Float.BYTES, lodBias);
        renderer.updateShaderStorageBufferObjectData(flags);
        if (compute && renderer.getCaps().contains(Caps.ComputeShader)) {
            bits.initializeEmpty(words * 4);
            renderer.updateShaderStorageBufferObjectData(bits);
            compact = new Material(assets, "VirtualTexture/Compact.j3md");
            compact.setShaderStorageBufferObject(VtParams.FEEDBACK, flags);
            compact.setShaderStorageBufferObject(VtParams.BITS, bits);
            compact.setInt(VtParams.WORD_COUNT, words);
        } else {
            compact = null;
        }
        bytes = compact == null ? words * 128 : words * 4;
        for (int i = 0; i < SLOTS; i++) {
            available.add(decoder.new Batch(bytes, compact != null));
        }
    }

    void collect(FeedbackDecoder.Request request) {
        int budget = MAX_REQUESTS;
        while (!submitted.isEmpty() && budget > 0) {
            FeedbackDecoder.Batch batch = submitted.peek();
            if (!batch.complete) {
                break;
            }
            budget = batch.drain(request, budget);
            if (!batch.complete) {
                available.add(submitted.remove());
            }
        }
        while (!available.isEmpty() && !pending.isEmpty() && pending.peek().isReady()) {
            FeedbackDecoder.Batch batch = available.remove();
            batch.input.clear();
            pending.peek().read(batch.input);
            recycled.add(pending.remove());
            submitted.add(batch);
            worker.execute(batch);
        }
    }

    String statistics() {
        return " feedbackCopies=" + snapshots + " reusedCopies=" + reuses;
    }

    void append(FrameGraph graph, RenderManager manager) {
        if (pending.size() >= SLOTS) {
            // Preserve accumulated flags until a slot becomes available.
            return;
        }
        var source = graph.importResource("VT/Requests", BufferObject.class, () -> flags);
        if (compact != null) {
            var packed = graph.importResource("VT/Bitset", BufferObject.class, () -> bits);
            graph.addPass("VT/Compact", context -> {
                context.get(source);
                context.get(packed);
                reduce(manager);
            })
                    .write(source, ResourceAccess.STORAGE_BUFFER)
                    .write(packed, ResourceAccess.STORAGE_BUFFER)
                    .sideEffect();
            graph.addPass("VT/Readback", context -> {
                context.get(packed);
                snapshot();
            })
                    .read(packed, ResourceAccess.BUFFER_TRANSFER)
                    .sideEffect();
        } else {
            graph.addPass("VT/Readback", context -> {
                context.get(source);
                readback();
            })
                    .read(source, ResourceAccess.BUFFER_TRANSFER)
                    .sideEffect();
        }
    }

    private void reduce(RenderManager manager) {
        if (pending.size() < SLOTS) {
            compact.dispatchCompute(manager, (words + 63) / 64, 1, 1);
        }
    }

    // Only direct postFrame calls need explicit scopes. FrameGraph times its own passes.
    void capture(RenderManager manager, AppProfiler profiler) {
        if (profiler == null) {
            if (compact != null) {
                compactDirect(manager);
            }
            readback();
            return;
        }
        if (compact != null) {
            profile(profiler, "VT/Compact", () -> compactDirect(manager));
        }
        profile(profiler, "VT/Readback", this::readback);
    }

    private static void profile(AppProfiler profiler, String name, Runnable work) {
        profiler.beginScope(name);
        try {
            work.run();
        } catch (RuntimeException | Error failure) {
            profiler.endScope();
            throw failure;
        }
        profiler.endScope();
    }

    private void compactDirect(RenderManager manager) {
        // Outside the graph there is no automatic STORAGE_BUFFER barrier.
        renderer.resourceBarrier(com.jme3.renderer.rgi.RGIBarrier.STORAGE_BUFFER);
        reduce(manager);
    }

    private void readback() {
        renderer.memoryBarrier(0x2200);
        snapshot();
    }

    private void snapshot() {
        if (pending.size() >= SLOTS) {
            return;
        }
        if (!recycled.isEmpty() && recycled.peek().resubmit()) {
            pending.add(recycled.remove());
            reuses++;
        } else {
            if (!recycled.isEmpty()) {
                recycled.remove().close();
            }
            pending.add(renderer.requestBufferReadback(compact == null ? flags : bits,
                    compact == null ? HEADER_BYTES : 0, bytes));
        }
        snapshots++;
        if (compact == null) {
            // Only the phase changes in the zeroed CPU mirror. Advance it after
            // recording a snapshot, never when the readback queue is full.
            phase = (phase + 1) & 31;
            flags.getData().putInt(0, phase);
            flags.setUpdateNeeded();
            renderer.updateShaderStorageBufferObjectData(flags);
        }
    }

    void close() {
        for (BufferReadback transfer : pending) {
            transfer.close();
        }
        pending.clear();
        worker.shutdownNow();
        for (BufferReadback transfer : recycled) {
            transfer.close();
        }
        recycled.clear();
        renderer.deleteBuffer(flags);
        if (compact != null) {
            renderer.deleteBuffer(bits);
        }
    }
}
