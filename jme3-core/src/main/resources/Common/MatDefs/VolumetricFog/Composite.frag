#import "Common/MatDefs/VolumetricFog/Froxel.glsllib"
#import "Common/ShaderLib/FogVolumeSampling.glsllib"

uniform sampler2D m_SceneDepth;
uniform sampler3D m_IntegratedVolume;
in vec2 texCoord;
layout(location = 0) out vec4 outFog;

void main() {
    float deviceDepth = texelFetch(m_SceneDepth, ivec2(gl_FragCoord.xy), 0).r;
    float axialDepth = m_DepthRange.y;
    if (deviceDepth < 1.0) {
        vec4 world = unprojectFog(texCoord, deviceDepth);
        axialDepth = min(axialDepth, dot(m_ViewDepth, world) / world.w);
    }
    outFog = integratedFogAtDepth(m_IntegratedVolume, texCoord, axialDepth,
            m_DepthRange, m_Parallel, m_Grid.z);
}
