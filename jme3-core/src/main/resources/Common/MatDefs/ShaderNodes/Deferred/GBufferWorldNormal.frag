#import "Common/ShaderLib/Deferred/WorldNormal.glsllib"

// The GLSL150 node generator uses a single output array in MRT order.
out vec4 outFragData[5];
uniform int m_DeferredShadingId;
uniform bool g_ShadowReceive;

void main() {
    outFragData[0] = vec4(gbuffer0.rgb, float(m_DeferredShadingId) + (g_ShadowReceive ? 0.0 : 0.25));
    outFragData[1] = vec4(encodeGBufferWorldNormal(worldNormal), gbuffer1W);
    outFragData[2] = gbuffer2;
    outFragData[3] = gbuffer3;
    outFragData[4] = gbuffer4;
}
