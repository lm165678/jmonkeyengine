#import "Common/ShaderLib/GLSLCompat.glsllib"
uniform sampler2D m_Texture;
uniform sampler2D m_SourceAlpha;
varying vec2 texCoord;

#ifdef APPLY_RCAS
    #define A_GPU 1
    #define A_GLSL 1
    #import "Common/ShaderLib/FidelityFX/FSR1/ffx_a.glsllib"
    #define FSR_RCAS_F 1
    #define FSR_RCAS_DENOISE 1
    #import "Common/ShaderLib/FidelityFX/FSR1/ffx_fsr1.glsllib"
    uniform float m_Sharpness;

    // FSR2 accumulates linear HDR with unit exposure and pre-exposure.
    AF4 FsrRcasLoadF(ASU2 position) {
        ivec2 p = clamp(position, ivec2(0), textureSize(m_Texture, 0) - 1);
        return clamp(texelFetch(m_Texture, p, 0), 0.0, 65504.0);
    }
    void FsrRcasInputF(inout AF1 r, inout AF1 g, inout AF1 b) {
    }
#endif

void main() {
    vec3 color;
    #ifdef APPLY_RCAS
        AU4 config = AU4(floatBitsToUint(exp2(2.0 * m_Sharpness - 2.0)), 0, 0, 0);
        FsrRcasF(color.r, color.g, color.b, AU2(gl_FragCoord.xy), config);
    #else
        color = texture(m_Texture, texCoord).rgb;
    #endif
    gl_FragColor = vec4(color, texture(m_SourceAlpha, texCoord).a);
}
