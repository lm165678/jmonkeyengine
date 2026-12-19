#if defined(VT_ENABLED) && !defined(DISCARD_ALPHA) && !defined(VT_MASKED)
    #define VT_EARLY_OPAQUE
#endif
#import "Common/ShaderLib/SceneDepthTests.glsllib"
#import "Common/ShaderLib/VirtualTexture.glsllib"
#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/ManagedShadows.glsllib"
#import "Common/ShaderLib/GI/ProbeSampling.glsllib"
#import "Common/ShaderLib/EnvironmentLighting.glsllib"
#import "Common/ShaderLib/GI/SdfGi.glsllib"
#import "Common/ShaderLib/DeferredSurface.glsllib"
#import "Common/ShaderLib/SurfaceCapture.glsllib"
#import "Common/ShaderLib/TransparentVolumetricFog.glsllib"

#ifdef VOLUMETRIC_FOG_BLEND
uniform vec4 g_VolumetricFogViewDepth;
#endif

// enable apis and import PBRLightingUtils
#define ENABLE_PBRLightingUtils_getWorldPosition 1
//#define ENABLE_PBRLightingUtils_getLocalPosition 1
#define ENABLE_PBRLightingUtils_getWorldNormal 1
#define ENABLE_PBRLightingUtils_getWorldTangent 1
#define ENABLE_PBRLightingUtils_getTexCoord 1
#define ENABLE_PBRLightingUtils_readPBRSurface 1
#define ENABLE_PBRLightingUtils_computeDirectLightContribution 1
#define ENABLE_PBRLightingUtils_computeProbesContribution 1

#import "Common/ShaderLib/module/pbrlighting/PBRLightingUtils.glsllib"
#import "Common/ShaderLib/Deferred/PbrIndirect.glsllib"
#import "Common/ShaderLib/GI/SpecularOcclusion.glsllib"

#ifdef DEBUG_VALUES_MODE
    uniform int m_DebugValuesMode;
#endif

uniform vec4 g_LightData[NB_LIGHTS];
uniform vec4 g_ShadowIndices[NB_LIGHTS];
uniform int g_LightCount;
uniform bool g_IsFirstLightPass;
uniform vec3 g_CameraPosition;

#if defined(BAKED_DIRECT_LIGHTMAP) && defined(STATIC_PROBE_LIGHTMAP)
    uniform sampler2D m_GiBakedDirect;
    uniform vec4 g_BakedDirectIndices;
    uniform vec2 g_BakedDirectLayout;
    uniform vec4 g_BakedDirectDirections[4];

    vec4 readBakedDirect(int band) {
        float size = 1.0 / g_BakedDirectLayout.x;
        float inset = g_BakedDirectLayout.y;
        vec2 uv = vec2(probeLightmapUv.x, float(band) * size
                + clamp(probeLightmapUv.y * size, inset, size - inset));
        return texture2D(m_GiBakedDirect, uv);
    }
#endif

#ifdef USE_FOG
    #import "Common/ShaderLib/MaterialFog.glsllib"
#endif

#import "Common/ShaderLib/TemporalFragment.glsllib"

#import "Common/ShaderLib/ForwardScreen.glsllib"

