#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/Deferred/SurfaceNormals.glsllib"

uniform sampler2D m_SurfaceHeader;
uniform sampler2D m_SurfaceData;
uniform mat4 m_ViewTransform;
uniform vec4 m_NormalBackground;

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    int model = int(texelFetch(m_SurfaceHeader, pixel, 0).a);
    vec3 worldNormal;
    if (model == SHADING_MODEL_LIGHTING) {
        worldNormal = decodeLightingNormal(texelFetch(m_SurfaceData, pixel, 0));
    } else if (model == SHADING_MODEL_PBR) {
        worldNormal = decodePbrNormal(texelFetch(m_SurfaceData, pixel, 0));
    } else if (model > SHADING_MODEL_UNSHADED) {
        // DeferredPipeline admits custom IDs only if every custom writer in
        // the batch explicitly declares GBufferNormal WorldSpace.
        worldNormal = normalize(texelFetch(m_SurfaceData, pixel, 0).xyz);
    } else {
        gl_FragColor = m_NormalBackground;
        return;
    }
    // Match the view-space convention of the legacy pre-normal pass.
    vec3 normal = mat3(m_ViewTransform) * worldNormal;
    gl_FragColor = vec4(vec3(normal.xy, -normal.z) * 0.5 + 0.5, 1.0);
}
