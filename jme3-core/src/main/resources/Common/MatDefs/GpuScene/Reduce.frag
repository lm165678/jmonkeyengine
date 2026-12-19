#import "Common/MatDefs/GpuScene/ReduceDepth.glsllib"
out vec4 color;
void main() {
    color = vec4(reduceDepth(ivec2(gl_FragCoord.xy)));
}
