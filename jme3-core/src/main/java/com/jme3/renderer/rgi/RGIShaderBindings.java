/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.rgi;

import com.jme3.shader.VarType;
import java.util.HashSet;
import java.util.Set;

/**
 * Program parameters bound independently of the graphics pipeline and vertex input.
 * Explicit descriptors capture numerical values instead of borrowing mutable scene
 * data. Resource handles retain their identity; their contents and GPU lifetime
 * are managed separately by the owning device.
 *
 * <p>Low-level extensions can prepare a descriptor without a graphics context,
 * provided its source values are not concurrently modified. Create and bind the
 * device object on the device's owning thread. The legacy Shader bridge retains
 * its immediate semantics and does not create these snapshots for each draw.</p>
 * <pre>{@code
 * // 第一步：准备本次绑定的数据；普通应用仍通过 Material 提交。
 * ColorRGBA tint = new ColorRGBA(1, 0, 0, 1);
 * RGIShaderBindings.Descriptor red = new RGIShaderBindings.Descriptor(program,
 *         new RGIShaderBindings.Value("u_Tint", VarType.Vector4, tint));
 * // 第二步：源数据可以继续修改，red 仍保存红色。
 * tint.set(0, 1, 0, 1);
 * // 第三步：在设备所属线程创建绑定，绘制时复用，不逐帧复制参数。
 * RGIShaderBindings bindings = device.RGICreateShaderBindings(red);
 * device.RGIGetCommandContext().RGISetShaderBindings(bindings);
 * // 第四步：改变参数时创建新的 Descriptor/绑定；重新绑定旧对象即可恢复。
 * // 等待 GPU 不再使用后，再通过创建它的设备销毁绑定及其资源。
 * }</pre>
 */
public interface RGIShaderBindings extends RGIResource {
    /**
     * Caller-owned parameter record. Construction copies numerical input; the
     * public {@link #value} remains a caller-owned copy for source compatibility.
     * A Descriptor captures it again, so later edits cannot change that descriptor.
     *
     * <p>Vectors, colors, quaternions, matrices and their supported arrays are
     * copied by value. FloatBuffer inputs for numeric arrays are read from position
     * to limit, with packed vector components and column-major matrices. IntBuffer
     * is accepted for IntArray. Buffer positions/limits are not changed; captured
     * buffers become typed arrays usable by Uniform. Scalar Float/Integer/Boolean
     * values are immutable. Resource parameters must use RGI handles, not mutable
     * Texture/BufferObject wrappers; unsupported values fail explicitly.</p>
     */
    final class Value {
        public final String name;
        public final VarType type;
        public final Object value;
        public Value(String name, VarType type, Object value) {
            if (name == null || type == null) {
                throw new IllegalArgumentException("Parameter name and type are required");
            }
            this.name = name;
            this.type = type;
            this.value = RGIParameterSnapshot.copy(type, value);
        }
    }

    /**
     * Immutable named buffer-block range. The buffer handle is borrowed, not its
     * contents: keep its version alive until GPU use completes, or record with
     * the device's resource-retention provider. A recorded batch holds the
     * underlying buffer and rejects unrelated in-place uploads to that version.
     *
     * <p>Offsets/sizes are bytes. Device creation also checks allocation bounds,
     * usage, alignment, binding limits and the linked block's minimum data size.
     * That minimum does not validate application indices into runtime-sized
     * storage arrays. The caller must provide enough elements and appropriate
     * synchronization for shader reads/writes. This descriptor adds no barrier.</p>
     *
     * <pre>{@code
     * // 第一步：在设备线程创建缓冲；data 必须按 shader 的 std140/std430 布局打包。
     * RGIBuffer buffer = device.RGICreateBufferResource(
     *         new RGIBuffer.Descriptor(data.remaining(), RGIBuffer.Descriptor.Usage.UNIFORM), data);
     * // 第二步：固定本次使用的块名、binding point 和字节范围；offset 需满足设备对齐。
     * BufferBinding range = new BufferBinding(BufferBinding.Kind.UNIFORM,
     *         "FrameData", 0, buffer, 0, data.remaining());
     * RGIShaderBindings bindings = device.RGICreateShaderBindings(new Descriptor(
     *         program, new Value[0], new BufferBinding[]{range}));
     * // 第三步：绑定后绘制；切换范围应创建另一绑定，重新绑定旧对象即可恢复。
     * device.RGIGetCommandContext().RGISetShaderBindings(bindings);
     * // 第四步：在途批次结束前不覆写缓冲。使用新版本，或完成/丢弃批次再更新。
     * // 最后等待 GPU 完成，通过创建它的设备销毁 bindings 和 buffer。
     * // 不支持该用途的后端明确拒绝；普通 Material 用法保持不变。
     * }</pre>
     */
    final class BufferBinding {
        /** Uniform and storage blocks have separate binding-point namespaces. */
        public enum Kind { UNIFORM, STORAGE }

