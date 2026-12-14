#import "Common/ShaderLib/Deferred/CustomGBuffer.glsllib"

in vec3 normal;
uniform float m_Weight;

void main() {
    // Write application records first. The helper owns only gbuffer1.xyz.
    writeGBuffer(vec4(0.0), vec4(0.0, 0.0, 0.0, m_Weight),
            vec4(0.0), vec4(0.0), vec4(0.0), m_DeferredShadingId);
    // Scale deliberately so the verification also checks normalization.
    writeGBufferWorldNormal(normal * 2.0);
}
