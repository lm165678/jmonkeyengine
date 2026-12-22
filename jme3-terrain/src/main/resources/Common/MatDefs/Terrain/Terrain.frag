#import "Common/ShaderLib/SceneDepthTests.glsllib"
#import "Common/ShaderLib/VirtualTexture.glsllib"
#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/MatDefs/Terrain/Modular/TerrainIndirect.frag.glsllib"
uniform sampler2D m_Alpha;
uniform sampler2D m_Tex1;
uniform sampler2D m_Tex2;
uniform sampler2D m_Tex3;
uniform float m_Tex1Scale;
uniform float m_Tex2Scale;
uniform float m_Tex3Scale;

varying vec2 texCoord;

#ifdef TRI_PLANAR_MAPPING
  varying vec4 vVertex;
  varying vec3 vNormal;
#endif

vec4 terrainAlpha(vec2 uv) {
    #if defined(VT_ENABLED) && defined(VT_Alpha)
        return vtLookup(m_Alpha, uv, m_VtAlpha);
    #else
        return texture2D(m_Alpha, uv);
    #endif
}

vec4 terrainTex1(vec2 uv) {
    #if defined(VT_ENABLED) && defined(VT_Tex1)
        return vtLookup(m_Tex1, uv, m_VtTex1);
    #else
        return texture2D(m_Tex1, uv);
    #endif
}

vec4 terrainTex2(vec2 uv) {
    #if defined(VT_ENABLED) && defined(VT_Tex2)
        return vtLookup(m_Tex2, uv, m_VtTex2);
    #else
        return texture2D(m_Tex2, uv);
    #endif
}

vec4 terrainTex3(vec2 uv) {
    #if defined(VT_ENABLED) && defined(VT_Tex3)
        return vtLookup(m_Tex3, uv, m_VtTex3);
    #else
        return texture2D(m_Tex3, uv);
    #endif
}

#import "Common/ShaderLib/TemporalFragment.glsllib"
void main(void)
{
    #ifdef TEMPORAL_VELOCITY
        outTemporalVelocity = temporalMotion();
    #endif

    // get the alpha value at this 2D texture coord
    vec4 alpha   = terrainAlpha(texCoord.xy);

#ifdef TRI_PLANAR_MAPPING
    // tri-planar texture bending factor for this fragment's normal
    vec3 blending = abs( vNormal );
    blending = (blending -0.2) * 0.7;
    blending = normalize(max(blending, 0.00001));      // Force weights to sum to 1.0 (very important!)
    float b = (blending.x + blending.y + blending.z);
    blending /= vec3(b, b, b);

    // texture coords
    vec4 coords = vVertex;

    vec4 col1 = terrainTex1(coords.yz * m_Tex1Scale);
    vec4 col2 = terrainTex1(coords.xz * m_Tex1Scale);
    vec4 col3 = terrainTex1(coords.xy * m_Tex1Scale);
    // blend the results of the 3 planar projections.
    vec4 tex1 = col1 * blending.x + col2 * blending.y + col3 * blending.z;

    col1 = terrainTex2(coords.yz * m_Tex2Scale);
    col2 = terrainTex2(coords.xz * m_Tex2Scale);
    col3 = terrainTex2(coords.xy * m_Tex2Scale);
    // blend the results of the 3 planar projections.
    vec4 tex2 = col1 * blending.x + col2 * blending.y + col3 * blending.z;

    col1 = terrainTex3(coords.yz * m_Tex3Scale);
    col2 = terrainTex3(coords.xz * m_Tex3Scale);
    col3 = terrainTex3(coords.xy * m_Tex3Scale);
    // blend the results of the 3 planar projections.
    vec4 tex3 = col1 * blending.x + col2 * blending.y + col3 * blending.z;

#else
	vec4 tex1    = terrainTex1(texCoord.xy * m_Tex1Scale); // Tile
	vec4 tex2    = terrainTex2(texCoord.xy * m_Tex2Scale); // Tile
	vec4 tex3    = terrainTex3(texCoord.xy * m_Tex3Scale); // Tile

#endif

    vec4 outColor = tex1 * alpha.r; // Red channel
	outColor = mix( outColor, tex2, alpha.g ); // Green channel
	outColor = mix( outColor, tex3, alpha.b ); // Blue channel
    writeTerrainColor(outColor);
}
