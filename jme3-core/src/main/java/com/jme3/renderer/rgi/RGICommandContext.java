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
 * Graphics and compute command context for direct execution or CPU recording.
 * A device context belongs to its native rendering thread. A recording context
 * such as {@link RGICommandList} belongs to its current producer and can hand a
 * sealed batch to the native thread. Each implementation defines its ownership
 * and publication rules; obtaining a context does not create an execution thread.
 * Bindings describe pending state, consumed by Draw/Dispatch in order.
 * Resource upload and legacy synchronous operations remain explicit execution
 * boundaries. Recorded parameters must stay stable, and programs, bindings and
 * buffers must remain valid through CPU consumption and subsequent GPU use.
 * {@link RGIResourceRetention} defines recorded resource ownership. The direct
 * GL path does not allocate command objects.
 * Closing the device's resource commands invalidates its publicly created handles;
 * compatibility imports retain the original renderer's ownership. Recreate handles
 * after close or context loss. State invalidation clears all pending bindings.
 * <pre>{@code
 * // 第一步：从 Renderer 的 RGI 取得当前线程的命令上下文。
 * RGICommandContext commands = rgi.RGIGetCommandContext();
 * // 第二步：绑定已创建的管线、着色器参数及顶点/索引资源。
 * commands.RGISetGraphicsPipeline(pipeline);
 * commands.RGISetShaderBindings(bindings);
 * commands.RGISetVertexInput(input);
 * // 第三步：一个三角形使用三个索引；普通应用仍使用 Geometry/Material。
 * commands.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
 * // 第四步：返回原渲染流程时重新绑定该流程所需的资源和管线。
 * }</pre>
 */
public interface RGICommandContext {
    /** @return whether prepared GPU profiling measurements can be consumed */
    default boolean RGISupportsProfilingQueries() {
        return false;
    }

    /**
     * Begins a backend-prepared measurement at this point in command order.
     * The matching end must use the same retained measurement version. The
     * backend validates native query ownership and rejects overlapping elapsed
     * measurements; the caller must not substitute a mutable native query ID.
     * Both commands can surround work in a resource pass. Unsupported targets
     * reject the complete list before executing any preceding command.
     * See {@link RGIProfilingQuery} for application usage and result lifetime.
     * @param query prepared measurement version, not null
     */
    default void RGIBeginProfilingQuery(RGIProfilingQuery query) {
        throw new UnsupportedOperationException("Prepared GPU profiling is unavailable");
    }

    /**
     * Ends the matching device measurement without waiting for its result.
     * The adapter polls and publishes the result on its device thread; CPU
     * replay completion is not an available GPU duration. Context loss or a
     * failed/abandoned batch must invalidate the measurement and release its
     * native state through the owner, not through the recording thread.
     * @param query the same prepared version passed to begin, not null
     */
    default void RGIEndProfilingQuery(RGIProfilingQuery query) {
        throw new UnsupportedOperationException("Prepared GPU profiling is unavailable");
    }

    /** Backend-neutral color attachment mask, not a native GL bit. */
    int COLOR_ATTACHMENT = 1;
    /** Backend-neutral depth attachment mask. */
    int DEPTH_ATTACHMENT = 2;
    /** Backend-neutral stencil attachment mask (clear only). */
    int STENCIL_ATTACHMENT = 4;

    /**
     * Whether ordered main-output conversion state can be consumed.
     * This is independent of shader color conversion and offscreen FBO formats.
     * @return true when {@link #RGISetMainFrameBufferSrgb} is implemented
     */
    default boolean RGISupportsMainFrameBufferSrgb() {
        return false;
    }

