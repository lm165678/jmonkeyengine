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
import com.jme3.util.BufferUtils;
import java.lang.ref.WeakReference;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.ConcurrentModificationException;
import java.util.Objects;

/**
 * Immutable CPU payload and layout of one legacy vertex-buffer version.
 * Capture copies elements zero through limit, matching the legacy upload's
 * rewind semantics; position, limit, mark, native ID and dirty flags of the
 * source are never changed. Byte, short, int, float and double storage preserve
 * their type and byte order. Half floats remain packed bytes. Native allocation
 * and capability validation belong to the eventual device-side upload.
 *
 * <p>The producer must exclusively own the source during capture/matching.
 * Revision/layout checks detect reported changes, not concurrent or unreported
 * writes through a raw Buffer. Call setUpdateNeeded after such writes as required
 * by VertexBuffer. Layout setters do not all advance getDataRevision, so matching
 * also compares offset, stride, normalization, instance span, usage and name.
 * Source references are weak identity checks, never execution dependencies.</p>
 *
 * <p>The byte budget limits the immutable payload before allocation. Creating
 * an execution buffer allocates a separate direct payload of the same size;
 * callers must budget both copies and retire execution-side native allocations.
 * GPU-only buffers without CPU data require a separate resource-version import
 * and are rejected here. The caller must also route GPU-written or native-aliased
 * buffers through that import even if an obsolete CPU shadow is still present;
 * VertexBuffer alone cannot identify those external writes. Interleaved attribute layouts are handled by
 * LegacyVertexInputSnapshot and do not duplicate their backing payload.</p>
 *
 * <pre>{@code
 * // 第一步：生产线程完成网格更新后，以明确字节预算捕获一个版本。
 * LegacyVertexBufferSnapshot snapshot = LegacyVertexBufferSnapshot.capture(source, 16 * 1024 * 1024L);
 * // 第二步：后续提交复用未变化的快照；dirty 被上传清除不会改变 revision。
 * if (!snapshot.matches(source)) {
 *     snapshot = LegacyVertexBufferSnapshot.capture(source, 16 * 1024 * 1024L);
 * }
 * // 第三步：安全发布后，在执行线程创建自己的 VertexBuffer，初始 native ID 为 -1。
 * VertexBuffer execution = snapshot.createExecutionBuffer();
 * // 仅 execution 交给设备上传/绑定，绝不把其 native ID 或 dirty 状态写回 source。
 * // 第四步：设备线程在该版本的在途使用结束后销毁 execution；源网格可继续编辑。
 * }</pre>
 */
final class LegacyVertexBufferSnapshot implements com.jme3.renderer.rgi.RGIResource {
    private enum Storage { BYTE, SHORT, INT, FLOAT, DOUBLE, NONE }

    /**
     * Allocation ownership is retained until an execution object is published.
     * Allocations are fresh writable direct buffers with position zero and the
     * requested byte capacity. Release receives that original byte allocation,
     * never a typed view. The default uses the engine's BufferUtils allocator.
     */
    interface ExecutionAllocator {
        ByteBuffer allocate(int bytes);

        void release(ByteBuffer allocation);
    }

    static final ExecutionAllocator DIRECT_ALLOCATOR = new ExecutionAllocator() {
        @Override
        public ByteBuffer allocate(int bytes) {
            return BufferUtils.createByteBuffer(bytes);
        }

        @Override
        public void release(ByteBuffer allocation) {
            BufferUtils.destroyDirectBuffer(allocation);
        }
    };

    private final WeakReference<VertexBuffer> source;
    private final WeakReference<Buffer> sourceData;
    private final Layout layout;
    private final byte[] bytes;

    private LegacyVertexBufferSnapshot(Plan plan, byte[] bytes) {
        source = new WeakReference<>(plan.source);
        sourceData = new WeakReference<>(plan.data);
        layout = plan.layout;
        this.bytes = bytes;
    }

    static LegacyVertexBufferSnapshot capture(VertexBuffer source, long maximumBytes) {
        Plan plan = plan(source, false);
        requireBudget(plan.byteSize(), maximumBytes);
        return plan.capture();
    }

    /** Producer-side reuse check; this method never compares native IDs or dirty flags. */
    boolean matches(VertexBuffer candidate) {
        return candidate != null && source.get() == candidate && layout.matches(candidate, sourceData.get());
    }

    long byteSize() {
        return bytes.length;
    }

    long sourceRevision() {
        return layout.revision;
    }

    VertexBuffer createExecutionBuffer() {
        return createExecutionBuffer(DIRECT_ALLOCATOR);
    }

