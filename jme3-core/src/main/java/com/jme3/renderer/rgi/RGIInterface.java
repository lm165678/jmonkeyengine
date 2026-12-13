/*
 * Copyright (c) 2009-2024 jMonkeyEngine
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
 * Device-owned Render Graphics Interface. Resources and command contexts have no
 * scene, Geometry, Mesh, Material or native API handles. The Renderer adapter
 * resolves existing assets into these resources; J3MD/J3M and scene APIs remain.
 *
 * <p>Creation and execution belong to the context's rendering thread. Resources
 * belong to one device and bindings must outlive their consuming draw/dispatch.
 * Submit and completion are distinct. Unsupported descriptions fail explicitly.
 * A separate RGI thread is not required.</p>
 * <pre>{@code
 * // 第一步：普通应用仍创建 Geometry 和 Material；底层扩展取得 RGI。
 * RGIInterface rgi = ((RGIRenderer) renderer).getRGI();
 * // 第二步：用中立描述创建资源，然后绑定管线、参数和顶点/索引输入。
 * RGICommandContext commands = rgi.RGIGetCommandContext();
 * commands.RGISetGraphicsPipeline(pipeline);
 * commands.RGISetShaderBindings(bindings);
 * commands.RGISetVertexInput(input);
 * // 第三步：绘制消费待提交状态；后端不接收 Mesh 或 Geometry。
 * commands.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
 * // 第四步：下一流程重新绑定目标和状态，按所属设备的生命周期释放资源。
 * }</pre>
 */
public interface RGIInterface extends RGICommands {
    /**
     * Optional pipeline list manager for this device. Access from its owner
     * thread between passes. It is disabled by default and closed by the device.
     * <pre>{@code
     * // 第一步：启动前用 settings.setPsoLoadEnabled(true) 配置 AppSettings，或使用 SDK 项目设置。
     * var manager = device.RGIGetPSOManager();
     * // 第二步：在加载阶段预热。未启用或后端不支持时仍按需创建管线。
     * if (manager != null) {
     *     manager.preloadPSOList("Scenes/Atrium");
     *     // 第三步：离开场景时释放清单；关闭项目和应用的 PSO 配置后重启恢复默认行为。
     *     manager.releasePSOList("Scenes/Atrium");
     * }
     * }</pre>
     * @return device manager or null if disabled or unavailable
     */
    default com.jme3.renderer.rgi.pso.RGIPSOManager RGIGetPSOManager() {
        return null;
    }

    /**
     * Inserts a GPU completion point after this device queue's preceding commands
     * and explicitly submits that prefix without waiting for completion. OpenGL
     * may flush here; polling and zero-timeout waits never perform that flush.
     * Invoke outside a resource pass on the device thread. Unsupported backends
     * reject this operation instead of returning a simulated completed token.
     * The default rendering path does not request these optional tokens.
     *
     * <p>CPU execution completion is not GPU completion. Keep the token until the
     * owning device observes a terminal outcome and retires it. OpenGL and Vulkan limit live
     * tokens, including completed but unretired tokens, to prevent unbounded tracking and native
     * sync growth. Tokens belong to one device/context generation. Native errors
     * invalidate pending completion observations before propagating.</p>
     *
     * <pre>{@code
     * // 第一步：设备线程完成本批绘制，结束 pass，再显式提交一个完成点。
     * RGIGpuCompletion token = rgi.RGISubmitGpuCompletion();
     * // 第二步：将 token 安全发布给准备线程；准备线程只能读取缓存状态。
     * RGIGpuCompletion.Status observed = token.getStatus();
     * // 第三步：设备线程推进状态，最多等待 1 ms，然后返回宿主事件循环。
     * RGIGpuCompletion.Status current = rgi.RGIPollGpuCompletion(token);
     * if (current == RGIGpuCompletion.Status.PENDING) {
     *     current = rgi.RGIWaitGpuCompletion(token, 1_000_000L);
     * }
     * // 第四步：终态后退休；宿主还须完成帧槽/资源版本的归还协议。
     * if (current != RGIGpuCompletion.Status.PENDING) {
     *     rgi.RGIRetireGpuCompletion(token);
     * }
     * // FAILED 时隔离失效资源并恢复设备；不能把它当作正常 GPU 完成。
     * }</pre>
     * @return a read-only token; no native handle is exposed
     */
    default RGIGpuCompletion RGISubmitGpuCompletion() {
        throw RGICommands.RGIUnsupported();
    }

