#import "Common/ShaderLib/GLSLCompat.glsllib"
uniform float m_tilingFactor;
uniform mat4 g_WorldViewProjectionMatrix;
uniform mat4 g_WorldMatrix;
uniform mat3 g_NormalMatrix;

uniform float m_terrainSize;

attribute vec4 inTexCoord;
attribute vec3 inNormal;
#import "Common/MatDefs/Terrain/Modular/TerrainIndirect.vert.glsllib"

attribute vec3 inPosition;

varying vec3 normal;
varying vec4 position;

#ifdef SDF_TRIANGLE_COLOR
    #import "Common/MatDefs/Terrain/Modular/RayFluxTriangle.vert.glsllib"
#endif

void terrainVertex(vec3 inPosition, vec3 inNormal, vec2 inTexCoord, vec4 inTangent) {
    terrainIndirectVertex(inPosition, inNormal);
 	normal = normalize(inNormal);
 	position = g_WorldMatrix * vec4(inPosition, 0.0);
    gl_Position = g_WorldViewProjectionMatrix * vec4(inPosition, 1);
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
        terrainVertex(inPosition, inNormal, vec2(0.0), vec4(0.0));
    #endif
}