    VertexBuffer createExecutionBuffer(ExecutionAllocator allocator) {
        Objects.requireNonNull(allocator, "allocator");
        ByteBuffer allocation = null;
        try {
            Buffer payload = null;
            if (layout.storage != Storage.NONE) {
                allocation = Objects.requireNonNull(allocator.allocate(bytes.length), "allocation");
                allocation.order(layout.order);
                allocation.put(bytes).flip();
                switch (layout.storage) {
                    case BYTE:
                        payload = allocation;
                        break;
                    case SHORT:
                        payload = allocation.asShortBuffer();
                        break;
                    case INT:
                        payload = allocation.asIntBuffer();
                        break;
                    case FLOAT:
                        payload = allocation.asFloatBuffer();
                        break;
                    case DOUBLE:
                        payload = allocation.asDoubleBuffer();
                        break;
                    default:
                        throw new AssertionError(layout.storage);
                }
            }
            return new ExecutionBuffer(layout, payload, allocation);
        } catch (RuntimeException | Error failure) {
            releaseAfterFailure(allocation, allocator, failure);
            throw failure;
        }
    }

    /** Only for an unsubmitted execution object whose construction transaction failed. */
    static void discardUnsubmitted(VertexBuffer buffer, ExecutionAllocator allocator, Throwable failure) {
        ExecutionBuffer owned = (ExecutionBuffer) buffer;
        releaseAfterFailure(owned.detachAllocation(), allocator, failure);
    }

    /** Called after native retirement; successful releases are not repeated on retry. */
    static void releaseExecutionData(VertexBuffer buffer, ExecutionAllocator allocator) {
        ExecutionBuffer owned = (ExecutionBuffer) buffer;
        if (owned.getId() != -1) {
            throw new IllegalStateException("Retire the native vertex buffer before releasing upload storage");
        }
        if (owned.allocation != null) {
            allocator.release(owned.allocation);
            owned.detachAllocation();
        }
    }

    private static void releaseAfterFailure(ByteBuffer allocation, ExecutionAllocator allocator, Throwable failure) {
        if (allocation == null) {
            return;
        }
        try {
            allocator.release(allocation);
        } catch (RuntimeException | Error cleanup) {
            if (cleanup != failure) {
                failure.addSuppressed(cleanup);
            }
        }
    }

    static void requireBudget(long bytes, long maximumBytes) {
        if (maximumBytes < 0 || bytes > maximumBytes) {
            throw new IllegalArgumentException("Vertex snapshot exceeds its non-negative byte budget");
        }
    }

    /** Describes without copying payload, allowing an entire input to preflight its total budget. */
    static Plan plan(VertexBuffer source, boolean layoutOnly) {
        return new Plan(Objects.requireNonNull(source, "source"), layoutOnly);
    }

    static final class Plan {
        final VertexBuffer source;
        private final Buffer data;
        private final Layout layout;

        private Plan(VertexBuffer source, boolean layoutOnly) {
            this.source = source;
            data = layoutOnly ? null : source.getData();
            layout = new Layout(source, data, layoutOnly);
        }

        long byteSize() {
            return layout.byteSize;
        }

        boolean layoutOnly() {
            return layout.storage == Storage.NONE;
        }

        boolean isCurrent() {
            return layout.matches(source, data);
        }

        LegacyVertexBufferSnapshot capture() {
            if (!isCurrent()) {
                throw new ConcurrentModificationException("Vertex buffer changed before snapshot capture");
            }
            byte[] copy = new byte[(int) layout.byteSize];
            ByteBuffer packed = ByteBuffer.wrap(copy).order(layout.order);
            switch (layout.storage) {
                case BYTE:
                    ByteBuffer byteView = ((ByteBuffer) data).duplicate();
                    byteView.position(0);
                    packed.put(byteView);
                    break;
                case SHORT:
                    ShortBuffer shortView = ((ShortBuffer) data).duplicate();
                    shortView.position(0);
                    packed.asShortBuffer().put(shortView);
                    break;
                case INT:
                    IntBuffer intView = ((IntBuffer) data).duplicate();
                    intView.position(0);
                    packed.asIntBuffer().put(intView);
                    break;
                case FLOAT:
                    FloatBuffer floatView = ((FloatBuffer) data).duplicate();
                    floatView.position(0);
                    packed.asFloatBuffer().put(floatView);
                    break;
                case DOUBLE:
                    DoubleBuffer doubleView = ((DoubleBuffer) data).duplicate();
                    doubleView.position(0);
                    packed.asDoubleBuffer().put(doubleView);
                    break;
                case NONE:
                    break;
                default:
                    throw new AssertionError(layout.storage);
            }
            if (!isCurrent()) {
                throw new ConcurrentModificationException("Vertex buffer changed during snapshot capture");
            }
            return new LegacyVertexBufferSnapshot(this, copy);
        }
    }

    private static final class Layout {
        final Type type;
        final Usage usage;
        final Format format;
        final int components;
        final int offset;
        final int stride;
        final int instanceSpan;
        final boolean normalized;
        final String name;
        final long revision;
        final Storage storage;
        final ByteOrder order;
        final int limit;
        final long byteSize;

