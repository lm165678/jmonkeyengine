#import "Common/ShaderLib/GLSLCompat.glsllib"

uniform sampler2D m_Atlas;
varying vec2 uv;
varying vec3 edge;

void main() {
    // Expand perspective depth for display only. Empty depth is dark.
    float depth = texture2D(m_Atlas, uv).r;
    float value = clamp(log2(1.0 + 512.0 * (1.0 - depth)) / 6.0, 0.0, 1.0);
    vec2 point = vec2(edge.x < 0.0 ? -1.0 - edge.x : edge.x, edge.y);
    vec2 distanceToEdge = min(point, abs(edge.z) - point);
    float line = 1.0 - step(1.0, min(distanceToEdge.x, distanceToEdge.y));
    if (edge.x < 0.0) {
        line = max(line, 1.0 - step(0.7, abs(distanceToEdge.x - distanceToEdge.y)));
    }
    vec3 tint = mix(vec3(0.15, 0.85, 1.0), vec3(1.0, 0.66, 0.22), step(0.0, edge.z));
    gl_FragColor = vec4(mix(vec3(0.025, 0.04, 0.06) + value * 0.94, tint, line), 1.0);
}
