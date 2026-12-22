#import "Common/ShaderLib/GLSLCompat.glsllib"
uniform sampler2D m_Texture;
uniform sampler2D m_History;
uniform sampler2D m_HistoryDepth;
uniform sampler2D m_Velocity;
#import "Common/MatDefs/Post/Cinematic/TemporalSampling.glsllib"
uniform float m_CurrentWeight;
uniform bool m_Reset;
varying vec2 texCoord;
#ifdef STORE_DEPTH
    layout(location = 1) out float historyDepth;
#endif
vec3 toYCoCg(vec3 c) {
    return vec3(dot(c, vec3(.25, .5, .25)), (c.r - c.b) * .5, (-c.r + 2.0 * c.g - c.b) * .25);
}
vec3 toRGB(vec3 c) {
    return vec3(c.x + c.y - c.z, c.x + c.z, c.x - c.y - c.z);
}
void main() {
    ivec2 centerPixel = temporalScenePixel(texCoord);
    // One neighborhood serves both reconstruction and history clipping.
    // A quadratic B-spline maintains a continuous footprint over jitter phases.
    vec2 jitter = m_CurrentJitter / m_InverseSize;
    vec2 lo = 0.5 * (0.5 - jitter) * (0.5 - jitter);
    vec2 hi = 0.5 * (0.5 + jitter) * (0.5 + jitter);
    vec3 wx = vec3(lo.x, 1.0 - lo.x - hi.x, hi.x);
    vec3 wy = vec3(lo.y, 1.0 - lo.y - hi.y, hi.y);
    vec4 current = vec4(0.0);
    vec3 minimum = vec3(1e20);
    vec3 maximum = vec3(-1e20);
    for (int y = -1; y <= 1; ++y) {
        for (int x = -1; x <= 1; ++x) {
            vec4 tap = texelFetch(m_Texture, temporalClampPixel(centerPixel + ivec2(x, y)), 0);
            current += tap * (wx[x + 1] * wy[y + 1]);
            vec3 sampleColor = toYCoCg(tap.rgb);
            minimum = min(minimum, sampleColor);
            maximum = max(maximum, sampleColor);
        }
    }
    float nearestDepth;
    ivec2 motionPixel = temporalClosestPixel(centerPixel, nearestDepth);
    #ifdef STORE_DEPTH
        // Write even on reset or disocclusion, before any early return.
        historyDepth = nearestDepth;
    #endif
    vec4 motion = texelFetch(m_Velocity, motionPixel, 0);
    // Velocity stores the previous depth in RGBA16F. The history depth has
    // full precision, so allow for quantization before rejecting a sample.
    float exponentScale = uintBitsToFloat(floatBitsToUint(abs(motion.z)) & 0x7f800000u);
    // Allow one half-float ULP because the render target may truncate on write.
    float halfStep = max(5.960464477539063e-8, exponentScale / 1024.0);
    float tolerance = max(halfStep + .000001,
            2.0 * max(abs(dFdx(motion.z)), abs(dFdy(motion.z))));
    vec2 historyUV = texCoord - motion.xy;
    if (m_Reset || motion.a < .5 || any(lessThan(historyUV, m_InverseSize * .5))
            || any(greaterThan(historyUV, vec2(1.0) - m_InverseSize * .5))) {
        gl_FragColor = current;
        return;
    }
    // History depth already stores the closest surface in the output
    // footprint. Offsetting it by the winning tap dilates edges twice.
    float oldDepth = texture(m_HistoryDepth, historyUV).r;
    float speed = length(motion.xy / m_InverseSize);
    bool mismatch = abs(oldDepth - motion.z) > tolerance;
    if (mismatch && speed > 0.25) {
        gl_FragColor = current;
        return;
    }
    vec3 history = toYCoCg(texture(m_History, historyUV).rgb);
    // Clip on the ray from the box center so the chroma channels move together.
    vec3 center = .5 * (minimum + maximum);
    // Half-float history can shift a constant Y/Co/Cg plane by one ULP.
    // A zero-width box amplifies that shift and drags valid colors inward.
    // Pad the extent by a relative allowance for half-float storage error.
    vec3 precisionPadding = max(vec3(.00001), max(abs(minimum), abs(maximum)) * .002);
    vec3 extent = .5 * (maximum - minimum) + precisionPadding;
    // A static subpixel leaf may vanish for one phase. Relax only the
    // high-contrast footprint, never the bounds of a uniform surface.
    float stationaryEdge = (1.0 - smoothstep(0.02, 0.25, speed))
            * smoothstep(0.2, 0.75, extent.x / max(center.x, 0.01));
    extent *= 1.0 + 0.25 * stationaryEdge;
    vec3 delta = history - center;
    vec3 normalized = abs(delta / extent);
    float scale = max(1.0, max(normalized.x, max(normalized.y, normalized.z)));
    // At rest an almost constant chroma component must not force luma
    // to the box center when the coverage of thin geometry alternates.
    vec3 clipped = mix(center + delta / scale, clamp(history, minimum, maximum), stationaryEdge);
    history = toRGB(clipped);
    float weight = mix(m_CurrentWeight, max(m_CurrentWeight, .25), clamp(speed / 40.0, 0.0, 1.0));
    // Static cutouts can alternate between leaf and background solely due
    // to jitter. Preserve clipped coverage, but respond faster to a depth change.
    if (mismatch) {
        weight = max(weight, 0.2);
    }
    weight *= 1.0 - 0.45 * stationaryEdge * (1.0 - weight);
    #ifdef HDR_WEIGHTING
        // Relative inverse luminance with a bounded ratio for lighting changes.
        const vec3 luma = vec3(0.2126, 0.7152, 0.0722);
        float h = max(1.0, dot(history, luma));
        float c = max(1.0, dot(current.rgb, luma));
        float ratio = clamp(c / h, 0.25, 4.0);
        weight /= mix(ratio, 1.0, weight);
    #endif
    gl_FragColor = vec4(mix(history, current.rgb, weight), current.a);
}
