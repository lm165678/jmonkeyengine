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

import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.bufferobject.BufferRegion;
import com.jme3.shader.bufferobject.DirtyRegionsIterator;
import com.jme3.util.BufferUtils;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * One fixed legacy buffer allocation shared by SSBO, indirect and vertex views.
 * CPU revisions do not change this identity: explicit ordered upload snapshots
 * change contents, while compute writes leave CPU upload state untouched.
 * Capacity or hint changes require another allocation epoch and a complete,
 * notified CPU update. Debug name changes preserve allocation identity; the
 * execution object's first label remains unchanged in this slice.
 * Producer matching uses a weak source identity and never reads its native ID.
 * The owner must bound live storage, upload payloads and registered versions.
 *
 * <p>Execution objects belong to their creating device thread. Their CPU memory
 * is only an upload shadow and may become stale after GPU writes. Binding a
 * clean execution object must not upload that shadow. A reset requires a new
 * complete initialization before reuse; context-loss recovery must establish
 * authoritative contents rather than treating an old shadow as GPU history.
 * Delete the native buffer before releasing CPU memory; failed release retains
 * the original allocation for cleanup retry only, and blocks further execution.
 * Shared vertex views own neither
 * this buffer's native ID nor its CPU memory.</p>
 *
 * <p>Playback may retain an idle superseded allocation in its bounded cache after
 * all CPU/GPU uses retire. Assigning it to a new epoch preserves native ownership
 * but requires a complete upload before binding, and rejects old-epoch uploads.</p>
 *
 * <p>Source native reset is not a GPU-history transfer protocol. Observing dirty
 * state without a CPU revision makes the next CPU update ambiguous and requires
 * explicit authoritative initialization. A reset followed by a CPU notification
 * between helper calls is indistinguishable from an ordinary full CPU update in
 * the existing BufferObject API. Source lifecycle must use the renderer/owner
 * and context-generation contract; this helper does not detect every reset.</p>
 *
 * <pre>{@code
 * // 第一步：生产线程创建固定存储版本；CPU revision 变化不替换此 identity。
 * LegacyBufferStorage storage = LegacyBufferStorage.capture(source, 64L * 1024 * 1024);
 * // 合法限长/扩容：先通知完整 CPU 更新，确认旧 epoch 可替换，再创建新的 storage。
 * // if (!storage.matches(source) && !storage.permitsReplacement(source)) {
 * //     throw new IllegalStateException(storage.describeMismatch(source));
 * // }
 * LegacyBufferUploadSnapshot.Capture captured = LegacyBufferUploadSnapshot.capture(
 *         storage, source, true, 64L * 1024 * 1024, 1024);
 * // 第二步：成功登记并追加 captured.snapshot() 命令后，才消费源 dirty 状态。
 * captured.acknowledge(source);
 * // 第三步：设备线程为 storage 创建一次执行对象，按序上传；后续绑定不重新上传。
 * BufferObject execution = storage.createExecutionBuffer();
 * captured.snapshot().applyToExecutionBuffer(execution);
 * driver.RGIUpdateShaderStorageBufferObjectData(execution);
 * // compute、indirect 与 vertex alias 都引用同一 storage/execution。
 * // 第四步：CPU/GPU 持有全部退休后，设备线程删除 native，再释放原始 CPU allocation。
 * driver.RGIDeleteBuffer(execution);
 * LegacyBufferStorage.releaseExecutionData(execution);
 * }</pre>
 */
final class LegacyBufferStorage implements RGIBuffer {
    private final WeakReference<BufferObject> source;
    private volatile boolean superseded;
    private final int bytes;
    private final BufferObject.AccessHint access;
    private final BufferObject.NatureHint nature;
    private final String name;
    private final long captureRevision;
    private final Thread producer = Thread.currentThread();
    private boolean acknowledged;
    private long acknowledgedRevision;
    private boolean unversionedDirtyObserved;

    private static final LegacyBufferObjectSnapshot.ExecutionAllocator ALLOCATOR
            = new LegacyBufferObjectSnapshot.ExecutionAllocator() {
        @Override
        public ByteBuffer allocate(int bytes) {
            return BufferUtils.createByteBuffer(bytes);
        }

        @Override
        public void release(ByteBuffer allocation) {
            BufferUtils.destroyDirectBuffer(allocation);
        }
    };

