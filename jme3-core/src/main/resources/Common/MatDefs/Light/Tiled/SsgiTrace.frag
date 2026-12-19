#define GI_HALF_SAMPLE
#define SSGI_TRACE
#import "Common/ShaderLib/Deferred/GBuffer.glsllib"
#import "Common/ShaderLib/Deferred/ScreenGi.glsllib"

layout(location = 0) out vec4 reflection;
#ifdef SSR_TEMPORAL
uniform sampler2D m_PreviousTrace;
#endif

#ifdef SSGI_HIZ
uniform sampler2D m_SsgiMin4;
uniform sampler2D m_SsgiMin16;

// A projected segment with positive w stays inside the convex cell of both
// endpoints. Only advance through space in front of its nearest old surface.
bool screenEmpty(vec4 a, vec4 b) {
    if (min(a.w, b.w) <= 0.0) {
        return false;
    }
    vec2 uv0 = a.xy / a.w * 0.5 + 0.5;
    vec2 uv1 = b.xy / b.w * 0.5 + 0.5;
    if (!screenInside(uv0) || !screenInside(uv1)) {
        return false;
    }
    ivec2 p0 = ivec2(uv0 * Resolution);
    ivec2 p1 = ivec2(uv1 * Resolution);
    if (any(notEqual(p0 / 16, p1 / 16))) {
        return false;
    }
    float farZ = max(a.w, b.w);
    float bound = farZ + max(0.04, farZ * 0.015);
    float nearZ = texelFetch(m_SsgiMin16, p0 / 16, 0).r;
    if (nearZ < 65504.0 && bound < nearZ) {
        return true;
    }
    if (all(equal(p0 / 4, p1 / 4))) {
        nearZ = texelFetch(m_SsgiMin4, p0 / 4, 0).r;
        return nearZ < 65504.0 && bound < nearZ;
    }
    return false;
}
#endif

// Clip to the visible frustum before spending the step budget.
float visibleLength(vec4 a, vec4 b) {
    vec3 positive = (a.w - a.xyz) / max(b.xyz - b.w, vec3(1e-7));
    vec3 negative = (a.w + a.xyz) / max(-b.xyz - b.w, vec3(1e-7));
    vec3 bounds = min(positive, negative);
    return min(m_SsgiSettings.z, min(bounds.x, min(bounds.y, bounds.z)));
}

#import "Common/ShaderLib/ScreenReflectionCone.glsllib"

