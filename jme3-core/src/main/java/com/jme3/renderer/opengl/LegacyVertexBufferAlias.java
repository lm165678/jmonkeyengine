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

import com.jme3.renderer.rgi.RGIResource;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.VertexBuffer.Format;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.VertexBuffer.Usage;
import com.jme3.util.NativeObject;
import java.lang.ref.WeakReference;
import java.nio.Buffer;
import java.util.Objects;

/**
 * Immutable vertex-attribute layout referencing canonical shared GPU storage.
 * Capture and matching never read the producer's native ID, CPU buffer,
 * data revision or element count. A stale CPU shadow is therefore not uploaded
 * over GPU-generated contents. The source reference is weak and used only for
 * producer-side identity matching; execution depends on the storage token.
 *
 * <p>The caller supplies the actual byte capacity of that storage version.
 * Capture checks that the first attribute element fits. Before a draw, the
 * command adapter must validate its known element-fetch range with
 * {@link #validateElementRange(long, long)}, including index, divisor and
 * base-instance effects. Capacity is not an indirect draw's instance count.
 * GPU-generated counts need a separately established maximum fetch bound;
 * neither this class nor its payload-free view can discover that count.</p>
 *
 * <p>One to four components support aligned packed/strided attributes. The
 * existing legacy driver handles multi-slot instance attributes as contiguous
 * Float4 columns, ignoring custom offset/stride. This adapter therefore accepts
 * 8/12/16 Float components only for InstanceData/PreviousInstanceData, with zero
 * offset and zero or tightly packed stride. Index and InterleavedData buffers
 * are not attributes and reject; an ordinary attribute may still use a stride
 * within its canonical storage. Native format/attribute-slot capabilities
 * remain the execution backend's responsibility.</p>
 *
 * <p>Execution views own no CPU allocation or native storage. Their layout is
 * immutable, they start without a native ID and never request an upload.
 * Attach/rebind them only on the device thread through the existing
 * shareVertexBufferStorage operation. InputView must transitively retain this
 * alias's canonical storage for every CPU/GPU use. Independent upload, native
 * registration, disposal and destructive cloning are forbidden. The adapter
 * must recognize {@link #isExecutionView(VertexBuffer)} when retiring inputs
 * and drop the view without passing it to driver.deleteBuffer; a direct driver
 * delete call bypasses VertexBuffer's own deletion methods and cannot be made
 * safe by this descriptor alone. Only the canonical storage owner deletes its
 * native allocation.</p>
 *
 * <pre>{@code
 * // 第一步：生产线程先将共享 BufferObject 解析为稳定存储版本和真实字节容量。
 * LegacyVertexBufferAlias<Storage> alias = LegacyVertexBufferAlias.capture(
 *         sourceAttribute, storageVersion, storageByteCapacity);
 * // 不读 sourceAttribute.getData()/getId()；其中 CPU 数据可能已过期。
 * // 第二步：InputView 持有 alias.storage()；按命令给定的最大读取范围校验。
 * alias.validateElementRange(firstElement, maximumElements);
 * // 间接实例数量不能从源 CPU 占位缓冲或 capacity 推算。
 * // 第三步：设备线程创建无数据/无所有权的布局视图，关联同一个执行存储。
 * VertexBuffer execution = alias.createExecutionView();
 * driver.RGIShareVertexBufferStorage(execution, resolveExecutionStorage(alias.storage()));
 * // 后续设备绘制使用 execution；Storage 换代时创建新 alias 并重新关联。
 * // 第四步：CPU/GPU 使用结束后丢弃 execution，只由 Storage 所有者回收 native。
 * // 不调用 execution.dispose()、driver.RGIDeleteBuffer(execution) 或上传 CPU 数据。
 * }</pre>
 */
final class LegacyVertexBufferAlias<T extends RGIResource> implements RGIResource {
    private final WeakReference<VertexBuffer> source;
    private final T storage;
    private final long byteCapacity;
    private final Type type;
    private final Format format;
    private final Usage usage;
    private final int components;
    private final int offset;
    private final int stride;
    private final int instanceSpan;
    private final boolean normalized;
    private final String name;
    private final int elementBytes;
    private final int effectiveStride;

