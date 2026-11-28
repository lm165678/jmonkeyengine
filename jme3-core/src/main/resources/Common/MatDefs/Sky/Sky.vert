#import "Common/ShaderLib/GLSLCompat.glsllib"
uniform mat4 g_ViewMatrix;
uniform mat4 g_ProjectionMatrix;
uniform mat3 m_SkyRotation;
attribute vec3 inPosition;
varying vec3 skyDirection;
void main() {
    vec4 p = g_ProjectionMatrix * vec4((g_ViewMatrix * vec4(inPosition, 0.0)).xyz, 1.0);
    gl_Position = p.xyww;
    #ifdef TEXTURED
        skyDirection = m_SkyRotation * normalize(inPosition);
    #else
        skyDirection = normalize(inPosition);
    #endif
}
