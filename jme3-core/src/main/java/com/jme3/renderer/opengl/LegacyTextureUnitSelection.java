/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors may
 *   be used to endorse or promote products derived from this software without
 *   specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.opengl;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable linked scalar sampler/image-unit layout, published by the device thread.
 * Cold programs retain all bound texture units. After linking, recorded draws
 * retain active units and all wrappers sharing their native storage, in binding
 * order. Those aliases preserve legacy last-bound sampling parameters even if
 * the final wrapper's unit is not read by this shader. Image bindings are tracked
 * independently. Unsupported unit values fall back to complete capture so the
 * existing playback validation still reports the error.
 */
final class LegacyTextureUnitSelection {
    private final String[] names;
    private final int[] defaults;

    LegacyTextureUnitSelection(String[] names, int[] defaults) {
        if (names.length != defaults.length) {
            throw new IllegalArgumentException("Sampler names and defaults must match");
        }
        this.names = names.clone();
        this.defaults = defaults.clone();
    }

    static LegacyTextureUnitSelection capture(GLProgramReflection layout, LegacyUniformSnapshot initialValues) {
        return capture(layout, initialValues, false);
    }

    static LegacyTextureUnitSelection captureImages(GLProgramReflection layout, LegacyUniformSnapshot initialValues) {
        return capture(layout, initialValues, true);
    }

    private static LegacyTextureUnitSelection capture(GLProgramReflection layout,
            LegacyUniformSnapshot initialValues, boolean images) {
        ArrayList<String> names = new ArrayList<>();
        for (GLProgramReflection.UniformInfo uniform : layout.uniforms()) {
            if (images ? LegacyImageBindings.supportedNativeType(uniform.type)
                    : LegacyUniformSnapshot.samplerType(uniform.type) != null) {
                if (uniform.arraySize != 1 || uniform.name.indexOf('[') >= 0) {
                    throw new UnsupportedOperationException("Recorded sampler/image arrays are not implemented: " + uniform.name);
                }
                names.add(uniform.name);
            }
        }
        int[] defaults = new int[names.size()];
        for (int i = 0; i < defaults.length; i++) {
            defaults[i] = initialValues.samplerUnit(names.get(i), 0);
        }
        return new LegacyTextureUnitSelection(names.toArray(new String[0]), defaults);
    }

    Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> select(LegacyUniformSnapshot values,
            Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> textures) {
        if (names.length == 0 || textures.isEmpty()) {
            return Collections.emptyMap();
        }
        long units = 0;
        LegacyTextureStorage[] used = new LegacyTextureStorage[names.length];
        for (int i = 0; i < names.length; i++) {
            int unit = values.samplerUnit(names[i], defaults[i]);
            if (unit < 0 || unit >= Long.SIZE) {
                return textures;
            }
            units |= 1L << unit;
            LegacyTextureSnapshot<LegacyTextureStorage> texture = textures.get(unit);
            used[i] = texture == null ? null : texture.version;
        }
        LinkedHashMap<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> selected = new LinkedHashMap<>();
        for (var entry : textures.entrySet()) {
            int unit = entry.getKey();
            boolean include = unit >= 0 && unit < Long.SIZE && (units & (1L << unit)) != 0;
            if (!include) {
                for (LegacyTextureStorage storage : used) {
                    if (entry.getValue().version == storage) {
                        include = true;
                        break;
                    }
                }
            }
            if (include) {
                selected.put(unit, entry.getValue());
            }
        }
        return selected.size() == textures.size() ? textures : Collections.unmodifiableMap(selected);
    }

    /** Revalidates only the effective bindings, including otherwise-unused aliases. */
    boolean matches(LegacyUniformSnapshot values,
            Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> current,
            Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> selected) {
        return matches(resolveUnits(values), current, selected);
    }

    /** The caller may reuse this mask only with the same immutable uniform values. */
    boolean matches(long units,
            Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> current,
            Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> selected) {
        return new SamplerPlan(units, selected).matches(current);
    }

