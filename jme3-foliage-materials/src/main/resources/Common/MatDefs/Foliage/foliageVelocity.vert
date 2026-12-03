#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/Instancing.glsllib"
#import "Common/MatDefs/Foliage/FoliageTemporal.glsllib"
#import "Common/MatDefs/Foliage/FoliageWind.glsllib"
attribute vec3 inPosition;
attribute vec2 inTexCoord;
void main() {
    vec4 position = vec4(inPosition, 1.0);
    foliageApply(position, inTexCoord);
    gl_Position = TransformWorldViewProjection(position);
    foliageTemporalPosition(vec4(inPosition, 1.0), inTexCoord);
}
