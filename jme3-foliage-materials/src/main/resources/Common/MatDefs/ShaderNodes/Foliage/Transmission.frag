void main() {
    result = albedo * lightColor * max(dot(-normalize(normal), normalize(lightDirection)), 0.0) * max(strength, 0.0);
}
