#define GI_HALF_SAMPLE
#define DEFERRED_SDF_GI
#import "Common/ShaderLib/Deferred/GBuffer.glsllib"
#import "Common/ShaderLib/GI/SdfGi.glsllib"

// The built-in PBR decoder reserves gbuffer4.a bits 1 and 2 for SDFGI and
// diffuse sky. Zero light alpha is a rejected sample, never a black receiver.
layout(location = 0) out vec4 outIncident;
layout(location = 1) out vec4 outGuide;

void main() {
    outIncident = vec4(0.0);
    outGuide = vec4(0.0);
    if (getShadingId() != SHADING_MODEL_PBR) {
        return;
    }
    int flags = int(getGBuffer4().a);
    if (flags != 3 && flags != 7) {
        return;
    }
    bool useSky = flags == 7;
    vec3 normal = decodePbrNormal(getGBuffer1());
    vec3 position = sdfGiPosition();
    outIncident = vec4(sdfGiIncident(position, normal, useSky), useSky ? 1.0 : -1.0);
    outGuide = vec4(normal, min(length(position), 65504.0));
}
