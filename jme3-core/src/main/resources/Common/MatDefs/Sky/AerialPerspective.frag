#import "Common/ShaderLib/GLSLCompat.glsllib"
uniform sampler2D m_SceneColor;
uniform sampler2D m_SceneDepth;
uniform sampler2D m_AerialRadiance;
uniform sampler2D m_AerialTransmittance;
uniform mat4 m_InverseViewProjection;
uniform vec3 m_WorldCamera;
uniform float m_UnitsPerKilometer;
uniform float m_AerialDistance;
uniform float m_AtlasSize;
uniform float m_Intensity;
uniform vec4 m_SceneViewport;
varying vec2 texCoord;
vec3 aerialSample(sampler2D atlas, float slice) {
    vec2 uv = (texCoord * (m_AtlasSize - 1.0) + 0.5) / m_AtlasSize;
    uv.x = (uv.x + slice) / m_AtlasSize;
    return texture2D(atlas, uv).rgb;
}
void main() {
    vec2 sceneUv = m_SceneViewport.xy + texCoord * m_SceneViewport.zw;
    vec4 source = texture2D(m_SceneColor, sceneUv);
    float depth = texture2D(m_SceneDepth, sceneUv).r;
    if (depth >= 0.999999) {
        gl_FragColor = source;
        return;
    }
    vec4 world = m_InverseViewProjection * vec4(texCoord * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
    float distance = length(world.xyz / world.w - m_WorldCamera) / m_UnitsPerKilometer;
    float z = sqrt(clamp(distance / m_AerialDistance, 0.0, 1.0)) * m_AtlasSize - 0.5;
    float lower = max(0.0, floor(z));
    float upper = min(m_AtlasSize - 1.0, lower + 1.0);
    float blend = clamp(z - lower, 0.0, 1.0);
    vec3 scattering = mix(aerialSample(m_AerialRadiance, lower), aerialSample(m_AerialRadiance, upper), blend);
    vec3 attenuation = mix(aerialSample(m_AerialTransmittance, lower), aerialSample(m_AerialTransmittance, upper), blend);
    // Fade the first slice to the exact zero-distance identity.
    float nearWeight = clamp(4.0 * (z + 0.5) * (z + 0.5), 0.0, 1.0);
    gl_FragColor = vec4(source.rgb * mix(vec3(1.0), attenuation, nearWeight) + scattering * m_Intensity * nearWeight, source.a);
}
