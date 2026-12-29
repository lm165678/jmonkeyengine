flat in vec4 tileBounds;
#ifdef TETRAHEDRAL_SHADOWS
    flat in int triangle;
#endif

void main() {
    if (any(lessThan(gl_FragCoord.xy, tileBounds.xy))
            || any(greaterThanEqual(gl_FragCoord.xy, tileBounds.zw))) {
        discard;
    }
    #ifdef TETRAHEDRAL_SHADOWS
        if (triangle >= 0) {
            // Assign diagonal texels to exactly one face, including ties.
            vec2 d = gl_FragCoord.xy - 0.5 * (tileBounds.xy + tileBounds.zw);
            int owner = abs(d.y) >= abs(d.x) ? (d.y >= 0.0 ? 0 : 1) : (d.x >= 0.0 ? 2 : 3);
            if (owner != triangle) {
                discard;
            }
        }
    #endif
}
