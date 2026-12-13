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

/**
 * Immutable, backend-neutral identity of a prepared texture update. The renderer
 * adapter owns the frozen destination allocation/view, update region, source
 * format and copied upload bytes. It never refers to mutable application pixels
 * or exposes a native texture handle. The destination itself may hold ordered
 * GPU content; an upload does not create an unrelated sampled texture copy.
 *
 * <p>The version's retention closure must include its destination allocation and
 * any upload storage. Keep that closure alive through queued CPU execution and
 * subsequent GPU completion. Reclaim failed uploads through the owning device's
 * recovery protocol, never by assuming that a Java return means GPU completion.
 * Implementations validate supported formats, bounds and finite payload budgets
 * before publishing this identity. Unsupported updates fail explicitly.</p>
 *
 * <pre>{@code
 * // 第一步：渲染适配器复制矩形像素，创建已登记且持有目标分配的 update 版本。
 * // RGITextureUpload update = adapter.captureTextureUpdate(...);
 * // 第二步：按顺序录制，后续 sampler/FBO 继续引用同一个目标 allocation。
 * list.begin();
 * list.RGIUploadTexture(update);
 * // Record the following draw commands here.
 * list.seal();
 * // 第三步：设备线程用支持此更新格式的 context 回放；不支持则在消费前拒绝。
 * // 第四步：CPU 列表与 GPU 完成持有均结束后，再由设备线程释放像素和版本预算。
 * }</pre>
 */
public interface RGITextureUpload extends RGIResource {
}
