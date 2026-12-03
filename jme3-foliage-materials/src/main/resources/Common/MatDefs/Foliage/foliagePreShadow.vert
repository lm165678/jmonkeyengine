// Independent foliage entry point; shared PBR/GI libraries are unchanged.
#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/Instancing.glsllib"
#import "Common/ShaderLib/Skinning.glsllib"
#import "Common/ShaderLib/MorphAnim.glsllib"

attribute vec3 inPosition;
attribute vec2 inTexCoord;

varying vec2 texCoord;

#import "Common/MatDefs/Foliage/FoliageWind.glsllib"
void main(){
    vec4 modelSpacePos = vec4(inPosition, 1.0);

   #ifdef NUM_MORPH_TARGETS
           Morph_Compute(modelSpacePos);
   #endif

   #ifdef NUM_BONES
       Skinning_Compute(modelSpacePos);
   #endif
    foliageApply(modelSpacePos, inTexCoord.xy);
    gl_Position = TransformWorldViewProjection(modelSpacePos);
    texCoord = inTexCoord;
}
