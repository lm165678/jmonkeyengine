package com.jme3.renderer;

/**
 * Standard depth policy for the main opaque queue. This does not change shadows,
 * capture cameras, transparent draws or the choice of a graphics backend.
 * See {@link ViewPort#setDepthPrePassMode(DepthPrePassMode)}.
 */
public enum DepthPrePassMode {
    /** Use the original color passes, with no view-requested depth pass. */
    Disabled,
    /** Use the GPU Scene occluder list and reduce its depth to a Hi-Z pyramid. */
    OccludersOnly,
    /** Pre-render compatible opaque surfaces without cutouts. */
    OpaqueOnly,
    /** Pre-render only unblended surfaces marked for alpha discard. */
    MaskedOnly,
    /** Include supported alpha-tested and distance-faded surfaces. */
    OpaqueAndMasked;

    /**
     * An attached scene processor can supply a default while active.
     * An explicit viewport choice always wins. No processor owns the setting.
     */
    public interface Provider {
        /** @return the active preference, or null while inactive */
        DepthPrePassMode preferredDepthPrePass();
    }
}
