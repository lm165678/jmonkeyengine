#import "Common/ShaderLib/SceneDepthTests.glsllib"
#extension GL_EXT_texture_array : enable
#import "Common/ShaderLib/VirtualTexture.glsllib"
#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/ManagedShadows.glsllib"
#import "Common/ShaderLib/GI/ProbeSampling.glsllib"
#import "Common/ShaderLib/EnvironmentLighting.glsllib"
#import "Common/ShaderLib/GI/SdfGi.glsllib"
#import "Common/ShaderLib/GI/SpecularOcclusion.glsllib"
#import "Common/MatDefs/Terrain/Modular/PBRTerrainCoverage.glsllib"
#import "Common/ShaderLib/DeferredSurface.glsllib"

uniform vec3 g_CameraPosition;

#define ENABLE_PBRLightingUtils_getWorldPosition 1
#define ENABLE_PBRLightingUtils_getLocalPosition 1
#define ENABLE_PBRLightingUtils_getWorldNormal 1
#define ENABLE_PBRLightingUtils_getTexCoord 1
#define ENABLE_PBRLightingUtils_computeDirectLightContribution 1
#define ENABLE_PBRLightingUtils_computeProbesContribution 1

#define ENABLE_PBRTerrainUtils_readPBRTerrainLayers 1

#import "Common/ShaderLib/module/pbrlighting/PBRLightingUtils.glsllib"
#import "Common/ShaderLib/Deferred/PbrIndirect.glsllib"
#import "Common/MatDefs/Terrain/Modular/PBRTerrainUtils.glsllib"
#ifdef AFFLICTIONTEXTURE
    #import "Common/MatDefs/Terrain/Modular/AfflictionLib.glsllib"
#endif

//declare PBR Lighting vars
uniform vec4 g_LightData[NB_LIGHTS];
uniform vec4 g_ShadowIndices[NB_LIGHTS];
uniform int g_LightCount;
uniform bool g_IsFirstLightPass;

#if !defined(DEFERRED_GBUFFER) && (defined(ENVIRONMENT_LIGHTING) || defined(GI_PROBES) || defined(STATIC_PROBE_LIGHTMAP) || defined(FORWARD_SDF_GI))
    #define TERRAIN_FIRST_PASS
#endif

#if defined(BAKED_DIRECT_LIGHTMAP) && defined(STATIC_PROBE_LIGHTMAP)
    uniform sampler2D m_GiBakedDirect;
    uniform vec4 g_BakedDirectIndices;
    uniform vec2 g_BakedDirectLayout;
    uniform vec4 g_BakedDirectDirections[4];

    vec4 terrainDirectBand(int band) {
        float size = 1.0 / g_BakedDirectLayout.x;
        float inset = g_BakedDirectLayout.y;
        float v = float(band) * size + clamp(probeLightmapUv.y * size, inset, size - inset);
        return texture2D(m_GiBakedDirect, vec2(probeLightmapUv.x, v));
    }
#endif

#ifdef DEBUG_VALUES_MODE
    uniform int m_DebugValuesMode;
#endif

#ifdef USE_FOG
    #import "Common/ShaderLib/MaterialFog.glsllib"
#endif

