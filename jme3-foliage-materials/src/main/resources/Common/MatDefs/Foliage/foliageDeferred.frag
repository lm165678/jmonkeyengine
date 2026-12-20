// Foliage uses PBR records with gbuffer4.b = thin-sheet transmission strength,
// except for live-GI specular and RayFlux receivers, where normal length
// carries transmission. RayFlux uses gbuffer2.a for sky fraction (flag 7)
// and gbuffer4.b for AO. Other surfaces keep gbuffer2.a for baked direct.
// Eligible live GI is added by the existing deferred receiver pass. IBL,
// Lightmap and unsupported GI policies remain in the material fragment.
vec4 deferredSurfaceShading() {
    PbrSurface surface = decodePbrSurface();
    float transmission = getGBuffer4().b;
    #if (defined(GI_SPECULAR_OCCLUSION) || defined(GI_ENVIRONMENT_SPECULAR)) && defined(DEFERRED_GI_LIGHT)
        if (deferredPbrSpecularPayload) {
            // Private foliage layout: normal direction stays unchanged while
            // its magnitude stores transmission. Shared GI normalizes it too.
            transmission = max(length(getGBuffer1().xyz) - 1.0, 0.0);
        }
    #endif
    vec3 position = getWorldPosition();
    vec3 viewDirection = getViewDirection(position);
    DeferredLightList lights = getLightList();
    vec3 result = surface.indirect;
    #ifdef DEFERRED_SDF_GI
        if (surface.flags == 3 || surface.flags == 7) {
            transmission = max(length(getGBuffer1().xyz) - 1.0, 0.0);
            vec3 response = surface.diffuse * surface.sdfGiAo * surface.terrainFactors.x;
            vec3 indirect = sdfGiLighting(surface.normal, response, surface.flags == 7);
            if (m_SdfGiDebug != 0) {
                return vec4(indirect, surface.opacity);
            }
            if (surface.flags == 7) {
                result = sdfGiOccludeSky(result, surface.skyFraction);
            }
            result += indirect;
        }
    #endif
    for (int entry = 0; entry < lights.count; ++entry) {
        DeferredLight light = getPbrLight(lights, entry, position, surface.normal);
        PbrSurface live = surface;
        #ifdef DEFERRED_BAKED_DIRECT
            int index = lights.allLights ? entry : readLightIndex(lights.offset + entry);
            if (surface.flags == 1 && index == m_BakedDirectLightIndex) {
                live.diffuse *= 1.0 - getGBuffer2().a;
            }
        #endif
        result += evaluatePbrLight(live, viewDirection, light);
        float factor = surface.terrainFactors.x * (light.attenuation == 1.0 ? surface.terrainFactors.y : 1.0);
        result += surface.diffuse * light.color * light.attenuation * max(dot(-surface.normal, light.direction), 0.0)
                * transmission * factor;
    }
    return vec4(result, surface.opacity);
}
