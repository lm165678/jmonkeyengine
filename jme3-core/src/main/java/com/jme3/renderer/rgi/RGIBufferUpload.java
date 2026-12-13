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
 * Identity of a prepared update to retained, ordered GPU buffer storage. The
 * adapter freezes the destination allocation, exact modified byte ranges and
 * CPU payload. Binding that storage as SSBO, vertex input or indirect commands
 * does not upload data; only explicit updates change its contents. GPU writes
 * must survive later CPU updates to disjoint ranges.
 *
 * <p>The retention closure includes destination storage and copied payload.
 * Producer batches using the same mutable storage must execute in order. A
 * failed or cancelled writer invalidates dependent batches until the adapter
 * explicitly restores the contents or creates a new allocation. This capability
 * is independent of the exclusive-update contract used by explicit resource
 * uploads in {@link RGIRecordedResourceRetention}; it does not weaken that
 * contract. Unsupported adapters reject replay before consuming the batch.</p>
 *
 * <pre>{@code
 * // 第一步：适配器冻结完整初始化或真实脏区；未改区域保留 GPU 计算结果。
 * // RGIBufferUpload update = adapter.captureBufferUpdate(...);
 * // 第二步：录制到有资源持有的列表，再确认生产线程的脏区已被捕获。
 * list.begin();
 * list.RGIUploadBuffer(update);
 * // Record the subsequent binding/dispatch/draw commands here.
 * list.seal();
 * // 第三步：设备线程按生产顺序回放，SSBO/实例属性/间接绘制共享同一分配。
 * // 第四步：CPU 与 GPU 持有都结束后回收上传字节；失败不能用旧 CPU 副本恢复历史。
 * }</pre>
 */
public interface RGIBufferUpload extends RGIResource {
}
