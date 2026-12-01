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
    vec2 center = depthTexelCenter(texCoord, depthSize, depthTexelSize);
    float centerDepth = sceneDepth(center);
    if (centerDepth >= 0.999999) {
        gl_FragColor = vec4(1.0, 65504.0, 0.0, 1.0);
        return;
    }
    vec3 p = aoViewPosition(center, centerDepth);
    vec2 uv = clamp(texCoord, m_PixelSize, 1.0 - m_PixelSize);
    vec2 leftUV = depthTexelCenter(uv - vec2(m_PixelSize.x, 0.0), depthSize, depthTexelSize);
    vec2 rightUV = depthTexelCenter(uv + vec2(m_PixelSize.x, 0.0), depthSize, depthTexelSize);
    vec2 downUV = depthTexelCenter(uv - vec2(0.0, m_PixelSize.y), depthSize, depthTexelSize);
    vec2 upUV = depthTexelCenter(uv + vec2(0.0, m_PixelSize.y), depthSize, depthTexelSize);
    vec3 left = p - aoViewPosition(leftUV, sceneDepth(leftUV));
    vec3 right = aoViewPosition(rightUV, sceneDepth(rightUV)) - p;
    vec3 down = p - aoViewPosition(downUV, sceneDepth(downUV));
    vec3 up = aoViewPosition(upUV, sceneDepth(upUV)) - p;
    vec3 dx = abs(left.z) < abs(right.z) ? left : right;
    vec3 dy = abs(down.z) < abs(up.z) ? down : up;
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
            vec2 q = texCoord + ray * fraction * fraction;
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
