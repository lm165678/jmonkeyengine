#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/MatDefs/Foliage/FoliageCoverage.glsllib"
// Single color target for the independent velocity pass.
varying vec4 temporalCurrent;
varying vec4 temporalPrevious;
uniform bool m_TemporalValid;
#ifdef TEMPORAL_GPU_INSTANCES
varying float temporalInstanceValid;
#endif
void main() {
    foliageCoverage();
    gl_FragColor = vec4(0.0);
    #ifdef TEMPORAL_GPU_INSTANCES
        if (temporalInstanceValid < 0.5) {
            return;
        }
    #endif
    if (m_TemporalValid && temporalCurrent.w > 0.0 && temporalPrevious.w > 0.0) {
        vec3 previous = temporalPrevious.xyz / temporalPrevious.w;
        gl_FragColor = vec4((temporalCurrent.xy / temporalCurrent.w - previous.xy) * 0.5,
                previous.z * 0.5 + 0.5, 1.0);
    }
}