    /**
     * Changes the main framebuffer's linear-to-sRGB write conversion in command
     * order. The non-null output token identifies a retained, caller-published
     * surface epoch; it does not bind that surface. An adapter keeps this state
     * while an offscreen framebuffer is bound and applies the native conversion
     * when its actual default framebuffer is selected. Offscreen framebuffer
     * conversion remains a property of that framebuffer. This neither changes
     * shader code nor linearizes sampled textures. Unsupported adapters reject
     * this command before replay; hardware without write control has an effective
     * false state, as defined by the adapter's frozen capabilities.
     *
     * <pre>{@code
     * // 第一步：设备线程发布不可变 outputEpoch；producer 保存其初始 sRGB 状态。
     * // 第二步：在 producer 所属的命令列表中明确保存、切换、恢复输出状态。
     * list.begin();
     * list.RGISetMainFrameBufferSrgb(outputEpoch, false);
     * // 录制目标绑定和已自行完成颜色转换的呈现绘制。
     * list.RGISetMainFrameBufferSrgb(outputEpoch, initialSrgb);
     * list.seal();
     * // 第三步：设备线程按序消费；producer 不读取当前 GL 状态。
     * list.execute(playback);
     * // 第四步：resize 前排空旧 epoch 的 CPU/GPU 使用，再发布新状态快照。
     * // 取消未执行列表不会改变设备状态；恢复 producer 的本批初始逻辑值。
     * }</pre>
     *
     * @param outputEpoch retained default-output epoch owned by the adapter
     * @param enabled requested main framebuffer conversion state
     */
    default void RGISetMainFrameBufferSrgb(RGIRenderTarget outputEpoch, boolean enabled) {
        throw new UnsupportedOperationException("Main framebuffer sRGB commands are unavailable");
    }

    /**
     * Whether prepared, retained buffer updates can be executed in order.
     * This adapter capability is separate from explicit-resource uploads.
     * @return true when {@link #RGIUploadBuffer} is implemented
     */
    default boolean RGISupportsBufferUploads() {
        return false;
    }

    /**
     * Applies frozen CPU ranges to a retained buffer allocation before later
     * commands. Bytes outside the update remain GPU-owned; binding a buffer
     * must not re-upload a stale full CPU copy. See {@link RGIBufferUpload}.
     * @param upload non-null registered update owned by this device adapter
     */
    default void RGIUploadBuffer(RGIBufferUpload upload) {
        throw new UnsupportedOperationException("Prepared buffer uploads are unavailable");
    }

    /**
     * Whether prepared readback requests can be consumed in command order.
     * Recording support does not imply support by a device adapter.
     * @return true when {@link #RGIReadback} is implemented
     */
    default boolean RGISupportsReadbacks() {
        return false;
    }

    /**
     * Reads a retained resource version into adapter-owned result storage after
     * all preceding commands. It never writes application buffers from a device
     * thread. The host publishes the result only after successful completion;
     * see {@link RGIReadback} for usage and lifetime requirements.
     * @param request validated, non-null readback request owned by this adapter
     */
    default void RGIReadback(RGIReadback request) {
        throw new UnsupportedOperationException("Prepared readbacks are unavailable");
    }

    /**
     * Whether prepared, retained texture-update versions can be executed in order.
     * Support still depends on the adapter's documented formats and dimensions.
     * @return true when {@link #RGIUploadTexture} is implemented
     */
    default boolean RGISupportsTextureUploads() {
        return false;
    }

    /**
     * Applies one immutable prepared update before subsequent commands. Its
     * retention closure includes destination storage and frozen pixel payload;
     * this method must not read application-owned pixels or replace the sampler's
     * allocation with an unrelated copy. See {@link RGITextureUpload} for usage
     * and CPU/GPU lifetime requirements. This is separate from resource passes.
     * @param upload non-null, registered update version owned by this device adapter
     */
    default void RGIUploadTexture(RGITextureUpload upload) {
        throw new UnsupportedOperationException("Prepared texture uploads are unavailable");
    }

    /**
     * Whether ordered target binding, clear, scissor and rectangle-copy commands
     * are implemented. Recording support does not imply device support.
     * @return true when all four optional commands can be consumed
     */
    default boolean RGISupportsRenderTargetCommands() {
        return false;
    }

    /**
     * Selects a retained target/view version. Null selects the context's declared
     * default surface, whose lifetime/resize epoch is controlled by its host;
     * it does not mean whichever framebuffer happens to be bound. Target-switch
     * mip generation and viewport behavior are defined by the device adapter.
     * All target resources must survive CPU consumption and subsequent GPU use.
     *
     * <pre>{@code
     * // 第一步：在生产线程开始列表，并绑定已登记且持有的目标版本。
     * list.begin();
     * list.RGISetRenderTarget(target);
     * // 第二步：明确清色和深度，关闭剪裁；无需改变现有 shader。
     * list.RGIClearAttachments(COLOR_ATTACHMENT | DEPTH_ATTACHMENT,
     *         0, 0, 0, 1, false, 0, 0, width, height);
     * // 第三步：录制原有 Pipeline/Bindings/Input/Draw 后 seal，发布给设备线程。
     * list.seal();
     * // 第四步：设备线程回放，GPU 完成后再退休目标；resize 前先排空旧 surface 代次。
     * list.execute(context);
     * }</pre>
     * @param target retained target/view or null for the declared default surface
     */
    default void RGISetRenderTarget(RGIRenderTarget target) {
        throw new UnsupportedOperationException("Render-target commands are unavailable");
    }

