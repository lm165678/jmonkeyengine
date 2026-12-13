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

import com.jme3.scene.VertexBuffer;
import com.jme3.scene.VertexBuffer.Format;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.VertexBuffer.Usage;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Stable geometry-input description for the ordinary legacy mesh submission.
 * Captures vertex attributes, the selected index/LOD buffer, interleaved backing
 * and optional instance streams; it does not capture topology, draw counts,
 * Material state or GPU-only buffer storage. No GL calls or source mutations occur.
 *
 * <p>As in the existing draw path, mesh-array entries with CpuOnly usage or the
 * Index/InterleavedData semantic are omitted from attributes. The explicitly
 * selected indices and backing are captured separately. CpuOnly instance/index/
 * backing streams are rejected because those slots must be GPU inputs. A strided
 * mesh attribute with interleaved backing captures layout only, even when it still
 * has obsolete local CPU data. A strided instance stream owns its own data.</p>
 *
 * <p>Each distinct VertexBuffer identity is copied once per snapshot, even if it
 * appears in multiple slots. The complete payload budget and all layouts are
 * checked before payload allocation. At most 256 source slots are accepted to
 * also bound metadata; device attribute limits are validated later. Independent
 * buffers sharing a raw Buffer are separate versions. Execution-side direct
 * copies need their own memory budget in addition to this immutable payload.
 * A failed reconstruction immediately releases all direct allocations created
 * by that attempt; cleanup failures are suppressed on the original failure.</p>
 *
 * <pre>{@code
 * // 第一步：在生产线程选好当前 LOD，捕获实际参与这次绘制的输入。
 * LegacyVertexInputSnapshot frozen = LegacyVertexInputSnapshot.capture(attributes,
 *         interleaved, instanceData, selectedIndices, 16 * 1024 * 1024L);
 * // 第二步：下一次提交先检查 revision 和所有布局参数，静态网格可复用 frozen。
 * if (!frozen.matches(attributes, interleaved, instanceData, selectedIndices)) {
 *     frozen = LegacyVertexInputSnapshot.capture(attributes,
 *             interleaved, instanceData, selectedIndices, 16 * 1024 * 1024L);
 * }
 * // 第三步：安全发布后，在执行线程为这个版本建立独立输入；所有 native ID 初始为 -1。
 * LegacyVertexInputSnapshot.ExecutionInput execution = frozen.createExecutionInput();
 * // 后端使用 execution.attributes / interleaved / instances / indices，不再读取源 Mesh。
 * // 第四步：在途使用结束后，仅在设备线程销毁 execution.ownedBuffers() 中的独立资源。
 * // 不要每个 Draw 重新创建 execution；由后续资源版本注册表按版本缓存它。
 * }</pre>
 */
final class LegacyVertexInputSnapshot {
    /** Resolves a complete plan transaction; shared versions are charged only once by its owner. */
    interface SnapshotResolver {
        LegacyVertexBufferSnapshot[] resolve(LegacyVertexBufferSnapshot.Plan[] plans, long maximumBytes);
    }

    private static final int MAX_SOURCE_SLOTS = 256;
    private final SourceSlot[] sourceAttributes;
    private final SourceSlot[] sourceInstances;
    private final LegacyVertexBufferSnapshot[] buffers;
    private final int[] attributes;
    private final int[] instances;
    private final int interleaved;
    private final int indices;
    private final long byteSize;

    private LegacyVertexInputSnapshot(SourceSlot[] sourceAttributes, SourceSlot[] sourceInstances,
            LegacyVertexBufferSnapshot[] buffers, int[] attributes, int[] instances,
            int interleaved, int indices, long byteSize) {
        this.sourceAttributes = sourceAttributes;
        this.sourceInstances = sourceInstances;
        this.buffers = buffers;
        this.attributes = attributes;
        this.instances = instances;
        this.interleaved = interleaved;
        this.indices = indices;
        this.byteSize = byteSize;
    }

    static LegacyVertexInputSnapshot capture(VertexBuffer[] attributes, VertexBuffer interleaved,
            VertexBuffer[] instances, VertexBuffer indices, long maximumBytes) {
        return capture(attributes, interleaved, instances, indices, maximumBytes, null);
    }

