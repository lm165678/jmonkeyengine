#import "Common/ShaderLib/GLSLCompat.glsllib"

layout(std430) buffer m_VtPageDebug {
    uvec4 vtDebugSize;
    uint vtDebugPixels[];
};

void main() {
    uvec2 pixel = uvec2(gl_FragCoord.xy);
    if (any(greaterThanEqual(pixel, vtDebugSize.xy))) {
        discard;
    }
    // Consume every mark, including ones hidden by a nearer ordinary draw.
    // Writing depth forces late tests. Depth writes to the attachment are off.
    uint mark = atomicExchange(vtDebugPixels[pixel.y * vtDebugSize.x + pixel.x], 0u);
    if (mark == 0u) {
        discard;
    }
    // Allow one D24 quantum when the final scene uses a different depth format.
    gl_FragDepth = max(0.0, (float(0xffffffu - (mark >> 8u)) - 1.0) / 16777215.0);
    uint code = mark & 255u;
    vec3 ink = vec3(0.85, 1.0, 0.015);
    if (code == 2u) {
        gl_FragColor = vec4(0.005, 0.005, 0.012, 0.75);
        return;
    }
    if (code == 3u) {
        ink = vec3(1.0, 0.035, 0.25);
    } else if (code == 4u) {
        ink = vec3(0.015, 1.0, 0.48);
    } else if (code == 5u) {
        ink = vec3(0.025, 0.75, 1.0);
    } else if (code == 6u) {
        ink = vec3(1.0, 0.45, 0.02);
    }
    gl_FragColor = vec4(ink, 0.95);
}
