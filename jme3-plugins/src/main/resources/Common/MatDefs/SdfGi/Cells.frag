uniform sampler3D m_VoxelAtlas;
uniform mat4 m_Inverse;
uniform vec4 m_Grids[3];
uniform vec3 m_Wraps[3];
uniform int m_Levels;
in vec2 ndc;
out vec4 outColor;

// Inspect actual occupied cells, including holes. Never infer occupancy
// from screen depth or interpolate six-bit face masks.
void main() {
    vec4 nearPoint = m_Inverse * vec4(ndc, -1.0, 1.0);
    vec4 midPoint = m_Inverse * vec4(ndc, 0.0, 1.0);
    vec3 eye = nearPoint.xyz / nearPoint.w;
    vec3 ray = normalize(midPoint.xyz / midPoint.w - eye);
    ray = mix(ray, vec3(1e-7), lessThan(abs(ray), vec3(1e-7)));
    vec3 stride = abs(1.0 / ray);
    ivec3 stepDir = ivec3(sign(ray));
    float closest = 1e20;
    vec3 color = vec3(0.018, 0.024, 0.034);
    for (int level = 0; level < m_Levels; ++level) {
        vec4 grid = m_Grids[level];
        vec3 start = (eye - grid.xyz) * grid.w;
        vec3 a = -start / ray;
        vec3 b = (64.0 - start) / ray;
        vec3 lo = min(a, b);
        vec3 hi = max(a, b);
        float t = max(0.0, max(lo.x, max(lo.y, lo.z)));
        float end = min(closest * grid.w, min(hi.x, min(hi.y, hi.z)));
        ivec3 cell = ivec3(floor(start + ray * (t + 0.0001)));
        vec3 next = (vec3(cell) + step(vec3(0.0), ray) - start) / ray;
        for (int i = 0; i < 192 && t < end; i++) {
            if (any(lessThan(cell, ivec3(0))) || any(greaterThan(cell, ivec3(63)))) {
                break;
            }
            ivec3 address = (cell + ivec3(m_Wraps[level])) & ivec3(63);
            address += ivec3(133, 1, 1 + 66 * level);
            vec3 hit = start + ray * t;
            vec3 finer = (grid.xyz - m_Grids[max(0, level - 1)].xyz) * grid.w + hit;
            bool covered = level > 0 && all(greaterThanEqual(finer, vec3(0.0)))
                    && all(lessThan(finer, vec3(32.0)));
            if (!covered && texelFetch(m_VoxelAtlas, address, 0).r > 0.0) {
                closest = t / grid.w;
                vec3 d = abs(hit - vec3(cell) - 0.5);
                float shade = d.y > max(d.x, d.z) ? 1.0 : (d.x > d.z ? 0.72 : 0.48);
                float edge = max(min(d.x, d.y), min(max(d.x, d.y), d.z));
                vec3 tint = level == 0 ? vec3(0.13, 0.8, 0.95)
                        : level == 1 ? vec3(0.94, 0.62, 0.15) : vec3(0.68, 0.44, 1.0);
                color = tint * shade * (1.0 - 0.83 * smoothstep(0.45, 0.49, edge));
                break;
            }
            t = min(next.x, min(next.y, next.z));
            ivec3 mask = ivec3(lessThanEqual(next, vec3(t)));
            cell += mask * stepDir;
            next += vec3(mask) * stride;
        }
    }
    outColor = vec4(color, 1.0);
}
