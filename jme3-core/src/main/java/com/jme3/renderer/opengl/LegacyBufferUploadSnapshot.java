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

import com.jme3.renderer.rgi.RGIResource;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.bufferobject.BufferRegion;
import com.jme3.shader.bufferobject.DirtyRegionsIterator;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Immutable ordered CPU uploads into one canonical buffer allocation.
 * Initialization explicitly declares complete CPU contents authoritative; it
 * does not import native GPU history. Later captures follow the existing
 * driver's dirty iterator: a full-buffer flag copies all CPU bytes, otherwise
 * only actual dirty spans are copied. Clean binds produce no upload snapshot.
 * Source CPU writes must mark dirty regions and notify setUpdateNeeded.
 *
 * <p>Capture and acknowledgment belong to the exclusively owning producer.
 * Only the snapshot crosses to execution; the producer-side Capture contains
 * weak source checks for a later explicit acknowledgment. Register and append
 * the snapshot successfully before acknowledging. Acknowledgment rechecks the
 * revision, data identity and dirty descriptors, then consumes dirty state
 * without changing native IDs or CPU revisions. Failure or cancellation after
 * acknowledgment requires rebuilding the producer and authoritative contents;
 * it must not silently continue from a discarded GPU update chain.</p>
 *
 * <p>A changed CPU revision with no dirty spans follows the legacy driver's
 * no-byte update: snapshot is null, but acknowledgment consumes the notification
 * and advances producer history. A same-revision clean capture acknowledges as
 * a no-op, preserving any native-reset dirty flags. An observed reset cannot be
 * safely subtracted from later dirty flags, so subsequent CPU updates reject
 * until explicit complete initialization. An unobserved reset plus notification
 * exposes the same full-dirty state as a regular full CPU overwrite; without a
 * source lifecycle revision the helper cannot promise a partial transfer for
 * that history. It follows actual iterator ranges, never inferred CPU intent.</p>
 *
 * <pre>{@code
 * // 第一步：首次明确使用完整 CPU 基线；以后同 storage 只捕获真实 dirty spans。
 * LegacyBufferUploadSnapshot.Capture capture = LegacyBufferUploadSnapshot.capture(
 *         storage, source, firstUse, 64L * 1024 * 1024, 1024);
 * LegacyBufferUploadSnapshot upload = capture.snapshot();
 * if (upload != null) {
 *     // 第二步：登记 Upload -> storage 依赖、追加有序命令成功后，再消费源 dirty。
 *     registerAndAppend(upload);
 * }
 * capture.acknowledge(source); // null snapshot 也确认零字节通知；同 revision 则安全 no-op。
 * if (upload != null) {
 *     // 第三步：设备线程保有一个 execution；partial 只走原驱动 SubData 路径。
 *     upload.applyToExecutionBuffer(execution);
 *     driver.RGIUpdateShaderStorageBufferObjectData(execution);
 * }
 * // 第四步：compute 后再次绑定同 storage 不复制 CPU shadow，GPU 未覆盖区保留原结果。
 * // storage/upload 的预算与 CPU/GPU retention 由录制 owner 管理，helper 不自动等待。
 * }</pre>
 */
final class LegacyBufferUploadSnapshot implements RGIResource {
    private static final int MAX_RANGES = 4096;
    private final LegacyBufferStorage storage;
    private final List<Range> ranges;
    private final boolean full;
    private final long bytes;

    private LegacyBufferUploadSnapshot(LegacyBufferStorage storage, List<Range> ranges,
            boolean full, long bytes) {
        this.storage = storage;
        this.ranges = Collections.unmodifiableList(ranges);
        this.full = full;
        this.bytes = bytes;
    }