    private LegacyBufferStorage(BufferObject source, long maximumBytes) {
        Objects.requireNonNull(source, "source");
        bytes = source.getDataSize();
        access = source.getAccessHint();
        nature = source.getNatureHint();
        name = source.getName();
        captureRevision = source.getDataRevision();
        if (maximumBytes < 0 || bytes < 0 || bytes > maximumBytes || access == null
                || access == BufferObject.AccessHint.CpuOnly || nature == null
                || name != null && name.length() > 65536) {
            throw new IllegalArgumentException("A bounded GPU buffer allocation and valid hints are required");
        }
        this.source = new WeakReference<>(source);
        if (!matches(source)) {
            throw new IllegalStateException("Buffer allocation changed during capture");
        }
    }

    static LegacyBufferStorage capture(BufferObject source, long maximumBytes) {
        return new LegacyBufferStorage(source, maximumBytes);
    }

    long byteSize() {
        return bytes;
    }

    /** A published replacement may recycle this allocation only after all CPU/GPU holds end. */
    void markSuperseded() {
        if (Thread.currentThread() != producer) {
            throw new IllegalStateException("Storage replacement belongs to its producer");
        }
        superseded = true;
    }

    boolean isSuperseded() {
        return superseded;
    }

    boolean sameAllocationLayout(LegacyBufferStorage other) {
        return bytes == other.bytes && access == other.access && nature == other.nature;
    }

    static boolean canRecycleExecutionBuffer(BufferObject buffer) {
        return buffer instanceof ExecutionBuffer && ((ExecutionBuffer) buffer).canRecycle();
    }

    void reuseExecutionBuffer(BufferObject buffer) {
        ExecutionBuffer execution = (ExecutionBuffer) buffer;
        if (!sameAllocationLayout(execution.storage) || !execution.canRecycle()) {
            throw new IllegalStateException("Only completed compatible execution allocations can be reused");
        }
        execution.storage = this;
        execution.pending.clear();
        execution.initializationRequired = true;
        execution.setName(name);
    }

    /** Producer-only matching; binding slots, names, native IDs and CPU revisions are independent. */
    boolean matches(BufferObject candidate) {
        if (Thread.currentThread() != producer) {
            throw new IllegalStateException("Source allocation matching belongs to the producer");
        }
        return candidate != null && source.get() == candidate && bytes == candidate.getDataSize()
                && access == candidate.getAccessHint() && nature == candidate.getNatureHint();
    }

    /** Detailed metadata diagnosis without reading native IDs or copying CPU contents. */
    String describeMismatch(BufferObject candidate) {
        if (Thread.currentThread() != producer) {
            throw new IllegalStateException("Source allocation diagnosis belongs to the producer");
        }
        String old = "oldBytes=" + bytes + " oldAccess=" + access + " oldNature=" + nature
                + " oldName=" + name + " oldRevision=" + (acknowledged ? acknowledgedRevision : captureRevision);
        if (candidate == null) {
            return old + " newSource=null";
        }
        return old + " newBytes=" + candidate.getDataSize() + " newAccess=" + candidate.getAccessHint()
                + " newNature=" + candidate.getNatureHint() + " newName=" + candidate.getName()
                + " newRevision=" + candidate.getDataRevision() + " sameSource=" + (source.get() == candidate)
                + " updateNeeded=" + candidate.isUpdateNeeded() + " observedReset=" + unversionedDirtyObserved;
    }

    /**
     * Tests evidence for a new allocation without copying its payload or consuming
     * source dirty state. Publish/retire epochs only after the replacement's full
     * initialization command is registered, appended and acknowledged successfully.
     * The old driver may prepare/rewind CPU data through its dirty iterator; any
     * revision or metadata change during this preflight rejects and may be retried.
     */
    boolean permitsReplacement(BufferObject candidate) {
        if (Thread.currentThread() != producer) {
            throw new IllegalStateException("Allocation replacement belongs to the producer");
        }
        if (candidate == null || source.get() != candidate || !acknowledged || unversionedDirtyObserved) {
            return false;
        }
        long revision = candidate.getDataRevision();
        if (revision == acknowledgedRevision) {
            if (candidate.isUpdateNeeded()) {
                unversionedDirtyObserved = true;
            }
            return false;
        }
        int nextBytes = candidate.getDataSize();
        BufferObject.AccessHint nextAccess = candidate.getAccessHint();
        BufferObject.NatureHint nextNature = candidate.getNatureHint();
        if (!candidate.isUpdateNeeded() || nextBytes < 0 || nextAccess == null
                || nextAccess == BufferObject.AccessHint.CpuOnly || nextNature == null
                || nextBytes == bytes && nextAccess == access && nextNature == nature) {
            return false;
        }
        boolean complete = LegacyBufferUploadSnapshot.coversCompleteUpdate(candidate, nextBytes);
        return complete && candidate.getDataRevision() == revision && candidate.isUpdateNeeded()
                && candidate.getDataSize() == nextBytes && candidate.getAccessHint() == nextAccess
                && candidate.getNatureHint() == nextNature;
    }