    /**
     * Sets the current scissor state, including before a copy with no prior draw.
     * Coordinates are framebuffer pixels. Width and height must be nonnegative.
     * @param enabled whether clipping is enabled
     * @param x left coordinate
     * @param y bottom coordinate
     * @param width clip width
     * @param height clip height
     */
    default void RGISetScissor(boolean enabled, int x, int y, int width, int height) {
        throw new UnsupportedOperationException("Render-target commands are unavailable");
    }

    /**
     * Clears selected attachments of the current target (depth=1, stencil=0).
     * Applies the supplied scissor state; the viewport does not restrict clearing.
     * Selected color/depth write masks are enabled as in the legacy clear path.
     * The color values must be finite; attachment formats define their clamping.
     * @param mask OR of the attachment constants; zero is allowed
     * @param red red clear component
     * @param green green clear component
     * @param blue blue clear component
     * @param alpha alpha clear component
     * @param scissor whether clipping is enabled
     * @param x clip left coordinate
     * @param y clip bottom coordinate
     * @param width clip width, nonnegative
     * @param height clip height, nonnegative
     */
    default void RGIClearAttachments(int mask, float red, float green, float blue, float alpha,
            boolean scissor, int x, int y, int width, int height) {
        throw new UnsupportedOperationException("Render-target commands are unavailable");
    }

    /**
     * Copies explicit pixel rectangles using nearest sampling and current scissor.
     * Does not switch the logical current target, generate mipmaps, or change the
     * viewport. Native framebuffer and output color-space state are restored.
     * Null endpoints name the declared default surface, not a mutable override.
     * Endpoint lifetime and format/sample compatibility are checked by the device.
     * @param source source target or declared default surface
     * @param destination destination target or declared default surface
     * @param sx0 source first x coordinate
     * @param sy0 source first y coordinate
     * @param sx1 source second x coordinate
     * @param sy1 source second y coordinate
     * @param dx0 destination first x coordinate
     * @param dy0 destination first y coordinate
     * @param dx1 destination second x coordinate
     * @param dy1 destination second y coordinate
     * @param mask COLOR_ATTACHMENT and/or DEPTH_ATTACHMENT; zero is allowed
     */
    default void RGICopyRenderTarget(RGIRenderTarget source, RGIRenderTarget destination,
            int sx0, int sy0, int sx1, int sy1, int dx0, int dy0, int dx1, int dy1, int mask) {
        throw new UnsupportedOperationException("Render-target commands are unavailable");
    }

    void RGISetGraphicsPipeline(RGIGraphicsPipeline pipeline);
    void RGISetShaderBindings(RGIShaderBindings bindings);
    void RGISetVertexInput(RGIVertexInput input);
    void RGIDrawPrimitive(int firstVertex, int vertexCount, int instanceCount);
    /** firstIndex is in elements; maxVertex is the index-range hint, not a count of primitives. */
    void RGIDrawIndexedPrimitive(int firstIndex, int indexCount, int baseVertex,
            int instanceCount, int firstInstance, int maxVertex);
    void RGIDrawIndexedIndirect(RGIBuffer commands, long byteOffset, int drawCount,
            RGIBuffer countBuffer, long countOffset, RGIBuffer statisticsSource,
            int[] sourceVertexCounts, int maxVertex);
    /**
     * Requires explicitly bound shader bindings, including after state invalidation.
     * Dispatch occurs outside a graphics pass. Publish writes with
     * RGIResourceBarrier before subsequent consumers; dispatch is not a CPU wait.
     * The desktop OpenGL and Vulkan implementations retain historical SSBO
     * publication. This does not publish to other consumer domains and is not
     * a substitute for explicit consumer-domain barriers on arbitrary backends.
     */
    void RGIDispatch(int x, int y, int z);
}
