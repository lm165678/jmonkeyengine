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

import com.jme3.material.RenderState;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.FrameBuffer;

/**
 * Compatibility-only resource import for the established Renderer/Material API.
 * New low-level clients use neutral RGI descriptors. Geometry/LOD decomposition
 * belongs to the Renderer adapter, never to the command context.
 */
public interface RGILegacyBridge {
    /** Complete material sequence hook; ownership and fallback follow Renderer.renderRetainedMaterial. */
    default boolean RGILegacyRetainedMaterialDraw(com.jme3.scene.Geometry geometry,
            com.jme3.light.LightList lights, com.jme3.renderer.RenderManager manager, Shader shader) {
        return false;
    }

    /** Reservation before the lighting callback; see Renderer.materialLightingPrepared. */
    default void RGILegacyMaterialLightingPrepared(Shader shader, com.jme3.material.Material.BindUnits units) {
    }

    /** Successful callback completion; see Renderer.materialDrawCompleted. */
    default void RGILegacyMaterialDrawCompleted(Shader shader) {
    }

    /** Stable material hook; ownership and fallback follow Renderer.prepareRetainedMaterial. */
    default boolean RGILegacyRetainedMaterial(com.jme3.scene.Geometry geometry,
            com.jme3.renderer.RenderManager manager, Shader shader, com.jme3.material.Material.BindUnits units) {
        return false;
    }

    /** Reservation after ordinary preparation; see Renderer.materialInputsPrepared. */
    default void RGILegacyMaterialInputsPrepared(Shader shader, com.jme3.material.Material.BindUnits units) {
    }

    /** Optional early draw; lifecycle and fallback follow Renderer.renderRetainedGeometry. */
    default boolean RGILegacyRetainedGeometry(com.jme3.scene.Geometry geometry,
            com.jme3.renderer.RenderManager manager) {
        return false;
    }

    /** Optional source scope; defaults and ownership follow Renderer.beginGeometrySource. */
    default com.jme3.renderer.Renderer.GeometryScope RGILegacyGeometrySource(com.jme3.scene.Geometry geometry) {
        return null;
    }

    /** Optional forced draw hint, with the same scope ownership as Renderer.beginGeometrySource. */
    default com.jme3.renderer.Renderer.GeometryScope RGILegacyGeometrySource(com.jme3.scene.Geometry geometry,
            String technique) {
        return RGILegacyGeometrySource(geometry);
    }

    /**
     * Optional complete direct-draw preparation/reuse. A true result means the
     * draw was executed; false requires the caller's ordinary path. Arguments
     * are borrowed on the owner thread. Statistics remain the caller's job.
     * No default caching or command reordering is enabled by this extension.
     */
    default boolean RGILegacyPreparedDraw(Shader shader, RenderState state, Mesh mesh,
            int lod, int instances, VertexBuffer[] instanceData, VertexBuffer indices) {
        return false;
    }

    /**
     * Optional prepared indexed-indirect submission. Stable pipeline, bindings
     * and vertex input may be reused, but command/count buffer contents remain
     * dynamic. Imported buffers must already contain the current CPU updates;
     * GPU producers still require the caller's normal resource barriers.
     * A true result means submitted; the default false preserves ordinary binding.
     * Calls and resource mutation belong to the renderer owner thread. Resources
     * must remain valid until the backend has consumed their submitted work.
     *
     * <pre>{@code
     * // 第一步：普通应用仍调用 Renderer；桥接层先导入本次间接命令数据。
     * RGIBuffer commands = bridge.RGILegacyBuffer(commandData);
     * // 第二步：尝试复用当前 Geometry source scope 内的完整绑定记录。
     * boolean submitted = bridge.RGILegacyPreparedIndirectDraw(shader, state,
     *         mesh, lod, instanceData, indices, commands, offset, drawCount,
     *         null, null, null);
     * // 第三步：返回 false 时按原流程绑定 pipeline/bindings/vertex input 后绘制。
     * // 关闭后端 preparedDraws/retainedGeometry 后重新创建设备，可恢复原路径。
     * }</pre>
     */
    default boolean RGILegacyPreparedIndirectDraw(Shader shader, RenderState state, Mesh mesh,
            int lod, VertexBuffer[] instanceData, VertexBuffer indices, RGIBuffer commands,
            long byteOffset, int drawCount, RGIBuffer countBuffer, RGIBuffer statistics,
            int[] sourceVertexCounts) {
        return false;
    }

