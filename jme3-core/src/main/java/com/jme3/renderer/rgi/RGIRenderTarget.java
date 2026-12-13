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

import com.jme3.texture.Image;

/**
 * Offscreen linear RGBA8 color target with an optional depth attachment, without
 * multisampling. The two-argument descriptor retains the color-only default.
 * A resource pass clears depth to one and stencil, if present, to zero. A pipeline
 * must declare the same depth format. Unsupported device formats fail creation;
 * there is no silent format substitution. All calls use the device-owning thread.
 * Resize by creating a replacement; retain the old target until GPU completion.
 * <pre>{@code
 * // 第一步：创建带深度的离屏目标；省略第三个参数则仍为旧版纯颜色目标。
 * RGIRenderTarget target = device.RGICreateRenderTargetResource(
 *         new RGIRenderTarget.Descriptor(800, 600, Image.Format.Depth32F));
 * // 第二步：创建 pipeline 时填写相同 depthFormat，并配置 RenderState 深度测试。
 * // 第三步：开始 pass 会清理颜色和深度，结束后按 TRANSFER_SOURCE 访问读回颜色。
 * device.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
 * device.RGIBeginResourcePass(target, 0, 0, 0, 1);
 * device.RGIEndResourcePass();
 * device.RGIWaitResourceCommands();
 * // 第四步：完成后销毁，或换回无深度目标与匹配的 pipeline。
 * device.RGIDestroyResource(target);
 * }</pre>
 */
public interface RGIRenderTarget extends RGIResource {
    /** Resize by creating a replacement and destroying the old target after completion. */
    final class Descriptor {
        public final int width;
        public final int height;
        public final Image.Format depthFormat;

        public Descriptor(int width, int height) {
            this(width, height, null);
        }

        public Descriptor(int width, int height, Image.Format depthFormat) {
            new RGITexture.Descriptor(width, height);
            if (depthFormat != null && depthFormat != Image.Format.Depth16 && depthFormat != Image.Format.Depth24
                    && depthFormat != Image.Format.Depth32F && depthFormat != Image.Format.Depth24Stencil8) {
                throw new IllegalArgumentException("Expected an explicit supported depth format");
            }
            this.width = width;
            this.height = height;
            this.depthFormat = depthFormat;
        }
    }
}
