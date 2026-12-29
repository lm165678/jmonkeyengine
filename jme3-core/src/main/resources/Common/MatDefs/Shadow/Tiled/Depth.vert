in vec3 inPosition;
in vec2 inInstanceData;
struct Caster {
    mat4 world;
    vec4 sphere;
    uvec4 draw;
};
struct Face {
    mat4 projection;
    vec4 tile;
};
layout(std430) readonly buffer m_Casters {
    Caster casters[];
};
layout(std430) readonly buffer m_Faces {
    Face faces[];
};
uniform vec2 m_AtlasSize;
flat out vec4 tileBounds;
#ifdef TETRAHEDRAL_SHADOWS
    flat out int triangle;
#endif

void main() {
    Face face = faces[int(inInstanceData.y)];
    mat4 world = casters[int(inInstanceData.x)].world;
    // The fourth row contains bounds metadata, not affine coefficients.
    vec3 position = mat3(world) * inPosition + world[3].xyz;
    vec4 clip = face.projection * vec4(position, 1.0);
    vec2 dimensions = face.tile.zw;
    #ifdef TETRAHEDRAL_SHADOWS
        triangle = -1;
        if (face.tile.w < 0.0) {
            triangle = int(-face.tile.w) - 1;
            dimensions.y = dimensions.x;
        }
    #endif
    vec2 extent = dimensions / m_AtlasSize;
    vec2 offset = (2.0 * face.tile.xy + dimensions) / m_AtlasSize - 1.0;
    gl_Position = vec4(clip.xy * extent + clip.w * offset, clip.zw);
    tileBounds = vec4(face.tile.xy, face.tile.xy + dimensions);
}
