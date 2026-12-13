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

import com.jme3.material.RenderState;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RendererException;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.bufferobject.BufferObject;
import java.util.Objects;

/**
 * Adapts scene meshes to resource bindings and explicit draw ranges. LOD,
 * Geometry instancing and legacy hybrid meshes are resolved above the backend.
 * One instance belongs to each Renderer backend route, with no per-draw command
 * allocation. Switching routes preserves each adapter's pending shader and state.
 */
final class RGIMeshSubmission {
    private final RGILegacyBackend device;
    private final RGILegacyBridge bridge;
    private final RGICommandContext commands;
    private RenderState state = RenderState.DEFAULT;
    private Shader shader;

    RGIMeshSubmission(RGILegacyBackend device) {
        this.device = device;
        if (!(device instanceof RGILegacyBridge)) {
            throw new IllegalArgumentException("Renderer requires an RGI asset compatibility bridge");
        }
        bridge = (RGILegacyBridge) device;
        commands = Objects.requireNonNull(device.RGIGetCommandContext(), "command context");
    }

    void prepareState(RenderState next) {
        if (next == null) {
            throw new IllegalArgumentException("Render state cannot be null");
        }
        state = next;
    }

    void prepareShader(Shader next) {
        if (next == null) {
            throw new IllegalArgumentException("Shader cannot be null");
        }
        shader = next;
    }

    void invalidate() {
        state = RenderState.DEFAULT;
        shader = null;
    }

    void dispatch(int x, int y, int z) {
        commands.RGISetShaderBindings(bridge.RGILegacyShaderBindings(shader));
        commands.RGIDispatch(x, y, z);
    }

    private void pipeline(Mesh mesh, Mesh.Mode topology) {
        commands.RGISetGraphicsPipeline(bridge.RGILegacyPipeline(shader, state,
                topology, mesh.getPatchVertexCount(), device.RGIGetCurrentFrameBuffer()));
    }

    private VertexBuffer indices(Mesh mesh, int lod) {
        return mesh.getNumLodLevels() > 0 ? mesh.getLodLevel(lod)
                : mesh.getBuffer(VertexBuffer.Type.Index);
    }

    private void bind(Mesh mesh, VertexBuffer index, VertexBuffer[] instances) {
        pipeline(mesh, mesh.getMode() == Mesh.Mode.Hybrid ? Mesh.Mode.Triangles : mesh.getMode());
        commands.RGISetShaderBindings(bridge.RGILegacyShaderBindings(shader));
        commands.RGISetVertexInput(bridge.RGILegacyVertexInput(mesh, instances, index));
        bridge.RGILegacyDrawState(mesh.getLineWidth());
    }

    void draw(Mesh mesh, int lod, int count, VertexBuffer[] instances) {
        if (mesh.getVertexCount() == 0 || mesh.getTriangleCount() == 0 || count == 0) {
            return;
        }
        int instanceCount = Math.max(mesh.getInstanceCount(), count);
        if (instanceCount > 1 && !device.RGIGetCaps().contains(Caps.MeshInstancing)) {
            throw new RendererException("Mesh instancing is not supported by the video hardware");
        }
        VertexBuffer index = indices(mesh, lod);
        if (bridge.RGILegacyPreparedDraw(shader, state, mesh, lod, instanceCount, instances, index)) {
            device.RGIGetStatistics().onMeshDrawn(mesh, lod, instanceCount);
            return;
        }
        bind(mesh, index, instances);
        device.RGIGetStatistics().onMeshDrawn(mesh, lod, instanceCount);
        if (index == null) {
            commands.RGIDrawPrimitive(0, mesh.getVertexCount(), instanceCount);
        } else if (mesh.getMode() == Mesh.Mode.Hybrid) {
            int[] starts = mesh.getModeStart();
            int[] lengths = mesh.getElementLengths();
            int firstIndex = 0;
            Mesh.Mode topology = Mesh.Mode.Triangles;
            for (int i = 0; i < lengths.length; i++) {
                if (i == starts[1]) {
                    topology = Mesh.Mode.TriangleStrip;
                } else if (i == starts[2]) {
                    topology = Mesh.Mode.TriangleFan;
                }
                pipeline(mesh, topology);
                commands.RGIDrawIndexedPrimitive(firstIndex, lengths[i], 0,
                        instanceCount, 0, mesh.getVertexCount());
                firstIndex += lengths[i];
            }
        } else {
            commands.RGIDrawIndexedPrimitive(0, index.getData().limit(), 0,
                    instanceCount, 0, mesh.getVertexCount());
        }
    }

    void drawIndirect(Mesh mesh, int lod, BufferObject buffer, long offset,
            int drawCount, VertexBuffer[] instances, BufferObject countBuffer,
            BufferObject statisticsBuffer, int[] sourceVertexCounts) {
        if (!device.RGIGetCaps().contains(Caps.IndirectDraw) && !device.RGIGetCaps().contains(Caps.OpenGL43)) {
            throw new UnsupportedOperationException("Indirect rendering requires the indirect-draw capability");
        }
        if (buffer == null || offset < 0 || (offset & 3) != 0
                || drawCount < 0 || mesh.getMode() != Mesh.Mode.Triangles) {
            throw new IllegalArgumentException("Invalid indexed indirect draw");
        }
        if (sourceVertexCounts != null && sourceVertexCounts.length != drawCount) {
            throw new IllegalArgumentException("One vertex count per command required");
        }
        if (drawCount == 0) {
            return;
        }
        VertexBuffer index = indices(mesh, lod);
        if (index == null) {
            throw new IllegalArgumentException("Indirect draw requires indices");
        }
        if (mesh.getVertexCount() == 0 || mesh.getTriangleCount() == 0) {
            return;
        }
        RGIBuffer counter = countBuffer == null ? null : bridge.RGILegacyBuffer(countBuffer);
        RGIBuffer statistics = statisticsBuffer == null ? null : bridge.RGILegacyBuffer(statisticsBuffer);
        // Imports may upload or replace storage. Finish them before binding the
        // draw so explicit backends need not interrupt its newly opened pass.
        RGIBuffer indirect = bridge.RGILegacyBuffer(buffer);
        if (bridge.RGILegacyPreparedIndirectDraw(shader, state, mesh, lod, instances,
                index, indirect, offset, drawCount, counter, statistics, sourceVertexCounts)) {
            return;
        }
        bind(mesh, index, instances);
        commands.RGIDrawIndexedIndirect(indirect, offset, drawCount,
                counter, 0, statistics, sourceVertexCounts, mesh.getVertexCount());
    }
}