    private LegacyVertexBufferAlias(VertexBuffer source, T storage, long byteCapacity) {
        this.source = new WeakReference<>(Objects.requireNonNull(source, "source"));
        this.storage = Objects.requireNonNull(storage, "storage");
        this.byteCapacity = byteCapacity;
        type = source.getBufferType();
        format = source.getFormat();
        usage = source.getUsage();
        components = source.getNumComponents();
        offset = source.getOffset();
        stride = source.getStride();
        instanceSpan = source.getInstanceSpan();
        normalized = source.isNormalized();
        if (type == null || format == null || usage == null || usage == Usage.CpuOnly
                || type == Type.Index || type == Type.InterleavedData || isReserved(type)
                || components < 1 || components > 16 || offset < 0 || stride < 0
                || instanceSpan < 0 || byteCapacity < 0) {
            throw new IllegalArgumentException("Invalid shared vertex-attribute layout or capacity");
        }
        name = source.getName();
        int componentBytes = format.getComponentSize();
        elementBytes = Math.multiplyExact(components, componentBytes);
        if (offset % componentBytes != 0 || stride % componentBytes != 0
                || stride != 0 && stride < elementBytes) {
            throw new IllegalArgumentException("Shared attribute offset/stride must be aligned and fit an element");
        }
        if (components > 4 && ((type != Type.InstanceData && type != Type.PreviousInstanceData)
                || format != Format.Float || components % 4 != 0 || offset != 0
                || stride != 0 && stride != elementBytes)) {
            throw new IllegalArgumentException("Legacy multi-slot attributes require packed Float4 instance columns");
        }
        effectiveStride = stride == 0 ? elementBytes : stride;
        validateElementRange(0, 1);
        if (!matchesLayout(source)) {
            throw new IllegalStateException("Source layout changed while capturing its shared-storage alias");
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean isReserved(Type type) {
        return type == Type.Reserved0;
    }

    static <T extends RGIResource> LegacyVertexBufferAlias<T> capture(
            VertexBuffer source, T storage, long byteCapacity) {
        return new LegacyVertexBufferAlias<>(source, storage, byteCapacity);
    }

    /** CPU bytes, dirty flags, debug labels and native IDs do not define this layout/storage version. */
    boolean matches(VertexBuffer candidate, T currentStorage, long currentByteCapacity) {
        return candidate != null && source.get() == candidate && storage == currentStorage
                && byteCapacity == currentByteCapacity && matchesLayout(candidate);
    }

    private boolean matchesLayout(VertexBuffer candidate) {
        return candidate.getBufferType() == type && candidate.getFormat() == format
                && candidate.getUsage() == usage && candidate.getNumComponents() == components
                && candidate.getOffset() == offset && candidate.getStride() == stride
                && candidate.getInstanceSpan() == instanceSpan && candidate.isNormalized() == normalized;
    }

    T storage() {
        return storage;
    }

    long byteCapacity() {
        return byteCapacity;
    }

    /**
     * Checks an explicit contiguous range of attribute elements, not draw or
     * instance counts. Nonnegative empty ranges fetch no bytes. The command
     * adapter computes this range from the draw's addressing contract.
     */
    void validateElementRange(long firstElement, long elementCount) {
        if (firstElement < 0 || elementCount < 0) {
            throw new IllegalArgumentException("Attribute element ranges must be nonnegative");
        }
        if (elementCount == 0) {
            return;
        }
        long end;
        try {
            long last = Math.addExact(firstElement, elementCount - 1);
            end = Math.addExact(Math.addExact(offset, Math.multiplyExact(last, effectiveStride)), elementBytes);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Attribute element address overflows", overflow);
        }
        if (end > byteCapacity) {
            throw new IllegalArgumentException("Attribute element range exceeds its canonical storage");
        }
    }

    VertexBuffer createExecutionView() {
        return new ExecutionView(this);
    }

    /** Used by input retirement to exclude borrowed views from native upload/deletion lists. */
    static boolean isExecutionView(VertexBuffer candidate) {
        return candidate instanceof ExecutionView;
    }

    private static final class ExecutionView extends VertexBuffer {
        // Retaining the descriptor preserves canonical storage identity; actual
        // CPU/GPU lifetime holds still belong to the owning InputView.
        private final LegacyVertexBufferAlias<?> alias;

        ExecutionView(LegacyVertexBufferAlias<?> alias) {
            super(alias.type);
            this.alias = alias;
            usage = alias.usage;
            format = alias.format;
            components = alias.components;
            componentsLength = alias.elementBytes;
            offset = alias.offset;
            stride = alias.stride;
            instanceSpan = alias.instanceSpan;
            normalized = alias.normalized;
            name = alias.name;
            data = null;
            lastLimit = 0;
            updateNeeded = false;
        }

        @Override
        public void resetObject() {
            id = -1;
            updateNeeded = false;
        }

        @Override
        public void setupData(Usage usage, int components, Format format, Buffer data) {
            throw nonOwning();
        }

        @Override
        public void updateData(Buffer data) {
            throw nonOwning();
        }

        @Override
        public void setUpdateNeeded() {
            throw nonOwning();
        }

        @Override
        public void setOffset(int offset) {
            throw nonOwning();
        }

        @Override
        public void setStride(int stride) {
            throw nonOwning();
        }

        @Override
        public void setNormalized(boolean normalized) {
            throw nonOwning();
        }

        @Override
        public void setInstanced(boolean instanced) {
            throw nonOwning();
        }

        @Override
        public void setInstanceSpan(int span) {
            throw nonOwning();
        }

        @Override
        public void setUsage(Usage usage) {
            throw nonOwning();
        }

        @Override
        public void setName(String name) {
            throw nonOwning();
        }

        @Override
        public void dispose() {
            throw nonOwning();
        }

        @Override
        public void deleteObject(Object renderer) {
            throw nonOwning();
        }

        @Override
        protected void deleteNativeBuffers() {
            throw nonOwning();
        }

        @Override
        public NativeObject createDestructableClone() {
            throw nonOwning();
        }

        @Override
        public VertexBuffer clone() {
            throw nonOwning();
        }

        @Override
        public VertexBuffer clone(Type type) {
            throw nonOwning();
        }

        private UnsupportedOperationException nonOwning() {
            return new UnsupportedOperationException("Shared vertex views borrow canonical storage; create/retire through their alias owner");
        }
    }
}