#import "Common/ShaderLib/TemporalFragment.glsllib"
void main(){       
    #ifdef TEMPORAL_VELOCITY
        outTemporalVelocity = temporalMotion();
    #endif
    vec3 wpos = PBRLightingUtils_getWorldPosition();
    vec3 worldViewDir = normalize(g_CameraPosition - wpos);
    
    // Create a blank PBRSurface.
    PBRSurface surface = PBRLightingUtils_createPBRSurface(worldViewDir);
    
    //pre-calculate necessary values for tri-planar blending
    TriPlanarUtils_calculateBlending(surface.geometryNormal);

    //reads terrain alphaMaps
    PBRTerrainUtils_readAlphaMaps();
    terrainCoverage(alphaBlend_0.r);
   
    //CUSTOM LIB EXAMPLE:
    #ifdef AFFLICTIONTEXTURE
        AfflictionLib_readAfflictionVector();
    #endif

    #if defined(TERRAIN_SURFACE_FEATURES) && defined(TERRAIN_BLEND_MODE) && TERRAIN_BLEND_MODE > 0
        float terrainRawWeight = 0.0;
        float terrainMaxHeight = -1e20;
        int terrainFirstLayer = -1;
    #endif

    // read and blend up to 12 texture layers
    #for i=0..12 (#ifdef ALBEDOMAP_$i $0 #endif)
    
        PBRTerrainTextureLayer terrainTextureLayer_$i = PBRTerrainUtils_createAdvancedPBRTerrainLayer($i, surface.geometryNormal);
        
        terrainTextureLayer_$i.roughness = m_Roughness_$i;
        terrainTextureLayer_$i.metallic = m_Metallic_$i;
        terrainTextureLayer_$i.emission = m_EmissiveColor_$i;

        #ifdef TERRAIN_SURFACE_FEATURES
            terrainReadSurface_$i(terrainTextureLayer_$i);
        #else
            #if defined(TRI_PLANAR_MAPPING) || defined(TRI_PLANAR_MAPPING_$i)
                #define LAYER_PLANAR true
            #else
                #define LAYER_PLANAR false
            #endif
            #if defined(VT_ENABLED) && defined(VT_AlbedoMap_$i)
                #ifdef USE_TEXTURE_ARRAYS
                    vec4 vtAlbedo_$i = terrainVirtualSample(m_VtAlbedoTextureArray, m_VtAlbedoMap_$i,
                            m_AlbedoMap_$i_scale, LAYER_PLANAR, false);
                #else
                    vec4 vtAlbedo_$i = terrainVirtualSample(m_AlbedoMap_$i, m_VtAlbedoMap_$i,
                            m_AlbedoMap_$i_scale, LAYER_PLANAR, false);
                #endif
                updateLayerFromPackedAlbedoMap(vtAlbedo_$i, terrainTextureLayer_$i);
            #elif defined(USE_TEXTURE_ARRAYS)
                #if defined(TRI_PLANAR_MAPPING) || defined(TRI_PLANAR_MAPPING_$i)
                    PBRTerrainUtils_readTriPlanarAlbedoTexArray(m_AlbedoMap_$i, m_AlbedoMap_$i_scale, m_AlbedoTextureArray, terrainTextureLayer_$i);
                #else
                    PBRTerrainUtils_readAlbedoTexArray(m_AlbedoMap_$i, m_AlbedoMap_$i_scale, m_AlbedoTextureArray, terrainTextureLayer_$i);
                #endif
            #elif defined(TRI_PLANAR_MAPPING) || defined(TRI_PLANAR_MAPPING_$i)
                PBRTerrainUtils_readTriPlanarAlbedoTexture(m_AlbedoMap_$i, m_AlbedoMap_$i_scale, terrainTextureLayer_$i);
            #else
                PBRTerrainUtils_readAlbedoTexture(m_AlbedoMap_$i, m_AlbedoMap_$i_scale, terrainTextureLayer_$i);
            #endif
            #ifdef NORMALMAP_$i
            #if defined(VT_ENABLED) && defined(VT_NormalMap_$i)
                #ifdef USE_TEXTURE_ARRAYS
                    vec4 vtNormal_$i = terrainVirtualSample(m_VtNormalParallaxTextureArray, m_VtNormalMap_$i,
                            m_AlbedoMap_$i_scale, LAYER_PLANAR, true);
                #else
                    vec4 vtNormal_$i = terrainVirtualSample(m_NormalMap_$i, m_VtNormalMap_$i,
                            m_AlbedoMap_$i_scale, LAYER_PLANAR, true);
                #endif
                if (LAYER_PLANAR) {
                    terrainTextureLayer_$i.normal = vtNormal_$i.xyz;
                    terrainTextureLayer_$i.height = vtNormal_$i.a;
                } else {
                    updateLayerFromPackedNormalParallaxVec(vtNormal_$i, terrainTextureLayer_$i);
                }
            #elif defined(USE_TEXTURE_ARRAYS)
                #if defined(TRI_PLANAR_MAPPING) || defined(TRI_PLANAR_MAPPING_$i)
                    PBRTerrainUtils_readTriPlanarNormalTexArray(m_NormalMap_$i, m_AlbedoMap_$i_scale, m_NormalParallaxTextureArray, terrainTextureLayer_$i);
                #else
                    PBRTerrainUtils_readNormalTexArray(m_NormalMap_$i, m_AlbedoMap_$i_scale, m_NormalParallaxTextureArray, terrainTextureLayer_$i);
                #endif
            #elif defined(TRI_PLANAR_MAPPING) || defined(TRI_PLANAR_MAPPING_$i)
                PBRTerrainUtils_readTriPlanarNormalTexture(m_NormalMap_$i, m_AlbedoMap_$i_scale, terrainTextureLayer_$i);
            #else
                PBRTerrainUtils_readNormalTexture(m_NormalMap_$i, m_AlbedoMap_$i_scale, terrainTextureLayer_$i);
            #endif
            #endif
            #ifdef METALLICROUGHNESSMAP_$i
            #if defined(VT_ENABLED) && defined(VT_MetallicRoughnessMap_$i)
                #ifdef USE_TEXTURE_ARRAYS
                    vec4 vtMetallicRoughnessAoEi_$i = terrainVirtualSample(m_VtMetallicRoughnessAoEiTextureArray, m_VtMetallicRoughnessMap_$i,
                            m_AlbedoMap_$i_scale, LAYER_PLANAR, false);
                #else
                    vec4 vtMetallicRoughnessAoEi_$i = terrainVirtualSample(m_MetallicRoughnessMap_$i, m_VtMetallicRoughnessMap_$i,
                            m_AlbedoMap_$i_scale, LAYER_PLANAR, false);
                #endif
                updateLayerFromPackedMRAoEiVec(vtMetallicRoughnessAoEi_$i, terrainTextureLayer_$i);
            #elif defined(USE_TEXTURE_ARRAYS)
                #if defined(TRI_PLANAR_MAPPING) || defined(TRI_PLANAR_MAPPING_$i)
                    PBRTerrainUtils_readTriPlanarMetallicRoughnessAoEiTexArray(m_MetallicRoughnessMap_$i, m_AlbedoMap_$i_scale, m_MetallicRoughnessAoEiTextureArray, terrainTextureLayer_$i);
                #else
                    PBRTerrainUtils_readMetallicRoughnessAoEiTexArray(m_MetallicRoughnessMap_$i, m_AlbedoMap_$i_scale, m_MetallicRoughnessAoEiTextureArray, terrainTextureLayer_$i);
                #endif
            #elif defined(TRI_PLANAR_MAPPING) || defined(TRI_PLANAR_MAPPING_$i)
                PBRTerrainUtils_readTriPlanarMetallicRoughnessAoEiTexture(m_MetallicRoughnessMap_$i, m_AlbedoMap_$i_scale, terrainTextureLayer_$i);
            #else
                PBRTerrainUtils_readMetallicRoughnessAoEiTexture(m_MetallicRoughnessMap_$i, m_AlbedoMap_$i_scale, terrainTextureLayer_$i);
            #endif
            #endif
            #undef LAYER_PLANAR
        #endif

        //CUSTOM LIB EXAMPLE: uses a custom alpha map to desaturate albedo color for a color-removal effect
        #ifdef AFFLICTIONTEXTURE
            afflictionMode = m_AfflictionMode_$i;     
            terrainTextureLayer_$i.albedo.rgb = alterLiveliness(terrainTextureLayer_$i.albedo.rgb, livelinessValue, afflictionMode); //changes saturation of albedo for this layer; does nothing if not using AfflictionAlphaMap for affliction splatting     
        #endif

        //blends this layer
        #if defined(TERRAIN_SURFACE_FEATURES) && defined(TERRAIN_BLEND_MODE) && TERRAIN_BLEND_MODE > 0
            float terrainWeight_$i = max(terrainTextureLayer_$i.blendValue, 0.0);
            terrainRawWeight += terrainWeight_$i;
            if (terrainFirstLayer < 0) {
                terrainFirstLayer = $i;
            }
            if (terrainWeight_$i > 1e-6) {
                terrainMaxHeight = max(terrainMaxHeight, terrainTextureLayer_$i.height * terrainWeight_$i);
            }
        #else
            PBRTerrainUtils_blendPBRTerrainLayer(surface, terrainTextureLayer_$i);
        #endif
    #endfor                     
    
    #if defined(TERRAIN_SURFACE_FEATURES) && defined(TERRAIN_BLEND_MODE) && TERRAIN_BLEND_MODE > 0
        surface.albedo = vec3(0.0);
        surface.normal = vec3(0.0);
        surface.roughness = 0.0;
        surface.metallic = 0.0;
        surface.ao = vec3(0.0);
        surface.emission = vec3(0.0);
        float terrainWeightSum = 0.0;
        #for i=0..12 (#ifdef ALBEDOMAP_$i $0 #endif)
            if (terrainRawWeight <= 1e-6) {
                terrainWeight_$i = terrainFirstLayer == $i ? 1.0 : 0.0;
            } else {
                #if TERRAIN_BLEND_MODE == 2
                    float transition = max(m_TerrainHeightTransition, 1e-4);
                    terrainWeight_$i *= max(terrainTextureLayer_$i.height * terrainWeight_$i
                            - terrainMaxHeight + transition, 1e-6);
                #endif
            }
            terrainWeightSum += terrainWeight_$i;
            surface.albedo += terrainTextureLayer_$i.albedo.rgb * terrainWeight_$i;
            #ifdef TERRAIN_DETAIL_PRESERVATION
                // Blend slopes relative to the geometry, rather than unit vectors.
                vec3 layerNormal_$i = terrainTextureLayer_$i.normal;
                surface.normal += (layerNormal_$i / max(dot(layerNormal_$i, surface.geometryNormal), 0.1)
                        - surface.geometryNormal) * terrainWeight_$i;
            #else
                surface.normal += terrainTextureLayer_$i.normal * terrainWeight_$i;
            #endif
            surface.roughness += terrainTextureLayer_$i.roughness * terrainWeight_$i;
            surface.metallic += terrainTextureLayer_$i.metallic * terrainWeight_$i;
            surface.ao += vec3(terrainTextureLayer_$i.ao) * terrainWeight_$i;
            surface.emission += terrainTextureLayer_$i.emission.rgb * terrainWeight_$i;
        #endfor
        float terrainInverseWeight = 1.0 / max(terrainWeightSum, 1e-6);
        surface.albedo *= terrainInverseWeight;
        #ifdef TERRAIN_DETAIL_PRESERVATION
            surface.normal += surface.geometryNormal * terrainWeightSum;
        #endif
        surface.normal = terrainSafeNormal(surface.normal, surface.geometryNormal);
        surface.roughness *= terrainInverseWeight;
        surface.metallic *= terrainInverseWeight;
        surface.ao *= terrainInverseWeight;
        surface.emission *= terrainInverseWeight;
    #endif
    #ifdef TERRAIN_SURFACE_FEATURES
        terrainApplyMacro(surface);
    #endif

    PBRLightingUtils_readSunLightExposureParams(surface);

    //CUSTOM LIB EXAMPLE: uses a custom alpha map and noise to blend an extra splat layer overtop of all other layers
    #ifdef AFFLICTIONTEXTURE
        AfflictionLib_blendSplatLayers(surface);
    #endif

   //Calculate necessary variables in pbr surface prior to applying lighting. Ensure all texture/param reading and blending occurrs prior to this being called!
    PBRLightingUtils_calculatePreLightingValues(surface);
    #ifdef SDF_VOXELIZATION
        writeRayFluxVoxel(wpos, surface.geometryNormal, surface.diffuseColor, surface.emission, false);
        return;
    #endif

    #if defined(BAKED_DIRECT_LIGHTMAP) && defined(STATIC_PROBE_LIGHTMAP)
        // A saved direct band replaces only the covered diffuse contribution.
        // Deferred batches identify one light. Forward supports up to four.
        vec4 bakedCoverage = vec4(0.0);
        if (g_IsFirstLightPass && g_ShadowReceive) {
            #ifdef DEFERRED_GBUFFER
                const int bands = 1;
            #else
                int bands = min(4, int(g_BakedDirectLayout.x));
            #endif
            for (int band = 0; band < bands; band++) {
                vec4 direction = g_BakedDirectDirections[band];
                if (direction.w > 0.0) {
                    vec4 baked = terrainDirectBand(band);
                    bakedCoverage[band] = clamp(baked.a, 0.0, 1.0);
                    float response = direction.w > 1.5 ? max(dot(surface.normal, direction.xyz), 0.0) : 1.0;
                    vec3 diffuse = baked.rgb * surface.diffuseColor * (vec3(1.0) - surface.fZero) * response;
                    surface.directLightContribution += diffuse * managedDynamicShadow(
                            g_BakedDirectIndices[band], wpos, surface.geometryNormal, true);
                }
            }
        }
    #endif
    
    #ifndef DEFERRED_GBUFFER
    // Calculate direct lights
    for(int i = 0;i < NB_LIGHTS; i+=3){
        #if (defined(GL_ES) && __VERSION__ >= 300) || (!defined(GL_ES) && __VERSION__ >= 150)
        if(i >= g_LightCount * 3){
            break;
        }
        #endif
        vec4 lightData0 = g_LightData[i];
        vec4 lightData1 = g_LightData[i+1];
        lightData0.rgb *= managedShadow(g_ShadowIndices[i / 3].x, wpos, surface.normal, g_ShadowReceive);
        #if defined(BAKED_DIRECT_LIGHTMAP) && defined(STATIC_PROBE_LIGHTMAP)
            float diffuseWeight = 1.0;
            int band = int(g_ShadowIndices[i / 3].y) - 1;
            if (g_ShadowReceive && band >= 0 && band < 4 && g_BakedDirectDirections[band].w > 0.0) {
                diffuseWeight -= g_IsFirstLightPass ? bakedCoverage[band] : clamp(terrainDirectBand(band).a, 0.0, 1.0);
            }
        #endif
        #ifdef SDFGI_DIRECTIONAL_SHADOWS
            if (lightData0.w < 0.5 && g_ShadowReceive) {
                lightData0.rgb *= sdfGiContact(wpos - g_CameraPosition, surface.normal, -lightData1.xyz);
            }
        #endif
        vec4 lightData2 = g_LightData[i+2];    
        PBRLightingUtils_computeDirectLightContribution(
          lightData0, lightData1, lightData2, g_ShadowIndices[i / 3].w,
          #if defined(BAKED_DIRECT_LIGHTMAP) && defined(STATIC_PROBE_LIGHTMAP)
              diffuseWeight,
          #endif
          surface
        );
    }    

    #endif

    prepareDeferredPbrIndirect(surface);

    #ifdef FORWARD_SDF_GI
        #if defined(TERRAIN_DISABLE_SKY_OCCLUSION) && defined(ENVIRONMENT_LIGHTING)
            // Keep probe RGB (including any integrated sky). Ordinary IBL owns the live sky.
            vec3 dynamicDiffuse = vec3(0.0);
            if (g_IsFirstLightPass) {
                dynamicDiffuse = sdfGiIncident(wpos - g_CameraPosition, surface.normal, false);
                if (m_SdfGiDebug <= 1) {
                    dynamicDiffuse *= surface.diffuseColor * surface.ao.r;
                }
            }
        #else
            vec3 dynamicDiffuse = sdfGiForward(wpos - g_CameraPosition, surface.normal,
                    surface.diffuseColor * surface.ao.r, g_IsFirstLightPass);
        #endif
        if (m_SdfGiDebug != 0) {
            gl_FragColor = vec4(dynamicDiffuse, surface.alpha);
            return;
        }
        surface.bakedLightContribution += dynamicDiffuse;
    #endif
    #ifdef TERRAIN_FIRST_PASS
    if (g_IsFirstLightPass) {
    #endif
        vec3 volumeIrradiance = vec3(0.0);
        #if (defined(GI_PROBES) || defined(STATIC_PROBE_LIGHTMAP)) && !defined(DEFERRED_GI_LIGHT) && !defined(DEFERRED_SDF_GI) && !defined(FORWARD_SDF_GI)
            volumeIrradiance = giSampleIrradiance(wpos, surface.normal, surface.geometryNormal);
            surface.bakedLightContribution += shLambertResponse(volumeIrradiance, surface.diffuseColor, surface.ao.r);
        #endif
        #ifdef GI_FORWARD_SPECULAR_OCCLUSION
            vec3 specularIllumination = volumeIrradiance;
            #ifdef ENVIRONMENT_LIGHTING
                // Include visible live sky in separated mode and at volume edges.
                specularIllumination += shNativeIrradiance(g_SkySh, giSkyDirection(surface.normal))
                        * giSkyDiffuseWeight * g_SkyIntensity;
            #endif
            float giSpecularWeight = giSpecularVisibility(specularIllumination, surface.roughness);
        #endif
        // Local cubemaps are draw-specific. Diffuse probes can run in DeferredLighting.
        PBRLightingUtils_computeProbesContribution(surface);
        #ifdef GI_FORWARD_SPECULAR_OCCLUSION
            // The local reflection binding supplies zero diffuse SH.
            surface.envLightContribution *= giSpecularWeight;
        #endif
        #ifdef ENVIRONMENT_LIGHTING
            #ifdef GI_CAPTURE_SKY
                float skyHemisphere;
                vec3 skyMask = giCaptureSkyMask(wpos, surface.geometryNormal, surface.normal, skyHemisphere);
            #endif
            #if !defined(DEFERRED_GI_LIGHT) && (defined(TERRAIN_DISABLE_SKY_OCCLUSION) || (!defined(DEFERRED_SDF_GI) && !defined(FORWARD_SDF_GI)))
            surface.envLightContribution += shLambertResponse(shNativeIrradiance(g_SkySh, giSkyDirection(surface.normal)),
                    surface.diffuseColor, surface.ao.r) * giSkyDiffuseWeight * g_SkyIntensity
                    #ifdef GI_CAPTURE_SKY
                        * skyMask
                    #endif
                    ;
            #endif
            // Local reflections replace distant sky specular; they do not add energy.
            if (g_EnvironmentData.z > 0.5) {
                vec3 reflected = getSpecularDominantDir(surface.normal,
                        reflect(-surface.viewDir, surface.normal), surface.roughness * surface.roughness);
                vec3 skySpecular = ApproximateSpecularIBLPolynomial(g_SkyMap,
                        surface.specularColor, surface.roughness, surface.NdotV, reflected,
                        g_SkyMipCount) * g_SkyIntensity
                        #if defined(GI_ENVIRONMENT_SPECULAR) && !defined(DEFERRED_GI_LIGHT)
                            * giEnvironmentSpecularFactor(wpos)
                        #endif
                        * (1.0 - environmentReflectionCoverage) * computeSpecularAO(clamp(surface.ao.r, 0.0, 1.0),
                        surface.roughness, surface.NdotV)
                        #ifdef GI_FORWARD_SPECULAR_OCCLUSION
                            * giSpecularWeight
                        #endif
                        #ifdef GI_CAPTURE_SKY
                            * skyHemisphere
                        #endif
                        ;
                #if !defined(TERRAIN_DISABLE_SKY_OCCLUSION) && (defined(FORWARD_SDF_GI) || defined(DEFERRED_SDF_GI))
                    skySpecular *= sdfGiSkyReflection;
                    sdfGiSkySpecular = skySpecular;
                #endif
                surface.envLightContribution += skySpecular;
            }
        #endif

    #ifdef TERRAIN_FIRST_PASS
    }
    #endif

    #ifdef GI_DEFERRED_SPECULAR_PAYLOAD
        // Only the built-in PBR decoder owns this alternate receiver layout.
        bool deferredSpecularReceiver = m_DeferredShadingId == 2;
        vec3 deferredEnvironmentSpecular = surface.envLightContribution;
    #endif

    // Put it all together
    gl_FragColor.rgb = vec3(0.0);
    gl_FragColor.rgb += surface.bakedLightContribution;
    gl_FragColor.rgb += surface.directLightContribution;
    #ifdef GI_DEFERRED_SPECULAR_PAYLOAD
        if (!deferredSpecularReceiver) {
            gl_FragColor.rgb += surface.envLightContribution;
        }
    #else
        gl_FragColor.rgb += surface.envLightContribution;
    #endif
    gl_FragColor.rgb += surface.emission;
    gl_FragColor.a = surface.alpha;  
    
    #ifdef USE_FOG
        gl_FragColor = MaterialFog_calculateFogColor(vec4(gl_FragColor));
    #endif
    
   //outputs the final value of the selected layer as a color for debug purposes. 
    #ifdef DEBUG_VALUES_MODE
        gl_FragColor = PBRLightingUtils_getColorOutputForDebugMode(m_DebugValuesMode, vec4(gl_FragColor.rgba), surface);
    #endif      
    #ifdef DEFERRED_GBUFFER
        // Upstream specular AA depends only on normal derivatives. Filter here,
        // before storing the normal, so deferred lighting keeps geometry derivatives.
        float deferredRoughness = surface.roughness;
        #ifdef SPECULAR_AA
            float sigma = 1.0;
            float kappa = 0.18;
            #ifdef SPECULAR_AA_SCREEN_SPACE_VARIANCE
                sigma = m_SpecularAASigma;
            #endif
            #ifdef SPECULAR_AA_THRESHOLD
                kappa = m_SpecularAAKappa;
            #endif
            deferredRoughness = sqrt(Specular_Anti_Aliasing(surface.normal, vec3(0.0),
                    surface.roughness * surface.roughness, sigma, kappa));
        #endif
        float transmission = 1.0;
        #ifdef USE_FOG
            #ifdef FOG_LINEAR
                transmission *= clamp((m_LinearFog.y - fogDistance) / (m_LinearFog.y - m_LinearFog.x), 0.0, 1.0);
            #endif
            #ifdef FOG_EXP
                transmission *= clamp(exp(-fogDistance * m_ExpFog), 0.0, 1.0);
            #endif
            #ifdef FOG_EXPSQ
                transmission *= clamp(exp(-pow(fogDistance * m_ExpSqFog, 2.0)), 0.0, 1.0);
            #endif
        #endif
        int model = m_DeferredShadingId;
        #ifdef DEBUG_VALUES_MODE
            model = 3;
        #endif
        #ifdef DEFERRED_GI_LIGHT
            #ifdef ENVIRONMENT_LIGHTING
                bool deferredSky = g_EnvironmentData.z > 0.5;
            #else
                bool deferredSky = false;
            #endif
            setDeferredGiReceiver(wpos, surface.normal, surface.geometryNormal,
                    surface.diffuseColor * clamp(surface.ao.r, 0.0, 1.0) * transmission, deferredSky);
            #ifdef GI_DEFERRED_SPECULAR_PAYLOAD
                if (deferredSpecularReceiver) {
                    // Local probes and the uncovered sky share the deferred GI gain.
                    deferredGiReceiver.rgb = deferredEnvironmentSpecular * transmission;
                }
            #endif
        #endif
        // Terrain PBR decoder: record4 holds fog transmission, sun exposure, and flag 1.
        writeDeferredSurface(surface.diffuseColor, surface.normal, deferredRoughness,
                surface.fZero, gl_FragColor.rgb, surface.alpha,
                vec3(transmission, surface.exposure, 0.0), 1.0, model);
        #if defined(BAKED_DIRECT_LIGHTMAP) && defined(STATIC_PROBE_LIGHTMAP)
            outGBuffer4.b = bakedCoverage.x;
        #endif
        #ifdef DEFERRED_SDF_GI
            // PbrModel consumes diffuse AO, dynamic receiver and optional sky.
            outGBuffer4.b = clamp(surface.ao.r, 0.0, 1.0);
            outGBuffer4.a = 3.0;
            #if defined(ENVIRONMENT_LIGHTING) && !defined(TERRAIN_DISABLE_SKY_OCCLUSION)
                if (g_EnvironmentData.z > 0.5) {
                    outGBuffer4.a = 7.0;
                    outGBuffer2.a = sdfGiPackSky(sdfGiSkySpecular * transmission, gl_FragColor.rgb);
                }
            #endif
        #endif
        #ifdef GI_DEFERRED_SPECULAR_PAYLOAD
            if (deferredSpecularReceiver) {
                // PBR-only, enabled live-GI receiver layout: .b is diffuse AO,
                // .a is negative unfiltered roughness (-2 encodes exact zero).
                // The decoder restores flag 1 and zero baked coverage. Other
                // surfaces retain their original modifier/coverage contract.
                outGBuffer4.b = clamp(surface.ao.r, 0.0, 1.0);
                outGBuffer4.a = surface.roughness > 0.0 ? -surface.roughness : -2.0;
            }
        #endif
    #endif
}