void traceReflection() {
    reflection = vec4(0.0, 0.0, 0.0, -1.0);
    int model = getShadingId();
    if (model != SHADING_MODEL_PBR && model != SHADING_MODEL_LIGHTING) {
        return;
    }
    vec4 record = getGBuffer1();
    float roughness = model == SHADING_MODEL_PBR ? record.w : pow(2.0 / (max(record.w, 0.0) + 2.0), 0.25);
    if (roughness >= 0.8) {
        return;
    }
    reflection = vec4(0.0);
    vec3 p = getWorldPosition();
    vec3 normal = model == SHADING_MODEL_PBR ? decodePbrNormal(record) : decodeLightingNormal(record);
    vec3 ray = reflect(normalize(p - CameraPosition), normal);
    float focal = 0.5 * Resolution.y * length(vec3(m_SsgiProjection[0].y,
            m_SsgiProjection[1].y, m_SsgiProjection[2].y));
    float z = (m_SsgiProjection * vec4(p, 1.0)).w;
    float bias = clamp(z / focal, 0.002, 0.04);
    vec3 origin = p + normal * bias;
    vec4 start = m_SsgiProjection * vec4(origin, 1.0);
    vec4 slope = m_SsgiProjection * vec4(ray, 0.0);
    float reach = visibleLength(start, slope);
    if (reach <= bias) {
        return;
    }
    vec4 endClip = start + slope * reach;
    vec2 spanPixels = abs(endClip.xy / endClip.w - start.xy / start.w) * Resolution * 0.5;
    int steps = int(clamp(ceil(max(spanPixels.x, spanPixels.y)), 1.0, m_SsgiSettings.w));
    #ifdef SSGI_HIZ
        vec4 oldStart = m_SsgiPrevious * vec4(origin, 1.0);
        vec4 oldSlope = m_SsgiPrevious * vec4(ray, 0.0);
        // Test disjoint four-tap spans. When the projected span grows beyond
        // a coarse cell, fall through to the normal march for this ray.
        bool trySkip = true;
    #endif
    ivec2 hitPixel = ivec2(0);
    float hitDepth = 1.0;
    float low = 0.0;
    float high = 0.0;
    int refine = -1;
    for (int i = 1; i <= steps + 5; ++i) {
        float t = float(i) / float(steps);
        float distanceAlong = refine < 0 ? reach * t * t : (low + high) * 0.5;
        #ifdef SSGI_HIZ
            if (trySkip && refine < 0 && (i & 3) == 1 && i + 3 <= steps) {
                float nextT = float(i + 3) / float(steps);
                float endDistance = reach * nextT * nextT;
                vec4 first = oldStart + oldSlope * distanceAlong;
                vec4 last = oldStart + oldSlope * endDistance;
                vec2 span = abs(last.xy * first.w - first.xy * last.w) * Resolution;
                trySkip = max(span.x, span.y) < 32.0 * first.w * last.w;
                if (trySkip && screenEmpty(first, last)) {
                    low = endDistance;
                    i += 3;
                    if (i == steps) {
                        break;
                    }
                    continue;
                }
            }
        #endif
        vec4 clip = start + slope * distanceAlong;
        vec3 ndc = clip.xyz / clip.w;
        vec2 uv = ndc.xy * 0.5 + 0.5;
        if (clip.w <= 0.0 || abs(ndc.z) > 1.0 || !screenInside(uv)) {
            break;
        }
        ivec2 pixel = ivec2(uv * Resolution);
        float depth = texelFetch(gbufferDepth, pixel, 0).r;
        if (depth < ndc.z * 0.5 + 0.5) {
            high = distanceAlong;
            hitPixel = pixel;
            hitDepth = depth;
            refine = max(refine, 0);
        } else {
            low = distanceAlong;
        }
        if (refine >= 0 && ++refine > 5) {
            break;
        }
        if (refine < 0 && i == steps) {
            break;
        }
    }
    if (refine < 0 || high < 2.0 * bias || hitDepth >= 1.0) {
        return;
    }
    vec3 q = screenPoint(hitPixel, hitDepth);
    float footprint = (start.w + slope.w * high) / focal;
    float thickness = clamp(footprint * 3.0 + high - low, 0.012, 0.25);
    vec3 error = q - (origin + ray * high);
    if (dot(error, error) > thickness * thickness) {
        return;
    }
    int source = int(texelFetch(gbuffer0, hitPixel, 0).a);
    if (source == SHADING_MODEL_PBR || source == SHADING_MODEL_LIGHTING) {
        vec4 hit = texelFetch(gbuffer1, hitPixel, 0);
        vec3 n = source == SHADING_MODEL_PBR ? decodePbrNormal(hit) : decodeLightingNormal(hit);
        if (dot(n, ray) >= 0.0) {
            return;
        }
    }
    vec3 light;
    if (!screenRadiance(q, light)) {
        return;
    }
    vec4 oldHit = m_SsgiPrevious * vec4(q, 1.0);
    light = coneColor(oldHit.xy / oldHit.w * 0.5 + 0.5, oldHit.w, light, roughness, high, focal);
    vec2 edge = min(vec2(hitPixel) + 0.5, Resolution - vec2(hitPixel) - 0.5);
    float weight = smoothstep(0.0, min(32.0, Resolution.y * 0.05), min(edge.x, edge.y));
    reflection = vec4(light * weight, weight);
}

void main() {
    traceReflection();
    #ifdef SSR_TEMPORAL
        if (reflection.a < 0.0) {
            return;
        }
        vec3 p = getWorldPosition();
        vec3 unused;
        if (!screenRadiance(p, unused)) {
            return;
        }
        vec4 old = m_SsgiPrevious * vec4(p, 1.0);
        vec2 previousPixel = (old.xy / old.w * 0.5 + 0.5) * Resolution;
        vec2 motion = previousPixel - (vec2(getGBufferPixel()) + 0.5);
        vec4 prior = texelFetch(m_PreviousTrace, ivec2(previousPixel) / 2, 0);
        if (prior.a < 0.0) {
            return;
        }
        // A miss may last only one frame at a silhouette. Decay its history
        // rapidly and reject large camera jumps instead of freezing a hit.
        float stability = 1.0 - smoothstep(2.0, 24.0, length(motion));
        if (reflection.a < 0.01 || prior.a < 0.01) {
            reflection = mix(reflection, prior, 0.32 * stability);
        } else {
            vec3 light = reflection.rgb / reflection.a;
            vec3 range = 0.05 + light * 0.35;
            prior.rgb = clamp(prior.rgb / prior.a, light - range, light + range) * prior.a;
            reflection = mix(reflection, prior, 0.65 * stability);
        }
    #endif
}
