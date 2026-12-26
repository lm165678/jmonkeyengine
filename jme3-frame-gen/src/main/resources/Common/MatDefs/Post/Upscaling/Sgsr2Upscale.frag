// Copyright (c) 2024, Qualcomm Innovation Center, Inc. All rights reserved.
// SPDX-License-Identifier: BSD-3-Clause. See SGSR2-LICENSE.txt.
// Adapted from SnapdragonGameStudios/snapdragon-gsr d926f074, glsl_2_pass_fs.
#import "Common/ShaderLib/GLSLCompat.glsllib"

uniform sampler2D m_Texture;
varying vec2 texCoord;
uniform sampler2D m_History;
uniform sampler2D m_MotionDepthClip;
uniform vec2 m_Jitter;
uniform vec2 m_OutputSize;
uniform vec2 m_ScaleRatio;
uniform float m_MinLerp;
uniform bool m_Reset;

float fastLanczos(float base) {
    float y = base - 1.0;
    float y2 = y * y;
    return (0.75 * y + y2) * y2;
}

void main() {
    ivec2 size = textureSize(m_Texture, 0);
    vec2 samplePos = texCoord * vec2(size) + m_Jitter;
    ivec2 pixel = clamp(ivec2(samplePos), ivec2(0), size - 1);
    vec4 mda = texelFetch(m_MotionDepthClip, pixel, 0);
    vec2 prevUV = texCoord - mda.xy;
    vec2 motion = mda.xy * 2.0;
    float speed = length(motion * m_OutputSize);
    float biasMin = max(1.0, 0.3 + 0.3 * m_ScaleRatio.x);
    float kernel = 0.5 * mix(m_ScaleRatio.x, biasMin, 0.25 * mda.z);
    float curve = mix(-2.0, -3.0, clamp(speed * 0.02, 0.0, 1.0));
    vec2 offset = vec2(pixel) + 0.5 - samplePos;

    // The fast fragment path uses a five-tap cross. Clamp integer fetches
    // explicitly at the viewport boundary, including the jittered last pixel.
    const ivec2 taps[5] = ivec2[5](ivec2(0, 1), ivec2(1, 0), ivec2(-1, 0), ivec2(0), ivec2(0, -1));
    vec4 sum = vec4(0.0);
    vec3 low = vec3(65504.0);
    vec3 high = vec3(-65504.0);
    vec3 mean = vec3(0.0);
    vec3 moment = vec3(0.0);
    float total = 0.0;
    for (int i = 0; i < 5; ++i) {
        vec3 c = texelFetch(m_Texture, clamp(pixel + taps[i], ivec2(0), size - 1), 0).rgb;
        vec2 delta = offset + vec2(taps[i]);
        float d2 = dot(delta, delta);
        float w = fastLanczos(clamp(d2 * kernel * kernel, 0.0, 1.0));
        sum += vec4(c * w, w);
        float box = exp(d2 * curve);
        mean += c * box;
        moment += c * c * box;
        total += box;
        low = min(low, c);
        high = max(high, c);
    }
    mean /= total;
    vec3 sigma = sqrt(abs(moment / total - mean * mean));
    // At cell corners the Lanczos sum can be nonpositive. Use the box
    // estimate with low confidence and keep accumulating valid history.
    vec3 current = sum.w > 1e-6 ? clamp(sum.rgb / sum.w, low - 0.075, high + 0.075) : mean;
    sum.w = max(sum.w / 3.0, 0.025);
    bool outside = any(lessThan(prevUV, vec2(0.0))) || any(greaterThan(prevUV, vec2(1.0)));
    if (!m_Reset && !outside && mda.w < 1.0) {
        vec3 original = textureLod(m_History, prevUV, 0.0).rgb;
        vec3 history = original;
        float update = 1.0 - mda.z;
        update = min(update, mix(update, sum.w * 10.0, clamp(speed * 10.0, 0.0, 1.0)));
        update = min(update, mix(update, sum.w, clamp(speed * 0.05, 0.0, 1.0)));
        float boxScale = max(mda.z, clamp(speed * 0.05, 0.0, 1.0));
        vec3 extent = sigma * mix(m_ScaleRatio.y, 1.0, boxScale);
        low = max(low, mean - extent);
        high = min(high, mean + extent);
        bool clipped = any(greaterThan(low, history)) || any(lessThan(high, history));
        float start = abs(motion.x) + abs(motion.y) > 1e-6 ? 0.0 : m_MinLerp;
        float keep = clipped ? start : 1.0;
        history = mix(clamp(history, low, high), history, keep);
        update = mix(min(update, 0.1), update, keep);
        float weight = sum.w / max(1.192e-7, update + sum.w);
        // A static silhouette alternates between the two depths as the Halton
        // sequence crosses the edge. Retain subpixel coverage on still cameras.
        // Movement, a mask or a cut must still respond immediately.
        if (m_MinLerp > 0.0 && speed < 0.01) {
            float stationary = 1.0 - smoothstep(0.0, 0.01, speed);
            history = mix(history, original, 0.94 * stationary);
            weight = mix(weight, min(weight, 0.09), stationary);
        }
        current = mix(history, current, mix(weight, 1.0, mda.w));
    }
    gl_FragColor = vec4(clamp(current, 0.0, 65504.0), texture(m_Texture, texCoord).a);
}