void main(){
    #ifdef TEMPORAL_VELOCITY
        outTemporalVelocity = temporalMotion();
    #endif
    vec3 wpos = PBRLightingUtils_getWorldPosition();
    vec3 worldViewDir = normalize(g_CameraPosition - wpos);
    
    // Create a blank PBRSurface.
    PBRSurface surface = PBRLightingUtils_createPBRSurface(worldViewDir);
    
    // Read surface data from standard PBR matParams. (note: matParams are declared in 'PBRLighting.j3md' and initialized as uniforms in 'PBRLightingUtils.glsllib')
    PBRLightingUtils_readPBRSurface(surface);          

    //Calculate necessary variables from pbr surface prior to applying lighting. Ensure all texture/param reading and blending occurrs prior to this being called!
    PBRLightingUtils_calculatePreLightingValues(surface);
    
    // Capture uses the latest material evaluation, without direct or probe lighting.
    #ifdef SURFACE_CAPTURE
        writeSurfaceAttributes(surface.diffuseColor, surface.normal, surface.emission);
        return;
    #endif

    #if defined(BAKED_DIRECT_LIGHTMAP) && defined(STATIC_PROBE_LIGHTMAP)
        // The saved diffuse contribution is independent of runtime light-list membership.
        // Cache coverage here for the first batch so each band only needs one sample.
        vec4 bakedCoverage = vec4(0.0);
        if (g_IsFirstLightPass && g_ShadowReceive) {
            #ifdef DEFERRED_GBUFFER
            {
                const int band = 0;
            #else
            for (int band = 0; band < 4; band++) {
                if (float(band) >= g_BakedDirectLayout.x) {
                    break;
                }
            #endif
                vec4 direction = g_BakedDirectDirections[band];
                if (direction.w > 0.0) {
                    vec4 baked = readBakedDirect(band);
                    bakedCoverage[band] = clamp(baked.a, 0.0, 1.0);
                    // Version one stored diffuse with the normal already applied.
                    float normalResponse = direction.w > 1.5 ? max(dot(surface.normal, direction.xyz), 0.0) : 1.0;
                    vec3 diffuse = baked.rgb * surface.diffuseColor * (vec3(1.0) - surface.fZero)
                            * normalResponse;
                    #if defined(EXPOSUREMAP) || defined(STATIC_SUN_INTENSITY) || defined(USE_VERTEX_COLORS_AS_SUN_INTENSITY) || defined(STATIC_SUN_EXPOSURE) || defined(USE_VERTEX_COLORS_AS_SUN_EXPOSURE)
                        diffuse *= surface.exposure;
                    #endif
                    // A moving caster can only attenuate existing baked irradiance.
                    if (any(notEqual(diffuse, vec3(0.0)))) {
                        surface.directLightContribution += diffuse * managedDynamicShadow(
                                g_BakedDirectIndices[band], wpos, surface.geometryNormal, true);
                    }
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
        float shadowIndex = g_ShadowIndices[i / 3].x;
        #if defined(BAKED_DIRECT_LIGHTMAP) && defined(STATIC_PROBE_LIGHTMAP)
            float diffuseWeight = 1.0;
            int band = int(g_ShadowIndices[i / 3].y) - 1;
            if (g_ShadowReceive && band >= 0 && g_BakedDirectDirections[band].w > 0.0) {
                // Bilinear filtering against empty texels yields premultiplied coverage.
                // Retain live diffuse only for the uncovered portion, and keep specular.
                diffuseWeight -= g_IsFirstLightPass ? bakedCoverage[band] : clamp(readBakedDirect(band).a, 0.0, 1.0);
            }
        #endif
        lightData0.rgb *= managedShadow(shadowIndex, wpos, surface.normal, g_ShadowReceive);
        vec4 lightData1 = g_LightData[i+1];
        #if defined(FORWARD_SCREEN) && FORWARD_SCREEN >= 4
            if (g_ShadowReceive && g_ShadowIndices[i / 3].z > 0.5) {
                bool directional = lightData0.w < 0.5;
                lightData0.rgb *= forwardContact(wpos, surface.normal,
                        directional ? -lightData1.xyz : lightData1.xyz - wpos, directional);
            }
        #endif
#ifdef SDFGI_DIRECTIONAL_SHADOWS
        if (lightData0.w < 0.5 && g_ShadowReceive) {
            lightData0.rgb *= sdfGiContact(wpos - g_CameraPosition, surface.normal, -lightData1.xyz);
        }
#endif
        vec4 lightData2 = g_LightData[i+2];    
        PBRLightingUtils_computeDirectLightContribution(
          lightData0, lightData1, lightData2,
          #if defined(BAKED_DIRECT_LIGHTMAP) && defined(STATIC_PROBE_LIGHTMAP)
              diffuseWeight,
          #endif
          surface
        );
    }


    #endif

    prepareDeferredPbrIndirect(surface);

    vec3 volumeIrradiance = vec3(0.0);
    #if defined(FORWARD_SDF_GI)
        vec3 dynamicDiffuse = sdfGiForward(wpos - g_CameraPosition, surface.normal,
                surface.diffuseColor * surface.ao.r, g_IsFirstLightPass);
        if (m_SdfGiDebug != 0) {
            gl_FragColor = vec4(dynamicDiffuse, surface.alpha);
            return;
        }
    #elif (defined(GI_PROBES) || defined(STATIC_PROBE_LIGHTMAP)) && !defined(DEFERRED_GI_LIGHT) && !defined(DEFERRED_SDF_GI)
        volumeIrradiance = giSampleIrradiance(wpos, surface.normal, surface.geometryNormal);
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
    // Calculate env probes
    PBRLightingUtils_computeProbesContribution(surface);
    #ifdef GI_FORWARD_SPECULAR_OCCLUSION
        // The local reflection binding supplies zero diffuse SH.
        surface.envLightContribution *= giSpecularWeight;
    #endif
    #if defined(SCREEN_REFLECTION) || defined(FORWARD_SCREEN)
        vec3 screenEnvironment = surface.envLightContribution;
    #endif
    #ifdef ENVIRONMENT_LIGHTING
        #ifdef GI_CAPTURE_SKY
            float skyHemisphere;
            vec3 skyMask = giCaptureSkyMask(wpos, surface.geometryNormal, surface.normal, skyHemisphere);
        #endif
        #if !defined(DEFERRED_GI_LIGHT) && !defined(DEFERRED_SDF_GI) && !defined(FORWARD_SDF_GI)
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
            #if defined(FORWARD_SDF_GI) || defined(DEFERRED_SDF_GI)
                skySpecular *= sdfGiSkyReflection;
                sdfGiSkySpecular = skySpecular;
            #endif
            surface.envLightContribution += skySpecular;
            #if defined(SCREEN_REFLECTION) || defined(FORWARD_SCREEN)
                screenEnvironment += skySpecular;
            #endif
        }
    #endif

    #ifdef GI_DEFERRED_SPECULAR_PAYLOAD
        // Only the built-in PBR decoder owns this alternate receiver layout.
        bool deferredSpecularReceiver = m_DeferredShadingId == 2;
        vec3 deferredEnvironmentSpecular = surface.envLightContribution;
    #endif

    // Put it all together
    gl_FragColor.rgb = surface.directLightContribution;
    // Additional passes accumulate only their batch of direct lights.
    if (g_IsFirstLightPass) {
        gl_FragColor.rgb += surface.bakedLightContribution;
        #if defined(FORWARD_SDF_GI)
            gl_FragColor.rgb += dynamicDiffuse;
        #elif defined(GI_PROBES) || defined(STATIC_PROBE_LIGHTMAP)
            gl_FragColor.rgb += shLambertResponse(volumeIrradiance, surface.diffuseColor, surface.ao.r);
        #endif
        #ifdef GI_DEFERRED_SPECULAR_PAYLOAD
            if (!deferredSpecularReceiver) {
                gl_FragColor.rgb += surface.envLightContribution;
            }
        #else
            gl_FragColor.rgb += surface.envLightContribution;
        #endif
        #ifdef FORWARD_SCREEN
            #if (FORWARD_SCREEN & 1) != 0
                gl_FragColor.rgb += forwardBounce(wpos, surface.normal) * surface.diffuseColor * surface.ao.r;
            #endif
            #if (FORWARD_SCREEN & 2) != 0
                float grazing = pow(1.0 - clamp(surface.NdotV, 0.0, 1.0), 5.0);
                gl_FragColor.rgb += forwardReflection(wpos, surface.normal, surface.roughness,
                        mix(surface.fZero, vec3(1.0), grazing), screenEnvironment);
            #endif
        #endif
        gl_FragColor.rgb += surface.emission;
    }
    gl_FragColor.a = surface.alpha;    

    #ifdef USE_FOG
        gl_FragColor = MaterialFog_calculateFogColor(vec4(gl_FragColor));
    #endif
    #ifdef VOLUMETRIC_FOG_BLEND
        float fogDepth = dot(g_VolumetricFogViewDepth, vec4(wPosition, 1.0));
        gl_FragColor.rgb = fogTransparentSurface(gl_FragColor, fogDepth, g_IsFirstLightPass);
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
        #ifdef SCREEN_REFLECTION
            outScreenEnvironment = vec4(screenEnvironment * transmission, transmission);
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
        // PBR decoder: record4 holds fog transmission, sun exposure, and flag 1.
        writeDeferredSurface(surface.diffuseColor, surface.normal, deferredRoughness,
                surface.fZero, gl_FragColor.rgb, surface.alpha,
                vec3(transmission, surface.exposure, 0.0), 1.0, model);
        #ifdef DEFERRED_SDF_GI
            // PBR-only: bit 1 selects dynamic GI, bit 2 requests this batch's
            // sky. The blue channel carries diffuse AO instead of baked coverage.
            outGBuffer4.b = clamp(surface.ao.r, 0.0, 1.0);
            outGBuffer4.a = 3.0;
            #ifdef ENVIRONMENT_LIGHTING
                if (g_EnvironmentData.z > 0.5) {
                    outGBuffer4.a = 7.0;
                    // This receiver owns record2.a. Local IBL and emission
                    // must not be darkened with the distant sky.
                    outGBuffer2.a = sdfGiPackSky(sdfGiSkySpecular * transmission, gl_FragColor.rgb);
                }
            #endif
        #endif
        #if defined(BAKED_DIRECT_LIGHTMAP) && defined(STATIC_PROBE_LIGHTMAP)
            // The batch identifies the light. Keep the original fog/exposure flags in alpha.
            outGBuffer4.b = bakedCoverage.x;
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
