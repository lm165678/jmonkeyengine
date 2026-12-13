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

import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.renderer.rgi.RGIShaderBindings.BufferBinding;
import com.jme3.util.BufferUtils;
import java.nio.IntBuffer;
import java.util.HashSet;
import java.util.Set;

/**
 * Validated ranges for one immutable linked program version. The driver resolves
 * device-owned buffers before creation and holds their native lifetime separately.
 * Creation reflects all active blocks, including the empty-descriptor case;
 * replay performs no queries or allocations. Raw range binding invalidates both
 * indexed and generic buffer caches, which the caller must handle before returning
 * to the legacy path. This helper neither inserts barriers nor retains storage.
 *
 * <pre>{@code
 * // 第一步：在设备线程解析每个 RGIBuffer 的所属设备、allocation 描述及原生 ID。
 * OpenGLShaderBufferBindings ranges = OpenGLShaderBufferBindings.create(
 *         gl4, programId, descriptions, allocations, ids);
 * // 第二步：将描述中的 buffer 加入绑定资源的 retention 依赖，再发布给命令列表。
 * // 第三步：回放时在同一设备线程绑定；不重新反射，不复制缓冲内容。
 * ranges.bind(gl4);
 * // 第四步：使旧 indexed/generic 缓冲缓存失效，确保后续旧路径重新绑定。
 * // 重新链接程序或替换 allocation 时创建新 ranges；不得复用旧原生 ID。
 * }</pre>
 */
final class OpenGLShaderBufferBindings {
    private static final OpenGLShaderBufferBindings EMPTY = new OpenGLShaderBufferBindings();

    private final GL4 owner;
    private final Thread thread;
    private final int program;
    private final int[] targets;
    private final int[] blocks;
    private final int[] points;
    private final int[] buffers;
    private final long[] offsets;
    private final long[] sizes;

    private OpenGLShaderBufferBindings() {
        owner = null;
        thread = null;
        program = 0;
        targets = new int[0];
        blocks = new int[0];
        points = new int[0];
        buffers = new int[0];
        offsets = new long[0];
        sizes = new long[0];
    }

    private OpenGLShaderBufferBindings(GL4 gl, int program, int count) {
        owner = gl;
        thread = Thread.currentThread();
        this.program = program;
        targets = new int[count];
        blocks = new int[count];
        points = new int[count];
        buffers = new int[count];
        offsets = new long[count];
        sizes = new long[count];
    }

