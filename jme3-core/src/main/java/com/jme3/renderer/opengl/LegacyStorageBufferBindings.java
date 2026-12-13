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
import com.jme3.shader.Shader;
import com.jme3.shader.ShaderBufferBlock;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/**
 * Immutable names, slots and capacities for legacy SSBO execution storage.
 * The resolver supplies canonical storage identities shared with compute,
 * indirect commands and vertex views; capture never reads native IDs or copies
 * CPU contents. UBO entries belong to their separate binding helper. Retention,
 * upload commands, ordering, GPU visibility and native deletion remain the
 * recorder's responsibility, including rollback of resolver-acquired leases.
 *
 * <p>Capture requires exclusive producer access to shader/block metadata.
 * Reflection belongs to a successfully linked device-owned mirror. Queries are
 * cached per encountered name; every validation rechecks active-block coverage
 * and the final storage at each shared slot. Inactive names return index -1;
 * they still affect the legacy final indexed-buffer binding. Both the driver's
 * eight SSBO slots and the native binding limit apply. This helper proves only
 * reflected minimum capacity, not shader-dependent runtime-array access bounds.</p>
 *
 * <pre>{@code
 * // 第一步：生产线程解析同一执行存储；此处不创建 CPU 数据副本或读取 native ID。
 * LegacyStorageBufferBindings<Storage> frozen = LegacyStorageBufferBindings.capture(
 *         shader, versions::storage, Storage::byteSize);
 * // 第二步：设备线程在独立镜像链接后建立布局，并在每次 dispatch/draw 前验证。
 * LegacyStorageBufferBindings.Layout layout = new LegacyStorageBufferBindings.Layout(gl4, mirrorId);
 * layout.validate(frozen);
 * // 第三步：按 entries 顺序绑定 execution buffer；inactive index 不绑定真实 block。
 * for (LegacyStorageBufferBindings.Entry<Storage> entry : frozen.entries()) {
 *     bindExecutionStorage(entry.binding, entry.storage);
 *     int index = layout.blockIndex(entry.name);
 *     if (index >= 0) {
 *         gl4.glShaderStorageBlockBinding(mirrorId, index, entry.binding);
 *     }
 * }
 * // 第四步：CPU 上传、compute 写入、屏障和 indirect/vertex 读取引用同一个 storage。
 * // 不因重新绑定而重传旧 CPU 数据；storage lease 保留到所有 CPU/GPU 使用结束。
 * }</pre>
 *
 * @param <T> retained execution-storage identity, never a mutable source buffer
 */
final class LegacyStorageBufferBindings<T extends RGIResource> {
    private static final LegacyStorageBufferBindings<?> EMPTY = new LegacyStorageBufferBindings<>(Collections.emptyList());
    private static final int MAX_BLOCKS = 256;
    private static final int MAX_NAME_CHARACTERS = 65536;
    private static final int DRIVER_BINDING_LIMIT = 8;

    interface ScratchAllocator {
        ByteBuffer allocate(int bytes);

        void release(ByteBuffer allocation);
    }

    private static final ScratchAllocator SCRATCH = new ScratchAllocator() {
        @Override
        public ByteBuffer allocate(int bytes) {
            return BufferUtils.createByteBuffer(bytes);
        }

        @Override
        public void release(ByteBuffer allocation) {
            BufferUtils.destroyDirectBuffer(allocation);
        }
    };

    static final class Entry<T extends RGIResource> {
        final String name;
        final int binding;
        final T storage;
        final long byteSize;

        private Entry(String name, int binding, T storage, long byteSize) {
            this.name = name;
            this.binding = binding;
            this.storage = storage;
            this.byteSize = byteSize;
        }
    }

    private final List<Entry<T>> entries;

    private LegacyStorageBufferBindings(List<Entry<T>> entries) {
        this.entries = Collections.unmodifiableList(entries);
    }

