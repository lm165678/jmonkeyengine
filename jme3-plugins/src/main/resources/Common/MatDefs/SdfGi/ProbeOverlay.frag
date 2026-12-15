#import "Common/ShaderLib/GI/ProbeMath.glsllib"
uniform sampler2D m_SdfGiIrradiance;
uniform sampler2D m_SdfGiMoments;
uniform int m_SdfGiCount;
uniform int m_SdfGiProbeMode;
#import "Common/ShaderLib/GI/SdfGiProbeMarker.glsllib"

in vec4 nearPoint;
in vec4 farPoint;
in vec4 probeGrid;
in vec4 probeMeta;
in vec3 probeTile;
out vec4 outColor;

void main() {
    // The alpha lane holds an integer version, even at the 1024 boundary.
    vec4 meta = vec4(probeMeta.xyz, round(probeMeta.w));
    if (!sdfGiMarkerVisible(meta)) {
        discard;
    }
    vec3 start = nearPoint.xyz / nearPoint.w;
    vec3 ray = farPoint.xyz - start * farPoint.w;
    float scale = length(ray);
    ray /= scale;
    vec3 center = (probeGrid.xyz - start) * probeGrid.w;
    ivec3 tile = ivec3(round(probeTile));
    vec3 color;
    float hit = 1e30;
    if (!sdfGiMarkerHit(center, ray, 0.0, hit, tile.z, tile.xy, meta, color)) {
        discard;
    }
    // Use the sphere surface depth, including for orthographic and infinite
    // projections. Hardware depth testing hides markers behind opaque walls.
    float distanceToHit = hit / probeGrid.w;
    float depth = distanceToHit * nearPoint.w / (scale + distanceToHit * (nearPoint.w - farPoint.w));
    if (depth < 0.0 || depth > 1.0) {
        discard;
    }
    gl_FragDepth = depth;
    outColor = vec4(color, 1.0);
}