    static Capture capture(LegacyBufferStorage storage, BufferObject source, boolean initialize,
            long maximumBytes, int maximumRanges) {
        Objects.requireNonNull(storage, "storage");
        Objects.requireNonNull(source, "source");
        if (maximumBytes < 0 || maximumRanges < 1 || maximumRanges > MAX_RANGES) {
            throw new IllegalArgumentException("Upload byte and region budgets must be bounded and non-negative");
        }
        requireStorage(storage, source);
        if (!initialize && !storage.hasInitialization()) {
            throw new IllegalStateException("Capture and acknowledge a complete CPU initialization first");
        }
        if (!initialize && !storage.needsUpload(source)) {
            return new Capture(storage, source, null, source.getDataRevision(),
                    Collections.emptyList(), maximumRanges, null, false);
        }
        if (!initialize && storage.hasUnversionedDirty()) {
            throw new IllegalStateException("Source dirty state changed without a CPU revision; rebuild or explicitly initialize complete CPU contents");
        }
        if (initialize && storage.byteSize() > maximumBytes) {
            throw new IllegalArgumentException("Complete CPU initialization exceeds the upload byte budget");
        }
        List<Descriptor> dirty = dirty(source, maximumRanges);
        boolean full = initialize || !dirty.isEmpty() && dirty.get(0).full;
        List<Descriptor> writes = full
                ? Collections.singletonList(new Descriptor(0, (int) storage.byteSize() - 1, true)) : dirty;
        long bytes = 0;
        for (Descriptor range : writes) {
            long length = range.length();
            if (range.start < 0 || length < 0 || length == 0 && !range.full
                    || (long) range.start + length > storage.byteSize() || length > maximumBytes - bytes) {
                throw new IllegalArgumentException("Dirty upload range exceeds storage or payload bounds");
            }
            bytes += length;
        }
        List<Range> frozen = new ArrayList<>(writes.size());
        ByteBuffer data = null;
        long revision = source.getDataRevision();
        if (!writes.isEmpty()) {
            data = Objects.requireNonNull(source.getData(), "complete CPU upload data");
            revision = source.getDataRevision();
            if (data.remaining() != storage.byteSize()) {
                throw new IllegalArgumentException("CPU data does not cover the canonical allocation");
            }
            for (Descriptor range : writes) {
                ByteBuffer input = data.duplicate();
                input.position(range.start);
                input.limit(range.end + 1);
                byte[] contents = new byte[(int) range.length()];
                input.get(contents);
                frozen.add(new Range(range.start, contents));
            }
        }
        if (source.getDataRevision() != revision) {
            throw new IllegalStateException("CPU buffer revision changed during capture");
        }
        requireStorage(storage, source);
        if (!sameDirty(dirty, dirty(source, maximumRanges))) {
            throw new IllegalStateException("Dirty buffer ranges changed during capture");
        }
        LegacyBufferUploadSnapshot snapshot = writes.isEmpty() ? null
                : new LegacyBufferUploadSnapshot(storage, frozen, full, bytes);
        return new Capture(storage, source, data, revision, dirty, maximumRanges, snapshot, true);
    }

    LegacyBufferStorage storage() {
        return storage;
    }

    long byteSize() {
        return bytes;
    }

    /** A complete CPU overwrite, either first initialization or a legacy full-buffer update. */
    boolean initializesStorage() {
        return full;
    }

    int rangeCount() {
        return ranges.size();
    }

    int offset(int index) {
        return ranges.get(index).offset;
    }

    int length(int index) {
        return ranges.get(index).bytes.length;
    }

    void applyToExecutionBuffer(BufferObject destination) {
        LegacyBufferStorage.apply(this, destination);
    }

    void copyTo(ByteBuffer destination) {
        for (Range range : ranges) {
            ByteBuffer output = destination.duplicate();
            output.clear();
            output.position(range.offset);
            output.put(range.bytes);
        }
    }

    /** Metadata-only proof for replacing an allocation; never copies or acknowledges payload. */
    static boolean coversCompleteUpdate(BufferObject source, int bytes) {
        List<Descriptor> ranges = dirty(source, MAX_RANGES);
        if (ranges.isEmpty()) {
            return false;
        }
        if (ranges.get(0).full) {
            return true;
        }
        long end = 0;
        for (Descriptor range : ranges) {
            if (range.start != end) {
                return false;
            }
            end = (long) range.end + 1;
        }
        return end == bytes;
    }

