#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/MatDefs/Fur/FurCoverage.glsllib"

varying vec2 texCoord;
#ifdef FUR_NORMAL_PASS
    varying vec3 furViewNormal;
#endif
#ifdef DEPTH_MASK
    varying float maskAlpha;
    uniform float m_AlphaDiscardThreshold;
    #ifdef DEPTH_BASE_MAP
        uniform sampler2D m_BaseColorMap;
    #endif
#endif

void main() {
    furCoverage(texCoord);
    #ifdef DEPTH_MASK
        float alpha = maskAlpha;
        #ifdef DEPTH_BASE_MAP
            alpha *= texture2D(m_BaseColorMap, texCoord).a;
        #endif
        if (alpha < m_AlphaDiscardThreshold) {
            discard;
        }
    #endif
    #ifdef FUR_NORMAL_PASS
        vec3 normal = normalize(furViewNormal);
        gl_FragColor = vec4(normal.xy * 0.5 + 0.5, -normal.z * 0.5 + 0.5, 1.0);
    #else
        gl_FragColor = vec4(1.0);
    #endif
}
