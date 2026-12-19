#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/ScreenDiffuseKernel.glsllib"
uniform sampler2D m_Texture;
varying vec2 texCoord;

#ifdef BLUR
uniform int m_FilterStride;

// Reciprocal view depth is affine over a plane. Use the less discontinuous
// slope to keep wide taps on sloping floors without crossing silhouettes.
float slopeAt(ivec2 pixel, ivec2 stepPixel, ivec2 size, float z) {
    float left = texelFetch(m_Texture, max(pixel - stepPixel, ivec2(0)), 0).a;
    float right = texelFetch(m_Texture, min(pixel + stepPixel, size - 1), 0).a;
    float a = 1.0 - z / max(left, 1e-6);
    float b = z / max(right, 1e-6) - 1.0;
    return abs(a) < abs(b) ? a : b;
}

void main() {
    ivec2 size = textureSize(m_Texture, 0);
    ivec2 pixel = ivec2(texCoord * size);
    vec4 center = texelFetch(m_Texture, pixel, 0);
    vec3 sum = center.rgb;
    float total = 1.0;
    if (center.a <= 0.0) {
        gl_FragColor = center;
        return;
    }
    int stride = screenDiffuseStride(pixel, m_FilterStride);
    vec2 slope = vec2(slopeAt(pixel, ivec2(1, 0), size, center.a),
                      slopeAt(pixel, ivec2(0, 1), size, center.a));
    // Bound extrapolation on grazing surfaces where a small slope error
    // can otherwise carry a wide tap around a corner.
    float gradient = max(abs(slope.x), abs(slope.y));
    stride = min(stride, int(clamp(0.04 / max(gradient, 1e-5), 2.0, 12.0)));
    float tolerance = 0.0025 + 0.0005 * float(stride);
    // Fill the first kernel at unit spacing to reduce noise on slopes.
    int stepSize = m_FilterStride == 1 ? 1 : stride;
    for (int y = -stride; y <= stride; y += stepSize) {
        for (int x = -stride; x <= stride; x += stepSize) {
            if (x == 0 && y == 0) {
                continue;
            }
            ivec2 p = clamp(pixel + ivec2(x, y), ivec2(0), size - 1);
            vec4 tap = texelFetch(m_Texture, p, 0);
            vec2 delta = vec2(p - pixel);
            float error = abs(center.a - tap.a * (1.0 + dot(slope, delta)));
            float width = center.a * tolerance;
            float weight = screenDiffuseWeight(delta / float(stride));
            weight *= 1.0 - smoothstep(width, 3.0 * width, error);
            sum += tap.rgb * weight;
            total += weight;
        }
    }
    gl_FragColor = vec4(sum / total, center.a);
}
#else
uniform vec4 m_Lens;
uniform vec2 m_Bounce;
#ifdef TEMPORAL
uniform sampler2D m_Prior;
uniform mat4 m_Reproject;
#endif

vec3 pointAt(ivec2 pixel, vec2 size, float z) {
    vec2 ndc = (vec2(pixel) + 0.5) * 2.0 / size - 1.0;
    return vec3((ndc + m_Lens.zw) / m_Lens.xy, -1.0) * z;
}

// Choose the smaller depth discontinuity on each axis at silhouettes.
vec3 tangentAt(ivec2 pixel, ivec2 stepPixel, ivec2 size, vec3 p) {
    ivec2 a = max(pixel - stepPixel, ivec2(0));
    ivec2 b = min(pixel + stepPixel, size - 1);
    vec3 left = p - pointAt(a, vec2(size), texelFetch(m_Texture, a, 0).a);
    vec3 right = pointAt(b, vec2(size), texelFetch(m_Texture, b, 0).a) - p;
    return abs(left.z) < abs(right.z) ? left : right;
}

// Span several texels to limit slope errors in half-float linear depth.
vec3 surfaceNormal(ivec2 pixel, ivec2 size, vec3 p) {
    vec3 n = cross(tangentAt(pixel, ivec2(3, 0), size, p),
                   tangentAt(pixel, ivec2(0, 3), size, p));
    return n * inversesqrt(max(1e-30, dot(n, n)));
}

void main() {
    ivec2 size = textureSize(m_Texture, 0);
    ivec2 pixel = ivec2(texCoord * size);
    float z = texelFetch(m_Texture, pixel, 0).a;
    gl_FragColor = vec4(0.0, 0.0, 0.0, z);
    if (z <= 0.0 || m_Bounce.y <= 0.0) {
        return;
    }
    vec3 p = pointAt(pixel, vec2(size), z);
    vec3 normal = surfaceNormal(pixel, size, p);
    float radius = m_Bounce.x;
    float span = min(1.0, 0.5 * radius * m_Lens.y / z) * float(size.y);
    // A fixed spiral across receivers projects copies of bright silhouettes.
    vec3 hash = fract(gl_FragCoord.xyx * vec3(0.1031, 0.1030, 0.0973));
    hash += dot(hash, hash.yzx + 33.33);
    float angle = 6.2831853 * fract((hash.x + hash.y) * hash.z);
    vec2 direction = vec2(cos(angle), sin(angle));
    float phase = fract((hash.y + hash.z) * hash.x);
    vec3 sum = vec3(0.0);
    float total = 0.0;
    for (int i = 0; i < 16; ++i) {
        direction = mat2(-0.73737, 0.67549, -0.67549, -0.73737) * direction;
        ivec2 q = pixel + ivec2(round(direction * (span * (float(i) + phase) / 16.0)));
        if (any(lessThan(q, ivec2(0))) || any(greaterThanEqual(q, size))) {
            continue;
        }
        vec4 tap = texelFetch(m_Texture, q, 0);
        vec3 ray = pointAt(q, vec2(size), tap.a) - p;
        float d2 = dot(ray, ray);
        if (tap.a <= 0.0 || d2 < 0.00001 || d2 >= radius * radius) {
            continue;
        }
        vec3 source = p + ray;
        ray *= inversesqrt(d2);
        float cosine = dot(normal, ray) - 0.04;
        if (cosine <= 0.0) {
            continue;
        }
        vec2 uv = (vec2(q) + 0.5) / vec2(size);
        vec2 edge = min(uv, 1.0 - uv);
        float weight = cosine * (1.0 - d2 / (radius * radius));
        weight *= smoothstep(0.0, 0.03, min(edge.x, edge.y));
        total += weight;
        // A visible back-facing emitter still blocks the receiver hemisphere.
        weight *= screenEmitterWeight(surfaceNormal(q, size, source), ray);
        sum += min(tap.rgb, vec3(8.0)) * weight;
    }
    vec3 bounce = sum * screenDiffuseGain(m_Bounce.y, total);
    #ifdef TEMPORAL
        vec4 clip = m_Reproject * vec4(p, 1.0);
        if (clip.w > 0.0) {
            vec2 uv = clip.xy / clip.w * 0.5 + 0.5;
            if (all(greaterThanEqual(uv, vec2(0.0))) && all(lessThan(uv, vec2(1.0)))) {
                vec4 prior = texelFetch(m_Prior, ivec2(uv * textureSize(m_Prior, 0)), 0);
                float valid = 1.0 - smoothstep(0.002, 0.015, abs(prior.a / clip.w - 1.0));
                float motion = 1.0 - smoothstep(0.02, 0.15, length(uv - texCoord));
                vec3 limit = 0.04 + 0.6 * bounce;
                bounce = mix(bounce, clamp(prior.rgb, bounce - limit, bounce + limit), 0.78 * valid * motion);
            }
        }
    #endif
    gl_FragColor = vec4(bounce, z);
}
#endif
