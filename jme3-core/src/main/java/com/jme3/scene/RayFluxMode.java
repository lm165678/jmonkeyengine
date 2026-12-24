package com.jme3.scene;

/**
 * Controls contribution to RayFlux geometry. This leaves receiving indirect
 * light, ordinary rendering, shadows and {@link Mobility} unchanged.
 *
 * @see Spatial#setRayFluxMode(RayFluxMode)
 */
public enum RayFluxMode {
    /** Use the parent policy, defaulting to Static for ordinary meshes. */
    Inherit,
    /** Keep the rolling voxel history on rigid motion. Newly exposed cells use the current pose. */
    Static,
    /** Repair the old and new placements on motion, rebuilding if incremental edits are unavailable. */
    Dynamic,
    /** Exclude this source from RayFlux geometry. */
    Disabled
}