    /** Native resets may set dirty flags without making the CPU shadow authoritative again. */
    boolean needsUpload(BufferObject candidate) {
        checkProducer(candidate);
        if (acknowledged && acknowledgedRevision == candidate.getDataRevision()) {
            if (candidate.isUpdateNeeded()) {
                unversionedDirtyObserved = true;
            }
            return false;
        }
        return true;
    }

    boolean hasUnversionedDirty() {
        if (Thread.currentThread() != producer) {
            throw new IllegalStateException("Upload acknowledgments belong to the producer");
        }
        return unversionedDirtyObserved;
    }

    boolean hasInitialization() {
        if (Thread.currentThread() != producer) {
            throw new IllegalStateException("Upload acknowledgments belong to the producer");
        }
        return acknowledged;
    }

    void acknowledgeRevision(BufferObject candidate, long revision) {
        checkProducer(candidate);
        acknowledgedRevision = revision;
        acknowledged = true;
        unversionedDirtyObserved = false;
    }

    private void checkProducer(BufferObject candidate) {
        if (Thread.currentThread() != producer || !matches(candidate)) {
            throw new IllegalStateException("Upload history belongs to this allocation's exclusive producer");
        }
    }

    BufferObject createExecutionBuffer() {
        return createExecutionBuffer(ALLOCATOR);
    }

    BufferObject createExecutionBuffer(LegacyBufferObjectSnapshot.ExecutionAllocator allocator) {
        Objects.requireNonNull(allocator, "allocator");
        ByteBuffer allocation = null;
        try {
            allocation = Objects.requireNonNull(allocator.allocate(bytes), "allocation");
            if (!allocation.isDirect() || allocation.isReadOnly() || allocation.capacity() != bytes) {
                throw new IllegalArgumentException("Execution storage must be writable direct memory of the requested size");
            }
            allocation.clear();
            return new ExecutionBuffer(this, allocation, allocator);
        } catch (RuntimeException | Error failure) {
            if (allocation != null) {
                try {
                    allocator.release(allocation);
                } catch (RuntimeException | Error cleanup) {
                    if (cleanup != failure) {
                        failure.addSuppressed(cleanup);
                    }
                }
            }
            throw failure;
        }
    }

    static void releaseExecutionData(BufferObject buffer) {
        if (!(buffer instanceof ExecutionBuffer)) {
            throw new IllegalArgumentException("Expected canonical execution buffer storage");
        }
        ((ExecutionBuffer) buffer).releaseData();
    }

    static void apply(LegacyBufferUploadSnapshot snapshot, BufferObject buffer) {
        if (!(buffer instanceof ExecutionBuffer)) {
            throw new IllegalArgumentException("Expected canonical execution buffer storage");
        }
        ((ExecutionBuffer) buffer).apply(snapshot);
    }

    private static final class ExecutionBuffer extends BufferObject {
        private LegacyBufferStorage storage;
        private final Thread owner = Thread.currentThread();
        private final LegacyBufferObjectSnapshot.ExecutionAllocator allocator;
        private final List<UploadRegion> pending = new ArrayList<>();
        private ByteBuffer allocation;
        private boolean released;
        private boolean retiring;
        private boolean initializationRequired = true;
        private final DirtyRegionsIterator uploads = new DirtyRegionsIterator(this) {
            private int cursor;

            @Override
            public void rewind() {
                cursor = 0;
            }

            @Override
            public boolean hasNext() {
                for (int i = cursor; i < pending.size(); i++) {
                    if (pending.get(i).isDirty()) {
                        return true;
                    }
                }
                return false;
            }

            @Override
            public BufferRegion next() {
                while (cursor < pending.size()) {
                    UploadRegion region = pending.get(cursor++);
                    if (region.isDirty()) {
                        return region;
                    }
                }
                return null;
            }
        };

