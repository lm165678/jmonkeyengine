/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.rgi;

/**
 * Optional context-thread presentation provider. See {@link RGIPresent} for a
 * complete installation/restoration example and borrowed-resource requirements.
 * Native access is backend-specific; never assume GL and Vulkan handles are
 * interchangeable. Providers requiring a replacement swapchain must coordinate
 * ownership through that backend's native extension rather than free host objects.
 */
public interface RGICustomPresent {
    enum Action {
        NATIVE, HANDLED
    }

    default void attached(RGIPresent output) {
    }

    /** Called before backbuffer resources are changed, after existing native use is quiescent. */
    default void beforeSurfaceChange(RGIPresent.Surface previous) {
    }

    default void surfaceChanged(RGIPresent.Surface current) {
    }

    Action present(RGIPresent.Frame frame);

    /** True only when host backbuffer advancement is still needed after HANDLED. */
    default boolean needsBackbufferAdvance() {
        return false;
    }

    default void afterPresent(RGIPresent.Frame frame, RGIPresent.Outcome outcome) {
    }

    /** Native use has quiesced. Release provider resources and borrowed references here. */
    default void detached() {
    }
}