        public final Kind kind;
        public final String blockName;
        public final int bindingPoint;
        public final RGIBuffer buffer;
        public final long byteOffset;
        public final long byteSize;

        public BufferBinding(Kind kind, String blockName, int bindingPoint,
                RGIBuffer buffer, long byteOffset, long byteSize) {
            if (kind == null || blockName == null || blockName.trim().isEmpty()
                    || blockName.indexOf('\0') >= 0 || bindingPoint < 0 || buffer == null
                    || byteOffset < 0 || byteSize <= 0 || byteOffset > Long.MAX_VALUE - byteSize) {
                throw new IllegalArgumentException("A named block, buffer and nonempty byte range are required");
            }
            this.kind = kind;
            this.blockName = blockName;
            this.bindingPoint = bindingPoint;
            this.buffer = buffer;
            this.byteOffset = byteOffset;
            this.byteSize = byteSize;
        }
    }

    /**
     * Immutable association of one named sampler2D uniform, texture and independent
     * sampler. The current explicit subset supports a single-mip RGBA8 texture;
     * other dimensions, arrays, comparison sampling and Image bindings are not
     * implied. Handles must belong to the same device as the program. The device
     * validates native uniform type/location and retains both resources when a
     * command list retains the created shader binding. See {@link RGISampler} for
     * creation, switching, restoration and lifecycle usage.
     */
    final class SampledTextureBinding {
        public final String name;
        public final RGITexture texture;
        public final RGISampler sampler;

        public SampledTextureBinding(String name, RGITexture texture, RGISampler sampler) {
            if (name == null || name.trim().isEmpty() || name.indexOf('\0') >= 0
                    || texture == null || sampler == null) {
                throw new IllegalArgumentException("A named texture uniform, texture and sampler are required");
            }
            this.name = name;
            this.texture = texture;
            this.sampler = sampler;
        }
    }
    /**
     * Immutable storage-image view. Image and sampler units are separate namespaces.
     * A negative layer selects all layers; a nonnegative layer selects one array
     * layer. The backend validates dimension, format, mip level and access against
     * its allocation and shader declaration. Unsupported views fail explicitly.
     * The initial public texture allocator provides single-level RGBA8 2D images;
     * ordinary Renderer imports may support additional formats and dimensions.
     * Create and execute on the device thread. Keep the texture alive until GPU
     * completion; the descriptor alone does not retain it or freeze its pixels.
     *
     * <pre>{@code
     * // 第一步：通常在 Material 中声明计算 shader，并用 setParam(name, VarType.Image2D, view)。
     * //         以下是已创建 program/texture 的低层扩展，不是普通材质的必需步骤。
     * StorageImageBinding image = new StorageImageBinding("outputImage", texture, 0, -1,
     *         com.jme3.texture.TextureImage.Access.WriteOnly);
     * // 第二步：捕获本次视图；修改原 TextureImage 不会修改这个不可变绑定。
     * RGIShaderBindings bindings = device.RGICreateShaderBindings(new Descriptor(
     *         program, new Value[0], new BufferBinding[0],
     *         new SampledTextureBinding[0], new StorageImageBinding[]{image}));
     * commands.RGISetShaderBindings(bindings);
     * commands.RGIDispatch(groupsX, groupsY, 1);
     * // 第三步：发布写入后再采样。再次 imageLoad 使用 STORAGE_IMAGE 屏障。
     * device.RGIResourceBarrier(RGIBarrier.SAMPLED_TEXTURE);
     * // 第四步：切回普通绘制绑定与图形 pass，GPU 完成后再释放 bindings/texture。
     * }</pre>
     */
    final class StorageImageBinding {
        public final String name;
        public final RGITexture texture;
        public final int level;
        public final int layer;
        public final com.jme3.texture.TextureImage.Access access;

        public StorageImageBinding(String name, RGITexture texture, int level, int layer,
                com.jme3.texture.TextureImage.Access access) {
            if (name == null || name.trim().isEmpty() || name.indexOf('\0') >= 0
                    || texture == null || level < 0 || layer < -1 || access == null) {
                throw new IllegalArgumentException("A named texture image, valid view and access are required");
            }
            this.name = name;
            this.texture = texture;
            this.level = level;
            this.layer = layer;
            this.access = access;
        }
    }

    /**
     * Immutable numerical parameter snapshot. The program and resource handles
     * retain their identity and must outlive GPU use; copying this descriptor does
     * not retain native resources or freeze texture/buffer contents. A backend can
     * still reject a parameter type that it does not support.
     */
    final class Descriptor {
        public final RGIShaderProgram program;
        private final Value[] values;
        private final BufferBinding[] bufferBindings;
        private final SampledTextureBinding[] sampledTextures;
        private final StorageImageBinding[] images;

