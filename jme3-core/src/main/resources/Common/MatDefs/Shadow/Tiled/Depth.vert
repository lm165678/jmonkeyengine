in vec3 inPosition;
in mat4 inInstanceData;
struct Face {
    mat4 projection;
    vec4 tile;
};
layout(std430) readonly buffer m_Faces {
    Face faces[];
};
uniform vec2 m_AtlasSize;
flat out vec4 tileBounds;

void main() {
    Face face = faces[int(inInstanceData[0].w)];
    vec3 position = mat3(inInstanceData) * inPosition + inInstanceData[3].xyz;
    vec4 clip = face.projection * vec4(position, 1.0);
    vec2 extent = face.tile.zw / m_AtlasSize;
    vec2 offset = (2.0 * face.tile.xy + face.tile.zw) / m_AtlasSize - 1.0;
    gl_Position = vec4(clip.xy * extent + clip.w * offset, clip.zw);
    tileBounds = vec4(face.tile.xy, face.tile.xy + face.tile.zw);
}
