/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.material;

import com.jme3.texture.Texture;
import com.jme3.util.SafeArrayList;

/**
 * Material-side GI switches for an opaque draw. Geometry supplies residency
 * and mobility separately, and the renderer still owns view and batch policy.
 * Read on the scene owner thread through {@link com.jme3.scene.Geometry#getGiReceiverState()}.
 */
public final class GiReceiverState {
    private static final int VERTEX = 1;
    private static final int DEBUG = 1 << 1;
    private static final int BOUNCE = 1 << 2;
    private static final int STATIC_MAP = 1 << 3;
    private static final int CAPTURE = 1 << 4;
    private static final int ENABLED = 1 << 5;
    private static final int IRRADIANCE = 1 << 6;
    private static final int MOMENTS = 1 << 7;
    private static final int SUN_VERTEX = 1 << 8;
    private static final int SUN_STATIC = 1 << 9;
    private static final int EXPOSURE_VERTEX = 1 << 10;
    private static final int EXPOSURE_STATIC = 1 << 11;
    private static final int EXPOSURE_MAP = 1 << 12;
    private static final int PROBES = ENABLED | IRRADIANCE | MOMENTS;
    private static final int SWITCHES = VERTEX | BOUNCE | ENABLED | SUN_VERTEX | EXPOSURE_VERTEX;
    private static final int LIGHT_DATA = VERTEX | SUN_VERTEX | SUN_STATIC | EXPOSURE_VERTEX
            | EXPOSURE_STATIC | EXPOSURE_MAP;

    private static final int IRRADIANCE_TEXTURE = 1 << 13;
    private static final int MOMENTS_TEXTURE = 1 << 14;
    private static final int PROBE_TEXTURES = ENABLED | IRRADIANCE_TEXTURE | MOMENTS_TEXTURE;

    private final int flags;

    private GiReceiverState(int flags) {
        this.flags = flags;
    }

    private static final java.util.Map<String, Integer> INPUTS = java.util.Map.ofEntries(
            java.util.Map.entry("VertexLighting", VERTEX),
            java.util.Map.entry("DebugValuesMode", DEBUG),
            java.util.Map.entry("GiBakeBounce", BOUNCE),
            java.util.Map.entry("GiStaticLightmap", STATIC_MAP),
            java.util.Map.entry("GiCaptureSkyDepth", CAPTURE),
            java.util.Map.entry("GiEnabled", ENABLED),
            java.util.Map.entry("GiIrradiance", IRRADIANCE),
            java.util.Map.entry("GiMoments", MOMENTS),
            java.util.Map.entry("UseVertexColorsAsSunIntensity", SUN_VERTEX),
            java.util.Map.entry("StaticSunIntensity", SUN_STATIC),
            java.util.Map.entry("UseVertexColorsAsSunExposure", EXPOSURE_VERTEX),
            java.util.Map.entry("StaticSunExposure", EXPOSURE_STATIC),
            java.util.Map.entry("SunLightExposureMap", EXPOSURE_MAP));

    static int flag(String name) {
        return INPUTS.getOrDefault(name, 0);
    }

    private static int apply(int flags, int bit, Object value) {
        if (bit == IRRADIANCE || bit == MOMENTS) {
            int textureBit = bit == IRRADIANCE ? IRRADIANCE_TEXTURE : MOMENTS_TEXTURE;
            flags = value instanceof Texture ? flags | textureBit : flags & ~textureBit;
        }
        boolean active = (bit & SWITCHES) != 0 ? Boolean.TRUE.equals(value) : value != null;
        return active ? flags | bit : flags & ~bit;
    }

    static GiReceiverState read(Material material, GiReceiverState previous) {
        int flags = 0;
        for (var input : INPUTS.entrySet()) {
            String name = input.getKey();
            MatParam param = material.getParam(name);
            if (param != null) {
                flags = apply(flags, input.getValue(), param.getValue());
                if (param.owner != material || !name.equals(param.getName())) {
                    material.invalidateGiReceiverState();
                }
            }
        }
        return previous != null && previous.flags == flags ? previous : new GiReceiverState(flags);
    }

    /** @return true for vertex-lit surfaces */
    public boolean vertexLighting() {
        return (flags & VERTEX) != 0;
    }

    /** @return whether the GBuffer writer needs the light list */
    public boolean needsLightData() {
        return (flags & LIGHT_DATA) != 0;
    }

    /** @return whether a debug mode parameter is bound, including mode zero */
    public boolean debug() {
        return (flags & DEBUG) != 0;
    }

    /** @return whether the material supplies both enabled probe textures */
    public boolean hasProbes() {
        return (flags & PROBES) == PROBES;
    }

    /** @return whether the deferred probe pass can shade these material inputs */
    public boolean allowsDeferredProbes() {
        return (flags & (PROBE_TEXTURES | BOUNCE | VERTEX | DEBUG)) == PROBE_TEXTURES;
    }

    /** @return whether the material permits RayFlux before mobility and view tests */
    public boolean allowsSdfGi(boolean deferred, boolean lightingModel) {
        int excluded = STATIC_MAP | DEBUG | BOUNCE;
        excluded |= deferred ? (lightingModel ? VERTEX : 0) : CAPTURE;
        return (flags & excluded) == 0;
    }

    /**
     * Owner-thread cache for nonempty inherited parameter lists. Holds no
     * listeners on shared ancestors. Only overrides affecting these switches
     * need revision tracking. Last enabled override wins, including null.
     */
    public static final class Overrides {
        private MatParamOverride[] snapshot;
        private MatParamOverride[] relevant;
        private long[] revisions;
        private GiReceiverState base;
        private GiReceiverState result;

        private static MatParamOverride[] relevantOverrides(MatParamOverride[] array) {
            int count = 0;
            for (MatParamOverride param : array) {
                if (flag(param.getName()) != 0) {
                    count++;
                }
            }
            if (count == array.length) {
                return array;
            }
            MatParamOverride[] filtered = new MatParamOverride[count];
            int index = 0;
            for (MatParamOverride param : array) {
                if (flag(param.getName()) != 0) {
                    filtered[index++] = param;
                }
            }
            return filtered;
        }

        /** @return the current material state with the inherited overrides applied */
        public GiReceiverState resolve(Material material, SafeArrayList<MatParamOverride> overrides) {
            MatParamOverride[] array = overrides.getArray();
            if (array != snapshot) {
                snapshot = array;
                relevant = relevantOverrides(array);
                revisions = new long[relevant.length];
                base = null;
            }
            GiReceiverState current = material.getGiReceiverState();
            if (relevant.length == 0) {
                return current;
            }
            boolean dirty = current != base;
            for (int i = 0; i < relevant.length; i++) {
                long revision = relevant[i].getChangeTracker().getRevision();
                if (revision != revisions[i]) {
                    revisions[i] = revision;
                    dirty = true;
                }
            }
            if (dirty) {
                int flags = current.flags;
                for (MatParamOverride override : relevant) {
                    if (override.isEnabled()) {
                        flags = apply(flags, flag(override.getName()), override.getValue());
                    }
                }
                base = current;
                result = flags == current.flags ? current : new GiReceiverState(flags);
            }
            return result;
        }
    }
}
