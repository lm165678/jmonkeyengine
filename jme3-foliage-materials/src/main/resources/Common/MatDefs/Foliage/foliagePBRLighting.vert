// Independent foliage entry point; shared PBR/GI libraries are unchanged.
#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/Instancing.glsllib"
#import "Common/ShaderLib/Skinning.glsllib"
#import "Common/ShaderLib/MorphAnim.glsllib"

uniform vec4 m_BaseColor;
uniform vec3 g_CameraPosition;
#define FOLIAGE_CAMERA_DECLARED

uniform vec4 g_AmbientLightColor;
varying vec2 texCoord;

#ifdef SEPARATE_TEXCOORD
   varying vec2 texCoord2;
   attribute vec2 inTexCoord2;
#endif

varying vec4 Color;

attribute vec3 inPosition;
attribute vec2 inTexCoord;
attribute vec3 inNormal;

#if defined(USE_VERTEX_COLORS_AS_SUN_INTENSITY)
    varying vec4 vertColors;
#endif

varying vec3 wNormal;
varying vec3 wPosition;

varying vec3 lPosition;

attribute vec4 inTangent;
varying vec4 wTangent;

#ifdef USE_FOG
    varying float fogDistance;

#endif

#import "Common/MatDefs/Foliage/FoliageTemporal.glsllib"

#ifdef STATIC_PROBE_LIGHTMAP
    #ifndef SEPARATE_TEXCOORD
        attribute vec2 inTexCoord2;
    #endif
    varying vec2 probeLightmapUv;
#endif
#import "Common/MatDefs/Foliage/FoliageWind.glsllib"
void main(){
    #ifdef STATIC_PROBE_LIGHTMAP
        probeLightmapUv = inTexCoord2;
    #endif

    vec4 modelSpacePos = vec4(inPosition, 1.0);
    vec3 modelSpaceNorm = inNormal;
    vec3 modelSpaceTan  = inTangent.xyz;

    lPosition = modelSpacePos.xyz;


    #ifdef USE_VERTEX_COLORS_AS_SUN_INTENSITY
        vertColors = inColor;
    #endif


    #ifdef NUM_MORPH_TARGETS
         #if defined(NORMALMAP) && !defined(VERTEX_LIGHTING)
            Morph_Compute(modelSpacePos, modelSpaceNorm, modelSpaceTan);
         #else
            Morph_Compute(modelSpacePos, modelSpaceNorm);
         #endif
    #endif

    #ifdef NUM_BONES
         #if defined(NORMALMAP) && !defined(VERTEX_LIGHTING)
         Skinning_Compute(modelSpacePos, modelSpaceNorm, modelSpaceTan);
         #else
         Skinning_Compute(modelSpacePos, modelSpaceNorm);
         #endif
    #endif

    #ifdef TEMPORAL_VELOCITY
        vec4 foliageBasePosition = modelSpacePos;
    #endif
    foliageApply(modelSpacePos, inTexCoord.xy);
    gl_Position = TransformWorldViewProjection(modelSpacePos);
    #ifdef TEMPORAL_VELOCITY
        foliageTemporalPosition(foliageBasePosition, inTexCoord.xy);
    #endif
    texCoord = inTexCoord;
    #ifdef SEPARATE_TEXCOORD
       texCoord2 = inTexCoord2;
    #endif

    wPosition = TransformWorld(modelSpacePos).xyz;
    wNormal  = TransformWorldNormal(modelSpaceNorm);

    wTangent = vec4(TransformWorldNormal(modelSpaceTan),inTangent.w);
#ifdef BILLBOARD_CARD
    wTangent = vec4(cardRight(g_ViewProjectionMatrix), inTangent.w);
    wNormal = cardNormal(g_ViewProjectionMatrix);
#endif

    Color = m_BaseColor;

    #ifdef VERTEX_COLOR
        Color *= inColor;
    #endif

    #ifdef USE_FOG
        fogDistance = distance(g_CameraPosition, (TransformWorld(modelSpacePos)).xyz);
    #endif

}