    /**
     * Queries a token on its device thread without flushing, submitting, or
     * waiting. Publishes PENDING, SUCCEEDED or FAILED to producer readers.
     * A terminal token may return its cached result without a native call.
     * Foreign tokens and tokens from an abandoned context generation are rejected.
     *
     * @param completion the token created by this device/context generation
     * @return its cached or newly observed outcome
     */
    default RGIGpuCompletion.Status RGIPollGpuCompletion(RGIGpuCompletion completion) {
        throw RGICommands.RGIUnsupported();
    }

    /**
     * Performs one bounded device-thread wait without an implicit flush. Zero is
     * exactly the nonblocking poll operation. Timeout preserves PENDING, and is
     * not a failure. No retry loop, queue-idle wait or GPU-wide finish is implied.
     * Native scheduling overhead can exceed the requested wait interval.
     *
     * @param completion the token created by this device/context generation
     * @param timeoutNanos from zero through RGIGpuCompletion.MAX_WAIT_NANOS (one second)
     * @return SUCCEEDED, PENDING on timeout, or FAILED when completion cannot be established
     */
    default RGIGpuCompletion.Status RGIWaitGpuCompletion(RGIGpuCompletion completion,
            long timeoutNanos) {
        throw RGICommands.RGIUnsupported();
    }

    /**
     * Retires a terminal token's tracking on its device thread, without waiting.
     * Backends may retain native fence storage in a bounded submission pool;
     * reuse cannot change an earlier token's terminal result. Pending tokens are
     * rejected. Repeated retirement in the same live
     * generation is harmless; producer-side token getters retain the final result.
     * A failed token does not authorize recycling that generation's GPU resources.
     *
     * @param completion a SUCCEEDED or FAILED token owned by this device generation
     */
    default void RGIRetireGpuCompletion(RGIGpuCompletion completion) {
        throw RGICommands.RGIUnsupported();
    }

    /**
     * Returns the device's lifetime provider for recorded public resources.
     * Obtain it on the owning render thread, then publish it with the handles to
     * recording threads. Each successful retain must be released after replay or
     * discard. Retention covers transitive resource dependencies and permits an
     * already recorded command to finish after destruction has been requested.
     * A pending destruction rejects new retains. Legacy asset imports are outside
     * this contract and implementations may reject them explicitly.
     * OpenGL rejects ordinary in-place buffer updates while a recorded use is
     * retained. A list's independent {@link RGIRecordedResourceRetention} scope
     * permits its recorded, ordered upload only when that scope owns all CPU holds
     * on the version. Otherwise create a new buffer version, or update after
     * execution/discard releases the previous uses. Uploads and retains cannot race.
     * <p>Resource destruction and device cleanup still belong to the owning
     * render thread. Close may reject outstanding recorded uses. Backends without
     * recorded-resource lifetime support throw {@link UnsupportedOperationException}.
     * <pre>{@code
     * // 第一步：在设备所属线程取得 provider，并安全发布已创建的公开资源。
     * RGIResourceRetention retention = rgi.RGIGetResourceRetention();
     * // 第二步：录制前持有资源，其纹理、缓冲和 program 依赖同时受到保护。
     * retention.retain(bindings);
     * try {
     *     // 第三步：发布并执行命令，或取消这次录制。
     * } finally {
     *     // 第四步：回放或取消完成后释放；原生销毁由设备所属线程处理。
     *     retention.release(bindings);
     * }
     * }</pre>
     * @return the device-owned retention provider
     */
    default RGIResourceRetention RGIGetResourceRetention() {
        throw RGICommands.RGIUnsupported();
    }

    default RGICommandContext RGIGetCommandContext() {
        throw RGICommands.RGIUnsupported();
    }

