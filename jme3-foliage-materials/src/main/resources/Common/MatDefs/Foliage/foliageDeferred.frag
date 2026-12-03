// Foliage uses PBR records with gbuffer4.b = thin-sheet transmission strength.
// gbuffer2.a = baked direct coverage, preserving Lightmap without modifying its implementation.
// Indirect GI/IBL/Lightmap is evaluated by the material's fragment entry point.
vec4 deferredSurfaceShading() {
    PbrSurface surface = decodePbrSurface();
    float transmission = getGBuffer4().b;
    vec3 position = getWorldPosition();
    vec3 viewDirection = getViewDirection(position);
    DeferredLightList lights = getLightList();
    vec3 result = surface.indirect;
    for (int entry = 0; entry < lights.count; ++entry) {
        DeferredLight light = getPbrLight(lights, entry, position, surface.normal);
        PbrSurface live = surface;
        #ifdef DEFERRED_BAKED_DIRECT
            int index = lights.allLights ? entry : readLightIndex(lights.offset + entry);
            if (index == m_BakedDirectLightIndex) {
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
