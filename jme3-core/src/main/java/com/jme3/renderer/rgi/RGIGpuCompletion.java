/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 *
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
 * Read-only completion of a submitted GPU command-stream prefix. Safe to publish
 * to a producer thread: these getters never call the backend, flush, wait, or
 * expose a native fence. The owning device updates the status when it polls or
 * waits. A cached PENDING status does not mean the GPU has not already finished.
 *
 * <p>CPU command-list/executor completion is separate from GPU completion.
 * SUCCEEDED means the covered GPU work finished; FAILED means completion cannot
 * be established and the resource generation must not be reused. Native retirement
 * preserves the terminal result. Tokens must never be reset or reused for another
 * submission. Creation, polling, waiting and retirement belong to the device
 * thread through {@link RGIInterface}, not through this token.</p>
 *
 * <pre>{@code
 * // 第一步：设备线程在本批命令之后插入并提交 GPU 完成点。
 * RGIGpuCompletion completion = device.RGISubmitGpuCompletion();
 * // 第二步：安全发布给准备线程；这里只读取缓存状态，不调用任何 GL/Vulkan。
 * if (completion.getStatus() == RGIGpuCompletion.Status.SUCCEEDED) {
 *     // GPU 已完成，但宿主仍须按帧槽协议等待设备线程退休与资源回收。
 * }
 * // 第三步：设备线程按预算查询；零超时查询绝不隐式 flush。
 * RGIGpuCompletion.Status status = device.RGIPollGpuCompletion(completion);
 * if (status == RGIGpuCompletion.Status.PENDING) {
 *     status = device.RGIWaitGpuCompletion(completion, 1_000_000L); // 最多 1 ms
 * }
 * // 第四步：只有终态才能退休。FAILED 不是“可以复用旧设备资源”。
 * if (status != RGIGpuCompletion.Status.PENDING) {
 *     device.RGIRetireGpuCompletion(completion);
 * }
 * // 若仍 PENDING，保留 token 并返回宿主事件循环；不忙等，不提前复用 GPU 帧槽。
 * }</pre>
 */
public interface RGIGpuCompletion {
    /** Maximum duration of one explicit device-thread wait, in nanoseconds. */
    long MAX_WAIT_NANOS = 1_000_000_000L;

    /** Status moves only from PENDING to one terminal outcome. */
    enum Status {
        PENDING, SUCCEEDED, FAILED
    }

    /** @return the safely published cached outcome; does not query the GPU */
    Status getStatus();

    /**
     * @return the failure cause after observing FAILED, otherwise null;
     * failed completion does not prove that the GPU has stopped using resources
     */
    Throwable getFailure();

    /** @return a device-generation-local logical submission sequence, not a native ID */
    long getSequence();
}
