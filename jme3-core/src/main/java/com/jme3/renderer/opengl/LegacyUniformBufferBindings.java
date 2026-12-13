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

import com.jme3.shader.Shader;
import com.jme3.shader.ShaderBufferBlock;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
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

/**
 * Frozen legacy CPU-owned UBO bindings. Buffer storage is resolved separately,
 * so bindings never retain a mutable producer Shader/BufferObject. SSBO writes
 * need execution-storage versions and are not represented by this upload helper.
 * Native layout queries run on the device thread once per encountered block name;
 * later draws only validate the captured byte size and binding point.
 *
 * <pre>{@code
 * // 第一步：生产线程捕获块名称、绑定点与完整 CPU 上传版本。
 * LegacyUniformBufferBindings frozen = LegacyUniformBufferBindings.capture(shader,
 *         source -> LegacyBufferObjectSnapshot.capture(source, 1024 * 1024L));
 * // 第二步：设备线程在镜像程序链接后建立布局，并验证全部活跃块有绑定。
 * LegacyUniformBufferBindings.Layout layout = new LegacyUniformBufferBindings.Layout(gl4, mirror.getId());
 * layout.validate(frozen);
 * // 第三步：逐项解析自有执行缓冲，交给原驱动的 UBO 绑定路径。
 * // 版本预算、CPU/GPU 持有与最终销毁由录制器/回放器管理。
 * }</pre>
 */
final class LegacyUniformBufferBindings {
    static final LegacyUniformBufferBindings EMPTY = new LegacyUniformBufferBindings(Collections.emptyList());

    static final class Entry {
        final String name;
        final int binding;
        final LegacyBufferObjectSnapshot storage;

        Entry(String name, int binding, LegacyBufferObjectSnapshot storage) {
            this.name = name;
            this.binding = binding;
            this.storage = storage;
        }
    }

    private final List<Entry> entries;

    private LegacyUniformBufferBindings(List<Entry> entries) {
        this.entries = Collections.unmodifiableList(entries);
    }

    static LegacyUniformBufferBindings capture(Shader shader,
            Function<BufferObject, LegacyBufferObjectSnapshot> resolver) {
        return capture(shader, resolver, false);
    }

    static LegacyUniformBufferBindings capture(Shader shader,
            Function<BufferObject, LegacyBufferObjectSnapshot> resolver, boolean separateStorageBindings) {
        Objects.requireNonNull(shader, "shader");
        Objects.requireNonNull(resolver, "resolver");
        if (shader.getBufferBlockMap().isEmpty()) {
            return EMPTY;
        }
        if (shader.getBufferBlockMap().size() > 256) {
            throw new IllegalArgumentException("Legacy uniform-block name budget exceeded");
        }
        List<Entry> entries = new ArrayList<>(shader.getBufferBlockMap().size());
        for (int i = 0; i < shader.getBufferBlockMap().size(); i++) {
            ShaderBufferBlock block = shader.getBufferBlockMap().getValue(i);
            BufferObject buffer = block.getBufferObject();
            String name = block.getName();
            if (block.getType() != ShaderBufferBlock.BufferType.UniformBufferObject) {
                if (separateStorageBindings) {
                    continue;
                }
                throw new UnsupportedOperationException("Recorded SSBO execution storage is not implemented");
            }
            if (name == null || name.isEmpty() || name.indexOf('\0') >= 0
                    || buffer == null || buffer.getBinding() < 0) {
                throw new IllegalArgumentException("A named uniform block and assigned buffer binding are required");
            }
            entries.add(new Entry(name, buffer.getBinding(), Objects.requireNonNull(resolver.apply(buffer), "storage")));
        }
        return entries.isEmpty() ? EMPTY : new LegacyUniformBufferBindings(entries);
    }

    List<Entry> entries() {
        return entries;
    }

    /** Reflection belongs to one linked mirror and its context owner thread. */
    static final class Layout {
        private final GL4 gl;
        private final int program;
        private final Thread owner = Thread.currentThread();
        private final int count;
        private final int bindingLimit;
        private final Map<String, Block> names = new HashMap<>();

