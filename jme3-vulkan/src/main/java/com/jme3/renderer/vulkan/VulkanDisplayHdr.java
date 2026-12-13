/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import org.lwjgl.system.Platform;
import static org.lwjgl.sdl.SDLEvents.*;
import static org.lwjgl.sdl.SDLProperties.*;
import static org.lwjgl.sdl.SDLVideo.*;

/** Monitor capabilities of an SDL window, independent of the requested output or swapchain. */
final class VulkanDisplayHdr {
    static final VulkanDisplayHdr SDR = new VulkanDisplayHdr(false, 1f, 1f);

    final boolean enabled;
    final float sdrWhite;
    final float headroom;

    private VulkanDisplayHdr(boolean enabled, float sdrWhite, float headroom) {
        this.enabled = enabled;
        this.sdrWhite = sdrWhite;
        this.headroom = headroom;
    }

    /** Read once after creation and after relevant events, on the SDL window owner thread. */
    static VulkanDisplayHdr read(long window) {
        if (window == 0 || Platform.get() != Platform.WINDOWS) {
            return SDR;
        }
        int properties = SDL_GetWindowProperties(window);
        if (properties == 0 || !SDL_GetBooleanProperty(properties, SDL_PROP_WINDOW_HDR_ENABLED_BOOLEAN, false)) {
            return SDR;
        }
        return fromLevels(SDL_GetFloatProperty(properties, SDL_PROP_WINDOW_SDR_WHITE_LEVEL_FLOAT, 0f),
                SDL_GetFloatProperty(properties, SDL_PROP_WINDOW_HDR_HEADROOM_FLOAT, 1f));
    }

    static VulkanDisplayHdr fromLevels(float sdrWhite, float headroom) {
        // The highlight curve divides by headroom - 1 at white. The scaled
        // peak must also fit in the FP16 output, even for a bad display report.
        if (!Float.isFinite(sdrWhite) || sdrWhite <= 0f || !Float.isFinite(headroom)
                || headroom <= 1f || sdrWhite * headroom > 65504f) {
            return SDR;
        }
        return new VulkanDisplayHdr(true, sdrWhite, headroom);
    }

    static boolean changesDisplay(int event) {
        switch (event) {
            case SDL_EVENT_WINDOW_HDR_STATE_CHANGED:
            case SDL_EVENT_WINDOW_DISPLAY_CHANGED:
            case SDL_EVENT_WINDOW_DISPLAY_SCALE_CHANGED:
            case SDL_EVENT_WINDOW_ENTER_FULLSCREEN:
            case SDL_EVENT_WINDOW_LEAVE_FULLSCREEN:
            case SDL_EVENT_WINDOW_SHOWN:
            case SDL_EVENT_WINDOW_RESTORED:
                return true;
            default:
                return false;
        }
    }
}
