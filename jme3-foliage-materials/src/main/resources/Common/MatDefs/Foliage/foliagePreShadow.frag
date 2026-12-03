#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/MatDefs/Foliage/FoliageCoverage.glsllib"
void main() {
    foliageCoverage();
    gl_FragColor = vec4(1.0);
}