    static OpenGLShaderBufferBindings create(GL4 gl, int program, BufferBinding[] bindings,
            RGIBuffer.Descriptor[] allocations, int[] bufferIds) {
        if (gl == null || program <= 0 || bindings == null || allocations == null || bufferIds == null
                || bindings.length != allocations.length || bindings.length != bufferIds.length) {
            throw new IllegalArgumentException("Linked program and matching resolved buffer arrays are required");
        }
        IntBuffer integer = BufferUtils.createIntBuffer(1);
        integer.put(0, -1);
        gl.glGetProgram(program, GL.GL_LINK_STATUS, integer);
        if (integer.get(0) != GL.GL_TRUE) {
            throw new IllegalArgumentException("Buffer blocks require a successfully linked program");
        }
        int uniformCount = activeCount(gl, program, GL4.GL_UNIFORM_BLOCK, integer);
        int storageCount = activeCount(gl, program, GL4.GL_SHADER_STORAGE_BLOCK, integer);
        if ((long) uniformCount + storageCount != bindings.length) {
            throw new IllegalArgumentException("Every active uniform/storage block must be bound exactly once");
        }
        if (bindings.length == 0) {
            return EMPTY;
        }
        int uniformLimit = uniformCount == 0 ? 0
                : positiveInteger(gl, GL3.GL_MAX_UNIFORM_BUFFER_BINDINGS, integer);
        int uniformAlignment = uniformCount == 0 ? 1
                : positiveInteger(gl, GL3.GL_UNIFORM_BUFFER_OFFSET_ALIGNMENT, integer);
        int storageLimit = storageCount == 0 ? 0
                : positiveInteger(gl, GL4.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS, integer);
        int storageAlignment = storageCount == 0 ? 1
                : positiveInteger(gl, GL4.GL_SHADER_STORAGE_BUFFER_OFFSET_ALIGNMENT, integer);
        IntBuffer property = BufferUtils.createIntBuffer(1);
        property.put(0, GL4.GL_BUFFER_DATA_SIZE);
        OpenGLShaderBufferBindings result = new OpenGLShaderBufferBindings(gl, program, bindings.length);
        Set<Long> blockIndices = new HashSet<>();
        Set<Long> bindingPoints = new HashSet<>();
        for (int i = 0; i < bindings.length; i++) {
            BufferBinding binding = bindings[i];
            RGIBuffer.Descriptor allocation = allocations[i];
            if (binding == null || allocation == null || bufferIds[i] == 0 || bufferIds[i] == -1) {
                throw new IllegalArgumentException("A live resolved buffer allocation is required");
            }
            boolean uniform = binding.kind == BufferBinding.Kind.UNIFORM;
            RGIBuffer.Descriptor.Usage usage = uniform
                    ? RGIBuffer.Descriptor.Usage.UNIFORM : RGIBuffer.Descriptor.Usage.STORAGE;
            int limit = uniform ? uniformLimit : storageLimit;
            int alignment = uniform ? uniformAlignment : storageAlignment;
            if (allocation.usage != usage || binding.byteOffset > allocation.byteSize - binding.byteSize
                    || binding.bindingPoint >= limit || binding.byteOffset % alignment != 0) {
                throw new IllegalArgumentException("Buffer usage, capacity, binding point or offset alignment is invalid");
            }
            int programInterface = uniform ? GL4.GL_UNIFORM_BLOCK : GL4.GL_SHADER_STORAGE_BLOCK;
            int block = gl.glGetProgramResourceIndex(program, programInterface, binding.blockName);
            int count = uniform ? uniformCount : storageCount;
            long namespace = uniform ? 0 : 1L << 32;
            if (block < 0 || block >= count || !blockIndices.add(namespace | block)
                    || !bindingPoints.add(namespace | binding.bindingPoint)) {
                throw new IllegalArgumentException("Inactive, aliased or multiply bound buffer block");
            }
            integer.put(0, -1);
            gl.glGetProgramResource(program, programInterface, block, property, integer);
            int minimum = integer.get(0);
            if (minimum < 0 || binding.byteSize < minimum) {
                throw new IllegalArgumentException("Buffer range does not cover the reflected block data size");
            }
            result.targets[i] = uniform ? GL3.GL_UNIFORM_BUFFER : GL4.GL_SHADER_STORAGE_BUFFER;
            result.blocks[i] = block;
            result.points[i] = binding.bindingPoint;
            result.buffers[i] = bufferIds[i];
            result.offsets[i] = binding.byteOffset;
            result.sizes[i] = binding.byteSize;
        }
        return result;
    }

    private static int activeCount(GL4 gl, int program, int programInterface, IntBuffer integer) {
        integer.put(0, -1);
        gl.glGetProgramInterface(program, programInterface, GL.GL_ACTIVE_RESOURCES, integer);
        int count = integer.get(0);
        if (count < 0) {
            throw new IllegalArgumentException("Incomplete active buffer-block reflection");
        }
        return count;
    }

    private static int positiveInteger(GL4 gl, int pname, IntBuffer integer) {
        integer.put(0, 0);
        gl.glGetInteger(pname, integer);
        int value = integer.get(0);
        if (value <= 0) {
            throw new IllegalArgumentException("Invalid buffer binding limit or alignment");
        }
        return value;
    }

    boolean isEmpty() {
        return targets.length == 0;
    }

    void bind(GL4 gl) {
        if (isEmpty()) {
            return;
        }
        if (owner != gl || thread != Thread.currentThread()) {
            throw new IllegalStateException("Buffer ranges belong to their creating GL context thread");
        }
        for (int i = 0; i < targets.length; i++) {
            if (targets[i] == GL3.GL_UNIFORM_BUFFER) {
                gl.glUniformBlockBinding(program, blocks[i], points[i]);
            } else {
                gl.glShaderStorageBlockBinding(program, blocks[i], points[i]);
            }
            gl.glBindBufferRange(targets[i], points[i], buffers[i], offsets[i], sizes[i]);
        }
    }
}
