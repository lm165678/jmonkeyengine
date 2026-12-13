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

import com.jme3.material.RenderState;
import static org.lwjgl.vulkan.VK10.*;

/** Fixed blend state matching the established RenderState equations. */
final class VulkanBlendState {
    final boolean enabled;
    int sourceColor = VK_BLEND_FACTOR_ONE;
    int destinationColor = VK_BLEND_FACTOR_ZERO;
    int sourceAlpha = VK_BLEND_FACTOR_ONE;
    int destinationAlpha = VK_BLEND_FACTOR_ZERO;
    int colorOperation = VK_BLEND_OP_ADD;
    int alphaOperation = VK_BLEND_OP_ADD;

    VulkanBlendState(RenderState state) {
        enabled = state.getBlendMode() != RenderState.BlendMode.Off;
        switch (state.getBlendMode()) {
            case Off:
                break;
            case Additive:
                destinationColor = VK_BLEND_FACTOR_ONE;
                break;
            case AlphaAdditive:
                sourceColor = VK_BLEND_FACTOR_SRC_ALPHA;
                destinationColor = VK_BLEND_FACTOR_ONE;
                break;
            case Alpha:
            case AlphaSumA:
                sourceColor = VK_BLEND_FACTOR_SRC_ALPHA;
                destinationColor = VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
                break;
            case PremultAlpha:
                destinationColor = VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
                break;
            case Modulate:
                sourceColor = VK_BLEND_FACTOR_DST_COLOR;
                break;
            case ModulateX2:
                sourceColor = VK_BLEND_FACTOR_DST_COLOR;
                destinationColor = VK_BLEND_FACTOR_SRC_COLOR;
                break;
            case Color:
            case Screen:
                destinationColor = VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR;
                break;
            case Exclusion:
                sourceColor = VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR;
                destinationColor = VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR;
                break;
            case Custom:
                sourceColor = factor(state.getCustomSfactorRGB());
                destinationColor = factor(state.getCustomDfactorRGB());
                sourceAlpha = factor(state.getCustomSfactorAlpha());
                destinationAlpha = factor(state.getCustomDfactorAlpha());
                colorOperation = equation(state.getBlendEquation().name());
                alphaOperation = state.getBlendEquationAlpha() == RenderState.BlendEquationAlpha.InheritColor
                        ? colorOperation : equation(state.getBlendEquationAlpha().name());
                return;
            default:
                throw new UnsupportedOperationException("Unsupported blend mode " + state.getBlendMode());
        }
        sourceAlpha = state.getBlendMode() == RenderState.BlendMode.AlphaSumA ? VK_BLEND_FACTOR_ONE : sourceColor;
        destinationAlpha = state.getBlendMode() == RenderState.BlendMode.AlphaSumA ? VK_BLEND_FACTOR_ONE : destinationColor;
    }

    private static int factor(RenderState.BlendFunc value) {
        switch (value) {
            case Zero:
                return VK_BLEND_FACTOR_ZERO;
            case One:
                return VK_BLEND_FACTOR_ONE;
            case Src_Color:
                return VK_BLEND_FACTOR_SRC_COLOR;
            case One_Minus_Src_Color:
                return VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR;
            case Dst_Color:
                return VK_BLEND_FACTOR_DST_COLOR;
            case One_Minus_Dst_Color:
                return VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR;
            case Src_Alpha:
                return VK_BLEND_FACTOR_SRC_ALPHA;
            case One_Minus_Src_Alpha:
                return VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
            case Dst_Alpha:
                return VK_BLEND_FACTOR_DST_ALPHA;
            case One_Minus_Dst_Alpha:
                return VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA;
            case Src_Alpha_Saturate:
                return VK_BLEND_FACTOR_SRC_ALPHA_SATURATE;
            default:
                throw new UnsupportedOperationException("Unsupported blend factor " + value);
        }
    }

    private static int equation(String value) {
        switch (value) {
            case "Add":
                return VK_BLEND_OP_ADD;
            case "Subtract":
                return VK_BLEND_OP_SUBTRACT;
            case "ReverseSubtract":
                return VK_BLEND_OP_REVERSE_SUBTRACT;
            case "Min":
                return VK_BLEND_OP_MIN;
            case "Max":
                return VK_BLEND_OP_MAX;
            default:
                throw new UnsupportedOperationException("Unsupported blend operation " + value);
        }
    }

    static int cull(RenderState.FaceCullMode mode) {
        switch (mode) {
            case Off:
                return VK_CULL_MODE_NONE;
            case Front:
                return VK_CULL_MODE_FRONT_BIT;
            case Back:
                return VK_CULL_MODE_BACK_BIT;
            case FrontAndBack:
                return VK_CULL_MODE_FRONT_AND_BACK;
            default:
                throw new UnsupportedOperationException("Unsupported face culling mode " + mode);
        }
    }
}
