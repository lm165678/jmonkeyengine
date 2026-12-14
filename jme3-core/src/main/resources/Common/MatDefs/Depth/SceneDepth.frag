#import "Common/ShaderLib/GLSLCompat.glsllib"

// Masked virtual materials keep a resident alpha source. No feedback writes here.
#ifdef DEPTH_MASK
    varying vec2 maskUv;
    varying float maskAlpha;
    uniform float m_AlphaDiscardThreshold;
    #ifdef DEPTH_BASE_MAP
        uniform sampler2D m_BaseColorMap;
    #elif defined(DEPTH_DIFFUSE_MAP)
        uniform sampler2D m_DiffuseMap;
    #elif defined(DEPTH_COLOR_MAP)
        uniform sampler2D m_ColorMap;
    #endif
    #ifdef DEPTH_COLOR
        uniform vec4 m_Color;
    #endif
    #ifdef DEPTH_ALPHA_MAP
        uniform sampler2D m_AlphaMap;
    #endif
#endif

void main() {
    #ifdef DEPTH_MASK
        float alpha = maskAlpha;
        #ifdef DEPTH_BASE_MAP
            alpha *= texture2D(m_BaseColorMap, maskUv).a;
        #elif defined(DEPTH_DIFFUSE_MAP)
            alpha *= texture2D(m_DiffuseMap, maskUv).a;
        #elif defined(DEPTH_COLOR_MAP)
            alpha *= texture2D(m_ColorMap, maskUv).a;
        #endif
        #ifdef DEPTH_COLOR
            alpha *= m_Color.a;
        #endif
        #ifdef DEPTH_ALPHA_MAP
            alpha *= texture2D(m_AlphaMap, maskUv).r;
        #endif
        if (alpha < m_AlphaDiscardThreshold) {
            discard;
        }
    #endif
    gl_FragColor = vec4(1.0);
}