    /**
     * Optional owner-thread automatic-uniform selection for the current program.
     * The fallback retains all bindings, including on recording routes. No native
     * work or shared Uniform mutation is required. Caller usage and list lifetime
     * follow {@link com.jme3.renderer.Renderer#getShaderUniformBindings}.
     * @param shader current legacy shader
     * @return borrowed list to consume immediately without modification
     */
    default java.util.List<com.jme3.shader.Uniform> RGILegacyUniformBindings(Shader shader) {
        return shader.getBoundUniformsView();
    }

    RGIGraphicsPipeline RGILegacyPipeline(Shader shader, RenderState state,
            Mesh.Mode topology, int patchVertices, FrameBuffer target);
    RGIVertexInput RGILegacyVertexInput(VertexBuffer[] attributes, VertexBuffer interleaved,
            VertexBuffer[] instanceData, VertexBuffer indices);
    /**
     * Imports vertex inputs with their structural owner. Ordinary Renderer mesh
     * submission uses this overload; applications should still use Material and
     * Renderer rather than importing bindings themselves. The default preserves
     * the raw-array path for backends without mesh dependency tracking.
     *
     * <p>Call on the backend owner thread. Publish membership changes through
     * Mesh.setBuffer/clearBuffer/setLodLevels, and publish buffer content changes
     * through VertexBuffer.updateData/setUpdateNeeded. Mutating Mesh's returned
     * buffer collections or arrays directly is unsupported. Caller-owned instance
     * arrays and custom accessor implementations retain conservative validation.
     * Releasing a cache must detach subscriptions after its last owner retires;
     * this does not replace GPU completion or resource barriers.
     * <pre>{@code
     * // 第一步：低层兼容扩展中，先准备材质管线；常规应用继续使用 renderer.renderMesh。
     * // 第二步：把 Mesh 所有权一并传入，让后端订阅成员变化。
     * RGIVertexInput input = bridge.RGILegacyVertexInput(mesh, null,
     *         mesh.getBuffer(VertexBuffer.Type.Index));
     * commands.RGISetVertexInput(input);
     * // 第三步：替换成员必须使用 setter；下次提交会重新准备受影响记录。
     * mesh.setBuffer(replacement);
     * // 无所有权信息的自定义扩展仍可调用原始数组重载，恢复保守校验。
     * }</pre>
     * @param mesh structural owner of the vertex attributes
     * @param instanceData optional caller-owned instance streams
     * @param indices selected index buffer, or null for nonindexed drawing
     * @return imported vertex input
     */
    default RGIVertexInput RGILegacyVertexInput(Mesh mesh, VertexBuffer[] instanceData, VertexBuffer indices) {
        return RGILegacyVertexInput(mesh.getBufferList().getArray(),
                mesh.getBuffer(VertexBuffer.Type.InterleavedData), instanceData, indices);
    }

    RGIShaderBindings RGILegacyShaderBindings(Shader shader);
    RGIBuffer RGILegacyBuffer(BufferObject buffer);
    /** Optional pre-pass upload hint; see Renderer.prepareBufferObject for lifecycle and fallback. */
    default void RGILegacyPrepareBuffer(BufferObject buffer) {
    }
    RGIShaderProgram RGILegacyShader(Shader shader);
    /** Preserves the established mesh line-width override (one means no override). */
    void RGILegacyDrawState(float lineWidth);
}
