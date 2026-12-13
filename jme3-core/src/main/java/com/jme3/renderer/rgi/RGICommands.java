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

import java.nio.ByteBuffer;

/**
 * Small backend-neutral resource/command contract, independent of legacy Material
 * translation. All calls belong to the creating render thread. Upload sources are
 * consumed before return; neither upload nor readback changes buffer positions.
 * Upload/readback ByteBuffers must be direct; readback buffers must be writable.
 * Resources belong to one device and cannot be shared with another driver.
 *
 * <p>This first subset supports a linear RGBA8 target, triangle lists, float vertex
 * attributes, unsigned indices, instancing and one nearest/clamp sampled texture.
 * It has no implicit fallback on unsupported devices. It does not imply that the
 * Vulkan backend can render legacy J3MD/FrameGraph scenes yet.</p>
 *
 * <pre>{@code
 * // 第一步：从当前 RGIRenderer 获取驱动，并检查低层资源能力。
 * RGICommands commands = renderer.getRGI();
 * if (!commands.RGISupportsResourceCommands()) {
 *     throw new UnsupportedOperationException("Resource commands unavailable");
 * }
 * // 第二步：创建目标，上传资源，绑定管线后提交绘制（完整代码见 TestRGIResources）。
 * RGIRenderTarget target = commands.RGICreateRenderTargetResource(
 *         new RGIRenderTarget.Descriptor(128, 128));
 * commands.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
 * commands.RGIBeginResourcePass(target, 0, 0, 0, 1);
 * // Bind a pipeline, vertex/index buffers and texture, then RGIDrawIndexedResource.
 * commands.RGIEndResourcePass();
 * // 第三步：显式声明读回用途；读回等待提交完成。恢复原路径前结束该低层 pass。
 * commands.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
 * commands.RGIReadRenderTargetResource(target, pixels);
 * commands.RGIDestroyResource(target);
 * }</pre>
 *
 * <p>Readback rows start at the lower left, matching OpenGL's framebuffer contract.
 * Both backends return rows in increasing clip-space Y; a Vulkan window backend
 * will need an explicit presentation orientation contract. Creation/update,
 * transitions, readback and destruction must occur outside a resource pass. End
 * the pass before returning to the legacy renderer, then bind the next pass's
 * framebuffer, viewport and clip rectangle as usual; these are not restored.
 * Submit preserves order;
 * wait guarantees completion. Destruction waits for pending use in this initial
 * synchronous implementation. The legacy path never invokes these methods.</p>
 */
public interface RGICommands {
    default boolean RGISupportsResourceCommands() {
        return false;
    }
    default RGIBuffer RGICreateBufferResource(RGIBuffer.Descriptor descriptor, ByteBuffer data) {
        throw RGIUnsupported();
    }
    /**
     * Updates the buffer's current storage on the owning device thread.
     * OpenGL rejects in-place updates while a recorded command retains this buffer,
     * including retention through a vertex input or shader binding. Allocate a new
     * buffer version or finish/discard those commands before updating the old one.
     * Destruction-requested buffers cannot be updated.
     * A command list's device-provided recording scope can authorize an already
     * recorded ordered upload when it owns every CPU hold on that version; such
     * an upload may finish after a destruction request. Ordinary callers cannot
     * bypass the update guard.
     *
     * @param buffer the live buffer to update
     * @param offset byte offset within the buffer
     * @param data direct upload data, copied during this call
     */
    default void RGIUpdateBufferResource(RGIBuffer buffer, long offset, ByteBuffer data) {
        throw RGIUnsupported();
    }
    default RGITexture RGICreateTextureResource(RGITexture.Descriptor descriptor, ByteBuffer data) {
        throw RGIUnsupported();
    }
    default RGIRenderTarget RGICreateRenderTargetResource(RGIRenderTarget.Descriptor descriptor) {
        throw RGIUnsupported();
    }
    default RGIPipeline RGICreatePipelineResource(RGIPipeline.Descriptor descriptor) {
        throw RGIUnsupported();
    }
    default void RGIBeginResourcePass(RGIRenderTarget target, float red, float green, float blue, float alpha) {
        throw RGIUnsupported();
    }
    default void RGIBindPipelineResource(RGIPipeline pipeline) {
        throw RGIUnsupported();
    }
    default void RGIBindTextureResource(RGITexture texture) {
        throw RGIUnsupported();
    }
    default void RGIBindVertexBufferResource(RGIBuffer buffer, long offset) {
        throw RGIUnsupported();
    }
    default void RGIBindIndexBufferResource(RGIBuffer buffer, long offset, RGIIndexType type) {
        throw RGIUnsupported();
    }
    /** firstIndex is in index elements; baseVertex is added to each fetched index. */
    default void RGIDrawIndexedResource(int indexCount, int instanceCount, int firstIndex, int baseVertex, int firstInstance) {
        throw RGIUnsupported();
    }
    default void RGIEndResourcePass() {
        throw RGIUnsupported();
    }
    default void RGITransitionResource(RGIRenderTarget target, RGIAccess access) {
        throw RGIUnsupported();
    }
    default void RGIReadRenderTargetResource(RGIRenderTarget target, ByteBuffer destination) {
        throw RGIUnsupported();
    }
    default void RGISubmitResourceCommands() {
        throw RGIUnsupported();
    }
    default void RGIWaitResourceCommands() {
        throw RGIUnsupported();
    }
    default void RGIDestroyResource(RGIResource resource) {
        throw RGIUnsupported();
    }
    /** Releases any remaining resources owned by this low-level command context. */
    default void RGICloseResourceCommands() {
        throw RGIUnsupported();
    }
    static UnsupportedOperationException RGIUnsupported() {
        return new UnsupportedOperationException("RGI resource commands are unavailable on this backend");
    }
}