    static <T extends RGIResource> LegacyStorageBufferBindings<T> capture(Shader shader,
            Function<BufferObject, T> resolver, ToLongFunction<T> capacity) {
        Objects.requireNonNull(shader, "shader");
        Objects.requireNonNull(resolver, "resolver");
        Objects.requireNonNull(capacity, "capacity");
        if (shader.getBufferBlockMap().isEmpty()) {
            return empty();
        }
        List<Entry<T>> entries = new ArrayList<>();
        Set<String> names = new HashSet<>();
        int characters = 0;
        for (int i = 0; i < shader.getBufferBlockMap().size(); i++) {
            ShaderBufferBlock block = shader.getBufferBlockMap().getValue(i);
            if (block.getType() == ShaderBufferBlock.BufferType.UniformBufferObject) {
                continue;
            }
            if (block.getType() != ShaderBufferBlock.BufferType.ShaderStorageBufferObject) {
                throw new IllegalArgumentException("A typed shader buffer block is required");
            }
            String name = block.getName();
            BufferObject source = block.getBufferObject();
            if (name == null || name.isEmpty() || name.indexOf('\0') >= 0 || !names.add(name)
                    || source == null || source.getBinding() < 0 || source.getBinding() >= DRIVER_BINDING_LIMIT) {
                throw new IllegalArgumentException("A unique named storage block and supported binding are required");
            }
            if (entries.size() >= MAX_BLOCKS || name.length() > MAX_NAME_CHARACTERS - characters) {
                throw new IllegalArgumentException("Legacy storage-block metadata budget exceeded");
            }
            characters += name.length();
            int binding = source.getBinding();
            T storage = Objects.requireNonNull(resolver.apply(source), "storage");
            long bytes = capacity.applyAsLong(storage);
            if (bytes < 0) {
                throw new IllegalArgumentException("Storage capacity must be non-negative");
            }
            if (block.getBufferObject() != source || source.getBinding() != binding
                    || block.getType() != ShaderBufferBlock.BufferType.ShaderStorageBufferObject
                    || !name.equals(block.getName())) {
                throw new IllegalStateException("Storage block changed while capturing its binding");
            }
            entries.add(new Entry<>(name, binding, storage, bytes));
        }
        return entries.isEmpty() ? empty() : new LegacyStorageBufferBindings<>(entries);
    }

    @SuppressWarnings("unchecked")
    private static <T extends RGIResource> LegacyStorageBufferBindings<T> empty() {
        // An immutable empty list cannot expose a storage value of the wrong type.
        return (LegacyStorageBufferBindings<T>) EMPTY;
    }

    List<Entry<T>> entries() {
        return entries;
    }

    /** Device-thread reflection cache for one linked mirror, independent of source shaders. */
    static final class Layout {
        private final GL4 gl;
        private final int program;
        private final ScratchAllocator allocator;
        private final Thread owner = Thread.currentThread();
        private final int count;
        private final int bindingLimit;
        private final Map<String, Block> names = new HashMap<>();
        private boolean validated;

        Layout(GL4 gl, int program) {
            this(gl, program, SCRATCH);
        }

        Layout(GL4 gl, int program, ScratchAllocator allocator) {
            this.gl = Objects.requireNonNull(gl, "gl");
            this.allocator = Objects.requireNonNull(allocator, "allocator");
            if (program <= 0) {
                throw new IllegalArgumentException("A linked mirror is required");
            }
            this.program = program;
            try (Scratch scratch = new Scratch(allocator)) {
                IntBuffer value = scratch.values;
                value.put(0, -1);
                gl.glGetProgram(program, GL.GL_LINK_STATUS, value);
                if (value.get(0) != GL.GL_TRUE) {
                    throw new IllegalStateException("Storage-block reflection requires successful linking");
                }
                value.put(0, -1);
                gl.glGetProgramInterface(program, GL4.GL_SHADER_STORAGE_BLOCK, GL.GL_ACTIVE_RESOURCES, value);
                count = value.get(0);
                value.put(0, -1);
                gl.glGetInteger(GL4.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS, value);
                int nativeLimit = value.get(0);
                if (count < 0 || count > MAX_BLOCKS || nativeLimit <= 0) {
                    throw new IllegalStateException("Invalid or excessive native storage-block layout");
                }
                bindingLimit = Math.min(DRIVER_BINDING_LIMIT, nativeLimit);
            }
        }

