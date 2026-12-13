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

import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable native reflection of one successfully linked program version.
 * Capture on the context owner thread, without concurrent relinking; keep the
 * result with that version and discard it after relink/deletion. No reflection
 * runs when reading this object. This internal low-level extension needs the
 * optional GL reflection queries (OpenGL 4.3 or GLES 3.1 in LWJGL 3).
 *
 * <p>Raw native types and names are preserved. In particular, an integer uniform,
 * sampler, image and atomic counter remain distinct GL types even though some
 * use integer values at upload. Unknown types are retained, never mapped to a
 * guessed numerical type. Callers must explicitly decide which types they support.
 * A location of -1 is valid for block members and some resource/built-in uniforms;
 * it is not permission to treat those uniforms as ordinary numerical values.</p>
 *
 * <p>Array size is the linked program's active span, not the original source's
 * declared length. Inactive trailing elements can be optimized out and cannot
 * affect this linked version's output. Names retain their native array/structure
 * suffixes. A size-one array can therefore still have a name ending in [0].</p>
 * <p>Each resource count is limited to 65536. Temporary native query storage is
 * released before returning, including failed queries; the snapshot owns only
 * immutable Java metadata.</p>
 *
 * <pre>{@code
 * // 第一步：在所属 GL 线程完成链接，再且仅为这个程序版本反射一次。
 * GLProgramReflection layout = GLProgramReflection.capture(gl, program);
 * // 第二步：按真实 GL 类型、数组跨度与 block 归属验证捕获能力。
 * for (GLProgramReflection.UniformInfo uniform : layout.uniforms()) {
 *     // Preserve uniform.type; do not infer sampler/image types from Java Int values.
 *     // Reject unsupported types or block resources before recording numeric commands.
 * }
 * // 第三步：使用活跃 SSBO 数量，避免通过解析宏展开前的 GLSL 猜测资源依赖。
 * int storageBlocks = layout.storageBlockCount();
 * // 第四步：把 layout 随程序版本缓存；重链接、删除或上下文丢失后重新建立。
 * }</pre>
 */
final class GLProgramReflection {
    // Bound driver-provided counts before allocating temporary native storage.
    private static final int MAX_RESOURCES = 65536;

    interface StorageAllocator {
        ByteBuffer allocate(int bytes);

        void release(ByteBuffer storage);
    }

    private static final StorageAllocator STORAGE = new StorageAllocator() {
        @Override
        public ByteBuffer allocate(int bytes) {
            return BufferUtils.createByteBuffer(bytes);
        }

        @Override
        public void release(ByteBuffer storage) {
            BufferUtils.destroyDirectBuffer(storage);
        }
    };

    /** One active native uniform, in the program's enumeration order. */
    static final class UniformInfo {
        final int index;
        final String name;
        final int type;
        final int arraySize;
        final int location;
        final int blockIndex;

        private UniformInfo(int index, String name, int type, int arraySize, int location, int blockIndex) {
            this.index = index;
            this.name = name;
            this.type = type;
            this.arraySize = arraySize;
            this.location = location;
            this.blockIndex = blockIndex;
        }

        boolean isBlockMember() {
            return blockIndex >= 0;
        }
    }

    private final List<UniformInfo> uniforms;
    private final int uniformBlockCount;
    private final int storageBlockCount;

    private GLProgramReflection(List<UniformInfo> uniforms, int uniformBlockCount, int storageBlockCount) {
        this.uniforms = Collections.unmodifiableList(uniforms);
        this.uniformBlockCount = uniformBlockCount;
        this.storageBlockCount = storageBlockCount;
    }

    static GLProgramReflection capture(GL gl, int program) {
        return capture(gl, program, STORAGE);
    }

    static GLProgramReflection capture(GL gl, int program, StorageAllocator allocator) {
        Objects.requireNonNull(gl, "gl");
        Objects.requireNonNull(allocator, "allocator");
        if (program <= 0) {
            throw new IllegalArgumentException("A linked native program is required");
        }
        try (Scratch scratch = new Scratch(allocator)) {
            return capture(gl, program, scratch);
        }
    }

