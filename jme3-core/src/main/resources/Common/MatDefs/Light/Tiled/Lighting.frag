#define textureCubeLod textureLod
#define textureCube texture
#define texture2D texture
#define mat3_sub mat3

#import "Common/ShaderLib/Deferred/GBuffer.glsllib"
#import "Common/ShaderLib/GI/ProbeSampling.glsllib"
#import "Common/ShaderLib/GI/SdfGi.glsllib"
#import "Common/ShaderLib/Deferred/LightList.glsllib"
#import "Common/ShaderLib/Deferred/ScreenGi.glsllib"
#import "Common/ShaderLib/Deferred/LightingModel.glsllib"
#import "Common/ShaderLib/Deferred/PbrModel.glsllib"
#import "Common/ShaderLib/GI/SdfGiDebug.glsllib"
#import "Common/ShaderLib/Deferred/UnshadedModel.glsllib"
#import "Common/ShaderLib/IrradianceSH.glsllib"
#import "Common/ShaderLib/GI/SpecularOcclusion.glsllib"

#ifdef DEFERRED_GI_LIGHT
uniform sampler2D m_DeferredGiReceivers;
uniform vec3 m_DeferredGiSky[9];
uniform float m_DeferredGiSkyIntensity;
#ifdef DEFERRED_GI_HALF
uniform sampler2D m_GiResolvedIrradiance;
uniform sampler2D m_GiResolvedSky;
uniform sampler2D m_GiReconstructionMask;
uniform sampler2D m_GiFallbackIrradiance;
uniform sampler2D m_GiFallbackSky;
#endif

vec3 evaluateDeferredProbeGi() {
    vec4 receiver = texelFetch(m_DeferredGiReceivers, getGBufferPixel(), 0);
    if (receiver.a == 0.0) {
        return vec3(0.0);
    }
    #ifdef DEFERRED_GI_HALF
    vec3 normal = normalize(getGBuffer1().xyz);
    vec3 irradiance;
    vec4 sky;
    if (texelFetch(m_GiReconstructionMask, getGBufferPixel(), 0).r > 0.5) {
        #if defined(GI_SPECULAR_OCCLUSION) || defined(GI_ENVIRONMENT_SPECULAR)
        vec4 indirect = texelFetch(m_GiFallbackIrradiance, getGBufferPixel(), 0);
        irradiance = indirect.rgb;
        giSpecularSupport = clamp(indirect.a, 0.0, 1.0);
        #else
        irradiance = texelFetch(m_GiFallbackIrradiance, getGBufferPixel(), 0).rgb;
        #endif
        sky = texelFetch(m_GiFallbackSky, getGBufferPixel(), 0);
    } else {
        #if defined(GI_SPECULAR_OCCLUSION) || defined(GI_ENVIRONMENT_SPECULAR)
        vec4 indirect = texelFetch(m_GiResolvedIrradiance, getGBufferPixel(), 0);
        irradiance = indirect.rgb;
        giSpecularSupport = clamp(indirect.a, 0.0, 1.0);
        #else
        irradiance = texelFetch(m_GiResolvedIrradiance, getGBufferPixel(), 0).rgb;
        #endif
        sky = texelFetch(m_GiResolvedSky, getGBufferPixel(), 0);
    }
    giSkyBentMoment = sky.xyz;
    giSkyDiffuseWeight = sky.w;
    #else
    float packedNormal = abs(receiver.a) - 1.0;
    vec2 octPlane = vec2(mod(packedNormal, 1024.0), floor(packedNormal / 1024.0));
    vec3 plane = giOctDecode(octPlane * (2.0 / 1023.0) - 1.0);
    vec3 normal = normalize(getGBuffer1().xyz);
    giReceiverCurvature = getGBuffer2().a;
    vec3 irradiance = giSampleIndirectOnPlane(getWorldPosition(), normal, plane).rgb;
    #endif
    if (receiver.a < 0.0) {
        irradiance += shNativeIrradiance(m_DeferredGiSky, giSkyDirection(normal))
                * (giSkyDiffuseWeight * m_DeferredGiSkyIntensity);
        #ifdef GI_ENVIRONMENT_SPECULAR
            if (deferredPhongSpecularPayload) {
                vec3 environment = receiver.rgb * giEnvironmentSpecularFactor(getWorldPosition());
                #ifdef SSGI_SPECULAR
                    screenEnvironment = environment;
                #endif
                return screenDiffuse(shLambertResponse(irradiance, deferredPhongDiffuseResponse, 1.0))
                        + environment;
            }
        #endif
    }
    #if defined(GI_SPECULAR_OCCLUSION) || defined(GI_ENVIRONMENT_SPECULAR)
        if (deferredPbrSpecularPayload) {
            float visibility = 1.0;
            #ifdef GI_SPECULAR_OCCLUSION
                visibility = giSpecularVisibility(irradiance, deferredPbrSpecularRoughness);
            #endif
            #ifdef GI_ENVIRONMENT_SPECULAR
                if (receiver.a < 0.0) {
                    visibility *= giEnvironmentSpecularFactor(getWorldPosition());
                }
            #endif
            #ifdef SSGI_SPECULAR
                screenEnvironment = receiver.rgb * visibility;
            #endif
            return screenDiffuse(shLambertResponse(irradiance, deferredPbrDiffuseResponse, 1.0))
                    + receiver.rgb * visibility;
        }
    #endif
    return screenDiffuse(shLambertResponse(irradiance, receiver.rgb, 1.0));
}
#endif

