/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.sdl.SDLEvents.*;

class VulkanDisplayHdrTest {
    @Test
    void keepsTheMonitorWhiteLevelSeparateFromRelativeHeadroom() {
        VulkanDisplayHdr display = VulkanDisplayHdr.fromLevels(3f, 1.779f);
        assertTrue(display.enabled);
        assertEquals(3f, display.sdrWhite);
        assertEquals(1.779f, display.headroom);
    }

    @Test
    void missingOrInvalidDisplayValuesFallBackToSdr() {
        assertSame(VulkanDisplayHdr.SDR, VulkanDisplayHdr.read(0));
        for (float invalid : new float[]{0f, -1f, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertSame(VulkanDisplayHdr.SDR, VulkanDisplayHdr.fromLevels(invalid, 2f));
            assertSame(VulkanDisplayHdr.SDR, VulkanDisplayHdr.fromLevels(1f, invalid));
        }
        assertSame(VulkanDisplayHdr.SDR, VulkanDisplayHdr.fromLevels(3f, 1f));
        assertSame(VulkanDisplayHdr.SDR, VulkanDisplayHdr.fromLevels(3f, 65504f));
        assertFalse(VulkanDisplayHdr.SDR.enabled);
        assertEquals(1f, VulkanDisplayHdr.SDR.sdrWhite);
        assertEquals(1f, VulkanDisplayHdr.SDR.headroom);
    }

    @Test
    void refreshesOnOutputChangesWithoutPollingDuringOrdinaryMovement() {
        assertTrue(VulkanDisplayHdr.changesDisplay(SDL_EVENT_WINDOW_HDR_STATE_CHANGED));
        assertTrue(VulkanDisplayHdr.changesDisplay(SDL_EVENT_WINDOW_DISPLAY_CHANGED));
        assertTrue(VulkanDisplayHdr.changesDisplay(SDL_EVENT_WINDOW_DISPLAY_SCALE_CHANGED));
        assertTrue(VulkanDisplayHdr.changesDisplay(SDL_EVENT_WINDOW_ENTER_FULLSCREEN));
        assertTrue(VulkanDisplayHdr.changesDisplay(SDL_EVENT_WINDOW_LEAVE_FULLSCREEN));
        assertTrue(VulkanDisplayHdr.changesDisplay(SDL_EVENT_WINDOW_SHOWN));
        assertTrue(VulkanDisplayHdr.changesDisplay(SDL_EVENT_WINDOW_RESTORED));
        assertFalse(VulkanDisplayHdr.changesDisplay(SDL_EVENT_WINDOW_MOVED));
        assertFalse(VulkanDisplayHdr.changesDisplay(SDL_EVENT_WINDOW_RESIZED));
        assertFalse(VulkanDisplayHdr.changesDisplay(SDL_EVENT_WINDOW_EXPOSED));
    }
}
