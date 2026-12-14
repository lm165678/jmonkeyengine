#import "Common/ShaderLib/GLSLCompat.glsllib"

attribute vec3 inPosition;
attribute vec2 inTexCoord;
uniform mat4 g_WorldMatrix;
uniform mat4 g_ViewProjectionMatrix;
uniform float g_Time;
uniform float m_Wind;
varying vec2 uv;

void main() {
    // Both techniques use the same clock, root weight and world-space offset.
    vec4 world = g_WorldMatrix * vec4(inPosition, 1.0);
    world.x += m_Wind * inTexCoord.y * sin(2.0 * g_Time + world.y);
    world.z += m_Wind * inTexCoord.y * cos(2.0 * g_Time + world.y);
    uv = inTexCoord;
    gl_Position = g_ViewProjectionMatrix * world;
}
