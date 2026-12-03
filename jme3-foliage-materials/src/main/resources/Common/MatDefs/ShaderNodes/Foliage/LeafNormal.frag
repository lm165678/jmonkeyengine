void main() {
    vec3 n = mix(normal, geometryNormal, clamp(blend, 0.0, 1.0));
    result = normalize(n) * (gl_FrontFacing ? 1.0 : -1.0);
}
