#import "Common/ShaderLib/SceneDepthTests.glsllib"
#import "Common/ShaderLib/VirtualTexture.glsllib"
#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/GI/ProbeSampling.glsllib"
#ifdef GI_PROBES
varying vec3 giWorldPosition;
varying vec3 giWorldNormal;
#endif
#import "Common/ShaderLib/DeferredSurface.glsllib"
#import "Common/ShaderLib/SurfaceCapture.glsllib"
#import "Common/ShaderLib/TransparentVolumetricFog.glsllib"

#ifdef VOLUMETRIC_FOG_BLEND
varying float fogViewDepth;
#endif

#if defined(HAS_GLOWMAP) || defined(HAS_COLORMAP) || (defined(HAS_LIGHTMAP) && !defined(SEPARATE_TEXCOORD))
    #define NEED_TEXCOORD1
#endif

#if defined(DISCARD_ALPHA)
    uniform float m_AlphaDiscardThreshold;
#endif

uniform vec4 m_Color;
uniform sampler2D m_ColorMap;
uniform sampler2D m_LightMap;

#ifdef DESATURATION
    uniform float m_DesaturationValue;
#endif

#ifdef HSV_OFFSET
    #import "Common/ShaderLib/HSVUtils.glsllib"
    uniform vec3 m_HSVOffset;
#endif

varying vec2 texCoord1;
varying vec2 texCoord2;

varying vec4 vertColor;
#ifdef SURFACE_CAPTURE
varying vec3 capturePosition;
#endif

#import "Common/ShaderLib/TemporalFragment.glsllib"

void main(){
    #ifdef TEMPORAL_VELOCITY
        outTemporalVelocity = temporalMotion();
    #endif
    vec4 color = vec4(1.0);

    #ifdef HAS_COLORMAP
        #if defined(VT_ENABLED) && defined(VT_ColorMap)
            color *= vtColor(m_ColorMap, texCoord1, m_VtColorMap);
        #else
            color *= texture2D(m_ColorMap, texCoord1);
        #endif
    #endif

    #ifdef HAS_VERTEXCOLOR
        color *= vertColor;
    #endif

    #ifdef HAS_COLOR
        color *= m_Color;
    #endif

    #if defined(HAS_LIGHTMAP) && !defined(SURFACE_CAPTURE)
        #ifdef SEPARATE_TEXCOORD
            #if defined(VT_ENABLED) && defined(VT_LightMap)
                color.rgb *= vtLookup(m_LightMap, texCoord2, m_VtLightMap).rgb;
            #else
                color.rgb *= texture2D(m_LightMap, texCoord2).rgb;
            #endif
        #else
            #if defined(VT_ENABLED) && defined(VT_LightMap)
                color.rgb *= vtLookup(m_LightMap, texCoord1, m_VtLightMap).rgb;
            #else
                color.rgb *= texture2D(m_LightMap, texCoord1).rgb;
            #endif
        #endif
    #endif

    #if defined(DISCARD_ALPHA)
        if(color.a < m_AlphaDiscardThreshold){
           discard;
        }
    #endif

    #ifdef HSV_OFFSET
        color.rgb = alterColorWithHsvOffset(color.rgb, m_HSVOffset);
    #endif

    #ifdef DESATURATION
        vec3 gray = vec3(dot(vec3(0.2126,0.7152,0.0722), color.rgb));
        color.rgb = vec3(mix(color.rgb, gray, m_DesaturationValue));
    #endif

    #ifdef SURFACE_CAPTURE
        vec3 captureNormal = cross(dFdx(capturePosition), dFdy(capturePosition));
        // Unshaded is explicitly treated as emissive, never as diffuse reflectance.
        writeSurfaceAttributes(vec3(0.0), captureNormal, color.rgb);
        return;
    #endif
    #if defined(GI_PROBES) && !defined(DEFERRED_GI_LIGHT)
        // Explicit additive receiver mode preserves the original unlit base.
        if (!m_GiBakeBounce) {
            color.rgb += color.rgb * giSampleIrradiance(giWorldPosition, normalize(giWorldNormal)) / 3.14159265359;
        }
    #endif
    #ifdef VOLUMETRIC_FOG_BLEND
        color.rgb = fogTransparentSurface(color, fogViewDepth, true);
    #endif
    gl_FragColor = color;
    #ifdef DEFERRED_GBUFFER
    vec3 deferredNormal = vec3(0.0, 0.0, 1.0);
    #ifdef DEFERRED_GI_LIGHT
        deferredNormal = normalize(giWorldNormal);
        setDeferredGiReceiver(giWorldPosition, deferredNormal, deferredNormal, color.rgb, false);
    #endif
    writeDeferredSurface(color.rgb,deferredNormal,1.0,vec3(0.0),
                         color.rgb,color.a,vec3(0.0),0.0,m_DeferredShadingId);
    #endif
}
