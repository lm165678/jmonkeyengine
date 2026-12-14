#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/Instancing.glsllib"
#import "Common/ShaderLib/Skinning.glsllib"
#import "Common/ShaderLib/MorphAnim.glsllib"

attribute vec3 inPosition;
#ifdef DEPTH_MASK
    attribute vec2 inTexCoord;
    varying vec2 maskUv;
    varying float maskAlpha;
    #ifdef DEPTH_VERTEX_COLOR
        attribute vec4 inColor;
    #endif
    #ifdef DEPTH_PBR
        uniform vec4 m_BaseColor;
    #elif defined(DEPTH_MATERIAL_COLORS)
        uniform vec4 m_Diffuse;
    #endif
#endif

void main() {
    vec4 position = vec4(inPosition, 1.0);
    #ifdef NUM_MORPH_TARGETS
        Morph_Compute(position);
    #endif
    #ifdef NUM_BONES
        Skinning_Compute(position);
    #endif
    gl_Position = TransformWorldViewProjection(position);
    #ifdef DEPTH_MASK
        maskUv = inTexCoord;
        maskAlpha = 1.0;
        #ifdef DEPTH_PBR
            maskAlpha = m_BaseColor.a;
        #elif defined(DEPTH_MATERIAL_COLORS)
            maskAlpha = m_Diffuse.a;
        #endif
        #ifdef DEPTH_VERTEX_COLOR
            maskAlpha *= inColor.a;
        #endif
    #endif
}
