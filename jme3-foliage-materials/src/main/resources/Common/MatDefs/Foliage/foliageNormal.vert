// Independent foliage entry point; shared PBR/GI libraries are unchanged.
#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/Instancing.glsllib"
#import "Common/ShaderLib/Skinning.glsllib"

attribute vec3 inPosition;
attribute vec3 inNormal;
attribute vec4 inTexCoord;

varying vec3 normal;
varying vec2 texCoord;

#import "Common/MatDefs/Foliage/FoliageWind.glsllib"
void main(void)
{
   texCoord=inTexCoord.xy;
   vec4 modelSpacePos = vec4(inPosition, 1.0);
   vec3 modelSpaceNormals = inNormal;
   #ifdef NUM_BONES
       Skinning_Compute(modelSpacePos,modelSpaceNormals);
   #endif
   normal = normalize(TransformNormal(modelSpaceNormals));
#ifdef BILLBOARD_CARD
    normal = mat3(g_ViewMatrix) * cardNormal(g_ViewProjectionMatrix);
#endif
   foliageApply(modelSpacePos, inTexCoord.xy);
    gl_Position = TransformWorldViewProjection(modelSpacePos);
}
