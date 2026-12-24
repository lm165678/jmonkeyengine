in vec3 inPosition;
in float inTexCoord2;
uniform sampler2D m_SdfGiMetadata;
uniform vec4 m_Grids[8];
uniform vec3 m_Wraps[8];
uniform mat4 m_RelativeViewProjection;
uniform mat4 m_Inverse;
uniform float m_YScale;
uniform int m_SdfGiProbeMode;
out vec4 nearPoint;
out vec4 farPoint;
out vec4 probeGrid;
out vec4 probeMeta;
out vec3 probeTile;

void main() {
    int id = int(inTexCoord2);
    int level = id >> 12;
    ivec3 cell = (ivec3(id) >> ivec3(0, 4, 8)) & ivec3(15);
    vec4 grid = m_Grids[level];
    gl_Position = vec4(2.0, 2.0, 0.0, 1.0);
    if (level > 0) {
        vec4 finer = m_Grids[level - 1];
        vec3 local = (grid.xyz - finer.xyz) * finer.w / vec3(1.0, m_YScale, 1.0) + vec3(cell) * 2.0;
        if (all(greaterThanEqual(local, vec3(0.0))) && all(lessThanEqual(local, vec3(15.0)))) {
            return;
        }
    }
    ivec3 slot = (cell + ivec3(m_Wraps[level])) & ivec3(15);
    int index = slot.x + 16 * slot.y + 256 * slot.z;
    ivec2 tile = ivec2(index & 63, (index >> 6) + 64 * level);
    probeMeta = texelFetch(m_SdfGiMetadata, tile, 0);
    if (probeMeta.w <= 0.0 && m_SdfGiProbeMode != 5) {
        return;
    }
    probeTile = vec3(tile, level);
    probeGrid = vec4(grid.xyz + vec3(cell) * vec3(1.0, m_YScale, 1.0) / grid.w, grid.w);

    // Include both ends of a relocation marker. Project its enclosing sphere
    // conservatively, allowing W to vary across the sphere at oblique angles.
    bool offsets = m_SdfGiProbeMode == 5;
    vec3 shift = offsets ? 0.5 * probeMeta.xyz : probeMeta.xyz;
    float radius = (offsets ? length(shift) + 0.07 : 0.12) / grid.w;
    vec4 clip = m_RelativeViewProjection * vec4(probeGrid.xyz + shift / grid.w, 1.0);
    mat4 rows = transpose(m_RelativeViewProjection);
    vec3 extent = radius * vec3(length(rows[0].xyz), length(rows[1].xyz), length(rows[3].xyz));
    if (clip.w + extent.z <= 0.0) {
        return;
    }
    vec2 side = inPosition.xy * 2.0 - 1.0;
    vec2 xy = clip.xy + side * extent.xy;
    vec2 w = clip.w - sign(side * xy) * extent.z;
    vec2 ndc = clamp(xy / max(w, vec2(1e-8)), -1.0, 1.0);
    gl_Position = vec4(ndc, 0.0, 1.0);
    nearPoint = m_Inverse * vec4(ndc, -1.0, 1.0);
    farPoint = m_Inverse * vec4(ndc, 1.0, 1.0);
}
