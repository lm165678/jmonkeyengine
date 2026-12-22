#if defined(VT_ENABLED) && !defined(DISCARD_ALPHA) && !defined(VT_MASKED)
    #define VT_EARLY_OPAQUE
#endif
#import "Common/ShaderLib/SceneDepthTests.glsllib"
#import "Common/ShaderLib/VirtualTexture.glsllib"
#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/ManagedShadows.glsllib"
uniform vec4 g_ShadowIndices[NB_LIGHTS];
#import "Common/ShaderLib/GI/ProbeSampling.glsllib"
#import "Common/ShaderLib/EnvironmentLighting.glsllib"
#import "Common/ShaderLib/GI/SdfGi.glsllib"
#import "Common/ShaderLib/TransparentVolumetricFog.glsllib"

#ifdef VOLUMETRIC_FOG_BLEND
varying float fogViewDepth;
#endif

#import "Common/ShaderLib/DeferredSurface.glsllib"
#import "Common/ShaderLib/SurfaceCapture.glsllib"
#import "Common/ShaderLib/Parallax.glsllib"
#import "Common/ShaderLib/Optics.glsllib"
#ifndef VERTEX_LIGHTING
    #import "Common/ShaderLib/BlinnPhongLighting.glsllib"
    #import "Common/ShaderLib/Lighting.glsllib"
#endif

// fog - jayfella
#ifdef USE_FOG
    #import "Common/ShaderLib/MaterialFog.glsllib"
#endif 

varying vec2 texCoord;
#ifdef SEPARATE_TEXCOORD
  varying vec2 texCoord2;
#endif

varying vec3 AmbientSum;
#if defined(SDF_VOXELIZATION) && defined(HAS_GLOWMAP)
    uniform sampler2D m_GlowMap;
#endif
#if defined(SDF_VOXELIZATION) && defined(HAS_GLOWCOLOR)
    uniform vec4 m_GlowColor;
#endif
varying vec4 DiffuseSum;
varying vec3 SpecularSum;

#ifndef VERTEX_LIGHTING
    uniform mat4 g_ViewMatrix;
    uniform vec4 g_LightData[NB_LIGHTS];
    uniform int g_LightCount;
    varying vec3 vPos; 
#endif

#ifdef DIFFUSEMAP
  uniform sampler2D m_DiffuseMap;
#endif

#ifdef SPECULARMAP
  uniform sampler2D m_SpecularMap;
#endif

#ifdef PARALLAXMAP
  uniform sampler2D m_ParallaxMap;  
#endif
#if (defined(PARALLAXMAP) || (defined(NORMALMAP_PARALLAX) && defined(NORMALMAP))) && !defined(VERTEX_LIGHTING) 
    uniform float m_ParallaxHeight;
#endif

#ifdef LIGHTMAP
  uniform sampler2D m_LightMap;
#endif
  
#ifdef NORMALMAP
  uniform sampler2D m_NormalMap;   
  varying vec4 vTangent;
#endif
varying vec3 vNormal;

#ifdef ALPHAMAP
  uniform sampler2D m_AlphaMap;
#endif

#ifdef COLORRAMP
  uniform sampler2D m_ColorRamp;
#endif

uniform float m_AlphaDiscardThreshold;

#ifndef VERTEX_LIGHTING
uniform float m_Shininess;

    #ifdef USE_REFLECTION 
        uniform float m_ReflectionPower;
        uniform float m_ReflectionIntensity;
        varying vec4 refVec;

        uniform ENVMAP m_EnvMap;
    #endif
#endif

#ifndef NORMAL_TYPE
  #define NORMAL_TYPE -1.0
#endif


varying vec3 giWorldPosition;
varying vec3 giWorldNormal;
varying vec3 giDiffuseReflectance;

uniform bool g_IsFirstLightPass;
uniform vec3 g_CameraPosition;

#import "Common/ShaderLib/TemporalFragment.glsllib"

#import "Common/ShaderLib/ForwardScreen.glsllib"

