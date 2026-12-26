// Copyright (c) 2024, Qualcomm Innovation Center, Inc. All rights reserved.
// SPDX-License-Identifier: BSD-3-Clause. See SGSR2-LICENSE.txt.
// Adapted from SnapdragonGameStudios/snapdragon-gsr d926f074, glsl_2_pass_fs.
#import "Common/ShaderLib/GLSLCompat.glsllib"

uniform sampler2D m_Texture;
varying vec2 texCoord;
uniform sampler2D m_Velocity;
uniform float m_DepthThreshold;
#ifdef USE_REACTIVE
    uniform sampler2D m_Reactive;
#endif
#ifdef USE_COMPOSITION
    uniform sampler2D m_Composition;
#endif

float nearest(vec4 z) {
    return min(min(z.x, z.y), min(z.z, z.w));
}

void main() {
    ivec2 size = textureSize(m_Texture, 0);
    ivec2 pixel = clamp(ivec2(texCoord * vec2(size)), ivec2(0), size - 1);
    vec2 inv = 1.0 / vec2(size);
    vec2 start = vec2(pixel) * inv;
    vec4 bl = textureGather(m_Texture, start, 0);
    vec4 br = textureGather(m_Texture, start + vec2(2.0 * inv.x, 0.0), 0);
    vec4 tl = textureGather(m_Texture, start + vec2(0.0, 2.0 * inv.y), 0);
    vec4 tr = textureGather(m_Texture, start + 2.0 * inv, 0);
    float z = min(min(bl.z, br.w), min(tl.y, tr.x));
    float clip = 0.0;
    if (z < 1.0 - 1e-5) {
        vec4 q = vec4(nearest(bl), nearest(br), nearest(tl), nearest(tr));
        vec4 weights = clamp(m_DepthThreshold * (1.0 - z) / (abs(z - q) + 1.19e-7), 0.0, 1.0);
        clip = 1.0 - dot(weights, vec4(0.25));
    }

    // TemporalScene already includes camera motion. Its signed UV delta uses
    // the same axis convention as texCoord on both desktop renderers.
    vec4 v = texelFetch(m_Velocity, pixel, 0);
    bool invalid = v.a < 0.5 || any(isnan(v.xy)) || any(isinf(v.xy));
    float reject = invalid ? 1.0 : 0.0;
    #ifdef USE_REACTIVE
        reject = max(reject, texelFetch(m_Reactive, pixel, 0).r);
    #endif
    #ifdef USE_COMPOSITION
        reject = max(reject, texelFetch(m_Composition, pixel, 0).r);
    #endif
    gl_FragColor = vec4(invalid ? vec2(0.0) : v.xy, clip, clamp(reject, 0.0, 1.0));
}