layout(location = 0) out vec4 outFragColor;
layout(location = 1) out vec4 outVelocity;
uniform sampler2D m_TemporalVelocity;
uniform bool m_TemporalOutput;

// Material-owned functions are inserted after the common access/light APIs.
// CUSTOM_MODEL_FUNCTIONS

// One model owns decoding its surface, evaluating lights and returning opacity.
// Only the shadingId header and depth attachment have shared meanings.
vec4 subfaceShading(int shadingId) {
    if (shadingId == SHADING_MODEL_LIGHTING) {
        return shadeLightingSurface();
    }
    if (shadingId == SHADING_MODEL_PBR) {
        return shadePbrSurface();
    }
    if (shadingId == SHADING_MODEL_UNSHADED) {
        return shadeUnshadedSurface();
    }
    // DeferredResources.assembleLightingSource replaces the marker below before
    // shader compilation, e.g. if (shadingId == 65535) {
    //     return deferredSurfaceModel65535();
    // }
    // ShadingModelRegistry renames each material's deferredSurfaceShading entry
    // to deferredSurfaceModel<ID>; the ID is also written during its GBuffer pass.
    // CUSTOM_MODEL_DISPATCH
    return vec4(0.0);
}

void main() {
    #ifdef DEFERRED_SDF_GI_PROBES
        vec3 probeColor;
        float probeDepth;
        if (sdfGiProbeOverlay(probeColor, probeDepth)) {
            outFragColor = vec4(probeColor, 1.0);
            outVelocity = vec4(0.0);
            gl_FragDepth = probeDepth;
            return;
        }
    #endif
    int shadingId = getShadingId();
    if (shadingId == SHADING_MODEL_BACKGROUND) {
        discard;
    }
    outFragColor = subfaceShading(shadingId);
    #ifdef DEFERRED_GI_LIGHT
        outFragColor.rgb += evaluateDeferredProbeGi();
    #endif
    #ifdef DEFERRED_SDF_GI
    if (m_SdfGiDebug == 0) {
    #endif
        #ifdef SSGI_DIFFUSE
            outFragColor.rgb += screenBounce;
        #endif
        #ifdef SSGI_SPECULAR
            if (shadingId == SHADING_MODEL_PBR || shadingId == SHADING_MODEL_LIGHTING) {
                screenReflect(getWorldPosition(), screenNormal, screenRoughness, screenResponse);
                outFragColor.rgb += screenCorrection;
            }
        #endif
    #ifdef DEFERRED_SDF_GI
    }
    #endif
    gl_FragDepth = getSurfaceDepth();
    outVelocity = m_TemporalOutput ? texelFetch(m_TemporalVelocity, ivec2(gl_FragCoord.xy), 0) : vec4(0.0);
}
