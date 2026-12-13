/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

/** Reused borrowed source, valid until the next context frame/resize boundary. */
final class VulkanPresentImage {
    // Driver handles can be recycled after a resize or same-size restart.
    Object allocation;
    long image;
    int format;
    int width;
    int height;

    void invalidate() {
        allocation = null;
        image = 0;
        format = 0;
        width = 0;
        height = 0;
    }
}
