#import "ShaderOrder/first.glsllib"
#import "ShaderOrder/second.glsllib"
void main() { gl_FragColor = vec4(firstValue() + secondValue()); }
