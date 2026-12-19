#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/MultiSample.glsllib"
uniform COLORTEXTURE m_Texture;
varying vec2 texCoord;
uniform DEPTHTEXTURE m_DepthTexture;
#import "Common/MatDefs/Post/Cinematic/DepthView.glsllib"
uniform vec2 m_PixelSize;
uniform vec2 m_ProjectionScale;
uniform float m_Radius;
uniform float m_Bias;
uniform bool m_Orthographic;

// Half-resolution AO queries can land between full-resolution depth texels.
// Use the center of the chosen texel for both the read and the view ray.
vec2 depthTexelCenter(vec2 uv, vec2 size, vec2 texelSize) {
    vec2 pixel = clamp(floor(uv * size + 0.0001), vec2(0.0), size - 1.0);
    return (pixel + 0.5) * texelSize;
}

vec3 aoViewPosition(vec2 center, float depth) {
    vec4 p = m_InverseProjection * vec4(center * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
    return p.xyz / p.w;
}

void main() {
    vec2 depthSize = vec2(getTextureSize(m_DepthTexture));
    vec2 depthTexelSize = 1.0 / depthSize;
    // Half-res centers straddle depth texels on even axes. Interpolated UVs
    // can round opposite ways for adjacent taps, collapsing the normal.
    // Pick the depth pixel once, then offset its center by whole texels.
    vec2 grid = ceil(depthSize * 0.5);
    vec2 pixel = floor(texCoord * grid) * 2.0 + (depthSize - grid * 2.0 + 1.0);
    vec2 center = (pixel + 0.5) * depthTexelSize;
    float centerDepth = sceneDepth(center);
    if (centerDepth >= 0.999999) {
        gl_FragColor = vec4(1.0, 65504.0, 0.0, 1.0);
        return;
    }
    vec3 p = aoViewPosition(center, centerDepth);
    vec2 low = max(center - depthTexelSize, 0.5 * depthTexelSize);
    vec2 high = min(center + depthTexelSize, 1.0 - 0.5 * depthTexelSize);
    vec2 leftUV = vec2(low.x, center.y);
    vec2 rightUV = vec2(high.x, center.y);
    vec2 downUV = vec2(center.x, low.y);
    vec2 upUV = vec2(center.x, high.y);
    vec3 left = p - aoViewPosition(leftUV, sceneDepth(leftUV));
    vec3 right = aoViewPosition(rightUV, sceneDepth(rightUV)) - p;
    vec3 down = p - aoViewPosition(downUV, sceneDepth(downUV));
    vec3 up = aoViewPosition(upUV, sceneDepth(upUV)) - p;
    vec3 dx = pixel.x > 0.0 && (pixel.x == depthSize.x - 1.0 || abs(left.z) < abs(right.z)) ? left : right;
    vec3 dy = pixel.y > 0.0 && (pixel.y == depthSize.y - 1.0 || abs(down.z) < abs(up.z)) ? down : up;
    vec3 n = cross(dx, dy);
    n /= max(length(n), 0.000001);
    n *= dot(n, -p) < 0.0 ? -1.0 : 1.0;
    vec2 radiusUV = 0.5 * m_Radius * abs(m_ProjectionScale);
    if (!m_Orthographic) {
        radiusUV /= max(abs(p.z), 0.0001);
    }
    radiusUV = min(radiusUV, vec2(0.25));
    // Static interleaved gradient noise breaks coherent step rings without a
    // temporal history dependency. Bilateral passes remove the spatial noise.
    float noise = fract(52.9829189 * fract(dot(floor(gl_FragCoord.xy), vec2(0.06711056, 0.00583715))));
    float occlusion = 0.0;
    for (int direction = 0; direction < 8; direction++) {
        float angle = (float(direction) + noise) * 0.78539816339;
        vec2 ray = vec2(cos(angle), sin(angle)) * radiusUV;
        float horizon = 0.0;
        for (int stepIndex = 1; stepIndex <= 4; stepIndex++) {
            float fraction = (float(stepIndex) - 0.5 + 0.5 * noise) / 4.0;
            vec2 q = center + ray * fraction * fraction;
            if (any(lessThan(q, m_PixelSize * 0.5)) || any(greaterThan(q, 1.0 - m_PixelSize * 0.5))) {
                continue;
            }
            vec2 sampleUV = depthTexelCenter(q, depthSize, depthTexelSize);
            float sampleDepth = sceneDepth(sampleUV);
            if (sampleDepth >= 0.999999) {
                continue;
            }
            vec3 delta = aoViewPosition(sampleUV, sampleDepth) - p;
            float distanceSquared = dot(delta, delta);
            float attenuation = max(0.0, 1.0 - distanceSquared / (m_Radius * m_Radius));
            float cosine = dot(n, delta) * inversesqrt(max(distanceSquared, 0.0000001));
            horizon = max(horizon, max(0.0, cosine - m_Bias) / (1.0 - m_Bias) * attenuation);
        }
        occlusion += horizon;
    }
    gl_FragColor = vec4(clamp(1.0 - occlusion / 8.0, 0.0, 1.0), min(abs(p.z), 65504.0), 0.0, 1.0);
}