    /**
     * Returns the required byte-offset alignment for an explicit UNIFORM or
     * STORAGE buffer range. Query on the owning device thread before packing
     * suballocations, and query again after recreating the device. Unsupported
     * backends/usages throw instead of assuming a platform alignment. This does
     * not describe the shader's internal std140/std430 member layout.
     *
     * <pre>{@code
     * // 第一步：在设备线程查询 UBO 子范围起始位置的对齐要求。
     * long alignment = rgi.RGIGetBufferOffsetAlignment(RGIBuffer.Descriptor.Usage.UNIFORM);
     * // 第二步：按 shader 布局计算 blockBytes，再将各子范围的起点对齐。
     * long stride = ((blockBytes + alignment - 1) / alignment) * alignment;
     * // 第三步：创建缓冲，将第二组参数写到 stride；绑定时仍传实际 blockBytes。
     * RGIShaderBindings.BufferBinding range = new RGIShaderBindings.BufferBinding(
     *         RGIShaderBindings.BufferBinding.Kind.UNIFORM, "FrameData", 0,
     *         buffer, stride, blockBytes);
     * // 第四步：改变范围时创建另一绑定；GPU 完成前不覆盖原内容。
     * // 完整可运行验证见 TestRGIBufferBindings；普通应用继续使用 Material/J3MD。
     * }</pre>
     * @param usage UNIFORM or STORAGE
     * @return positive byte alignment for this device
     */
    default long RGIGetBufferOffsetAlignment(RGIBuffer.Descriptor.Usage usage) {
        throw RGICommands.RGIUnsupported();
    }

    default RGIShaderProgram RGICreateShaderProgram(RGIShaderProgram.Descriptor descriptor) {
        throw RGICommands.RGIUnsupported();
    }

    default RGIGraphicsPipeline RGICreateGraphicsPipeline(RGIGraphicsPipeline.Descriptor descriptor) {
        throw RGICommands.RGIUnsupported();
    }

    default RGIVertexInput RGICreateVertexInput(RGIVertexInput.Descriptor descriptor) {
        throw RGICommands.RGIUnsupported();
    }

    default RGIShaderBindings RGICreateShaderBindings(RGIShaderBindings.Descriptor descriptor) {
        throw RGICommands.RGIUnsupported();
    }

    /**
     * Creates an independent sampler on the device thread. A sampler does not own
     * its sampled texture; shader bindings retain both resources. Descriptors may
     * be prepared on other threads. Destroy the handle through RGIDestroyResource
     * after recorded and GPU uses have released it. Unsupported descriptions or
     * backends fail explicitly. Ordinary Material rendering does not opt in.
     *
     * <pre>{@code
     * // 第一步：默认描述是 nearest 过滤和 clamp-to-edge 寻址。
     * RGISampler.Descriptor samplerDescription = new RGISampler.Descriptor();
     * // 第二步：在设备线程创建；sampler 不接管 texture 的所有权。
     * RGISampler sampler = rgi.RGICreateSamplerResource(samplerDescription);
     * // 第三步：通过 shader binding 关联 sampler 与纹理，按命令持有规则提交。
     * RGIShaderBindings.SampledTextureBinding sample =
     *         new RGIShaderBindings.SampledTextureBinding("u_Texture", texture, sampler);
     * // 完整 binding 构造、切换和恢复示例见 RGISampler。
     * // 第四步：GPU 和录制使用结束后，在设备线程请求销毁。
     * rgi.RGIDestroyResource(sampler);
     * }</pre>
     * @param descriptor immutable filtering/addressing description
     * @return an opaque independent sampler handle
     */
    default RGISampler RGICreateSamplerResource(RGISampler.Descriptor descriptor) {
        throw RGICommands.RGIUnsupported();
    }

    /** Publishes shader writes to neutral consumer domains, without a CPU wait. */
    default void RGIResourceBarrier(int domains) {
        if (domains != 0) {
            throw RGICommands.RGIUnsupported();
        }
    }

    /** Begins an optional capture marker, paired with RGIPopDebugGroup. */
    default void RGIPushDebugGroup(String name) {
    }

    /** Ends an optional capture marker. */
    default void RGIPopDebugGroup() {
    }
}