void main(){
    #ifdef TEMPORAL_VELOCITY
        outTemporalVelocity = temporalMotion();
    #endif
    #if !defined(VERTEX_LIGHTING)
        #if defined(NORMALMAP)
            vec3 tbnNormal = normalize(vNormal.xyz);
            vec3 tbnTangent = normalize(vTangent.xyz - tbnNormal * dot(vTangent.xyz, tbnNormal));
            vec3 tbnBinormal = normalize(cross(tbnNormal, tbnTangent)) * vTangent.w;
            mat3 tbnMat = mat3(tbnTangent, tbnBinormal, tbnNormal);

            if (!gl_FrontFacing)
            {
                tbnMat[2] = -tbnMat[2];
            }

            vec3 viewDir = normalize(-vPos.xyz * tbnMat);
        #else
            vec3 viewDir = normalize(-vPos.xyz);
        #endif
    #endif

    vec2 newTexCoord;
     
    #if (defined(PARALLAXMAP) || (defined(NORMALMAP_PARALLAX) && defined(NORMALMAP))) && !defined(VERTEX_LIGHTING) 
     
       #ifdef STEEP_PARALLAX
           #ifdef NORMALMAP_PARALLAX
               //parallax map is stored in the alpha channel of the normal map         
               newTexCoord = steepParallaxOffset(m_NormalMap, viewDir, texCoord, m_ParallaxHeight);
           #else
               //parallax map is a texture
               newTexCoord = steepParallaxOffset(m_ParallaxMap, viewDir, texCoord, m_ParallaxHeight);         
           #endif
       #else
           #ifdef NORMALMAP_PARALLAX
               //parallax map is stored in the alpha channel of the normal map         
               newTexCoord = classicParallaxOffset(m_NormalMap, viewDir, texCoord, m_ParallaxHeight);
           #else
               //parallax map is a texture
               newTexCoord = classicParallaxOffset(m_ParallaxMap, viewDir, texCoord, m_ParallaxHeight);
           #endif
       #endif
    #else
       newTexCoord = texCoord;    
    #endif
    
   #ifdef DIFFUSEMAP
      #if defined(VT_ENABLED) && defined(VT_DiffuseMap)
          vec4 diffuseColor = vtColor(m_DiffuseMap, newTexCoord, m_VtDiffuseMap);
      #else
          vec4 diffuseColor = texture2D(m_DiffuseMap, newTexCoord);
      #endif
    #else
      vec4 diffuseColor = vec4(1.0);
    #endif

    float alpha = DiffuseSum.a * diffuseColor.a;

    #ifdef ALPHAMAP
       alpha = alpha * texture2D(m_AlphaMap, newTexCoord).r;
    #endif

    #ifdef DISCARD_ALPHA
        if(alpha < m_AlphaDiscardThreshold){
            discard;
        }
    #endif
 
    // ***********************
    // Read from textures
    // ***********************
    #if defined(NORMALMAP) && !defined(VERTEX_LIGHTING)
      #if defined(VT_ENABLED) && defined(VT_NormalMap)
          vec4 normalHeight = vtLookup(m_NormalMap, newTexCoord, m_VtNormalMap);
      #else
          vec4 normalHeight = texture2D(m_NormalMap, newTexCoord);
      #endif
      vec3 normal = normalize((normalHeight.xyz * vec3(2.0, NORMAL_TYPE * 2.0 ,2.0) - vec3(1.0, NORMAL_TYPE * 1.0,1.0)));
    #elif !defined(VERTEX_LIGHTING)
      vec3 normal = normalize(vNormal); 

      if (!gl_FrontFacing)
      {
          normal = -normal;
      }           
    #endif


        vec3 giSurfaceNormal = normalize(giWorldNormal);
        #if defined(NORMALMAP) && !defined(VERTEX_LIGHTING)
            vec3 giViewNormal = tbnMat * normal;
            giSurfaceNormal = normalize(vec3(dot(g_ViewMatrix[0].xyz, giViewNormal),
                    dot(g_ViewMatrix[1].xyz, giViewNormal), dot(g_ViewMatrix[2].xyz, giViewNormal)));
        #else
            if (!gl_FrontFacing) {
                giSurfaceNormal = -giSurfaceNormal;
            }
        #endif
    #ifdef SPECULARMAP
      vec4 specularColor = texture2D(m_SpecularMap, newTexCoord);
    #else
      vec4 specularColor = vec4(1.0);
    #endif

    #ifdef SDF_VOXELIZATION
        // Back-face lighting flips toward the projection camera. The distance
        // field needs one fixed orientation regardless of projection axis.
        vec3 glow = vec3(0.0);
        #ifdef HAS_GLOWMAP
            glow = texture2D(m_GlowMap, newTexCoord).rgb;
            #ifdef HAS_GLOWCOLOR
                glow *= m_GlowColor.rgb;
            #endif
        #elif defined(HAS_GLOWCOLOR)
            glow = m_GlowColor.rgb;
        #endif
        writeRayFluxVoxel(giWorldPosition, giWorldNormal, DiffuseSum.rgb * diffuseColor.rgb, glow, true);
        return;
    #elif defined(SURFACE_CAPTURE)
        #ifdef NORMALMAP
            vec3 captureNormal = normalize(transpose(mat3(g_ViewMatrix)) * tbnMat * normal);
        #else
            vec3 captureNormal = normalize(transpose(mat3(g_ViewMatrix)) * normal);
        #endif
        writeSurfaceAttributes(DiffuseSum.rgb * diffuseColor.rgb, captureNormal, vec3(0.0));
        return;
    #endif

    #ifdef LIGHTMAP
       vec3 lightMapColor;
       #ifdef SEPARATE_TEXCOORD
          #if defined(VT_ENABLED) && defined(VT_LightMap)
              lightMapColor = vtLookup(m_LightMap, texCoord2, m_VtLightMap).rgb;
          #else
              lightMapColor = texture2D(m_LightMap, texCoord2).rgb;
          #endif
       #else
          #if defined(VT_ENABLED) && defined(VT_LightMap)
              lightMapColor = vtLookup(m_LightMap, texCoord, m_VtLightMap).rgb;
          #else
              lightMapColor = texture2D(m_LightMap, texCoord).rgb;
          #endif
       #endif
       specularColor.rgb *= lightMapColor;
       diffuseColor.rgb  *= lightMapColor;
    #endif

    #ifdef DEFERRED_GBUFFER
        vec3 deferredDiffuse;
        vec3 deferredSpec=vec3(0.0);
        vec3 deferredBase;
        vec3 deferredN=vec3(0.0,0.0,1.0);
        vec3 deferredRef=vec3(0.0);
        float deferredFlags=0.0;
        float deferredParameter=1.0;
        int deferredModel=m_DeferredShadingId;
        #ifdef VERTEX_LIGHTING
            // Preserve vertex-lighting interpolation, but compose through the
            // deferred path. Direct lighting is evaluated by the vertex shader.
            deferredDiffuse=vec3(0.0);
            deferredBase=AmbientSum*diffuseColor.rgb+DiffuseSum.rgb*diffuseColor.rgb+SpecularSum*specularColor.rgb;
            deferredModel=3;
        #else
            deferredDiffuse=DiffuseSum.rgb*diffuseColor.rgb;
            deferredSpec=SpecularSum*specularColor.rgb;
            deferredBase=AmbientSum*diffuseColor.rgb;
            deferredParameter=m_Shininess;
            #ifdef NORMALMAP
                deferredN=normalize(transpose(mat3(g_ViewMatrix))*tbnMat*normal);
            #else
                deferredN=normalize(transpose(mat3(g_ViewMatrix))*normal);
            #endif
            #ifdef USE_REFLECTION
                vec4 environment=Optics_GetEnvColor(m_EnvMap,refVec.xyz);
                deferredRef=environment.rgb*refVec.w*specularColor.rgb;
                deferredSpec*=1.0-refVec.w;
                deferredFlags+=2.0;
            #endif
            #ifdef COLORRAMP
                deferredFlags+=1.0;
            #endif
        #endif
        #if (defined(GI_PROBES) || defined(STATIC_PROBE_LIGHTMAP)) && !defined(DEFERRED_GI_LIGHT) && !defined(DEFERRED_SDF_GI)
            deferredBase += giDiffuseReflectance * diffuseColor.rgb
                    * giSampleIrradiance(giWorldPosition, giSurfaceNormal, normalize(giWorldNormal)) / 3.14159265359;
        #endif
        #ifdef DEFERRED_SDF_GI
            // Lighting owns bits 3 and 4 of gbuffer4.a. Keep ramp, reflection
            // and baked specular flags intact. Fog already scales deferredDiffuse.
            deferredFlags += 8.0;
        #endif
    #ifdef ENVIRONMENT_LIGHTING
            #if defined(DEFERRED_GI_LIGHT) || defined(DEFERRED_SDF_GI)
                giSkyDiffuseWeight = 0.0;
            #endif
            #ifdef DEFERRED_SDF_GI
                if (g_EnvironmentData.z > 0.5) {
                    deferredFlags += 16.0;
                }
            #endif
            vec3 phongEnvironment = environmentPhong(giWorldPosition, giSurfaceNormal,
                    normalize(g_CameraPosition - giWorldPosition),
                    giDiffuseReflectance * diffuseColor.rgb, SpecularSum * specularColor.rgb,
                    m_Shininess, giEnvironmentDiffuseWeight);
            #if defined(DEFERRED_GI_LIGHT) && defined(GI_ENVIRONMENT_SPECULAR)
                // Sky diffuse is deferred above. Bit 2 moves the combined environment
                // specular to receiver.rgb; gbuffer0 already carries the diffuse response.
                deferredFlags += 4.0;
            #else
                deferredBase += phongEnvironment;
            #endif
    #endif
        float fogTransmission=1.0;
        #ifdef USE_FOG
            #ifdef FOG_LINEAR
                float f=clamp((m_LinearFog.y-fog_distance)/(m_LinearFog.y-m_LinearFog.x),0.0,1.0);
                deferredBase=mix(m_FogColor.rgb,deferredBase,f);fogTransmission*=f;
            #endif
            #ifdef FOG_EXP
                float e=clamp(exp(-fog_distance*m_ExpFog),0.0,1.0);
                deferredBase=mix(m_FogColor.rgb,deferredBase,e);fogTransmission*=e;
            #endif
            #ifdef FOG_EXPSQ
                float q=clamp(exp(-pow(fog_distance*m_ExpSqFog,2.0)),0.0,1.0);
                deferredBase=mix(m_FogColor.rgb,deferredBase,q);fogTransmission*=q;
            #endif
            deferredDiffuse*=fogTransmission;deferredSpec*=fogTransmission;deferredRef*=fogTransmission;
        #endif
        #ifdef DEFERRED_GI_LIGHT
            #ifdef ENVIRONMENT_LIGHTING
                bool deferredSky = g_EnvironmentData.z > 0.5;
            #else
                bool deferredSky = false;
            #endif
            setDeferredGiReceiver(giWorldPosition, giSurfaceNormal, normalize(giWorldNormal),
                    giDiffuseReflectance * diffuseColor.rgb * fogTransmission, deferredSky);
            #if defined(ENVIRONMENT_LIGHTING) && defined(GI_ENVIRONMENT_SPECULAR)
                deferredGiReceiver.rgb = phongEnvironment * fogTransmission;
            #endif
        #endif
        #ifdef SCREEN_REFLECTION
            outScreenEnvironment = vec4(screenPhongSpecular * fogTransmission, fogTransmission);
        #endif
        writeDeferredSurface(deferredDiffuse,deferredN,deferredParameter,deferredSpec,
                             deferredBase,alpha,deferredRef,deferredFlags,deferredModel);
        #if defined(DEFERRED_SDF_GI) && defined(ENVIRONMENT_LIGHTING)
            // Lighting owns record2.a for the sky part of its environment.
            outGBuffer2.a = sdfGiPackSky(sdfGiSkySpecular * fogTransmission, deferredBase);
        #endif
        return;
    #endif

    #ifdef VERTEX_LIGHTING
        gl_FragColor.rgb = AmbientSum.rgb  * diffuseColor.rgb 
                         + DiffuseSum.rgb  * diffuseColor.rgb
                         + SpecularSum.rgb * specularColor.rgb;                         
    #else       
        
        int i = 0;
        gl_FragColor.rgb = AmbientSum * diffuseColor.rgb;

        #ifdef USE_REFLECTION
             vec4 refColor = Optics_GetEnvColor(m_EnvMap, refVec.xyz);
        #endif

        for( int i = 0;i < NB_LIGHTS; i+=3){
            #if (defined(GL_ES) && __VERSION__ >= 300) || (!defined(GL_ES) && __VERSION__ >= 150)
            if(i >= g_LightCount * 3){
                break;
            }
            #endif
            vec4 lightColor = g_LightData[i];
            vec4 lightData1 = g_LightData[i+1];                
            vec4 lightDir;
            vec3 lightVec;            
            lightComputeDir(vPos, lightColor.w, lightData1, lightDir,lightVec);

            float spotFallOff = 1.0;
            #if __VERSION__ >= 110
                // allow use of control flow
            if(lightColor.w > 1.0){
            #endif
                spotFallOff =  computeSpotFalloff(g_LightData[i+2], lightVec);
            #if __VERSION__ >= 110
            }
            #endif
         
            #ifdef NORMALMAP         
                //Normal map -> lighting is computed in tangent space
                lightDir.xyz = normalize(lightDir.xyz * tbnMat);                
            #else
                //no Normal map -> lighting is computed in view space
                lightDir.xyz = normalize(lightDir.xyz);                
            #endif

            vec2 light = computeLighting(normal, viewDir, lightDir.xyz, lightDir.w * spotFallOff , m_Shininess);

            // Workaround, since it is not possible to modify varying variables
            vec4 SpecularSum2 = vec4(SpecularSum, 1.0);
            #ifdef USE_REFLECTION                    
                 // Interpolate light specularity toward reflection color
                 // Multiply result by specular map
                 specularColor = mix(SpecularSum2 * light.y, refColor, refVec.w) * specularColor;

                 SpecularSum2 = vec4(1.0);
                 light.y = 1.0;
            #endif

            vec3 DiffuseSum2 = DiffuseSum.rgb;
            #ifdef COLORRAMP
               DiffuseSum2.rgb  *= texture2D(m_ColorRamp, vec2(light.x, 0.0)).rgb;
               SpecularSum2.rgb *= texture2D(m_ColorRamp, vec2(light.y, 0.0)).rgb;
               light.xy = vec2(1.0);
            #endif

#ifdef SDFGI_DIRECTIONAL_SHADOWS
            if (lightColor.w < 0.5 && g_ShadowReceive) {
                vec3 sun = -transpose(mat3(g_ViewMatrix)) * lightData1.xyz;
                lightColor.rgb *= sdfGiContact(giWorldPosition - g_CameraPosition, giSurfaceNormal, sun);
            }
#endif
            #if defined(FORWARD_SCREEN) && FORWARD_SCREEN >= 4
                if (g_ShadowReceive && g_ShadowIndices[i / 3].z > 0.5) {
                    bool directional = lightColor.w < 0.5;
                    vec3 vector = directional ? -lightData1.xyz : lightData1.xyz - vPos;
                    lightColor.rgb *= forwardContact(giWorldPosition, giSurfaceNormal,
                            transpose(mat3(g_ViewMatrix)) * vector, directional);
                }
            #endif
            lightColor.rgb *= managedShadow(g_ShadowIndices[i / 3].x, giWorldPosition, giSurfaceNormal, g_ShadowReceive);
            gl_FragColor.rgb += DiffuseSum2.rgb   * lightColor.rgb * diffuseColor.rgb  * vec3(light.x) +
                                SpecularSum2.rgb * lightColor.rgb * specularColor.rgb * vec3(light.y);
        }
           
     #endif


    #if defined(FORWARD_SDF_GI)
        vec3 dynamicDiffuse = sdfGiForward(giWorldPosition - g_CameraPosition, giSurfaceNormal,
                giDiffuseReflectance * diffuseColor.rgb, g_IsFirstLightPass);
        if (m_SdfGiDebug != 0) {
            gl_FragColor = vec4(dynamicDiffuse, alpha);
            return;
        }
        gl_FragColor.rgb += dynamicDiffuse;
    #elif defined(GI_PROBES) || defined(STATIC_PROBE_LIGHTMAP)
        if (g_IsFirstLightPass) {
            gl_FragColor.rgb += giDiffuseReflectance * diffuseColor.rgb
                    * giSampleIrradiance(giWorldPosition, giSurfaceNormal, normalize(giWorldNormal)) / 3.14159265359;
        }
    #endif
    #ifdef ENVIRONMENT_LIGHTING
        if (g_IsFirstLightPass) {
            gl_FragColor.rgb += environmentPhong(giWorldPosition, giSurfaceNormal,
                    normalize(g_CameraPosition - giWorldPosition),
                    giDiffuseReflectance * diffuseColor.rgb, SpecularSum * specularColor.rgb,
                    m_Shininess, giEnvironmentDiffuseWeight);
        }
    #endif

    #ifdef FORWARD_SCREEN
        if (g_IsFirstLightPass) {
            #if (FORWARD_SCREEN & 1) != 0
                gl_FragColor.rgb += forwardBounce(giWorldPosition, giSurfaceNormal) * giDiffuseReflectance * diffuseColor.rgb;
            #endif
            #if (FORWARD_SCREEN & 2) != 0
                float screenRoughness = pow(2.0 / (max(m_Shininess, 0.0) + 2.0), 0.25);
                gl_FragColor.rgb += forwardReflection(giWorldPosition, giSurfaceNormal, screenRoughness,
                        SpecularSum * specularColor.rgb, screenPhongSpecular);
            #endif
        }
    #endif
    // add fog after the lighting because shadows will cause the fog to darken
    // which just results in the geometry looking like it's changed color
    #ifdef USE_FOG
        gl_FragColor = MaterialFog_calculateFogColor(vec4(gl_FragColor));
    #endif

    gl_FragColor.a = alpha;
    #ifdef VOLUMETRIC_FOG_BLEND
        gl_FragColor.rgb = fogTransparentSurface(gl_FragColor, fogViewDepth, g_IsFirstLightPass);
    #endif
}
