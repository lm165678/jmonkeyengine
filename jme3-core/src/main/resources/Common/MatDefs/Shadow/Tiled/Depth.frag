flat in vec4 tileBounds;

void main() {
    // A single multi-draw uses the whole atlas as its viewport. Triangles
    // crossing a face boundary must never write a neighbouring face.
    if (any(lessThan(gl_FragCoord.xy, tileBounds.xy))
            || any(greaterThanEqual(gl_FragCoord.xy, tileBounds.zw))) {
        discard;
    }
}