        ExecutionBuffer(LegacyBufferStorage storage, ByteBuffer allocation,
                LegacyBufferObjectSnapshot.ExecutionAllocator allocator) {
            this.storage = storage;
            this.allocation = allocation;
            this.allocator = allocator;
            data = allocation;
            setAccessHint(storage.access);
            setNatureHint(storage.nature);
            setName(storage.name);
        }

        private void checkOwner() {
            if (Thread.currentThread() != owner || released || retiring) {
                throw new IllegalStateException("Execution buffer belongs to its live device owner");
            }
        }

        private boolean canRecycle() {
            checkOwner();
            if (getId() < 0 || initializationRequired || super.isUpdateNeeded()) {
                return false;
            }
            for (UploadRegion region : pending) {
                if (region.isDirty()) {
                    return false;
                }
            }
            return true;
        }

        private void apply(LegacyBufferUploadSnapshot snapshot) {
            checkOwner();
            if (snapshot.storage() != storage) {
                throw new IllegalArgumentException("Upload belongs to a different allocation epoch");
            }
            for (UploadRegion region : pending) {
                if (region.isDirty()) {
                    throw new IllegalStateException("Finish the preceding upload before applying another snapshot");
                }
            }
            if (initializationRequired && !snapshot.initializesStorage()) {
                throw new IllegalStateException("Execution storage requires a complete CPU initialization");
            }
            pending.clear();
            snapshot.copyTo(allocation);
            for (int i = 0; i < snapshot.rangeCount(); i++) {
                pending.add(new UploadRegion(snapshot.offset(i), snapshot.length(i), snapshot.initializesStorage()));
            }
            super.setUpdateNeeded(false);
        }

        @Override
        public ByteBuffer getData() {
            checkOwner();
            allocation.clear();
            return allocation;
        }

        @Override
        public boolean isUpdateNeeded() {
            checkOwner();
            if (initializationRequired && pending.isEmpty()) {
                throw new IllegalStateException("Initialize execution storage before binding it");
            }
            return super.isUpdateNeeded();
        }

        @Override
        public DirtyRegionsIterator getDirtyRegions() {
            checkOwner();
            if (initializationRequired && pending.isEmpty()) {
                throw new IllegalStateException("Initialize execution storage before binding it");
            }
            uploads.rewind();
            return uploads;
        }

        @Override
        public void resetObject() {
            if (Thread.currentThread() != owner) {
                throw new IllegalStateException("Execution reset belongs to its device owner");
            }
            super.resetObject();
            pending.clear();
            initializationRequired = true;
        }

        @Override
        public void setData(ByteBuffer contents) {
            throw new UnsupportedOperationException("Canonical execution storage has a fixed allocation");
        }

        @Override
        public void initializeEmpty(int length) {
            throw new UnsupportedOperationException("Create another canonical storage epoch");
        }

        @Override
        public void setRegions(List<BufferRegion> regions) {
            throw new UnsupportedOperationException("Only captured upload snapshots define execution dirty ranges");
        }

        @Override
        public BufferObject clone() {
            throw new UnsupportedOperationException("Canonical execution storage cannot share native ownership through cloning");
        }

        private void releaseData() {
            if (Thread.currentThread() != owner || getId() != -1) {
                throw new IllegalStateException("Delete/reset the native allocation on its device owner before releasing CPU memory");
            }
            if (!released) {
                retiring = true;
                allocator.release(allocation);
                allocation = null;
                data = null;
                pending.clear();
                released = true;
            }
        }

        @Override
        protected void deleteNativeBuffers() {
            releaseData();
        }

        private final class UploadRegion extends BufferRegion {
            UploadRegion(int start, int length, boolean full) {
                super(start, start + length - 1);
                bo = ExecutionBuffer.this;
                fullBufferRegion = full;
            }

            @Override
            public void clearDirty() {
                super.clearDirty();
                if (fullBufferRegion) {
                    initializationRequired = false;
                }
            }
        }
    }
}
