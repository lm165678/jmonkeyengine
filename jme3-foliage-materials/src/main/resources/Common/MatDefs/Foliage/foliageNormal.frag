#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/MatDefs/Foliage/FoliageCoverage.glsllib"
varying vec3 normal;
void main() {
    foliageCoverage();
    vec3 n = gl_FrontFacing ? normal : -normal;
    gl_FragColor = vec4(n.xy * 0.5 + 0.5, -n.z * 0.5 + 0.5, 1.0);
}
