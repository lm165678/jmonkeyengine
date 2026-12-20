#define GI_HALF_SAMPLE
#define DEFERRED_SDF_GI
#import "Common/ShaderLib/Deferred/GBuffer.glsllib"
#import "Common/ShaderLib/GI/SdfGi.glsllib"

// The selected custom receiver opts into PBR normals and flags under its registry-local ID.
uniform int m_SdfGiCustomId;
// Each built-in model owns its flags and normal decoder. Zero light alpha
// is a rejected sample, never a black receiver.
layout(location = 0) out vec4 outIncident;
layout(location = 1) out vec4 outGuide;

void main() {
    outIncident = vec4(0.0);
    outGuide = vec4(0.0);
    int model = getShadingId();
    vec3 normal;
    bool useSky;
    if (model == SHADING_MODEL_PBR || model == m_SdfGiCustomId) {
        int flags = int(getGBuffer4().a);
        if (flags != 3 && flags != 7) {
            return;
        }
        useSky = flags == 7;
        normal = decodePbrNormal(getGBuffer1());
    } else if (model == SHADING_MODEL_LIGHTING) {
        int flags = int(getGBuffer4().a);
        if ((flags & 8) == 0) {
            return;
        }
        useSky = (flags & 16) != 0;
        normal = decodeLightingNormal(getGBuffer1());
    } else {
        return;
    }
    vec3 position = sdfGiPosition();
    vec3 incident = sdfGiIncident(position, normal, useSky);
    // Keep zero for non-receivers. Sign selects sky, magnitude stores its visibility.
    outIncident = vec4(incident, (useSky ? 1.0 : -1.0) * (1.0 + sdfGiSkyWeight));
    outGuide = vec4(normal, min(length(position), 65504.0));
}
