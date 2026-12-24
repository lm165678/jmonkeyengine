#import "Common/ShaderLib/SdfGiCascades.glsllib"
#ifdef MESH_SURFACE
#define NEAR_ONLY 1
#import "Common/ShaderLib/SdfGiTrace.glsllib"
uniform int m_Mode;
#elif defined(GPU_DISTANCE)
uniform sampler3D m_SdfField0;
uniform sampler3D m_SdfField1;
#else
uniform sampler3D m_VoxelAtlas;
uniform float m_YMultiplier;
#endif
uniform mat4 m_Inverse;
uniform vec4 m_Grids[8];
uniform vec3 m_Wraps[8];
uniform int m_Levels;
in vec2 ndc;
out vec4 outColor;

#ifdef MESH_SURFACE
// Use the probe tracer's owner selection and packed material decode at
// the sample center. Magenta indicates an unresolved surface record.
vec3 meshColor(int level, ivec3 cell, vec3 ray) {
#if GPU_LEVELS > 2
    vec4 field = m_GpuGrids[level];
#else
    vec4 field = level == 0 ? m_SdfGrid0 : m_SdfGrid1;
#endif
    vec3 p = (field.xyz - m_SdfGrid2.xyz) + vec3(cell) * field.w;
    SdfGiHit hit = SdfGiHit(SDFGI_UNKNOWN, 0.0, vec3(0.0), vec3(0.0), vec3(0.0));
    float offset;
    // The surface band reaches sqrt(3)/2 cells. Debugging a lattice point
    // must accept its actual owner even outside the narrower trace tolerance.
    sdfGiMeshOwner(p, ray, field.w, 0.867, hit, offset);
    if (hit.status != SDFGI_HIT) {
        sdfGiMeshOwner(p, vec3(0.0), field.w, 0.867, hit, offset);
    }
    if (hit.status != SDFGI_HIT) {
        return vec3(1.0, 0.0, 1.0);
    }
    if (m_Mode == 11) {
        return hit.normal * 0.5 + 0.5;
    }
    if (m_Mode == 12) {
        return hit.emission / (1.0 + hit.emission);
    }
    return hit.diffuse;
}
#endif

// Inspect the resident rings without filtering the occupancy or triangle IDs.
void main() {
    vec4 nearPoint = m_Inverse * vec4(ndc, -1.0, 1.0);
    vec4 midPoint = m_Inverse * vec4(ndc, 0.0, 1.0);
    vec3 eye = nearPoint.xyz / nearPoint.w;
    vec3 ray = normalize(midPoint.xyz / midPoint.w - eye);
#ifndef GPU_DISTANCE
    eye.y *= m_YMultiplier;
    ray.y *= m_YMultiplier;
#endif
    ray = mix(ray, vec3(1e-7), lessThan(abs(ray), vec3(1e-7)));
    vec3 stride = abs(1.0 / ray);
    ivec3 stepDir = ivec3(sign(ray));
    float closest = 1e20;
    vec3 color = vec3(0.018, 0.024, 0.034);
#ifdef GPU_DISTANCE
    int side = textureSize(m_SdfField0, 0).x;
#else
    int side = textureSize(m_VoxelAtlas, 0).y - 2;
#endif
    for (int level = 0; level < m_Levels; ++level) {
        vec4 grid = m_Grids[level];
        vec3 start = (eye - grid.xyz) * grid.w;
        vec3 a = -start / ray;
        vec3 b = (float(side) - start) / ray;
        vec3 lo = min(a, b);
        vec3 hi = max(a, b);
        float t = max(0.0, max(lo.x, max(lo.y, lo.z)));
        float end = min(closest * grid.w, min(hi.x, min(hi.y, hi.z)));
        ivec3 cell = ivec3(floor(start + ray * (t + 0.0001)));
        vec3 next = (vec3(cell) + step(vec3(0.0), ray) - start) / ray;
        for (int i = 0; i < 3 * side && t < end; i++) {
            if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, ivec3(side)))) {
                break;
            }
            ivec3 address = (cell + ivec3(m_Wraps[level])) & ivec3(side - 1);
            vec3 hit = start + ray * t;
            vec3 finer = (grid.xyz - m_Grids[max(0, level - 1)].xyz) * grid.w + hit;
            bool covered = level > 0 && all(greaterThanEqual(finer, vec3(0.0)))
                    && all(lessThan(finer, vec3(side / 2)));
#ifdef GPU_DISTANCE
            // Both fields retain subcell distances. Display their surface
            // band within half a cell diagonal of the sample center.
            float distanceCells = (level == 0 ? texelFetch(m_SdfField0, address, 0).r
                    : texelFetch(m_SdfField1, address, 0).r) * grid.w;
#if GPU_LEVELS > 2
            if (level >= 2) {
                distanceCells = sdfGiExtraFetch(level, address).r * grid.w;
            }
#endif
            bool occupied = distanceCells <= 0.866026;
#else
            address += ivec3(1 + 2 * (side + 2), 1, 1 + (side + 2) * level);
            bool occupied = texelFetch(m_VoxelAtlas, address, 0).r > 0.0;
#endif
            if (!covered && occupied) {
                closest = t / grid.w;
#ifdef MESH_SURFACE
                color = meshColor(level, cell, ray);
#else
                vec3 d = abs(hit - vec3(cell) - 0.5);
                float shade = d.y > max(d.x, d.z) ? 1.0 : (d.x > d.z ? 0.72 : 0.48);
                float edge = max(min(d.x, d.y), min(max(d.x, d.y), d.z));
                vec3 tint = level == 0 ? vec3(0.13, 0.8, 0.95)
                        : level == 1 ? vec3(0.94, 0.62, 0.15) : vec3(0.68, 0.44, 1.0);
#ifdef GPU_DISTANCE
                tint = mix(tint, vec3(1.0), distanceCells);
#endif
                color = tint * shade * (1.0 - 0.83 * smoothstep(0.45, 0.49, edge));
#endif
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