        Layout(VertexBuffer source, Buffer data, boolean layoutOnly) {
            type = source.getBufferType();
            usage = source.getUsage();
            format = source.getFormat();
            components = source.getNumComponents();
            offset = source.getOffset();
            stride = source.getStride();
            instanceSpan = source.getInstanceSpan();
            normalized = source.isNormalized();
            name = source.getName();
            revision = source.getDataRevision();
            if (type == null || usage == null || format == null || components < 1
                    || offset < 0 || stride < 0 || instanceSpan < 0
                    || format != null && components > Integer.MAX_VALUE / format.getComponentSize()
                    || components > 4 && (type != Type.InstanceData && type != Type.PreviousInstanceData
                    || components % 4 != 0)) {
                throw new IllegalArgumentException("Invalid legacy vertex-buffer layout");
            }
            if (layoutOnly) {
                if (stride == 0) {
                    throw new IllegalArgumentException("A backing interleaved layout requires a positive stride");
                }
                storage = Storage.NONE;
                order = ByteOrder.nativeOrder();
                limit = 0;
                byteSize = 0;
                return;
            }
            if (data == null) {
                throw new IllegalArgumentException("CPU vertex data is absent; import its GPU resource version separately");
            }
            storage = storage(data);
            order = order(data);
            limit = data.limit();
            boolean matchingType;
            switch (format) {
                case Byte:
                case UnsignedByte:
                case Half:
                    matchingType = storage == Storage.BYTE;
                    break;
                case Short:
                case UnsignedShort:
                    matchingType = storage == Storage.SHORT;
                    break;
                case Int:
                case UnsignedInt:
                    matchingType = storage == Storage.INT;
                    break;
                case Float:
                    matchingType = storage == Storage.FLOAT;
                    break;
                case Double:
                    matchingType = storage == Storage.DOUBLE;
                    break;
                default:
                    throw new AssertionError(format);
            }
            if (!matchingType || format == Format.Half && (limit & 1) != 0) {
                throw new IllegalArgumentException("Vertex format does not match its typed CPU payload");
            }
            byteSize = (long) limit * (storage == Storage.BYTE ? 1 : format.getComponentSize());
            if (byteSize > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("One vertex snapshot cannot exceed the Java array size limit");
            }
        }

        boolean matches(VertexBuffer source, Buffer expectedData) {
            if (source.getBufferType() != type || source.getUsage() != usage || source.getFormat() != format
                    || source.getNumComponents() != components || source.getOffset() != offset
                    || source.getStride() != stride || source.getInstanceSpan() != instanceSpan
                    || source.isNormalized() != normalized) {
                return false;
            }
            // Debug labels do not change vertex storage or layout. In particular,
            // getName() formats a default label for every unnamed source buffer.
            if (storage == Storage.NONE) {
                return true;
            }
            Buffer current = source.getData();
            return current != null && current == expectedData && source.getDataRevision() == revision
                    && current.limit() == limit && order(current) == order;
        }
    }

    private static Storage storage(Buffer data) {
        if (data instanceof ByteBuffer) {
            return Storage.BYTE;
        }
        if (data instanceof ShortBuffer) {
            return Storage.SHORT;
        }
        if (data instanceof IntBuffer) {
            return Storage.INT;
        }
        if (data instanceof FloatBuffer) {
            return Storage.FLOAT;
        }
        if (data instanceof DoubleBuffer) {
            return Storage.DOUBLE;
        }
        throw new UnsupportedOperationException("Unsupported vertex storage: " + data.getClass().getName());
    }

    private static ByteOrder order(Buffer data) {
        if (data instanceof ByteBuffer) {
            return ((ByteBuffer) data).order();
        }
        if (data instanceof ShortBuffer) {
            return ((ShortBuffer) data).order();
        }
        if (data instanceof IntBuffer) {
            return ((IntBuffer) data).order();
        }
        if (data instanceof FloatBuffer) {
            return ((FloatBuffer) data).order();
        }
        if (data instanceof DoubleBuffer) {
            return ((DoubleBuffer) data).order();
        }
        throw new UnsupportedOperationException("Unsupported vertex storage: " + data.getClass().getName());
    }

    /** Metadata-only interleaved views legitimately have no local payload. */
    private static final class ExecutionBuffer extends VertexBuffer {
        private ByteBuffer allocation;

        ExecutionBuffer(Layout layout, Buffer payload, ByteBuffer allocation) {
            super(layout.type);
            this.allocation = allocation;
            usage = layout.usage;
            format = layout.format;
            components = layout.components;
            componentsLength = components * format.getComponentSize();
            offset = layout.offset;
            stride = layout.stride;
            instanceSpan = layout.instanceSpan;
            normalized = layout.normalized;
            name = layout.name;
            data = payload;
            lastLimit = payload == null ? 0 : payload.limit();
            setUpdateNeeded();
        }

        private ByteBuffer detachAllocation() {
            ByteBuffer result = allocation;
            allocation = null;
            data = null;
            return result;
        }
    }
}
