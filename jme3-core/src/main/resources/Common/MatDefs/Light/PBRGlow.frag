#import "Common/ShaderLib/VirtualTexture.glsllib"
#import "Common/ShaderLib/GLSLCompat.glsllib"
#if defined(NEED_TEXCOORD1) 
    varying vec2 texCoord1;
#else 
    varying vec2 texCoord;
#endif


#ifdef HAS_EMISSIVEMAP
  uniform sampler2D m_EmissiveMap;
#endif

#ifdef HAS_EMISSIVECOLOR
  uniform vec4 m_Emissive;
#endif


void main(){
    #ifdef HAS_EMISSIVEMAP
        #ifdef HAS_EMISSIVECOLOR
           vec4 color = m_Emissive;
        #else
           vec4 color = vec4(1.0);
        #endif

        #if defined(NEED_TEXCOORD1) 
           #if defined(VT_ENABLED) && defined(VT_EmissiveMap)
               gl_FragColor = vtLookup(m_EmissiveMap, texCoord1, m_VtEmissiveMap) * color;
           #else
               gl_FragColor = texture2D(m_EmissiveMap, texCoord1) * color;
           #endif
        #else 
           #if defined(VT_ENABLED) && defined(VT_EmissiveMap)
               gl_FragColor = vtLookup(m_EmissiveMap, texCoord, m_VtEmissiveMap) * color;
           #else
               gl_FragColor = texture2D(m_EmissiveMap, texCoord) * color;
           #endif
        #endif
    #else
        #ifdef HAS_EMISSIVECOLOR
            gl_FragColor =  m_Emissive;
        #else
            gl_FragColor = vec4(0.0);
        #endif
    #endif
}
