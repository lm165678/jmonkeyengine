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
package com.jme3.renderer.rgi;

/**
 * Immutable sampling state independent of texture storage. This first explicit
 * subset applies to single-mip two-dimensional RGBA8 textures. It supports point
 * or linear filtering and U/V addressing, without mip filtering, anisotropy,
 * comparison sampling or image load/store. Ordinary applications still use
 * Material/J3MD and Texture; this is a low-level rendering extension.
 *
 * <p>Descriptors can be prepared on any thread. Creation, binding and destruction
 * belong to the owning device thread. A sampler does not own a texture; a recorded
 * shader binding retains both through the device's retention provider. Requesting
 * destruction does not revoke already recorded use, and native deletion must wait
 * for the last GPU use. Unsupported backends fail explicitly.</p>
 *
 * <pre>{@code
 * // 第一步：在设备线程创建纹理和独立 sampler；默认是 nearest + clamp-to-edge。
 * RGISampler sampler = device.RGICreateSamplerResource(new RGISampler.Descriptor(
 *         RGISampler.Filter.LINEAR, RGISampler.Filter.LINEAR,
 *         RGISampler.Wrap.REPEAT, RGISampler.Wrap.REPEAT));
 * // 第二步：固定这次绑定的 texture + sampler，不修改原 Texture/Image 的采样参数。
 * RGIShaderBindings.SampledTextureBinding sample =
 *         new RGIShaderBindings.SampledTextureBinding("u_Texture", texture, sampler);
 * RGIShaderBindings binding = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(
 *         program, new RGIShaderBindings.Value[0], new RGIShaderBindings.BufferBinding[0],
 *         new RGIShaderBindings.SampledTextureBinding[]{sample}));
 * // 第三步：切换采样方式时绑定另一不可变对象；重新绑定原对象即可恢复。
 * device.RGIGetCommandContext().RGISetShaderBindings(binding);
 * // 第四步：录制使用设备 retention，最后 GPU 使用完成后释放 binding、sampler 和 texture。
 * // OpenGL 显式绘制结束会解除 sampler 对象绑定，使普通 Material 保持原有采样行为。
 * }</pre>
 */
public interface RGISampler extends RGIResource {
    enum Filter { NEAREST, LINEAR }

    enum Wrap { CLAMP_TO_EDGE, REPEAT, MIRRORED_REPEAT }

    /** Immutable sampling parameters; null values are never implicit defaults. */
    final class Descriptor {
        public final Filter minFilter;
        public final Filter magFilter;
        public final Wrap wrapU;
        public final Wrap wrapV;

        /** Creates nearest filtering with clamp-to-edge addressing on both axes. */
        public Descriptor() {
            this(Filter.NEAREST, Filter.NEAREST, Wrap.CLAMP_TO_EDGE, Wrap.CLAMP_TO_EDGE);
        }

        public Descriptor(Filter minFilter, Filter magFilter, Wrap wrapU, Wrap wrapV) {
            if (minFilter == null || magFilter == null || wrapU == null || wrapV == null) {
                throw new IllegalArgumentException("Sampler filters and addressing modes are required");
            }
            this.minFilter = minFilter;
            this.magFilter = magFilter;
            this.wrapU = wrapU;
            this.wrapV = wrapV;
        }
    }
}
