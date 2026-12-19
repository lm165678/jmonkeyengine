#if defined(VT_ENABLED) && !defined(DISCARD_ALPHA) && !defined(VT_MASKED)
    #define VT_EARLY_OPAQUE
#endif
#import "Common/ShaderLib/SceneDepthTests.glsllib"
#import "Common/ShaderLib/VirtualTexture.glsllib"
#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/ManagedShadows.glsllib"
uniform float g_ShadowIndex;
#import "Common/ShaderLib/GI/ProbeSampling.glsllib"
#import "Common/ShaderLib/EnvironmentLighting.glsllib"
#import "Common/ShaderLib/GI/SdfGi.glsllib"

#import "Common/ShaderLib/Parallax.glsllib"
#import "Common/ShaderLib/Optics.glsllib"
#ifndef VERTEX_LIGHTING
    #import "Common/ShaderLib/BlinnPhongLighting.glsllib"
    #import "Common/ShaderLib/Lighting.glsllib"
#endif

#ifdef USE_FOG
    #import "Common/ShaderLib/MaterialFog.glsllib"
#endif 

#ifdef HSV_OFFSET
    #import "Common/ShaderLib/HSVUtils.glsllib"
    uniform vec3 m_HSVOffset;
#endif

varying vec2 texCoord;
#ifdef SEPARATE_TEXCOORD
  varying vec2 texCoord2;
#endif

varying vec3 AmbientSum;
varying vec4 DiffuseSum;
varying vec3 SpecularSum;

#ifndef VERTEX_LIGHTING
  uniform vec4 g_LightDirection;
#if defined(SDFGI_DIRECTIONAL_SHADOWS) || (defined(FORWARD_SCREEN) && FORWARD_SCREEN >= 4)
  uniform vec4 g_LightColor;
  uniform vec4 g_LightPosition;
#endif
  //varying vec3 vPosition;
  varying vec3 vViewDir;
  varying vec4 vLightDir;
  varying vec3 lightVec;
#else
  varying vec2 vertexLightValues;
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
    varying vec3 vViewDirPrlx;
#endif

#ifdef LIGHTMAP
  uniform sampler2D m_LightMap;
#endif
  
#ifdef NORMALMAP
  uniform sampler2D m_NormalMap;   
#else
  varying vec3 vNormal;
#endif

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
#if defined(NORMALMAP) && !defined(VERTEX_LIGHTING)
varying vec4 giWorldTangent;
#endif
varying vec3 giDiffuseReflectance;

uniform bool g_IsFirstLightPass;
uniform vec3 g_CameraPosition;

#import "Common/ShaderLib/TemporalFragment.glsllib"

#import "Common/ShaderLib/ForwardScreen.glsllib"