        Layout(GL4 gl, int program) {
            this(gl, program, false);
        }

        Layout(GL4 gl, int program, boolean separateStorageBindings) {
            this.gl = Objects.requireNonNull(gl, "gl");
            if (program <= 0) {
                throw new IllegalArgumentException("A linked mirror is required");
            }
            this.program = program;
            ByteBuffer allocation = BufferUtils.createByteBuffer(Integer.BYTES);
            try {
                IntBuffer value = allocation.asIntBuffer();
                value.put(0, -1);
                gl.glGetProgramInterface(program, GL4.GL_UNIFORM_BLOCK, GL.GL_ACTIVE_RESOURCES, value);
                count = value.get(0);
                value.put(0, -1);
                gl.glGetProgramInterface(program, GL4.GL_SHADER_STORAGE_BLOCK, GL.GL_ACTIVE_RESOURCES, value);
                if (!separateStorageBindings && value.get(0) != 0) {
                    throw new UnsupportedOperationException("Recorded SSBO execution storage is not implemented");
                }
                value.put(0, -1);
                gl.glGetInteger(GL3.GL_MAX_UNIFORM_BUFFER_BINDINGS, value);
                bindingLimit = value.get(0);
                if (count < 0 || count > 256 || bindingLimit <= 0) {
                    throw new IllegalArgumentException("Invalid or excessive native uniform-block layout");
                }
            } finally {
                BufferUtils.destroyDirectBuffer(allocation);
            }
        }

        void validate(LegacyUniformBufferBindings bindings) {
            if (Thread.currentThread() != owner) {
                throw new IllegalStateException("Uniform-block reflection belongs to its device thread");
            }
            Set<Integer> bound = new HashSet<>();
            Map<Integer, Long> finalSizes = new HashMap<>();
            for (Entry entry : bindings.entries) {
                finalSizes.put(entry.binding, entry.storage.byteSize());
            }
            for (Entry entry : bindings.entries) {
                Block block = names.get(entry.name);
                if (block == null) {
                    block = reflect(entry.name);
                    names.put(entry.name, block);
                }
                // Legacy block traversal leaves the last buffer at a shared slot.
                if (entry.binding >= bindingLimit || block.minimumBytes > finalSizes.get(entry.binding)) {
                    throw new IllegalArgumentException("Uniform buffer binding or size does not match the linked block: " + entry.name);
                }
                if (block.index >= 0) {
                    bound.add(block.index);
                }
            }
            if (bound.size() != count) {
                throw new IllegalArgumentException("Every active uniform block needs recorded storage");
            }
        }

        int blockIndex(String name) {
            if (Thread.currentThread() != owner || !names.containsKey(name)) {
                throw new IllegalStateException("Validate the block on its device owner before binding");
            }
            return names.get(name).index;
        }

        private Block reflect(String name) {
            if (names.size() >= 256) {
                throw new IllegalStateException("Uniform-block reflection cache exhausted");
            }
            int index = gl.glGetProgramResourceIndex(program, GL4.GL_UNIFORM_BLOCK, name);
            if (index == -1) {
                return new Block(-1, 0);
            }
            if (index < 0 || index >= count) {
                throw new IllegalStateException("Invalid reflected uniform-block index");
            }
            ByteBuffer allocation = BufferUtils.createByteBuffer(2 * Integer.BYTES);
            try {
                IntBuffer property = allocation.asIntBuffer();
                property.limit(1);
                property.put(0, GL4.GL_BUFFER_DATA_SIZE);
                IntBuffer value = allocation.asIntBuffer();
                value.position(1);
                value = value.slice();
                value.put(0, -1);
                gl.glGetProgramResource(program, GL4.GL_UNIFORM_BLOCK, index, property, value);
                if (value.get(0) < 0) {
                    throw new IllegalStateException("Missing reflected uniform-block size");
                }
                return new Block(index, value.get(0));
            } finally {
                BufferUtils.destroyDirectBuffer(allocation);
            }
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
