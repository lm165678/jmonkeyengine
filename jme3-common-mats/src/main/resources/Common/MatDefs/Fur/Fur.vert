#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/Instancing.glsllib"
#import "Common/ShaderLib/Skinning.glsllib"
#import "Common/ShaderLib/MorphAnim.glsllib"

uniform vec4 m_BaseColor;
uniform float m_FurLength;
uniform vec3 m_FurDirection;
// x = height, y = -1 for shells, +1 for fins and 0 for an unlayered mesh.
attribute vec2 inTexCoord8;
varying vec2 furLayer;
#ifdef FUR_NORMAL_PASS
    varying vec3 furViewNormal;
#endif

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

#if defined (VERTEX_COLOR) || defined(USE_VERTEX_COLORS_AS_SUN_INTENSITY) || defined(DEPTH_VERTEX_COLOR)
    attribute vec4 inColor;
#endif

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
    uniform vec3 g_CameraPosition;
#endif

#import "Common/ShaderLib/TemporalVertex.glsllib"

#ifdef STATIC_PROBE_LIGHTMAP
    #ifndef SEPARATE_TEXCOORD
        attribute vec2 inTexCoord2;
    #endif
    varying vec2 probeLightmapUv;
#endif
void main() {
    #if defined(SDF_VOXELIZATION) || defined(SURFACE_CAPTURE)
        // Only the support surface contributes to the GI proxy. Avoid
        // rasterizing coincident layers into the same voxel or card.
        if (inTexCoord8.x > 0.0 || inTexCoord8.y > 0.5) {
            gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
            return;
        }
    #endif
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

    // Skin the support first. Both shell instances and the two rows of a
    // fin use the same weights, then extrude along the posed normal.
    #ifdef NUM_BONES
        #if defined(NORMALMAP) && !defined(VERTEX_LIGHTING)
            Skinning_Compute(modelSpacePos, modelSpaceNorm, modelSpaceTan);
        #else
            Skinning_Compute(modelSpacePos, modelSpaceNorm);
        #endif
    #endif

    furLayer = inTexCoord8;
    float height = furLayer.x;
    vec3 n = modelSpaceNorm / max(length(modelSpaceNorm), 1e-6);
    vec3 bend = m_FurDirection - n * dot(n, m_FurDirection);
    modelSpacePos.xyz += max(m_FurLength, 0.0) * height * (n + height * bend);
    gl_Position = TransformWorldViewProjection(modelSpacePos);
    #ifdef FUR_NORMAL_PASS
        furViewNormal = TransformNormal(modelSpaceNorm);
    #endif
    #ifdef TEMPORAL_VELOCITY
        temporalPosition(modelSpacePos);
    #endif
    texCoord = inTexCoord;
    #ifdef SEPARATE_TEXCOORD
       texCoord2 = inTexCoord2;
    #endif

    wPosition = TransformWorld(modelSpacePos).xyz;
    wNormal  = TransformWorldNormal(modelSpaceNorm);

    wTangent = vec4(TransformWorldNormal(modelSpaceTan),inTangent.w);

    Color = m_BaseColor;

    #if defined(VERTEX_COLOR) || defined(DEPTH_VERTEX_COLOR)
        Color *= inColor;
    #endif

    #ifdef USE_FOG
        fogDistance = distance(g_CameraPosition, (TransformWorld(modelSpacePos)).xyz);
    #endif

}
