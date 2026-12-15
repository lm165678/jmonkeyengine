/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.material;

/**
 * Shared names in the material and scene resource contracts. Technique names
 * belong to {@link TechniqueDef}. Keep texture bindings stable if a technique
 * is renamed.
 */
public final class MaterialParams {
    /** Scene depth texture and corresponding frame graph resource. */
    public static final String SCENE_DEPTH = "SceneDepth";
    /** Read-only depth comparison for a surface covered by the prepass. */
    public static final String SCENE_DEPTH_EQUAL = "SceneDepthEqual";
    /** Probe volume metadata texture. */
    public static final String GI_VOLUME_DATA = "GiVolumeData";
    /** Zero for the legacy single-grid layout. */
    public static final String GI_VOLUME_COUNT = "GiVolumeCount";
    /** Select shared indirect illumination in the lighting pass. */
    public static final String DEFERRED_GI_IN_LIGHTING = "DeferredGiInLighting";
    /** Enable the deferred indirect receiver attachments. */
    public static final String DEFERRED_GI_PAYLOAD = "DeferredGiPayload";
    /** Select dynamic SDFGI on built-in deferred Lighting and PBRLighting receivers. */
    public static final String DEFERRED_SDF_GI = "DeferredSdfGi";
    /** View-selected variant for Forward Lighting and PBRLighting. Never persisted on the material. */
    public static final String FORWARD_SDF_GI = "ForwardSdfGi";

    /** Optional page table used to enable virtual sampling on a material. */
    public static final String VT_TABLE = "VtTable";
    /** Optional storage buffer for reporting visible virtual pages. */
    public static final String VT_FEEDBACK = "VtFeedback";

    private MaterialParams() {
    }
}
