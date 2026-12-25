#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/Instancing.glsllib"
#import "Common/ShaderLib/Skinning.glsllib"
#import "Common/ShaderLib/MorphAnim.glsllib"
#import "Common/MatDefs/Fur/FurDeformation.glsllib"

attribute vec3 inPosition;
attribute vec3 inNormal;
attribute vec2 inTexCoord;
varying vec2 texCoord;
#ifdef DEPTH_MASK
    uniform vec4 m_BaseColor;
    varying float maskAlpha;
    #ifdef DEPTH_VERTEX_COLOR
        attribute vec4 inColor;
    #endif
#endif
#ifdef FUR_NORMAL_PASS
    varying vec3 furViewNormal;
#endif

void main() {
    vec4 position = vec4(inPosition, 1.0);
    vec3 normal = inNormal;
    #ifdef NUM_MORPH_TARGETS
        Morph_Compute(position, normal);
    #endif
    #ifdef NUM_BONES
        Skinning_Compute(position, normal);
    #endif
    position.xyz += furOffset(normal);
    gl_Position = TransformWorldViewProjection(position);
    texCoord = inTexCoord;
    #ifdef DEPTH_MASK
        maskAlpha = m_BaseColor.a;
        #ifdef DEPTH_VERTEX_COLOR
            maskAlpha *= inColor.a;
        #endif
    #endif
    #ifdef FUR_NORMAL_PASS
        furViewNormal = TransformNormal(normal);
    #endif
}
