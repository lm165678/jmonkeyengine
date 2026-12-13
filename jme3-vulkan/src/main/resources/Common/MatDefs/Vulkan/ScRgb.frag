#import "Common/ShaderLib/GLSLCompat.glsllib"

uniform sampler2D m_Texture;
uniform float m_HdrHeadroom;
uniform float m_SdrWhite;
varying vec2 texCoord;

void main() {
    // Match Blit.frag's HDR shoulder. WSI bypasses SDL's SDR-white scaling,
    // so convert relative scene white to absolute scRGB units in this pass.
    vec3 rgb = max(texture2D(m_Texture, texCoord).rgb, vec3(0.0));
    float peak = max(max(rgb.r, rgb.g), rgb.b);
    float available = m_HdrHeadroom - 1.0;
    float aboveWhite = max(peak - 1.0, 0.0);
    float mappedPeak = min(peak, 1.0) + available * (aboveWhite / (available + aboveWhite));
    gl_FragColor = vec4(rgb * (mappedPeak / max(peak, 0.00000001)) * m_SdrWhite, 1.0);
}