    static LegacyVertexInputSnapshot capture(VertexBuffer[] attributes, VertexBuffer interleaved,
            VertexBuffer[] instances, VertexBuffer indices, long maximumBytes, SnapshotResolver resolver) {
        Objects.requireNonNull(attributes, "attributes");
        LegacyVertexBufferSnapshot.requireBudget(0, maximumBytes);
        long slots = (long) attributes.length + (instances == null ? 0 : instances.length)
                + (interleaved == null ? 0 : 1) + (indices == null ? 0 : 1);
        if (slots > MAX_SOURCE_SLOTS) {
            throw new IllegalArgumentException("Too many source vertex-input slots");
        }
        VertexBuffer[] attributeSources = attributes.clone();
        VertexBuffer[] instanceSources = instances == null ? null : instances.clone();
        IdentityHashMap<VertexBuffer, Boolean> required = new IdentityHashMap<>();
        if (interleaved != null) {
            requireGpuInput(interleaved, "interleaved backing");
            if (interleaved.getBufferType() != Type.InterleavedData) {
                throw new IllegalArgumentException("Interleaved backing must have the InterleavedData semantic");
            }
            require(required, interleaved, false);
        }
        if (indices != null) {
            requireGpuInput(indices, "selected indices");
            Format format = indices.getFormat();
            if (indices.getBufferType() != Type.Index || format != Format.UnsignedByte
                    && format != Format.UnsignedShort && format != Format.UnsignedInt) {
                throw new IllegalArgumentException("Selected indices require an unsigned index-buffer format");
            }
            require(required, indices, false);
        }
        for (VertexBuffer attribute : attributeSources) {
            Objects.requireNonNull(attribute, "attribute");
            if (!omitted(attribute)) {
                require(required, attribute, interleaved != null && attribute.getStride() != 0);
            }
        }
        if (instanceSources != null) {
            for (VertexBuffer instance : instanceSources) {
                requireGpuInput(instance, "instance stream");
                if (instance.getBufferType() == Type.Index || instance.getBufferType() == Type.InterleavedData) {
                    throw new IllegalArgumentException("An instance stream must be a vertex attribute");
                }
                require(required, instance, false);
            }
        }

        IdentityHashMap<VertexBuffer, Integer> positions = new IdentityHashMap<>();
        List<LegacyVertexBufferSnapshot.Plan> plans = new ArrayList<>(required.size());
        long totalBytes = 0;
        for (Map.Entry<VertexBuffer, Boolean> entry : required.entrySet()) {
            LegacyVertexBufferSnapshot.Plan plan = LegacyVertexBufferSnapshot.plan(entry.getKey(), entry.getValue());
            totalBytes += plan.byteSize();
            if (resolver == null) {
                LegacyVertexBufferSnapshot.requireBudget(totalBytes, maximumBytes);
            }
            positions.put(entry.getKey(), plans.size());
            plans.add(plan);
        }
        LegacyVertexBufferSnapshot[] captured;
        if (resolver == null) {
            captured = new LegacyVertexBufferSnapshot[plans.size()];
            for (int i = 0; i < captured.length; i++) {
                captured[i] = plans.get(i).capture();
            }
        } else {
            captured = resolver.resolve(plans.toArray(new LegacyVertexBufferSnapshot.Plan[0]), maximumBytes);
            if (captured.length != plans.size()) {
                throw new IllegalArgumentException("Shared vertex resolver returned an incomplete input");
            }
        }
        SourceSlot[] attributeSlots = slots(attributeSources, positions);
        SourceSlot[] instanceSlots = instanceSources == null ? null : slots(instanceSources, positions);
        LegacyVertexInputSnapshot result = new LegacyVertexInputSnapshot(attributeSlots, instanceSlots,
                captured, activeSlots(attributeSlots, true), instanceSlots == null ? null : activeSlots(instanceSlots, false),
                interleaved == null ? -1 : positions.get(interleaved),
                indices == null ? -1 : positions.get(indices), totalBytes);
        if (!result.matches(attributes, interleaved, instances, indices)) {
            throw new ConcurrentModificationException("Vertex input changed during snapshot capture");
        }
        return result;
    }

    boolean matches(VertexBuffer[] attributes, VertexBuffer interleaved, VertexBuffer[] instances,
            VertexBuffer indices) {
        return matches(sourceAttributes, attributes) && matches(sourceInstances, instances)
                && matches(this.interleaved, interleaved) && matches(this.indices, indices);
    }

    long byteSize() {
        return byteSize;
    }

    LegacyVertexBufferSnapshot[] buffers() {
        return buffers.clone();
    }

    /** Builds a layout over retained device buffers; this input owns no payload or native name. */
    ExecutionInput createSharedExecutionInput(java.util.function.Function<LegacyVertexBufferSnapshot, VertexBuffer> resolver) {
        VertexBuffer[] resolved = new VertexBuffer[buffers.length];
        for (int i = 0; i < resolved.length; i++) {
            resolved[i] = Objects.requireNonNull(resolver.apply(buffers[i]), "shared vertex buffer");
        }
        return new ExecutionInput(select(resolved, attributes), interleaved < 0 ? null : resolved[interleaved],
                instances == null ? null : select(resolved, instances), indices < 0 ? null : resolved[indices],
                new VertexBuffer[0], LegacyVertexBufferSnapshot.DIRECT_ALLOCATOR);
    }

    ExecutionInput createExecutionInput() {
        return createExecutionInput(LegacyVertexBufferSnapshot.DIRECT_ALLOCATOR);
    }

