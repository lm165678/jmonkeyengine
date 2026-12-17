// Flatten two distance fields and three variable-size padded visibility levels
// into a diagnostic target. No filtering, interpolation or tonemap.
uniform sampler3D m_LiveField0;
uniform sampler3D m_LiveField1;
uniform sampler3D m_FullField0;
uniform sampler3D m_FullField1;
uniform sampler3D m_LiveAtlas;
uniform sampler3D m_FullAtlas;
layout(std430) readonly buffer m_LiveSeeds0 {
    uint live0[];
};
layout(std430) readonly buffer m_LiveSeeds1 {
    uint live1[];
};
layout(std430) readonly buffer m_FullSeeds0 {
    uint full0[];
};
layout(std430) readonly buffer m_FullSeeds1 {
    uint full1[];
};
out vec4 outColor;

float visibilityError(ivec3 cell) {
    vec4 delta = abs(texelFetch(m_LiveAtlas, cell, 0) - texelFetch(m_FullAtlas, cell, 0));
    return max(max(delta.x, delta.y), max(delta.z, delta.w));
}

void main() {
    int index = int(gl_FragCoord.x) + 1600 * int(gl_FragCoord.y);
    int side = textureSize(m_LiveField0, 0).x;
    int count = side * side * side;
    if (index < 2 * count) {
        bool nearLevel = index < count;
        int offset = index % count;
        ivec3 cell = ivec3(offset % side, (offset / side) % side, offset / (side * side));
        vec4 a = nearLevel ? texelFetch(m_LiveField0, cell, 0) : texelFetch(m_LiveField1, cell, 0);
        vec4 b = nearLevel ? texelFetch(m_FullField0, cell, 0) : texelFetch(m_FullField1, cell, 0);
        uint current = nearLevel ? live0[offset] : live1[offset];
        uint reference = nearLevel ? full0[offset] : full1[offset];
#ifdef STORE_SURFACE
        offset += count;
        uint other = nearLevel ? live0[offset] : live1[offset];
        uint otherRef = nearLevel ? full0[offset] : full1[offset];
        bool changed = current != reference || other != otherRef;
        bool occupied = (reference | otherRef) != 0u;
#else
        // The atomic tie-break priority is not part of the decoded seed.
        bool occupied = reference != 0u;
        bool changed = (current != 0u) != occupied || ((current ^ reference) & 4095u) != 0u;
#endif
        outColor = vec4(abs(a.r - b.r), float(any(notEqual(a.gba, b.gba))),
                float(changed), occupied ? 2.0 : 1.0);
        return;
    }
    index -= 2 * count;
    int pitch = textureSize(m_FullAtlas, 0).y;
    if (index >= 3 * pitch * pitch * pitch) {
        outColor = vec4(0.0);
        return;
    }
    ivec3 cell = ivec3(index % pitch, (index / pitch) % pitch, index / (pitch * pitch));
    float lo = visibilityError(cell);
    float hi = visibilityError(cell + ivec3(pitch, 0, 0));
    // Occupancy uses exact texel fetches and has no initialized gutter.
    ivec3 local = ivec3(cell.xy, cell.z % pitch);
    float mask = 0.0;
    float error = 0.0;
    if (all(greaterThan(local, ivec3(0))) && all(lessThan(local, ivec3(pitch - 1)))) {
        cell.x += 2 * pitch;
        mask = texelFetch(m_FullAtlas, cell, 0).r;
        error = abs(texelFetch(m_LiveAtlas, cell, 0).r - mask);
    }
    outColor = vec4(lo, hi, error, mask > 0.0 ? 4.0 : 3.0);
}
