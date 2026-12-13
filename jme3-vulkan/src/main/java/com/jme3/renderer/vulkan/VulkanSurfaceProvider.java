/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import org.lwjgl.vulkan.VkInstance;

/** Platform window ownership stays outside the device; the device owns its surface. */
interface VulkanSurfaceProvider {
    String[] extensions();
    long createSurface(VkInstance instance);
    int apiVersion();
}