    private static GLProgramReflection capture(GL gl, int program, Scratch scratch) {
        IntBuffer scalar = scratch.allocate(3);
        IntBuffer query = slice(scalar, 0, 1);
        if (programProperty(gl, program, GL.GL_LINK_STATUS, query) != GL.GL_TRUE) {
            throw new IllegalStateException("Program reflection requires successful linking");
        }
        int count = programProperty(gl, program, GL.GL_ACTIVE_UNIFORMS, query);
        int uniformBlocks = programProperty(gl, program, GL.GL_ACTIVE_UNIFORM_BLOCKS, query);
        query.put(0, -1);
        gl.glGetProgramInterface(program, GL4.GL_SHADER_STORAGE_BLOCK, GL.GL_ACTIVE_RESOURCES, query);
        int storageBlocks = query.get(0);
        if (count < 0 || count > MAX_RESOURCES
                || uniformBlocks < 0 || uniformBlocks > MAX_RESOURCES
                || storageBlocks < 0 || storageBlocks > MAX_RESOURCES) {
            throw new IllegalStateException("Incomplete native program resource counts");
        }
        List<UniformInfo> uniforms = new ArrayList<>(count);
        if (count == 0) {
            return new GLProgramReflection(uniforms, uniformBlocks, storageBlocks);
        }
        IntBuffer vector = scratch.allocate(count * 2);
        IntBuffer indices = slice(vector, 0, count);
        IntBuffer blocks = slice(vector, count, count);
        for (int index = 0; index < count; index++) {
            indices.put(index, index);
            blocks.put(index, Integer.MIN_VALUE);
        }
        gl.glGetActiveUniforms(program, indices, GL.GL_UNIFORM_BLOCK_INDEX, blocks);
        IntBuffer size = slice(scalar, 1, 1);
        IntBuffer type = slice(scalar, 2, 1);
        Set<String> names = new HashSet<>();
        for (int index = 0; index < count; index++) {
            size.put(0, -1);
            type.put(0, 0);
            String name = gl.glGetActiveUniform(program, index, size, type);
            int arraySize = size.get(0);
            int nativeType = type.get(0);
            int block = blocks.get(index);
            if (name == null || name.isEmpty() || name.indexOf('\0') >= 0
                    || !names.add(name) || arraySize <= 0 || nativeType == 0
                    || block < -1 || block >= uniformBlocks) {
                throw new IllegalStateException("Incomplete active uniform at index " + index);
            }
            int location = gl.glGetUniformLocation(program, name);
            if (location < -1 || (block >= 0 && location != -1)) {
                throw new IllegalStateException("Inconsistent active uniform location for " + name);
            }
            uniforms.add(new UniformInfo(index, name, nativeType, arraySize, location, block));
        }
        return new GLProgramReflection(uniforms, uniformBlocks, storageBlocks);
    }

    private static IntBuffer slice(IntBuffer storage, int start, int count) {
        IntBuffer view = storage.duplicate();
        view.position(start);
        view.limit(start + count);
        return view.slice();
    }

    /** Own original allocations, not typed views, also on failed reflection. */
    private static final class Scratch implements AutoCloseable {
        private final StorageAllocator allocator;
        private final List<ByteBuffer> allocations = new ArrayList<>(2);

        Scratch(StorageAllocator allocator) {
            this.allocator = allocator;
        }

        IntBuffer allocate(int integers) {
            ByteBuffer storage = allocator.allocate(Math.multiplyExact(integers, Integer.BYTES));
            allocations.add(storage);
            return storage.asIntBuffer();
        }

        @Override
        public void close() {
            Throwable failure = null;
            for (ByteBuffer storage : allocations) {
                try {
                    allocator.release(storage);
                } catch (RuntimeException | Error problem) {
                    if (failure == null) {
                        failure = problem;
                    } else if (failure != problem) {
                        failure.addSuppressed(problem);
                    }
                }
            }
            if (failure instanceof Error) {
                throw (Error) failure;
            }
            if (failure != null) {
                throw (RuntimeException) failure;
            }
        }
    }

    List<UniformInfo> uniforms() {
        return uniforms;
    }

    /**
     * Numeric/sampler state from the GL default uniform block only. The caller
     * must validate named UBO/SSBO resources separately against the original
     * reflection; this view is not proof that the program has no buffer blocks.
     */
    GLProgramReflection defaultBlockUniforms() {
        if (uniformBlockCount == 0 && storageBlockCount == 0) {
            return this;
        }
        List<UniformInfo> defaults = new ArrayList<>();
        for (UniformInfo uniform : uniforms) {
            if (!uniform.isBlockMember()) {
                defaults.add(uniform);
            }
        }
        return new GLProgramReflection(defaults, 0, 0);
    }

    int uniformBlockCount() {
        return uniformBlockCount;
    }

    int storageBlockCount() {
        return storageBlockCount;
    }

    private static int programProperty(GL gl, int program, int property, IntBuffer output) {
        output.put(0, -1);
        gl.glGetProgram(program, property, output);
        return output.get(0);
    }
}