    static final class Capture {
        private final Thread producer = Thread.currentThread();
        private final LegacyBufferStorage storage;
        private final WeakReference<BufferObject> source;
        private final WeakReference<ByteBuffer> data;
        private final long revision;
        private final List<Descriptor> dirty;
        private final int maximumRanges;
        private final LegacyBufferUploadSnapshot snapshot;
        private final boolean consumeDirty;
        private boolean acknowledged;

        private Capture(LegacyBufferStorage storage, BufferObject source, ByteBuffer data, long revision,
                List<Descriptor> dirty, int maximumRanges, LegacyBufferUploadSnapshot snapshot, boolean consumeDirty) {
            this.storage = storage;
            this.source = new WeakReference<>(source);
            this.data = data == null ? null : new WeakReference<>(data);
            this.revision = revision;
            this.dirty = dirty;
            this.maximumRanges = maximumRanges;
            this.snapshot = snapshot;
            this.consumeDirty = consumeDirty;
        }

        LegacyBufferUploadSnapshot snapshot() {
            return snapshot;
        }

        long revision() {
            return revision;
        }

        void acknowledge(BufferObject candidate) {
            if (Thread.currentThread() != producer || acknowledged || source.get() != candidate) {
                throw new IllegalStateException("Acknowledge this capture once on its producer with the same source");
            }
            requireStorage(storage, candidate);
            if (!consumeDirty) {
                if (candidate.getDataRevision() != revision) {
                    throw new IllegalStateException("Source changed before the clean capture was acknowledged");
                }
                acknowledged = true;
                return;
            }
            ByteBuffer expected = data == null ? null : data.get();
            if (candidate.getDataRevision() != revision
                    || data != null && (expected == null || candidate.getData() != expected)
                    || candidate.getDataRevision() != revision
                    || !sameDirty(dirty, dirty(candidate, maximumRanges))) {
                throw new IllegalStateException("Source changed before the captured upload was acknowledged");
            }
            DirtyRegionsIterator iterator = candidate.getDirtyRegions();
            BufferRegion region;
            while ((region = iterator.next()) != null) {
                boolean full = region.isFullBufferRegion();
                region.clearDirty();
                if (full) {
                    break;
                }
            }
            candidate.clearUpdateNeeded();
            storage.acknowledgeRevision(candidate, revision);
            acknowledged = true;
        }
    }

    private static void requireStorage(LegacyBufferStorage storage, BufferObject source) {
        if (!storage.matches(source)) {
            throw new IllegalArgumentException("Source no longer matches this canonical allocation epoch");
        }
    }

    private static List<Descriptor> dirty(BufferObject source, int maximumRanges) {
        List<Descriptor> result = new ArrayList<>();
        DirtyRegionsIterator iterator = source.getDirtyRegions();
        BufferRegion region;
        long end = -1;
        while ((region = iterator.next()) != null) {
            if (result.size() >= maximumRanges) {
                throw new IllegalArgumentException("Dirty upload region count exceeds its budget");
            }
            Descriptor descriptor = new Descriptor(region.getStart(), region.getEnd(), region.isFullBufferRegion());
            if (!descriptor.full && (descriptor.start <= end || descriptor.start < 0
                    || descriptor.end < descriptor.start || descriptor.end >= source.getDataSize())) {
                throw new IllegalArgumentException("Dirty ranges must be ordered, disjoint and within source storage");
            }
            result.add(descriptor);
            if (descriptor.full) {
                break;
            }
            end = descriptor.end;
        }
        return result;
    }

    private static boolean sameDirty(List<Descriptor> first, List<Descriptor> second) {
        if (first.size() != second.size()) {
            return false;
        }
        for (int i = 0; i < first.size(); i++) {
            Descriptor a = first.get(i);
            Descriptor b = second.get(i);
            if (a.start != b.start || a.end != b.end || a.full != b.full) {
                return false;
            }
        }
        return true;
    }

    private static final class Descriptor {
        final int start;
        final int end;
        final boolean full;

        Descriptor(int start, int end, boolean full) {
            this.start = start;
            this.end = end;
            this.full = full;
        }

        long length() {
            return (long) end - start + 1;
        }
    }

    private static final class Range {
        final int offset;
        final byte[] bytes;

        Range(int offset, byte[] bytes) {
            this.offset = offset;
            this.bytes = bytes;
        }
    }
}
