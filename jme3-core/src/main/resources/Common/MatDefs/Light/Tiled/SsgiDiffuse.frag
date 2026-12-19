#define GI_HALF_SAMPLE
#define SSGI_GATHER
#import "Common/ShaderLib/Deferred/GBuffer.glsllib"
#import "Common/ShaderLib/Deferred/ScreenGi.glsllib"

layout(location = 0) out vec4 incident;

void main() {
    incident = vec4(0.0, 0.0, 0.0, -1.0);
    int model = getShadingId();
    if (model != SHADING_MODEL_PBR && model != SHADING_MODEL_LIGHTING) {
        return;
    }
    vec3 normal = model == SHADING_MODEL_PBR ? decodePbrNormal(getGBuffer1()) : decodeLightingNormal(getGBuffer1());
    vec3 p = getWorldPosition();
    #ifdef SSGI_FILTER
    incident = screenFilter(p, normal);
    #else
    float radius = m_SsgiSettings.x;
    float z = (m_SsgiProjection * vec4(p, 1.0)).w;
    float scale = length(vec3(m_SsgiProjection[0].y, m_SsgiProjection[1].y, m_SsgiProjection[2].y));
    float pixels = min(Resolution.y, 0.5 * Resolution.y * scale * radius / max(z, 0.001));

    // Different low-discrepancy spirals per receiver break up copies of silhouettes.
    // The pattern is stable across frames even when temporal AA is disabled.
    vec2 seed = gl_FragCoord.xy;
    // Decorrelate the spiral from the denoiser's three-pixel lattice.
    vec3 hash = fract(seed.xyx * vec3(0.1031, 0.1030, 0.0973));
    hash += dot(hash, hash.yzx + 33.33);
    float angle = 6.2831853 * fract((hash.x + hash.y) * hash.z);
    vec2 direction = vec2(cos(angle), sin(angle));
    float phase = fract((hash.y + hash.z) * hash.x);
    vec2 center = vec2(getGBufferPixel()) + 0.5;
    vec4 sum = vec4(0.0);
    const int taps = 16;
    for (int i = 0; i < taps; ++i) {
        direction = mat2(-0.73737, 0.67549, -0.67549, -0.73737) * direction;
        float fraction = (float(i) + phase) / float(taps);
        vec2 uv = (center + direction * (pixels * fraction)) / Resolution;
        if (!screenInside(uv)) {
            continue;
        }
        ivec2 pixel = ivec2(uv * Resolution);
        float depth = texelFetch(gbufferDepth, pixel, 0).r;
        if (depth >= 1.0) {
            continue;
        }
        vec3 q = screenPoint(pixel, depth);
        vec3 delta = q - p;
        float d2 = dot(delta, delta);
        if (d2 < 0.00001 || d2 >= radius * radius) {
            continue;
        }
        vec3 ray = delta * inversesqrt(d2);
        float cosine = dot(normal, ray) - 0.04;
        vec3 light;
        if (cosine <= 0.0 || !screenRadiance(q, light)) {
            continue;
        }
        float weight = cosine * (1.0 - d2 / (radius * radius));
        weight *= smoothstep(0.0, 0.03, min(min(uv.x, uv.y), min(1.0 - uv.x, 1.0 - uv.y)));
        sum.a += weight;
        int source = int(texelFetch(gbuffer0, pixel, 0).a);
        if (source == SHADING_MODEL_PBR || source == SHADING_MODEL_LIGHTING) {
            vec4 record = texelFetch(gbuffer1, pixel, 0);
            vec3 n = source == SHADING_MODEL_PBR ? decodePbrNormal(record) : decodeLightingNormal(record);
            weight *= smoothstep(0.0, 0.15, -dot(n, ray));
        }
        sum.rgb += min(light, vec3(8.0)) * weight;
    }
    // One shared gain keeps history feedback bounded as the intensity rises.
    incident = sum * min(m_SsgiSettings.y * (2.0 / float(taps)), 0.9 / max(sum.a, 0.001));
    #endif
}
