// Custom model. Visualize signed normals only after decoding the GBuffer.
// The fourth channel is independent of normal encoding.
vec4 deferredSurfaceShading() {
    vec4 surface = getGBuffer1();
    if (abs(surface.w - 0.375) > 0.001 || abs(length(surface.xyz) - 1.0) > 0.002) {
        return vec4(1.0, 0.0, 1.0, 1.0);
    }
    return vec4(surface.xyz * 0.5 + 0.5, 1.0);
}
