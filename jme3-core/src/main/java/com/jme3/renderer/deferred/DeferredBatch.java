/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.deferred;

import com.jme3.light.EnvironmentLight;
import com.jme3.light.Light;
import com.jme3.light.LightList;
import com.jme3.light.LightProbe;
import com.jme3.scene.Geometry;
import com.jme3.texture.Texture;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** Opaque geometry sharing direct lights, color ramp and enabled specular-GI tuning. */
final class DeferredBatch {
    final List<Geometry> geometries = new ArrayList<>();
    final List<Light> lights = new ArrayList<>();
    final Set<Light> identities = Collections.newSetFromMap(new IdentityHashMap<Light, Boolean>());
    Texture colorRamp;
    DeferredProbeGi probeGi;
    SdfGiLighting sdfGi;
    EnvironmentLight sdfGiSky;
    int sdfGiCustomId = -1;
    private int firstSdfGiReceiver = -1;
    SSGIFilter ssgi;
    int screenMode;
    boolean visualizeSdfGi;
    String directShadowId;
    float giSpecularOcclusionStrength = 1f;
    float giSpecularOcclusionLuminance = 0.125f;

    void reset() {
        geometries.clear();
        lights.clear();
        identities.clear();
        colorRamp = null;
        probeGi = null;
        sdfGi = null;
        sdfGiSky = null;
        sdfGiCustomId = -1;
        firstSdfGiReceiver = -1;
        ssgi = null;
        screenMode = 0;
        visualizeSdfGi = false;
        directShadowId = null;
        giSpecularOcclusionStrength = 1f;
        giSpecularOcclusionLuminance = 0.125f;
    }

    // The GBuffer consumes this same ordered list. Keep the rejected prefix
    // and the first hit so the two stages evaluate each receiver only once.
    void selectSdfGi(SdfGiLighting field) {
        for (int i = 0; i < geometries.size(); i++) {
            if (SdfGiLighting.accepts(geometries.get(i), this)) {
                firstSdfGiReceiver = i;
                sdfGi = field;
                break;
            }
        }
    }

    boolean receivesSdfGi(int index, Geometry geometry) {
        if (index <= firstSdfGiReceiver) {
            return index == firstSdfGiReceiver;
        }
        return SdfGiLighting.accepts(geometry, this);
    }

    boolean matches(LightList list, Texture ramp, float strength, float luminance) {
        return Float.floatToIntBits(giSpecularOcclusionStrength) == Float.floatToIntBits(strength)
                && Float.floatToIntBits(giSpecularOcclusionLuminance) == Float.floatToIntBits(luminance)
                && matches(list, ramp);
    }

    boolean matches(LightList list, Texture ramp) {
        if (colorRamp != ramp) {
            return false;
        }
        int count = 0;
        for (Light light : list) {
            if (!(light instanceof LightProbe) && !(light instanceof com.jme3.light.EnvironmentLight)) {
                count++;
                if (!identities.contains(light)) {
                    return false;
                }
            }
        }
        return count == identities.size();
    }
}
