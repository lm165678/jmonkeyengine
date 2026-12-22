#import "Common/ShaderLib/GLSLCompat.glsllib"
uniform mat4 g_WorldViewProjectionMatrix;

uniform mat4 g_WorldMatrix;
#import "Common/MatDefs/Terrain/Modular/TerrainIndirect.vert.glsllib"

attribute vec3 inPosition;
attribute vec3 inNormal;
attribute vec2 inTexCoord;

varying vec2 texCoord;

#ifdef TRI_PLANAR_MAPPING
  varying vec4 vVertex;
  varying vec3 vNormal;
#endif

#ifdef SDF_TRIANGLE_COLOR
    #import "Common/MatDefs/Terrain/Modular/RayFluxTriangle.vert.glsllib"
#endif

void terrainVertex(vec3 inPosition, vec3 inNormal, vec2 inTexCoord, vec4 inTangent) {
    terrainIndirectVertex(inPosition, inNormal);
    gl_Position = g_WorldViewProjectionMatrix * vec4(inPosition, 1.0);
    texCoord = inTexCoord;

#ifdef TRI_PLANAR_MAPPING
    vVertex = vec4(inPosition,0.0);
    vNormal = inNormal;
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
