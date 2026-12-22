#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/Instancing.glsllib"

attribute vec3 inPosition;
attribute vec3 inNormal;
attribute vec2 inTexCoord;
#ifdef STATIC_PROBE_LIGHTMAP
    attribute vec2 inTexCoord2;
    varying vec2 probeLightmapUv;
#endif

varying vec2 texCoord;
varying vec3 wPosition;
varying vec3 wNormal;
varying vec3 lPosition;

uniform vec4 g_AmbientLightColor;

#ifdef USE_FOG
    varying float fogDistance;
    uniform vec3 g_CameraPosition;
#endif

#ifdef SDF_TRIANGLE_COLOR
    #import "Common/MatDefs/Terrain/Modular/RayFluxTriangle.vert.glsllib"
#endif

void terrainVertex(vec3 inPosition, vec3 inNormal, vec2 inTexCoord, vec4 inTangent) {
    vec4 modelSpacePos = vec4(inPosition, 1.0);

    gl_Position = TransformWorldViewProjection(modelSpacePos);

    texCoord = inTexCoord;
    #ifdef STATIC_PROBE_LIGHTMAP
        probeLightmapUv = inTexCoord2;
    #endif

    wPosition = (g_WorldMatrix * vec4(inPosition, 1.0)).xyz;    
    
    wNormal  = normalize(TransformWorldNormal(inNormal));
    
    lPosition = modelSpacePos.xyz;     
    
    #ifdef USE_FOG
        fogDistance = distance(g_CameraPosition, (g_WorldMatrix * modelSpacePos).xyz);
    #endif
    
}

#import "Common/ShaderLib/TemporalVertex.glsllib"
void main() {
    #ifdef TEMPORAL_VELOCITY
        temporalPosition(vec4(inPosition, 1.0));
    #endif
    #ifdef SDF_TRIANGLE_COLOR
        vec3 positionInput;
        vec3 normalInput;
        vec2 uvInput;
        vec4 tangentInput;
        vec4 clip = terrainCentroid(positionInput, normalInput, uvInput, tangentInput);
        terrainVertex(positionInput, normalInput, uvInput, tangentInput);
        gl_Position = clip;
    #else
        terrainVertex(inPosition, inNormal, inTexCoord, vec4(0.0));
    #endif
}
