#import "Common/ShaderLib/SceneDepthTests.glsllib"
#import "Common/ShaderLib/GLSLCompat.glsllib"

varying vec2 uv;

void main() {
    // Procedural coverage has no AlphaDiscardThreshold parameter.
    if (abs(uv.x - 0.5) > 0.45 * sin(3.14159265 * uv.y)) {
        discard;
    }
    #ifdef DEPTH_ONLY
        gl_FragColor = vec4(1.0);
    #else
        gl_FragColor = vec4(0.7, 0.9, 0.05, 1.0);
    #endif
}
