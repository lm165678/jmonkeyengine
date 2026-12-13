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
 * Optional per-recording-scope ownership of submitted GPU resource versions.
 * This extends CPU retention: a GPU reservation is established before replay,
 * while all CPU references are still held. Submission associates an independent
 * dependency snapshot with a completion token before CPU references are released.
 * Reusing command storage must not alter that GPU snapshot.
 *
 * <p>These methods belong to the owning device thread. Global providers reject
 * scope-only operations. GPU submission and retirement must not hold the
 * resource-registry lock; exclusive ordered uploads retain their atomic guard.
 * Failure after replay starts conservatively quarantines the referenced versions;
 * it never pretends that partially issued GPU work was cancelled. A FAILED token
 * does not release those versions for reuse.</p>
 *
 * <pre>{@code
 * // 第一步：普通调用者优先使用列表的受保护入口，不手工管理 scope。
 * RGICommandList list = new RGICommandList(device.RGIGetResourceRetention());
 * list.begin();
 * // 录制完整 pass、资源绑定和绘制；上传使用独占的缓冲版本。
 * list.seal();
 * // 第二步：设备线程尝试预留 GPU 预算。null 表示没消费任何命令，列表仍 SEALED。
 * RGIGpuCompletion completion = list.tryExecuteTrackedResources(device);
 * if (completion == null) {
 *     // 有限查询/等待并退休较早提交后，再尝试；不要把预算不足当作设备失败。
 * } else {
 *     // 第三步：CPU 列表可复用，GPU 资源仍由独立引用保护。
 *     list.begin();
 *     list.discard();
 *     // 第四步：设备线程确认成功并退休后，相关 GPU 引用才允许释放。
 *     if (device.RGIPollGpuCompletion(completion) == RGIGpuCompletion.Status.SUCCEEDED) {
 *         device.RGIRetireGpuCompletion(completion);
 *     }
 * }
 * // 上下文丢失时由设备失效流程放弃旧代；不能用 FAILED 冒充成功退休。
 * }</pre>
 */
public interface RGIGpuResourceRetention extends RGIRecordedResourceRetention {
    /** Preserves this optional capability when a list creates an independent scope. */
    @Override
    RGIGpuResourceRetention openRecordingScope();

    /**
     * Atomically reserves GPU dependency references and one future completion slot.
     * A false result leaves all ownership unchanged; no native work has occurred.
     * Unsupported targets or a batch that can never fit the configured reference
     * budget are errors, not temporary backpressure.
     *
     * @param target the same device that owns this scope's resources
     * @return true when protected replay may start, false at the finite GPU budget
     */
    boolean tryBeginGpuUse(RGIInterface target);

    /**
     * Submits this scope's already-started GPU use and detaches its dependency
     * snapshot from reusable recording state. The provider creates the completion
     * itself, so an unrelated older fence cannot be attached to newer commands.
     * CPU references must still be held during this call.
     *
     * @return the completion for the protected prefix
     */
    RGIGpuCompletion submitGpuUse();

    /**
     * Quarantines an active use after partial replay/submission failure. Idempotent
     * when submission already quarantined it. Does not release uncertain GPU use,
     * wait for completion, destroy resources, or modify another scope's CPU holds.
     *
     * @param cause the first replay/submission failure, not null
     */
    void failGpuUse(Throwable cause);
}
