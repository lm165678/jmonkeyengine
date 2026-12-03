void main() {
    float w = clamp(uv.y, 0.0, 1.0);
    result = position + direction / max(length(direction), 0.0001) * (strength * w * w * sin(time + seed));
}