        public Descriptor(RGIShaderProgram program, Value... values) {
            this(program, values, new BufferBinding[0]);
        }

        /**
         * Captures values and immutable buffer ranges. Duplicate block names or
         * binding points within one block kind are rejected; native aliases are
         * additionally checked by the device. Arrays are copied, handles are not
         * retained by this descriptor. See {@link BufferBinding} for usage.
         *
         * @param program shader program owning the named blocks
         * @param values numeric/texture values, possibly empty
         * @param bufferBindings buffer ranges, possibly empty
         */
        public Descriptor(RGIShaderProgram program, Value[] values, BufferBinding[] bufferBindings) {
            this(program, values, bufferBindings, new SampledTextureBinding[0]);
        }

        /**
         * Captures typed sampled-texture associations in addition to numeric
         * values and buffer ranges. Sampled names must be distinct from every
         * Value name and from each other; the device also rejects native aliases.
         * No handle is retained by this descriptor alone. See {@link RGISampler}
         * for a complete low-level usage example.
         *
         * @param program shader program
         * @param values numeric or legacy texture shorthand values
         * @param bufferBindings immutable uniform/storage ranges
         * @param sampledTextures immutable texture/sampler pairs
         */
        public Descriptor(RGIShaderProgram program, Value[] values, BufferBinding[] bufferBindings,
                SampledTextureBinding[] sampledTextures) {
            this(program, values, bufferBindings, sampledTextures, new StorageImageBinding[0]);
        }

        /**
         * Captures image views in addition to the other immutable associations.
         * Names are unique across values, samplers and images. See {@link StorageImageBinding}
         * for creation, barriers, switching and lifetime requirements.
         * @param program shader program
         * @param values numeric or legacy sampled values
         * @param bufferBindings uniform/storage buffer ranges
         * @param sampledTextures texture/sampler pairs
         * @param images storage-image views
         */
        public Descriptor(RGIShaderProgram program, Value[] values, BufferBinding[] bufferBindings,
                SampledTextureBinding[] sampledTextures, StorageImageBinding[] images) {
            if (program == null || values == null || bufferBindings == null || sampledTextures == null || images == null) {
                throw new IllegalArgumentException("Program and parameters are required");
            }
            this.program = program;
            this.values = new Value[values.length];
            for (int i = 0; i < values.length; i++) {
                Value value = values[i];
                if (value == null) {
                    throw new IllegalArgumentException("Null parameter");
                }
                this.values[i] = new Value(value.name, value.type, value.value);
            }
            this.bufferBindings = bufferBindings.clone();
            Set<String> names = new HashSet<>();
            Set<String> points = new HashSet<>();
            for (BufferBinding binding : this.bufferBindings) {
                if (binding == null) {
                    throw new IllegalArgumentException("Null buffer binding");
                }
                if (!names.add(binding.kind + ":" + binding.blockName)
                        || !points.add(binding.kind + ":" + binding.bindingPoint)) {
                    throw new IllegalArgumentException("Duplicate buffer block or binding point");
                }
            }
            this.sampledTextures = sampledTextures.clone();
            names.clear();
            for (Value value : this.values) {
                names.add(value.name);
            }
            for (SampledTextureBinding binding : this.sampledTextures) {
                if (binding == null || !names.add(binding.name)) {
                    throw new IllegalArgumentException("Null or duplicate sampled-texture binding");
                }
            }
            this.images = images.clone();
            for (StorageImageBinding binding : this.images) {
                if (binding == null || !names.add(binding.name)) {
                    throw new IllegalArgumentException("Null or duplicate image binding");
                }
            }
        }

        /**
         * Returns independent numerical values with the same resource handles.
         * Backends take this copy once when creating bindings, not on each draw.
         *
         * @return caller-owned parameter copies
         */
        public Value[] RGIValues() {
            Value[] result = new Value[values.length];
            for (int i = 0; i < values.length; i++) {
                Value value = values[i];
                result[i] = new Value(value.name, value.type, value.value);
            }
            return result;
        }

        /**
         * Returns a new array of immutable ranges referencing the same buffers.
         *
         * @return caller-owned array; modifying it cannot change the descriptor
         */
        public BufferBinding[] RGIBufferBindings() {
            return bufferBindings.clone();
        }

        /** @return an independent array of immutable texture/sampler associations */
        public SampledTextureBinding[] RGISampledTextures() {
            return sampledTextures.clone();
        }

        /** @return an independent array of immutable storage-image views */
        public StorageImageBinding[] RGIImages() {
            return images.clone();
        }
    }
}
