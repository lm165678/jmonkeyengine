/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.rgi.RGIPresent.ColorEncoding;
import java.util.function.IntUnaryOperator;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;
import static org.lwjgl.vulkan.EXTSwapchainColorspace.VK_COLOR_SPACE_EXTENDED_SRGB_LINEAR_EXT;
import static org.lwjgl.vulkan.KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
import static org.lwjgl.vulkan.VK10.*;

/** Selects an advertised WSI pair and the single transfer function that feeds it. */
final class VulkanSurfaceFormat {
    enum Request {
        LINEAR, SHADER, HARDWARE, HDR_WITH_SHADER_FALLBACK, HDR_WITH_HARDWARE_FALLBACK;

        static Request forDisplay(boolean gamma, boolean shader, boolean hdr) {
            if (!gamma) {
                return LINEAR;
            }
            if (hdr) {
                return shader ? HDR_WITH_SHADER_FALLBACK : HDR_WITH_HARDWARE_FALLBACK;
            }
            return shader ? SHADER : HARDWARE;
        }
    }

    final int format;
    final int colorSpace;
    final ColorEncoding encoding;
    final boolean hardwareSrgb;

    private VulkanSurfaceFormat(int format, int colorSpace, ColorEncoding encoding, boolean hardwareSrgb) {
        this.format = format;
        this.colorSpace = colorSpace;
        this.encoding = encoding;
        this.hardwareSrgb = hardwareSrgb;
    }

    static VulkanSurfaceFormat select(Request request, boolean extended, VkSurfaceFormatKHR.Buffer formats,
            IntUnaryOperator features) {
        boolean hdr = extended && (request == Request.HDR_WITH_SHADER_FALLBACK
                || request == Request.HDR_WITH_HARDWARE_FALLBACK);
        boolean preferHardware = request == Request.HARDWARE || request == Request.HDR_WITH_HARDWARE_FALLBACK;
        boolean linear = request == Request.LINEAR;
        boolean fp16 = (features.applyAsInt(VK_FORMAT_R16G16B16A16_SFLOAT) & VK_FORMAT_FEATURE_BLIT_SRC_BIT) != 0;
        boolean unorm = (features.applyAsInt(VK_FORMAT_R8G8B8A8_UNORM) & VK_FORMAT_FEATURE_BLIT_SRC_BIT) != 0;
        int hardware = VK_FORMAT_UNDEFINED;
        int shader = VK_FORMAT_UNDEFINED;
        for (VkSurfaceFormatKHR candidate : formats) {
            int space = candidate.colorSpace();
            int format = candidate.format();
            if (hdr && fp16 && space == VK_COLOR_SPACE_EXTENDED_SRGB_LINEAR_EXT
                    && (format == VK_FORMAT_R16G16B16A16_SFLOAT || format == VK_FORMAT_UNDEFINED)
                    && canReceive(features, VK_FORMAT_R16G16B16A16_SFLOAT)) {
                return new VulkanSurfaceFormat(VK_FORMAT_R16G16B16A16_SFLOAT, space, ColorEncoding.SCRGB, false);
            }
            if (space != VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                continue;
            }
            if (unorm && shader == VK_FORMAT_UNDEFINED) {
                shader = firstSupported(format, VK_FORMAT_B8G8R8A8_UNORM, VK_FORMAT_R8G8B8A8_UNORM, features);
            }
            if (!linear && fp16 && hardware == VK_FORMAT_UNDEFINED) {
                hardware = firstSupported(format, VK_FORMAT_B8G8R8A8_SRGB, VK_FORMAT_R8G8B8A8_SRGB, features);
            }
        }
        if (hardware != VK_FORMAT_UNDEFINED && (preferHardware || shader == VK_FORMAT_UNDEFINED)) {
            return new VulkanSurfaceFormat(hardware, VK_COLOR_SPACE_SRGB_NONLINEAR_KHR, ColorEncoding.SRGB, true);
        }
        if (shader != VK_FORMAT_UNDEFINED) {
            return new VulkanSurfaceFormat(shader, VK_COLOR_SPACE_SRGB_NONLINEAR_KHR,
                    linear ? ColorEncoding.LINEAR : ColorEncoding.SRGB, false);
        }
        throw new UnsupportedOperationException("No compatible presentation format and color space with blit support");
    }

    private static int firstSupported(int advertised, int bgra, int rgba, IntUnaryOperator features) {
        if ((advertised == VK_FORMAT_UNDEFINED || advertised == bgra) && canReceive(features, bgra)) {
            return bgra;
        }
        if ((advertised == VK_FORMAT_UNDEFINED || advertised == rgba) && canReceive(features, rgba)) {
            return rgba;
        }
        return VK_FORMAT_UNDEFINED;
    }

    private static boolean canReceive(IntUnaryOperator features, int format) {
        return (features.applyAsInt(format) & VK_FORMAT_FEATURE_BLIT_DST_BIT) != 0;
    }
}
