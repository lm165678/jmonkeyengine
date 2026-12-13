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

import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.bufferobject.BufferRegion;
import com.jme3.util.BufferUtils;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Objects;

/**
 * One CPU-owned whole-buffer upload version for legacy UBO/SSBO adaptation.
 * This is not a GPU-written resource version, nor an automatic import into the
 * recorder. The caller must guarantee that the complete CPU data describes the
 * desired storage; partial GPU edits must use an execution-storage version.
 * Capture/cache checks use BufferObject.getData(), including its documented
 * rewind/lazy-layout preparation, on the exclusively owned producer thread.
 * Only changed versions copy bytes; dirty-flag consumption alone does not copy.
 * The budget limits one heap payload. Each execution copy additionally owns the
 * same number of direct bytes; the caller must bound live copies and versions.
 * Execution buffers keep a fixed allocation: create another copy from the
 * snapshot instead of cloning, replacing storage, or adding a region layout.
 *
 * <pre>{@code
 * // 第一步：生产线程冻结完整 CPU 内容；调用者保证没有未同步的 GPU 写入。
 * LegacyBufferObjectSnapshot frozen = LegacyBufferObjectSnapshot.capture(source, 1024 * 1024L);
 * // 第二步：修改内容后调用 source.setUpdateNeeded()；旧快照保持不变。
 * // 第三步：设备线程创建自有执行缓冲，绑定点由本次 block binding 设置。
 * BufferObject execution = frozen.createExecutionBuffer();
 * // 第四步：CPU/GPU 使用结束且删除 native buffer 后释放其自有 CPU 数据。
 * driver.RGIDeleteBuffer(execution);
 * LegacyBufferObjectSnapshot.releaseExecutionData(execution);
 * }</pre>
 */
final class LegacyBufferObjectSnapshot implements com.jme3.renderer.rgi.RGIBuffer {
    /** Returns fresh, writable direct storage of exactly the requested capacity. */
    interface ExecutionAllocator {
        ByteBuffer allocate(int bytes);

        void release(ByteBuffer allocation);
    }

    private static final ExecutionAllocator DIRECT_ALLOCATOR = new ExecutionAllocator() {
        @Override
        public ByteBuffer allocate(int bytes) {
            return BufferUtils.createByteBuffer(bytes);
        }

        @Override
        public void release(ByteBuffer allocation) {
            BufferUtils.destroyDirectBuffer(allocation);
        }
    };

    private final WeakReference<BufferObject> source;
    private final WeakReference<ByteBuffer> sourceData;
    private final long revision;
    private final BufferObject.AccessHint access;
    private final BufferObject.NatureHint nature;
    private final ByteOrder order;
    private final String name;
    private final byte[] bytes;

    private LegacyBufferObjectSnapshot(BufferObject original, long maximumBytes) {
        Objects.requireNonNull(original, "source");
        if (maximumBytes < 0 || original.getAccessHint() == null
                || original.getAccessHint() == BufferObject.AccessHint.CpuOnly
                || original.getNatureHint() != BufferObject.NatureHint.Draw) {
            throw new IllegalArgumentException("A CPU-owned draw buffer and non-negative byte budget are required");
        }
        if (original.getDataSize() > maximumBytes) {
            throw new IllegalArgumentException("Buffer snapshot exceeds its payload budget");
        }
        ByteBuffer data = original.getData();
        if (data.remaining() > maximumBytes) {
            throw new IllegalArgumentException("Prepared buffer exceeds its payload budget");
        }
        source = new WeakReference<>(original);
        sourceData = new WeakReference<>(data);
        revision = original.getDataRevision();
        access = original.getAccessHint();
        nature = original.getNatureHint();
        order = data.order();
        name = original.getName();
        bytes = new byte[data.remaining()];
        data.duplicate().get(bytes);
        if (!matches(original)) {
            throw new java.util.ConcurrentModificationException("Buffer changed while capturing its upload version");
        }
    }

    static LegacyBufferObjectSnapshot capture(BufferObject source, long maximumBytes) {
        return new LegacyBufferObjectSnapshot(source, maximumBytes);
    }

    long byteSize() {
        return bytes.length;
    }

    boolean matches(BufferObject candidate) {
        if (candidate == null || source.get() != candidate || !matchesMetadata(candidate)
                || candidate.getDataSize() != bytes.length) {
            return false;
        }
        ByteBuffer current = candidate.getData();
        return current == sourceData.get() && current.remaining() == bytes.length && current.order() == order
                && matchesMetadata(candidate);
    }

    private boolean matchesMetadata(BufferObject candidate) {
        return revision == candidate.getDataRevision()
                && access == candidate.getAccessHint() && nature == candidate.getNatureHint()
                && Objects.equals(name, candidate.getName());
    }

    BufferObject createExecutionBuffer() {
        return createExecutionBuffer(DIRECT_ALLOCATOR);
    }

    BufferObject createExecutionBuffer(ExecutionAllocator allocator) {
        Objects.requireNonNull(allocator, "allocator");
        ByteBuffer allocation = null;
        try {
            allocation = Objects.requireNonNull(allocator.allocate(bytes.length), "allocation");
            if (!allocation.isDirect() || allocation.isReadOnly() || allocation.capacity() != bytes.length) {
                throw new IllegalArgumentException("Execution storage must be a writable direct buffer of the requested size");
            }
            allocation.clear();
            allocation.order(order);
            allocation.put(bytes).flip();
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
        if (!(buffer instanceof ExecutionBuffer) || buffer.getId() != -1) {
            throw new IllegalArgumentException("Only retired execution buffer storage can be released");
        }
        ((ExecutionBuffer) buffer).releaseData();
    }

    private static final class ExecutionBuffer extends BufferObject {
        private final ExecutionAllocator allocator;
        private ByteBuffer allocation;
        private boolean released;

        ExecutionBuffer(LegacyBufferObjectSnapshot snapshot, ByteBuffer allocation, ExecutionAllocator allocator) {
            this.allocation = allocation;
            this.allocator = allocator;
            data = allocation;
            setAccessHint(snapshot.access);
            setNatureHint(snapshot.nature);
            setName(snapshot.name);
        }

        @Override
        public ByteBuffer getData() {
            if (released) {
                throw new IllegalStateException("Execution buffer storage has been released");
            }
            return super.getData();
        }

        @Override
        public void setData(ByteBuffer contents) {
            throw new UnsupportedOperationException("Execution storage has a fixed owner; release it through the snapshot helper");
        }

        @Override
        public void initializeEmpty(int length) {
            throw new UnsupportedOperationException("Create another execution buffer from its snapshot");
        }

        @Override
        public void setRegions(List<BufferRegion> regions) {
            throw new UnsupportedOperationException("Execution buffers upload one complete storage version");
        }

        @Override
        public BufferObject clone() {
            throw new UnsupportedOperationException("Create another execution buffer from its snapshot");
        }

        private void releaseData() {
            if (!released) {
                allocator.release(allocation);
                allocation = null;
                data = null;
                released = true;
            }
        }

        @Override
        protected void deleteNativeBuffers() {
            releaseData();
        }
    }
}