    /** Frozen matching metadata, shared by copies of one immutable binding descriptor. */
    static final class SamplerPlan {
        private final long units;
        private final int[] selectedUnits;
        private final LegacyTextureSnapshot<?>[] selected;

        SamplerPlan(long units, Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> textures) {
            this.units = units;
            selectedUnits = new int[textures.size()];
            selected = new LegacyTextureSnapshot<?>[textures.size()];
            int index = 0;
            for (var entry : textures.entrySet()) {
                selectedUnits[index] = entry.getKey();
                selected[index++] = entry.getValue();
            }
        }

        boolean matches(Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> current) {
            if (units == 0) {
                return selected.length == 0;
            }
            // Never call get() on the access-ordered producer map. Match both
            // active slots and shared-storage aliases in their binding order.
            int index = 0;
            for (var entry : current.entrySet()) {
                int unit = entry.getKey();
                boolean include = units == -1L
                        || unit >= 0 && unit < Long.SIZE && (units & (1L << unit)) != 0;
                if (!include) {
                    for (LegacyTextureSnapshot<?> texture : selected) {
                        if (entry.getValue().version == texture.version) {
                            include = true;
                            break;
                        }
                    }
                }
                if (include) {
                    if (index == selected.length || selectedUnits[index] != unit
                            || selected[index] != entry.getValue()) {
                        return false;
                    }
                    index++;
                }
            }
            return index == selected.length;
        }
    }

    Map<Integer, LegacyRecordingBackend.ImageBinding> selectImages(LegacyUniformSnapshot values,
            Map<Integer, LegacyRecordingBackend.ImageBinding> images) {
        long units = resolveUnits(values);
        if (units == -1L) {
            return images;
        }
        if (units == 0 || images.isEmpty()) {
            return Collections.emptyMap();
        }
        LinkedHashMap<Integer, LegacyRecordingBackend.ImageBinding> selected = new LinkedHashMap<>();
        for (var entry : images.entrySet()) {
            int unit = entry.getKey();
            if (unit >= 0 && unit < Long.SIZE && (units & (1L << unit)) != 0) {
                selected.put(unit, entry.getValue());
            }
        }
        return selected.size() == images.size() ? images : Collections.unmodifiableMap(selected);
    }

    boolean matchesImages(LegacyUniformSnapshot values, Map<Integer, LegacyRecordingBackend.ImageBinding> current,
            Map<Integer, LegacyRecordingBackend.ImageBinding> selected) {
        return matchesImages(resolveUnits(values), current, selected);
    }

    boolean matchesImages(long units, Map<Integer, LegacyRecordingBackend.ImageBinding> current,
            Map<Integer, LegacyRecordingBackend.ImageBinding> selected) {
        if (units == -1L) {
            return sameOrderedBindings(current, selected);
        }
        if (units == 0) {
            return selected.isEmpty();
        }
        var previous = selected.entrySet().iterator();
        for (var entry : current.entrySet()) {
            int unit = entry.getKey();
            if (unit >= 0 && unit < Long.SIZE && (units & (1L << unit)) != 0) {
                if (!previous.hasNext()) {
                    return false;
                }
                var prior = previous.next();
                if (!entry.getKey().equals(prior.getKey()) || entry.getValue() != prior.getValue()) {
                    return false;
                }
            }
        }
        return !previous.hasNext();
    }

    /** Invalid/out-of-mask units conservatively retain the complete state for playback validation. */
    long resolveUnits(LegacyUniformSnapshot values) {
        long units = 0;
        for (int i = 0; i < names.length; i++) {
            int unit = values.samplerUnit(names[i], defaults[i]);
            if (unit < 0 || unit >= Long.SIZE) {
                return -1L;
            }
            units |= 1L << unit;
        }
        return units;
    }

    private static <T> boolean sameOrderedBindings(Map<Integer, T> first, Map<Integer, T> second) {
        if (first.size() != second.size()) {
            return false;
        }
        var previous = second.entrySet().iterator();
        for (var entry : first.entrySet()) {
            var prior = previous.next();
            if (!entry.getKey().equals(prior.getKey()) || entry.getValue() != prior.getValue()) {
                return false;
            }
        }
        return true;
    }
}
