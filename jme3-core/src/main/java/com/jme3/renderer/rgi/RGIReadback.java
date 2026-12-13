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
 * Identity of a validated readback request with an immutable source version,
 * region and format. The adapter owns private result storage; mutable scene
 * objects and the caller's destination buffer must not cross into device work.
 * Retention covers the source and result storage through CPU consumption and
 * GPU completion, including failure recovery. A host must explicitly publish a
 * successful result before the producer resumes work that depends on its bytes.
 * Unsupported formats, oversized results and invalid regions fail before replay.
 *
 * <p>Creating or recording a request performs no native work. It does not imply
 * asynchronous completion or a running execution thread. Command-list execution
 * success alone is not a GPU fence. The adapter defines its result access API
 * and may require a completion wait before publication. Requests must never
 * expose partial data as a successful read.</p>
 *
 * <pre>{@code
 * // 第一步：适配器检查格式、范围和内存预算，捕获目标版本与私有结果存储。
 * // RGIReadback request = adapter.prepareReadback(...);
 * // 第二步：把读回放在此前绘制之后，目标版本由列表持有。
 * list.begin();
 * // Record the preceding draws here.
 * list.RGIReadback(request);
 * list.seal();
 * // 第三步：设备线程回放，并完成适配器要求的 GPU 等待和资源退休。
 * // 第四步：成功结果发布给生产线程后再复制到调用者缓冲；失败则停止依赖它的工作。
 * // 同步旧 API 需要在该边界等待；不能直接在生产线程调用图形驱动。
 * }</pre>
 */
public interface RGIReadback extends RGIResource {
}