    ExecutionInput createExecutionInput(LegacyVertexBufferSnapshot.ExecutionAllocator allocator) {
        Objects.requireNonNull(allocator, "allocator");
        VertexBuffer[] owned = new VertexBuffer[buffers.length];
        try {
            for (int i = 0; i < owned.length; i++) {
                owned[i] = buffers[i].createExecutionBuffer(allocator);
            }
            return new ExecutionInput(select(owned, attributes), interleaved < 0 ? null : owned[interleaved],
                    instances == null ? null : select(owned, instances), indices < 0 ? null : owned[indices], owned,
                    allocator);
        } catch (RuntimeException | Error failure) {
            for (VertexBuffer buffer : owned) {
                if (buffer != null) {
                    LegacyVertexBufferSnapshot.discardUnsubmitted(buffer, allocator, failure);
                }
            }
            throw failure;
        }
    }

    private boolean matches(SourceSlot[] slots, VertexBuffer[] candidates) {
        if (slots == null || candidates == null) {
            return slots == null && candidates == null;
        }
        if (slots.length != candidates.length) {
            return false;
        }
        for (int i = 0; i < slots.length; i++) {
            if (!slots[i].matches(candidates[i])
                    || slots[i].buffer >= 0 && !buffers[slots[i].buffer].matches(candidates[i])) {
                return false;
            }
        }
        return true;
    }

    private boolean matches(int index, VertexBuffer candidate) {
        return index < 0 ? candidate == null : buffers[index].matches(candidate);
    }

    private static boolean omitted(VertexBuffer source) {
        return source.getUsage() == Usage.CpuOnly || source.getBufferType() == Type.Index
                || source.getBufferType() == Type.InterleavedData;
    }

    private static void requireGpuInput(VertexBuffer source, String role) {
        if (source == null || source.getUsage() == Usage.CpuOnly) {
            throw new IllegalArgumentException("A GPU vertex buffer is required for " + role);
        }
    }

    private static void require(IdentityHashMap<VertexBuffer, Boolean> required,
            VertexBuffer source, boolean layoutOnly) {
        Boolean previous = required.get(source);
        required.put(source, previous == null ? layoutOnly : previous && layoutOnly);
    }

    private static SourceSlot[] slots(VertexBuffer[] sources, IdentityHashMap<VertexBuffer, Integer> positions) {
        SourceSlot[] result = new SourceSlot[sources.length];
        for (int i = 0; i < sources.length; i++) {
            Integer index = positions.get(sources[i]);
            result[i] = new SourceSlot(sources[i], index == null ? -1 : index);
        }
        return result;
    }

    private static int[] activeSlots(SourceSlot[] slots, boolean meshAttributes) {
        int count = 0;
        for (SourceSlot slot : slots) {
            if (!meshAttributes || !slot.omitted) {
                count++;
            }
        }
        int[] result = new int[count];
        int cursor = 0;
        for (SourceSlot slot : slots) {
            if (!meshAttributes || !slot.omitted) {
                result[cursor++] = slot.buffer;
            }
        }
        return result;
    }

    private static VertexBuffer[] select(VertexBuffer[] owned, int[] slots) {
        VertexBuffer[] result = new VertexBuffer[slots.length];
        for (int i = 0; i < slots.length; i++) {
            result[i] = owned[slots[i]];
        }
        return result;
    }

    private static final class SourceSlot {
        final WeakReference<VertexBuffer> source;
        final Type type;
        final Usage usage;
        final boolean omitted;
        final int buffer;

        SourceSlot(VertexBuffer source, int buffer) {
            this.source = new WeakReference<>(source);
            type = source.getBufferType();
            usage = source.getUsage();
            omitted = omitted(source);
            this.buffer = buffer;
        }

        boolean matches(VertexBuffer candidate) {
            return candidate != null && source.get() == candidate && candidate.getBufferType() == type
                    && candidate.getUsage() == usage;
        }
    }

    /** Mutable execution-side objects, owned exclusively by the consuming device thread. */
    static final class ExecutionInput {
        final VertexBuffer[] attributes;
        final VertexBuffer interleaved;
        final VertexBuffer[] instances;
        final VertexBuffer indices;
        private final VertexBuffer[] owned;
        private final LegacyVertexBufferSnapshot.ExecutionAllocator allocator;

        private ExecutionInput(VertexBuffer[] attributes, VertexBuffer interleaved,
                VertexBuffer[] instances, VertexBuffer indices, VertexBuffer[] owned,
                LegacyVertexBufferSnapshot.ExecutionAllocator allocator) {
            this.attributes = attributes;
            this.interleaved = interleaved;
            this.instances = instances;
            this.indices = indices;
            this.owned = owned;
            this.allocator = allocator;
        }

        /** Each independently owned buffer appears once, including metadata-only interleaved views. */
        VertexBuffer[] ownedBuffers() {
            return owned.clone();
        }

        /** Device owner calls after all CPU/GPU uses and native buffer deletion. May retry failed releases. */
        void releaseCpuData() {
            for (VertexBuffer buffer : owned) {
                if (buffer.getId() != -1) {
                    throw new IllegalStateException("All native input buffers must retire before releasing CPU storage");
                }
            }
            for (VertexBuffer buffer : owned) {
                LegacyVertexBufferSnapshot.releaseExecutionData(buffer, allocator);
            }
        }
    }
}