void main(){
    #ifdef TEMPORAL_VELOCITY
        outTemporalVelocity = temporalMotion();
    #endif
    vec2 newTexCoord;
     
    #if (defined(PARALLAXMAP) || (defined(NORMALMAP_PARALLAX) && defined(NORMALMAP))) && !defined(VERTEX_LIGHTING) 
     
       #ifdef STEEP_PARALLAX
           #ifdef NORMALMAP_PARALLAX
               //parallax map is stored in the alpha channel of the normal map         
               newTexCoord = steepParallaxOffset(m_NormalMap, vViewDirPrlx, texCoord, m_ParallaxHeight);
           #else
               //parallax map is a texture
               newTexCoord = steepParallaxOffset(m_ParallaxMap, vViewDirPrlx, texCoord, m_ParallaxHeight);         
           #endif
       #else
           #ifdef NORMALMAP_PARALLAX
               //parallax map is stored in the alpha channel of the normal map         
               newTexCoord = classicParallaxOffset(m_NormalMap, vViewDirPrlx, texCoord, m_ParallaxHeight);
           #else
               //parallax map is a texture
               newTexCoord = classicParallaxOffset(m_ParallaxMap, vViewDirPrlx, texCoord, m_ParallaxHeight);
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

    #ifdef HSV_OFFSET
        diffuseColor.rgb = alterColorWithHsvOffset(diffuseColor.rgb, m_HSVOffset);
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
      // Note we invert directx style normal maps to opengl style
      vec3 normal = normalize((normalHeight.xyz * vec3(2.0,NORMAL_TYPE * 2.0,2.0) - vec3(1.0,NORMAL_TYPE * 1.0,1.0)));
      #ifdef LATC
        normal.z = sqrt(1.0 - (normal.x * normal.x) - (normal.y * normal.y));
      #endif      
    #elif !defined(VERTEX_LIGHTING)
      vec3 normal = vNormal;
      #if !defined(LOW_QUALITY) && !defined(V_TANGENT)
         normal = normalize(normal);
      #endif
    #endif


        vec3 giSurfaceNormal = normalize(giWorldNormal);
        #if defined(NORMALMAP) && !defined(VERTEX_LIGHTING)
            vec3 giTangent = normalize(giWorldTangent.xyz - giSurfaceNormal * dot(giWorldTangent.xyz, giSurfaceNormal));
            vec3 giBitangent = cross(giSurfaceNormal, giTangent) * giWorldTangent.w;
            giSurfaceNormal = normalize(mat3(giTangent, giBitangent, giSurfaceNormal) * normal);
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

    #ifdef FORWARD_SDF_GI
        vec3 dynamicDiffuse = sdfGiForward(giWorldPosition - g_CameraPosition, giSurfaceNormal,
                giDiffuseReflectance * diffuseColor.rgb, g_IsFirstLightPass);
        if (m_SdfGiDebug != 0) {
            gl_FragColor = vec4(dynamicDiffuse, alpha);
            return;
        }
    #endif
    #ifdef VERTEX_LIGHTING
       vec2 light = vertexLightValues.xy;
       #ifdef COLORRAMP
            diffuseColor.rgb  *= texture2D(m_ColorRamp, vec2(light.x, 0.0)).rgb;
            specularColor.rgb *= texture2D(m_ColorRamp, vec2(light.y, 0.0)).rgb;
            light.xy = vec2(1.0);
       #endif

       gl_FragColor.rgb =  AmbientSum     * diffuseColor.rgb + 
                           (DiffuseSum.rgb * diffuseColor.rgb  * vec3(light.x) +
                           SpecularSum * specularColor.rgb * vec3(light.y))
                           * managedShadow(g_ShadowIndex, giWorldPosition, giSurfaceNormal, g_ShadowReceive);
    #else
       vec4 lightDir = vLightDir;
       lightDir.xyz = normalize(lightDir.xyz);
       vec3 viewDir = normalize(vViewDir);
       float spotFallOff = 1.0;

       #if __VERSION__ >= 110
        // allow use of control flow
        if(g_LightDirection.w != 0.0){
       #endif
          spotFallOff =  computeSpotFalloff(g_LightDirection, lightVec);
       #if __VERSION__ >= 110
          if(spotFallOff <= 0.0){
              gl_FragColor.rgb = AmbientSum * diffuseColor.rgb;
              gl_FragColor.a   = alpha;

    #if defined(FORWARD_SDF_GI)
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

              return;
          }
         }        
       #endif

       vec2   light = computeLighting(normal, viewDir, lightDir.xyz, lightDir.w * spotFallOff, m_Shininess) ;
       #if defined(FORWARD_SCREEN) && FORWARD_SCREEN >= 4
           if (g_ContactLight && g_ShadowReceive) {
               bool directional = g_LightColor.w < 0.5;
               light *= forwardContact(giWorldPosition, giSurfaceNormal,
                       directional ? -g_LightPosition.xyz : g_LightPosition.xyz - giWorldPosition, directional);
           }
       #endif
       #ifdef COLORRAMP
            diffuseColor.rgb  *= texture2D(m_ColorRamp, vec2(light.x, 0.0)).rgb;
            specularColor.rgb *= texture2D(m_ColorRamp, vec2(light.y, 0.0)).rgb;
            light.xy = vec2(1.0);
       #endif

       // Workaround, since it is not possible to modify varying variables
       vec4 SpecularSum2 = vec4(SpecularSum, 1.0);
       #ifdef USE_REFLECTION
            vec4 refColor = Optics_GetEnvColor(m_EnvMap, refVec.xyz);

            // Interpolate light specularity toward reflection color
            // Multiply result by specular map
            specularColor = mix(SpecularSum2 * light.y, refColor, refVec.w) * specularColor;

            SpecularSum2 = vec4(1.0);
            light.y = 1.0;
       #endif

#ifdef SDFGI_DIRECTIONAL_SHADOWS
       if (g_LightColor.w < 0.5 && g_ShadowReceive) {
           light *= sdfGiContact(giWorldPosition - g_CameraPosition, giSurfaceNormal, -g_LightPosition.xyz);
       }
#endif
       gl_FragColor.rgb =  AmbientSum       * diffuseColor.rgb  +
                           (DiffuseSum.rgb * diffuseColor.rgb * vec3(light.x) +
                           SpecularSum2.rgb * specularColor.rgb * vec3(light.y))
                           * managedShadow(g_ShadowIndex, giWorldPosition, giSurfaceNormal, g_ShadowReceive);
    #endif


    #if defined(FORWARD_SDF_GI)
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
}
