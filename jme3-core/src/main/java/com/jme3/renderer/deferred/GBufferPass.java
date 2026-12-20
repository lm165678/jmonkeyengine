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

import com.jme3.material.MatParamOverride;
import com.jme3.material.Material;
import com.jme3.material.MaterialParams;
import com.jme3.material.TechniqueDef;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.scene.Geometry;
import com.jme3.shader.VarType;

/** Runs native surface techniques without changing material instances. */
final class GBufferPass implements DeferredPass {
    private final MatParamOverride screenReflection =
        new MatParamOverride(VarType.Int, "ScreenReflection", 5);
    private final MatParamOverride lightDataOverride =
        new MatParamOverride(VarType.Texture2D, "DeferredLightData", null);
    private final MatParamOverride lightCountOverride =
        new MatParamOverride(VarType.Int, "DeferredLightCount", 0);
    private final MatParamOverride shadingIdOverride =
        new MatParamOverride(VarType.Int, "DeferredShadingId", 0);
    private final MatParamOverride giPayload = new MatParamOverride(VarType.Boolean, MaterialParams.DEFERRED_GI_PAYLOAD, true);
    private final MatParamOverride giInLighting = new MatParamOverride(VarType.Boolean, MaterialParams.DEFERRED_GI_IN_LIGHTING, true);
    private final MatParamOverride sdfGiInLighting =
            new MatParamOverride(VarType.Boolean, MaterialParams.DEFERRED_SDF_GI, true);

    @Override
    public void reset() {
        lightDataOverride.setValue(null);
        lightCountOverride.setValue(0);
        shadingIdOverride.setValue(0);
    }

    @Override
    public boolean execute(DeferredRenderContext frame) {
        RenderManager rm = frame.manager;
        Renderer renderer = frame.renderer;
        Camera camera = frame.camera();
        lightDataOverride.setValue(frame.resources.lightTexture);
        lightCountOverride.setValue(frame.lights.size());
        String oldTechnique = rm.getForcedTechnique();
        DeferredProbeGi probeGi = frame.batch.probeGi;
        boolean useSdfGi = frame.batch.sdfGi != null;
        try {
            renderer.setFrameBuffer(frame.resources.gbuffer);
            renderer.setBackgroundColor(ColorRGBA.BlackNoAlpha);
            com.jme3.renderer.DepthPrePass depthPass = frame.viewport.getDepthPrePass();
            renderer.clearBuffers(true, depthPass == null, true);
            rm.setCamera(camera, false);
            rm.setForcedTechnique(TechniqueDef.G_BUFFER);
            if ((frame.batch.screenMode & 2) != 0) {
                screenReflection.setValue(frame.resources.gbuffer.getNumColorTargets() - 1);
                rm.addForcedMatParam(screenReflection);
            }
            if (probeGi != null) {
                rm.addForcedMatParam(giPayload);
                rm.addForcedMatParam(giInLighting);
            }
            if (useSdfGi) {
                rm.addForcedMatParam(sdfGiInLighting);
            }
            for (Geometry geometry : frame.batch.geometries) {
                Material material = geometry.getMaterial();
                String previous = material.getActiveTechnique() == null
                    ? TechniqueDef.DEFAULT_TECHNIQUE_NAME
                    : material.getActiveTechnique().getDef().getName();
                int shadingId = frame.models.resolve(material.getMaterialDef(), frame.resources.getAssetManager());
                shadingIdOverride.setValue(shadingId);
                rm.addForcedMatParam(shadingIdOverride);
                boolean needsLightData = Boolean.TRUE.equals(parameter(geometry, "VertexLighting"))
                    || Boolean.TRUE.equals(parameter(geometry, "UseVertexColorsAsSunIntensity"))
                    || parameter(geometry, "StaticSunIntensity") != null
                    || Boolean.TRUE.equals(parameter(geometry, "UseVertexColorsAsSunExposure"))
                    || parameter(geometry, "StaticSunExposure") != null
                    || parameter(geometry, "SunLightExposureMap") != null;
                if (needsLightData) {
                    rm.addForcedMatParam(lightDataOverride);
                    rm.addForcedMatParam(lightCountOverride);
                }
                if (probeGi != null) {
                    giInLighting.setEnabled(probeGi.includes(geometry));
                }
                if (useSdfGi) {
                    boolean receiver = SdfGiLighting.accepts(geometry, frame.batch);
                    sdfGiInLighting.setEnabled(receiver);
                    // Automatic IDs belong to this registry, never assume a fixed custom ID.
                    if (receiver && frame.batch.sdfGiCustomId < 0
                            && material.getMaterialDef().getDeferredLightingShader() != null) {
                        frame.batch.sdfGiCustomId = shadingId;
                    }
                }
                boolean direct = frame.batch.directShadowId != null && geometry.getResidentDirectLightmap() != null;
                com.jme3.material.RenderState oldState = rm.getForcedRenderState();
                boolean overridden = depthPass != null && depthPass.beginColor(rm, geometry);
                try {
                    if (direct) {
                        // Forced capture techniques suppress normal shadow and Lightmap bindings.
                        // This receiver needs both while writing its native PBR GBuffer surface.
                        rm.setForcedTechnique(null);
                        material.selectTechnique(TechniqueDef.G_BUFFER, rm);
                    }
                    rm.renderGeometry(geometry);
                } finally {
                    if (depthPass != null) {
                        depthPass.endColor(rm, oldState, overridden);
                    }
                    if (direct) {
                        rm.setForcedTechnique(TechniqueDef.G_BUFFER);
                    }
                    rm.removeForcedMatParam(shadingIdOverride);
                    if (needsLightData) {
                        rm.removeForcedMatParam(lightDataOverride);
                        rm.removeForcedMatParam(lightCountOverride);
                    }
                    material.selectTechnique(previous, rm);
                }
            }
            return true;
        } finally {
            if (useSdfGi) {
                rm.removeForcedMatParam(sdfGiInLighting);
            }
            if (probeGi != null) {
                rm.removeForcedMatParam(giInLighting);
                rm.removeForcedMatParam(giPayload);
            }
            if ((frame.batch.screenMode & 2) != 0) {
                rm.removeForcedMatParam(screenReflection);
            }
            rm.setForcedTechnique(oldTechnique);
        }
    }
    static Object parameter(Geometry geometry, String name) {
        Object value = geometry.getMaterial().getParamValue(name);
        for (MatParamOverride override : geometry.getWorldMatParamOverrides()) {
            if (override.isEnabled() && name.equals(override.getName())) {
                value = override.getValue();
            }
        }
        return value;
    }
}
