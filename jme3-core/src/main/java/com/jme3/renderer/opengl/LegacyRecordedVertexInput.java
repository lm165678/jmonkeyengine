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
package com.jme3.renderer.opengl;

import com.jme3.scene.VertexBuffer;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.VertexBuffer.Usage;
import com.jme3.shader.bufferobject.BufferObject;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Frozen legacy input combining CPU-owned attributes and canonical GPU aliases.
 * CPU inputs use the existing bounded snapshot implementation. Alias resolution
 * happens before CPU capture, so aliased placeholder data, revisions and native
 * IDs are never read. Capture/matching require exclusive producer ownership.
 *
 * <p>Only current input metadata changes on a later capture; previously recorded
 * inputs retain their original CPU snapshots and alias storage identities. The
 * caller must retain every {@link #dependencies()} entry through CPU/GPU
 * completion and keep its device mirror alive. The resolver returns null for an
 * ordinary CPU stream and must not allocate a replacement native buffer. Index
 * and interleaved backing aliases are rejected. Strided aliases in the mesh
 * attribute array cannot coexist with interleaved backing: the unchanged legacy
 * driver would source their bytes from that backing. Instance-array aliases may
 * have independent strides.</p>
 *
 * <p>Execution reconstruction creates independent CPU buffers plus borrowed
 * alias views. Only {@link ExecutionInput#ownedBuffers()} may be uploaded or
 * deleted as independent buffers. Alias native storage is deleted exclusively
 * by its canonical owner. The execution resolver must return the already
 * uploaded, clean BufferObject belonging to the requested storage generation;
 * neither this helper nor shareVertexBufferStorage uploads CPU shadow contents.
 * Caller-side version caches should reuse reconstructed inputs.</p>
 *
 * <p>The recording backend uses the shared reconstruction overload: CPU buffers
 * are immutable resource versions, resolved once by the device owner, just like
 * canonical aliases. Such input views own no buffer payload; destroying a view
 * must not delete its borrowed vertex/index buffers. The standalone overload
 * retains its original independent-allocation behavior for snapshot diagnostics.</p>
 *
 * <pre>{@code
 * // 第一步：生产线程先建立共享 VB 到 canonical storage 的映射，再捕获混合输入。
 * LegacyRecordedVertexInput input = LegacyRecordedVertexInput.capture(
 *         attributes, interleaved, instances, indices, aliases::resolve, byteBudget);
 * // 第二步：Input 的生命周期必须同时持有 input.aliasStorages()。
 * // sameSources 用于寻找缓存槽；matches 再检查 CPU revision、布局和 storage 版本。
 * if (!input.matches(attributes, interleaved, instances, indices, aliases::resolve)) {
 *     input = LegacyRecordedVertexInput.capture(
 *             attributes, interleaved, instances, indices, aliases::resolve, byteBudget);
 * }
 * // 第三步：设备线程先执行 BufferObject 上传，再解析共享 storage，最后建立输入。
 * LegacyRecordedVertexInput.ExecutionInput execution =
 *         input.createExecutionInput(storageTable::resolveUploadedBuffer, driver);
 * // 使用 execution.attributes/interleaved/instances/indices 发出绘制。
 * // 间接实例数来自 GPU 命令，不能从 CPU 占位或 storage capacity 推算。
 * // 第四步：CPU/GPU 使用结束后只删除 ownedBuffers，再释放 CPU 分配。
 * for (VertexBuffer owned : execution.ownedBuffers()) {
 *     driver.RGIDeleteBuffer(owned);
 * }
 * execution.releaseCpuData();
 * // 别名 view 随 input 丢弃；共享 native BufferObject 由 storage owner 退休。
 * }</pre>
 */
final class LegacyRecordedVertexInput {
    private static final int MAX_SOURCE_SLOTS = 256;

    private final Sources sources;
    private final LegacyVertexInputSnapshot cpu;
    private final Slot[] attributes;
    private final Slot[] instances;
    private final Alias[] aliases;
    private final boolean indexed;

    private LegacyRecordedVertexInput(Sources sources, LegacyVertexInputSnapshot cpu,
            Slot[] attributes, Slot[] instances, Alias[] aliases, boolean indexed) {
        this.sources = sources;
        this.cpu = cpu;
        this.attributes = attributes;
        this.instances = instances;
        this.aliases = aliases;
        this.indexed = indexed;
    }

    static LegacyRecordedVertexInput capture(VertexBuffer[] attributes, VertexBuffer interleaved,
            VertexBuffer[] instances, VertexBuffer indices,
            Function<VertexBuffer, LegacyVertexBufferAlias<LegacyBufferStorage>> aliasResolver,
            long maximumBytes) {
        return capture(attributes, interleaved, instances, indices, aliasResolver, maximumBytes, null);
    }

    static LegacyRecordedVertexInput capture(VertexBuffer[] attributes, VertexBuffer interleaved,
            VertexBuffer[] instances, VertexBuffer indices,
            Function<VertexBuffer, LegacyVertexBufferAlias<LegacyBufferStorage>> aliasResolver,
            long maximumBytes, LegacyVertexInputSnapshot.SnapshotResolver cpuResolver) {
        Objects.requireNonNull(attributes, "attributes");
        Objects.requireNonNull(aliasResolver, "aliasResolver");
        LegacyVertexBufferSnapshot.requireBudget(0, maximumBytes);
        long slots = (long) attributes.length + (instances == null ? 0 : instances.length)
                + (interleaved == null ? 0 : 1) + (indices == null ? 0 : 1);
        if (slots > MAX_SOURCE_SLOTS) {
            throw new IllegalArgumentException("Too many recorded vertex-input source slots");
        }
        VertexBuffer[] sourceAttributes = attributes.clone();
        VertexBuffer[] sourceInstances = instances == null ? null : instances.clone();
        IdentityHashMap<VertexBuffer, LegacyVertexBufferAlias<LegacyBufferStorage>> resolved = new IdentityHashMap<>();
        resolve(interleaved, aliasResolver, resolved);
        resolve(indices, aliasResolver, resolved);
        if (resolved.get(interleaved) != null || resolved.get(indices) != null) {
            throw new IllegalArgumentException("Index and interleaved backing aliases are unsupported");
        }
        for (VertexBuffer source : sourceAttributes) {
            resolve(Objects.requireNonNull(source, "attribute"), aliasResolver, resolved);
        }
        if (sourceInstances != null) {
            for (VertexBuffer source : sourceInstances) {
                resolve(Objects.requireNonNull(source, "instance"), aliasResolver, resolved);
            }
        }
        List<Alias> aliases = new ArrayList<>();
        IdentityHashMap<VertexBuffer, Integer> aliasIndices = new IdentityHashMap<>();
        List<VertexBuffer> cpuAttributes = new ArrayList<>();
        List<VertexBuffer> cpuInstances = sourceInstances == null ? null : new ArrayList<>();
        List<Slot> attributeSlots = captureSlots(sourceAttributes, false, interleaved,
                resolved, aliasIndices, aliases, cpuAttributes);
        List<Slot> instanceSlots = sourceInstances == null ? null
                : captureSlots(sourceInstances, true, interleaved, resolved, aliasIndices, aliases, cpuInstances);
        LegacyVertexInputSnapshot cpu = LegacyVertexInputSnapshot.capture(
                cpuAttributes.toArray(new VertexBuffer[0]), interleaved,
                cpuInstances == null ? null : cpuInstances.toArray(new VertexBuffer[0]),
                indices, maximumBytes, cpuResolver);
        LegacyRecordedVertexInput result = new LegacyRecordedVertexInput(
                new Sources(sourceAttributes, interleaved, sourceInstances, indices,
                        resolved), cpu, attributeSlots.toArray(new Slot[0]),
                instanceSlots == null ? null : instanceSlots.toArray(new Slot[0]),
                aliases.toArray(new Alias[0]), indices != null);
        if (!result.matches(attributes, interleaved, instances, indices, aliasResolver)) {
            throw new ConcurrentModificationException("Vertex input changed during mixed capture");
        }
        return result;
    }

    private static void resolve(VertexBuffer source,
            Function<VertexBuffer, LegacyVertexBufferAlias<LegacyBufferStorage>> resolver,
            IdentityHashMap<VertexBuffer, LegacyVertexBufferAlias<LegacyBufferStorage>> resolved) {
        if (source != null && !resolved.containsKey(source)) {
            LegacyVertexBufferAlias<LegacyBufferStorage> alias = resolver.apply(source);
            if (alias != null && !alias.matches(source, alias.storage(), alias.storage().byteSize())) {
                throw new IllegalArgumentException("Alias does not describe this source and canonical capacity");
            }
            resolved.put(source, alias);
        }
    }

    private static List<Slot> captureSlots(VertexBuffer[] sources, boolean instanceArray,
            VertexBuffer interleaved,
            IdentityHashMap<VertexBuffer, LegacyVertexBufferAlias<LegacyBufferStorage>> resolved,
            IdentityHashMap<VertexBuffer, Integer> aliasIndices, List<Alias> aliases,
            List<VertexBuffer> cpuSources) {
        List<Slot> result = new ArrayList<>();
        int cpuIndex = 0;
        for (VertexBuffer source : sources) {
            LegacyVertexBufferAlias<LegacyBufferStorage> alias = resolved.get(source);
            if (alias == null) {
                cpuSources.add(source);
                if (instanceArray || !omitted(source)) {
                    result.add(new Slot(false, cpuIndex++));
                }
            } else {
                if (omitted(source) || !instanceArray && interleaved != null && source.getStride() != 0) {
                    throw new IllegalArgumentException("Alias conflicts with legacy vertex-input routing");
                }
                Integer index = aliasIndices.get(source);
                if (index == null) {
                    index = aliases.size();
                    aliasIndices.put(source, index);
                    aliases.add(new Alias(source, alias));
                }
                result.add(new Slot(true, index));
            }
        }
        return result;
    }

    /** Source identities and array slot structure only, independent of revision or layout changes. */
    boolean sameSources(VertexBuffer[] attributes, VertexBuffer interleaved,
            VertexBuffer[] instances, VertexBuffer indices) {
        return sources.same(attributes, interleaved, instances, indices);
    }

    boolean referencesSource(VertexBuffer source) {
        for (Source slot : sources.unique) {
            if (slot.reference.get() == source) {
                return true;
            }
        }
        return false;
    }

    boolean matches(VertexBuffer[] attributes, VertexBuffer interleaved,
            VertexBuffer[] instances, VertexBuffer indices,
            Function<VertexBuffer, LegacyVertexBufferAlias<LegacyBufferStorage>> aliasResolver) {
        Objects.requireNonNull(aliasResolver, "aliasResolver");
        if (!sameSources(attributes, interleaved, instances, indices)) {
            return false;
        }
        return matchesKnownSources(attributes, interleaved, instances, indices, aliasResolver, false);
    }

    /** Caller verifies source identities and owns the alias-table generation. */
    boolean matchesKnownSources(VertexBuffer[] attributes, VertexBuffer interleaved,
            VertexBuffer[] instances, VertexBuffer indices,
            Function<VertexBuffer, LegacyVertexBufferAlias<LegacyBufferStorage>> aliasResolver,
            boolean unchangedAliasLayout) {
        if (aliases.length == 0 && unchangedAliasLayout) {
            // CPU revisions, data identity and complete layouts are still checked.
            return cpu.matches(attributes, interleaved, instances, indices);
        }
        for (Source source : sources.unique) {
            VertexBuffer candidate = source.reference.get();
            if (candidate == null) {
                return false;
            }
            LegacyVertexBufferAlias<LegacyBufferStorage> current = aliasResolver.apply(candidate);
            if (source.alias == null) {
                if (current != null) {
                    return false;
                }
            } else if (current == null
                    || !source.alias.matches(candidate, current.storage(), current.byteCapacity())
                    || !current.matches(candidate, current.storage(), current.storage().byteSize())) {
                return false;
            }
        }
        if (aliases.length == 0) {
            return cpu.matches(attributes, interleaved, instances, indices);
        }
        return cpu.matches(sources.cpuAttributes(attributes), interleaved,
                sources.cpuInstances(instances), indices);
    }

    long byteSize() {
        return cpu.byteSize();
    }

    LegacyVertexBufferSnapshot[] cpuBuffers() {
        return cpu.buffers();
    }

    com.jme3.renderer.rgi.RGIResource[] dependencies() {
        LegacyVertexBufferSnapshot[] buffers = cpu.buffers();
        LegacyBufferStorage[] storages = aliasStorages();
        com.jme3.renderer.rgi.RGIResource[] result =
                new com.jme3.renderer.rgi.RGIResource[buffers.length + storages.length];
        System.arraycopy(buffers, 0, result, 0, buffers.length);
        System.arraycopy(storages, 0, result, buffers.length, storages.length);
        return result;
    }

    boolean hasIndices() {
        return indexed;
    }

    /** Unique canonical dependencies; the returned array does not expose mutable input metadata. */
    LegacyBufferStorage[] aliasStorages() {
        IdentityHashMap<LegacyBufferStorage, Boolean> seen = new IdentityHashMap<>();
        List<LegacyBufferStorage> result = new ArrayList<>();
        for (Alias alias : aliases) {
            LegacyBufferStorage storage = alias.snapshot.storage();
            if (seen.put(storage, Boolean.TRUE) == null) {
                result.add(storage);
            }
        }
        return result.toArray(new LegacyBufferStorage[0]);
    }

    /**
     * Validates alias ranges known from a direct draw. Divisors use the native
     * addressing rule: firstInstance + floor(instance / divisor). For indexed
     * per-vertex inputs maxVertex is only the existing driver's range hint, not
     * proof of the actual index values or a vertex count; their index/base-vertex
     * validity remains the caller's existing contract. This method does not
     * validate CPU streams or guess indirect counts from storage capacity.
     */
    void validateDirectDraw(int firstVertex, int vertexCount, int instanceCount,
            int firstInstance, boolean indexed, int maxVertex) {
        if (firstVertex < 0 || vertexCount < 0 || instanceCount < 0
                || firstInstance < 0 || maxVertex < 0 || indexed && !this.indexed) {
            throw new IllegalArgumentException("Invalid direct draw addressing");
        }
        if (vertexCount == 0 || instanceCount == 0) {
            return;
        }
        for (Alias alias : aliases) {
            if (alias.divisor > 0) {
                long elements = ((long) instanceCount + alias.divisor - 1) / alias.divisor;
                alias.snapshot.validateElementRange(firstInstance, elements);
            } else if (!indexed) {
                alias.snapshot.validateElementRange(firstVertex, vertexCount);
            }
        }
    }

    ExecutionInput createExecutionInput(Function<LegacyBufferStorage, BufferObject> resolver, OpenGLDrv driver) {
        return createExecutionInput(resolver, driver, LegacyVertexBufferSnapshot.DIRECT_ALLOCATOR);
    }

    ExecutionInput createExecutionInput(Function<LegacyBufferStorage, BufferObject> resolver,
            OpenGLDrv driver, LegacyVertexBufferSnapshot.ExecutionAllocator allocator) {
        return createExecutionInput(resolver, driver, allocator, null);
    }

    /** Shared CPU versions and aliases are borrowed; their resource owners perform native retirement. */
    ExecutionInput createSharedExecutionInput(Function<LegacyBufferStorage, BufferObject> resolver,
            OpenGLDrv driver, Function<LegacyVertexBufferSnapshot, VertexBuffer> cpuResolver) {
        return createExecutionInput(resolver, driver, LegacyVertexBufferSnapshot.DIRECT_ALLOCATOR,
                Objects.requireNonNull(cpuResolver, "cpuResolver"));
    }

    private ExecutionInput createExecutionInput(Function<LegacyBufferStorage, BufferObject> resolver,
            OpenGLDrv driver, LegacyVertexBufferSnapshot.ExecutionAllocator allocator,
            Function<LegacyVertexBufferSnapshot, VertexBuffer> cpuResolver) {
        Objects.requireNonNull(resolver, "resolver");
        Objects.requireNonNull(driver, "driver");
        Objects.requireNonNull(allocator, "allocator");
        LegacyVertexInputSnapshot.ExecutionInput owned = cpuResolver == null ? cpu.createExecutionInput(allocator)
                : cpu.createSharedExecutionInput(cpuResolver);
        try {
            VertexBuffer[] borrowed = new VertexBuffer[aliases.length];
            IdentityHashMap<LegacyBufferStorage, BufferObject> resolved = new IdentityHashMap<>();
            for (int i = 0; i < aliases.length; i++) {
                LegacyVertexBufferAlias<LegacyBufferStorage> alias = aliases[i].snapshot;
                BufferObject storage = resolved.get(alias.storage());
                if (storage == null) {
                    storage = Objects.requireNonNull(resolver.apply(alias.storage()), "execution storage");
                    if (storage.getId() < 0 || storage.isUpdateNeeded()
                            || storage.getDataSize() != alias.storage().byteSize()) {
                        throw new IllegalStateException("Resolve an uploaded, clean canonical storage generation");
                    }
                    resolved.put(alias.storage(), storage);
                }
                borrowed[i] = alias.createExecutionView();
                driver.RGIShareVertexBufferStorage(borrowed[i], storage);
            }
            return new ExecutionInput(select(attributes, owned.attributes, borrowed), owned.interleaved,
                    instances == null ? null : select(instances, owned.instances, borrowed), owned.indices, owned);
        } catch (RuntimeException | Error failure) {
            for (VertexBuffer buffer : owned.ownedBuffers()) {
                try {
                    LegacyVertexBufferSnapshot.releaseExecutionData(buffer, allocator);
                } catch (RuntimeException | Error cleanup) {
                    if (cleanup != failure) {
                        failure.addSuppressed(cleanup);
                    }
                }
            }
            throw failure;
        }
    }

    private static VertexBuffer[] select(Slot[] slots, VertexBuffer[] cpu, VertexBuffer[] aliases) {
        VertexBuffer[] result = new VertexBuffer[slots.length];
        for (int i = 0; i < slots.length; i++) {
            Slot slot = slots[i];
            result[i] = slot.alias ? aliases[slot.index] : cpu[slot.index];
        }
        return result;
    }

    private static boolean omitted(VertexBuffer source) {
        return source.getUsage() == Usage.CpuOnly || source.getBufferType() == Type.Index
                || source.getBufferType() == Type.InterleavedData;
    }

    private static final class Slot {
        final boolean alias;
        final int index;

        Slot(boolean alias, int index) {
            this.alias = alias;
            this.index = index;
        }
    }

    private static final class Alias {
        final LegacyVertexBufferAlias<LegacyBufferStorage> snapshot;
        final int divisor;

        Alias(VertexBuffer source, LegacyVertexBufferAlias<LegacyBufferStorage> snapshot) {
            this.snapshot = snapshot;
            divisor = source.getInstanceSpan();
        }
    }

    private static final class Source {
        final WeakReference<VertexBuffer> reference;
        final LegacyVertexBufferAlias<LegacyBufferStorage> alias;

        Source(VertexBuffer source, LegacyVertexBufferAlias<LegacyBufferStorage> alias) {
            reference = new WeakReference<>(source);
            this.alias = alias;
        }
    }

    private static final class Sources {
        final Source[] attributes;
        final Source[] instances;
        final WeakReference<VertexBuffer> interleaved;
        final WeakReference<VertexBuffer> indices;
        final Source[] unique;

        Sources(VertexBuffer[] attributes, VertexBuffer interleaved, VertexBuffer[] instances, VertexBuffer indices,
                IdentityHashMap<VertexBuffer, LegacyVertexBufferAlias<LegacyBufferStorage>> resolved) {
            IdentityHashMap<VertexBuffer, Source> slots = new IdentityHashMap<>();
            for (var entry : resolved.entrySet()) {
                slots.put(entry.getKey(), new Source(entry.getKey(), entry.getValue()));
            }
            this.attributes = refs(attributes, slots);
            this.instances = instances == null ? null : refs(instances, slots);
            this.interleaved = interleaved == null ? null : new WeakReference<>(interleaved);
            this.indices = indices == null ? null : new WeakReference<>(indices);
            unique = slots.values().toArray(new Source[0]);
        }

        boolean same(VertexBuffer[] attributes, VertexBuffer interleaved, VertexBuffer[] instances, VertexBuffer indices) {
            return same(this.attributes, attributes) && same(this.instances, instances)
                    && same(this.interleaved, interleaved) && same(this.indices, indices);
        }

        VertexBuffer[] cpuAttributes(VertexBuffer[] candidates) {
            return cpu(attributes, candidates);
        }

        VertexBuffer[] cpuInstances(VertexBuffer[] candidates) {
            return instances == null ? null : cpu(instances, candidates);
        }

        private static VertexBuffer[] cpu(Source[] slots, VertexBuffer[] candidates) {
            int length = 0;
            for (Source slot : slots) {
                if (slot.alias == null) {
                    length++;
                }
            }
            VertexBuffer[] result = new VertexBuffer[length];
            int target = 0;
            for (int i = 0; i < slots.length; i++) {
                if (slots[i].alias == null) {
                    result[target++] = candidates[i];
                }
            }
            return result;
        }

        private static Source[] refs(VertexBuffer[] buffers, IdentityHashMap<VertexBuffer, Source> sources) {
            Source[] result = new Source[buffers.length];
            for (int i = 0; i < result.length; i++) {
                result[i] = sources.get(buffers[i]);
            }
            return result;
        }

        private static boolean same(Source[] sources, VertexBuffer[] candidates) {
            if (sources == null || candidates == null) {
                return sources == null && candidates == null;
            }
            if (sources.length != candidates.length) {
                return false;
            }
            for (int i = 0; i < sources.length; i++) {
                if (candidates[i] == null || sources[i].reference.get() != candidates[i]) {
                    return false;
                }
            }
            return true;
        }

        private static boolean same(WeakReference<VertexBuffer> source, VertexBuffer candidate) {
            return source == null ? candidate == null : candidate != null && source.get() == candidate;
        }
    }

    /** Device-owned CPU buffers and non-owning alias layouts for one immutable input. */
    static final class ExecutionInput {
        final VertexBuffer[] attributes;
        final VertexBuffer interleaved;
        final VertexBuffer[] instances;
        final VertexBuffer indices;
        private final LegacyVertexInputSnapshot.ExecutionInput cpu;
        private final Thread owner = Thread.currentThread();

        ExecutionInput(VertexBuffer[] attributes, VertexBuffer interleaved, VertexBuffer[] instances,
                VertexBuffer indices, LegacyVertexInputSnapshot.ExecutionInput cpu) {
            this.attributes = attributes;
            this.interleaved = interleaved;
            this.instances = instances;
            this.indices = indices;
            this.cpu = cpu;
        }

        VertexBuffer[] ownedBuffers() {
            return cpu.ownedBuffers();
        }

        /** Native deletion precedes this call. Successful releases are not repeated on retry. */
        void releaseCpuData() {
            if (Thread.currentThread() != owner) {
                throw new IllegalStateException("Execution input belongs to its device owner");
            }
            cpu.releaseCpuData();
        }
    }
}
