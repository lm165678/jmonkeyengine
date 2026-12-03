void main() {
    result = 1.0 - smoothstep(start, max(end, start + 0.001), distance(worldPosition, cameraPosition));
}
