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
package com.jme3.renderer.vulkan;

import com.jme3.renderer.rgi.RGIBarrier;
import static org.lwjgl.vulkan.VK10.*;

/** Publishes compute writes to the declared subsequent consumers, without a CPU wait. */
final class VulkanBarrierState {
    final int stages;
    final int access;

    VulkanBarrierState(int domains) {
        this(domains, false);
    }

    VulkanBarrierState(int domains, boolean geometryShaders) {
        this(domains, shaderStages(geometryShaders, false));
    }

    // A stage bit is only valid when the corresponding device feature was enabled.
    static int shaderStages(boolean geometryShaders, boolean tessellationShaders) {
        int result = VK_PIPELINE_STAGE_VERTEX_SHADER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
                | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        if (geometryShaders) {
            result |= VK_PIPELINE_STAGE_GEOMETRY_SHADER_BIT;
        }
        if (tessellationShaders) {
            result |= VK_PIPELINE_STAGE_TESSELLATION_CONTROL_SHADER_BIT
                    | VK_PIPELINE_STAGE_TESSELLATION_EVALUATION_SHADER_BIT;
        }
        return result;
    }

    VulkanBarrierState(int domains, int shaderStages) {
        if (domains == RGIBarrier.ALL) {
            stages = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
            access = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
            return;
        }
        if ((domains & ~1023) != 0 || domains == 0) {
            throw new IllegalArgumentException("Unknown or empty RGI consumer domains");
        }
        int destinationStages = 0;
        int destinationAccess = 0;
        if ((domains & RGIBarrier.FRAMEBUFFER) != 0) {
            destinationStages |= VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                    | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
            destinationAccess |= VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                    | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
        }
        if ((domains & (RGIBarrier.SAMPLED_TEXTURE | RGIBarrier.STORAGE_IMAGE | RGIBarrier.STORAGE_BUFFER | RGIBarrier.UNIFORM_BUFFER)) != 0) {
            destinationStages |= shaderStages;
            destinationAccess |= VK_ACCESS_SHADER_READ_BIT;
            if ((domains & (RGIBarrier.STORAGE_IMAGE | RGIBarrier.STORAGE_BUFFER)) != 0) {
                destinationAccess |= VK_ACCESS_SHADER_WRITE_BIT;
            }
            if ((domains & RGIBarrier.UNIFORM_BUFFER) != 0) {
                destinationAccess |= VK_ACCESS_UNIFORM_READ_BIT;
            }
        }
        if ((domains & (RGIBarrier.VERTEX_BUFFER | RGIBarrier.INDEX_BUFFER)) != 0) {
            destinationStages |= VK_PIPELINE_STAGE_VERTEX_INPUT_BIT;
            if ((domains & RGIBarrier.VERTEX_BUFFER) != 0) {
                destinationAccess |= VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT;
            }
            if ((domains & RGIBarrier.INDEX_BUFFER) != 0) {
                destinationAccess |= VK_ACCESS_INDEX_READ_BIT;
            }
        }
        if ((domains & RGIBarrier.INDIRECT_COMMAND) != 0) {
            destinationStages |= VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT;
            destinationAccess |= VK_ACCESS_INDIRECT_COMMAND_READ_BIT;
        }
        if ((domains & (RGIBarrier.TEXTURE_TRANSFER | RGIBarrier.BUFFER_TRANSFER)) != 0) {
            destinationStages |= VK_PIPELINE_STAGE_TRANSFER_BIT;
            destinationAccess |= VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;
        }
        stages = destinationStages;
        access = destinationAccess;
    }
}
