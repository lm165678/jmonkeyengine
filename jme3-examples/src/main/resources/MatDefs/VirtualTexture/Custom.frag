#import "Common/ShaderLib/SceneDepthTests.glsllib"
#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/VirtualTexture.glsllib"

#ifndef DEPTH_ONLY
    varying vec2 texCoord1;
    uniform sampler2D m_SurfaceTex;
    #if defined(VT_ENABLED) && defined(USE_SURFACE_PAGES)
        uniform vec4 m_PageInfo;
    #endif
#endif

void main() {
    #ifndef DEPTH_ONLY
        #if defined(VT_ENABLED) && defined(USE_SURFACE_PAGES)
            gl_FragColor = vtLookup(m_SurfaceTex, texCoord1, m_PageInfo);
        #else
            gl_FragColor = texture2D(m_SurfaceTex, texCoord1);
        #endif
    #endif
}