        void validate(LegacyStorageBufferBindings<?> bindings) {
            checkOwner();
            validated = false;
            Objects.requireNonNull(bindings, "bindings");
            Map<Integer, Long> finalSizes = new HashMap<>();
            Map<Integer, Entry<?>> finalBlocks = new HashMap<>();
            Map<Integer, Integer> minimumSizes = new HashMap<>();
            for (Entry<?> entry : bindings.entries) {
                if (entry.binding >= bindingLimit) {
                    throw new IllegalArgumentException("Storage buffer binding exceeds device limits: " + entry.name);
                }
                finalSizes.put(entry.binding, entry.byteSize);
                Block block = names.get(entry.name);
                if (block == null) {
                    block = reflect(entry.name);
                    names.put(entry.name, block);
                }
                if (block.index >= 0) {
                    Integer previous = minimumSizes.put(block.index, block.minimumBytes);
                    if (previous != null && previous != block.minimumBytes) {
                        throw new IllegalStateException("Inconsistent reflected storage-block aliases");
                    }
                    finalBlocks.put(block.index, entry);
                }
            }
            if (finalBlocks.size() != count) {
                throw new IllegalArgumentException("Every active storage block needs recorded storage");
            }
            for (Map.Entry<Integer, Entry<?>> binding : finalBlocks.entrySet()) {
                Entry<?> entry = binding.getValue();
                if (minimumSizes.get(binding.getKey()) > finalSizes.get(entry.binding)) {
                    throw new IllegalArgumentException("Storage buffer is smaller than the linked block: " + entry.name);
                }
            }
            validated = true;
        }

        int blockIndex(String name) {
            checkOwner();
            if (!validated || !names.containsKey(name)) {
                throw new IllegalStateException("Successfully validate the bindings before querying a block index");
            }
            return names.get(name).index;
        }

        private void checkOwner() {
            if (Thread.currentThread() != owner) {
                throw new IllegalStateException("Storage-block reflection belongs to its device thread");
            }
        }

        private Block reflect(String name) {
            if (names.size() >= MAX_BLOCKS) {
                throw new IllegalStateException("Storage-block reflection cache exhausted");
            }
            int index = gl.glGetProgramResourceIndex(program, GL4.GL_SHADER_STORAGE_BLOCK, name);
            if (index == -1) {
                return new Block(-1, 0);
            }
            if (index < 0 || index >= count) {
                throw new IllegalStateException("Invalid reflected storage-block index");
            }
            try (Scratch scratch = new Scratch(allocator)) {
                IntBuffer property = scratch.values;
                property.put(0, GL4.GL_BUFFER_DATA_SIZE);
                IntBuffer value = scratch.second;
                value.put(0, -1);
                gl.glGetProgramResource(program, GL4.GL_SHADER_STORAGE_BLOCK, index, property, value);
                if (value.get(0) < 0) {
                    throw new IllegalStateException("Missing reflected storage-block size");
                }
                return new Block(index, value.get(0));
            }
        }
    }

    private static final class Scratch implements AutoCloseable {
        private final ScratchAllocator allocator;
        private final ByteBuffer allocation;
        final IntBuffer values;
        final IntBuffer second;

        Scratch(ScratchAllocator allocator) {
            this.allocator = allocator;
            allocation = Objects.requireNonNull(allocator.allocate(2 * Integer.BYTES), "scratch allocation");
            try {
                if (!allocation.isDirect() || allocation.isReadOnly() || allocation.capacity() != 2 * Integer.BYTES) {
                    throw new IllegalArgumentException("Reflection scratch must be writable direct storage of the requested size");
                }
                allocation.clear();
                allocation.order(ByteOrder.nativeOrder());
                IntBuffer view = allocation.asIntBuffer();
                values = view.duplicate();
                values.limit(1);
                view.position(1);
                second = view.slice();
            } catch (RuntimeException | Error failure) {
                try {
                    allocator.release(allocation);
                } catch (RuntimeException | Error cleanup) {
                    if (cleanup != failure) {
                        failure.addSuppressed(cleanup);
                    }
                }
                throw failure;
            }
        }

        @Override
        public void close() {
            allocator.release(allocation);
        }
    }

    private static final class Block {
        final int index;
        final int minimumBytes;

        Block(int index, int minimumBytes) {
            this.index = index;
            this.minimumBytes = minimumBytes;
        }
    }
}
