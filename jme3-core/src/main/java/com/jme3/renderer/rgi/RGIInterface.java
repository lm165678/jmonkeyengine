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
    default RGICommandContext RGIGetCommandContext() {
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
