#import "Common/ShaderLib/GLSLCompat.glsllib"
uniform sampler2D m_Texture;
uniform sampler2D m_DepthTexture;
uniform vec2 m_Projection;
varying vec2 texCoord;
void main() {
    float depth = texture(m_DepthTexture, texCoord).r;
    float distanceZ = m_Projection.y / (depth * 2.0 - 1.0 + m_Projection.x);
    float z = depth < 1.0 ? min(distanceZ, 65504.0) : 0.0;
    #ifdef DEPTH_ONLY
        gl_FragColor = vec4(z);
    #else
        gl_FragColor = vec4(texture(m_Texture, texCoord).rgb, z);
    #endif
}
