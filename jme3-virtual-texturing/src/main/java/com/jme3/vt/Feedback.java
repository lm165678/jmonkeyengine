package com.jme3.vt;

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.renderer.BufferReadback;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.framegraph.FrameGraph;
import com.jme3.renderer.framegraph.ResourceAccess;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.function.IntConsumer;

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
    private final ByteBuffer result;
    private final int words;

    Feedback(Renderer renderer, AssetManager assets, int pages, boolean compute) {
        this.renderer = renderer;
        words = (pages + 31) / 32;
        flags.initializeEmpty(HEADER_BYTES + words * 128);
        renderer.updateShaderStorageBufferObjectData(flags);
        if (compute && renderer.getCaps().contains(Caps.ComputeShader)) {
            bits.initializeEmpty(words * 4);
            renderer.updateShaderStorageBufferObjectData(bits);
            compact = new Material(assets, "VirtualTexture/Compact.j3md");
            compact.setShaderStorageBufferObject("VtFeedback", flags);
            compact.setShaderStorageBufferObject("VtBits", bits);
            compact.setInt("WordCount", words);
        } else {
            compact = null;
        }
        result = BufferUtils.createByteBuffer(compact == null ? words * 128 : words * 4);
    }

    void collect(IntConsumer request) {
        while (!pending.isEmpty() && pending.peek().isReady()) {
            result.clear();
            try (BufferReadback transfer = pending.remove()) {
                transfer.read(result);
            }
            result.clear();
            for (int i = 0; i < result.capacity() / 4; i++) {
                int mask = result.getInt(4 * i);
                if (compact == null) {
                    if (mask != 0) {
                        request.accept(i);
                    }
                } else {
                    while (mask != 0) {
                        request.accept(32 * i + Integer.numberOfTrailingZeros(mask));
                        mask &= mask - 1;
                    }
                }
            }
        }
    }

    void append(FrameGraph graph, RenderManager manager) {
        var source = graph.importResource("VT/Requests", BufferObject.class, () -> flags);
        if (compact != null) {
            var packed = graph.importResource("VT/Bitset", BufferObject.class, () -> bits);
            graph.addPass("VT/Compact", context -> reduce(manager))
                    .write(source, ResourceAccess.STORAGE_BUFFER)
                    .write(packed, ResourceAccess.STORAGE_BUFFER)
                    .sideEffect();
            graph.addPass("VT/Readback", context -> snapshot())
                    .read(source, ResourceAccess.STORAGE_BUFFER)
                    .read(packed, ResourceAccess.BUFFER_TRANSFER)
                    .sideEffect();
        } else {
            graph.addPass("VT/Readback", context -> capture(manager))
                    .read(source, ResourceAccess.BUFFER_TRANSFER)
                    .sideEffect();
        }
    }

    private void reduce(RenderManager manager) {
        if (pending.size() < 3) {
            // Fragment writes in the ordinary buckets precede this subgraph.
            renderer.memoryBarrier(0x2000);
            compact.dispatchCompute(manager, (words + 63) / 64, 1, 1);
        }
    }

    void capture(RenderManager manager) {
        if (compact != null) {
            reduce(manager);
        }
        renderer.memoryBarrier(0x2200);
        snapshot();
    }

    private void snapshot() {
        if (pending.size() >= 3) {
            return;
        }
        pending.add(renderer.requestBufferReadback(compact == null ? flags : bits,
                compact == null ? HEADER_BYTES : 0, result.capacity()));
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
        renderer.deleteBuffer(flags);
        if (compact != null) {
            renderer.deleteBuffer(bits);
        }
    }
}
