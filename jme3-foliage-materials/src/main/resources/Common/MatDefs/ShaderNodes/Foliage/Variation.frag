void main() {
    float randomValue = fract(sin(seed * 12.9898) * 43758.5453);
    result = color * mix(vec3(1.0), tint, clamp(strength * randomValue, 0.0, 1.0));
}
