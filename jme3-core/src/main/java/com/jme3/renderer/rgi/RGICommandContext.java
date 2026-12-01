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
 * Render-thread graphics and compute command context. Bindings describe pending
 * state; Draw/Dispatch consume it in order. A separate command-recording thread
 * is not required. Resource upload and legacy synchronous operations remain
 * explicit execution boundaries. Programs, bindings and buffers must outlive
 * their consuming command. No command objects are allocated by the GL path.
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
     * The legacy SSBO publication after dispatch is retained.
     */
    void RGIDispatch(int x, int y, int z);
}
