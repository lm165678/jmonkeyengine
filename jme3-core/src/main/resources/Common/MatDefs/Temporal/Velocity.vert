#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/Instancing.glsllib"
#import "Common/ShaderLib/Skinning.glsllib"
attribute vec3 inPosition;
#define TEMPORAL_VELOCITY
#ifdef NUM_BONES
    #define TEMPORAL_SKINNING
#endif
#import "Common/ShaderLib/TemporalVertex.glsllib"
attribute vec2 inTexCoord;
varying vec2 texCoord;
#ifdef VERTEX_COLOR
    attribute vec4 inColor;
    varying float vertexAlpha;
#endif
void main() {
    vec4 position = vec4(inPosition, 1.0);
    #ifdef NUM_BONES
        Skinning_Compute(position);
    #endif
    gl_Position = TransformWorldViewProjection(position);
    temporalPosition(position);
    texCoord = inTexCoord;
    #ifdef VERTEX_COLOR
        vertexAlpha = inColor.a;
    #endif
}
