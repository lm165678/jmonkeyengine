#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/Sky/Atmosphere.glsllib"
uniform vec3 m_PlanetCamera;
uniform mat4 m_InverseViewProjection;
uniform vec3 m_WorldCamera;
uniform float m_UnitsPerKilometer;
uniform float m_AerialDistance;
uniform int m_LutMode;
uniform float m_AtlasSize;
varying vec2 texCoord;
void main() {
    vec3 direction;
    float maximum = 1e8;
    if (m_LutMode == 0) {
        direction = skyViewDirection(texCoord);
    } else {
        float slice = floor(texCoord.x * m_AtlasSize);
        vec2 uv = vec2(fract(texCoord.x * m_AtlasSize), texCoord.y);
        // Store screen endpoints at the first/last texel centers. The atlas
        // sampler applies the inverse mapping so it does not narrow the view.
        uv = (uv * m_AtlasSize - 0.5) / (m_AtlasSize - 1.0);
        vec4 world = m_InverseViewProjection * vec4(uv * 2.0 - 1.0, 1.0, 1.0);
        direction = normalize(world.xyz / world.w - m_WorldCamera);
        maximum = m_AerialDistance * pow((slice + 0.5) / m_AtlasSize, 2.0);
    }
    vec3 radiance;
    vec3 throughput;
    skyIntegrate(m_PlanetCamera, direction, maximum, radiance, throughput);
    if (m_LutMode == 2) {
        gl_FragColor = vec4(throughput, 1.0);
    } else {
        gl_FragColor = vec4(radiance, 1.0);
    }
}
