#import "Common/ShaderLib/SceneDepthTests.glsllib"
#import "Common/ShaderLib/VirtualTexture.glsllib"
#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/MatDefs/Terrain/Modular/TerrainIndirect.frag.glsllib"
uniform vec3 m_region1;
uniform vec3 m_region2;
uniform vec3 m_region3;
uniform vec3 m_region4;


#if defined(VT_ENABLED) && defined(VT_region1ColorMap)
    uniform vec4 m_Vtregion1ColorMap;
    #define sample_region1ColorMap(uv) vtLookup(m_region1ColorMap, uv, m_Vtregion1ColorMap)
#else
    #define sample_region1ColorMap(uv) texture2D(m_region1ColorMap, uv)
#endif

#if defined(VT_ENABLED) && defined(VT_region2ColorMap)
    uniform vec4 m_Vtregion2ColorMap;
    #define sample_region2ColorMap(uv) vtLookup(m_region2ColorMap, uv, m_Vtregion2ColorMap)
#else
    #define sample_region2ColorMap(uv) texture2D(m_region2ColorMap, uv)
#endif

#if defined(VT_ENABLED) && defined(VT_region3ColorMap)
    uniform vec4 m_Vtregion3ColorMap;
    #define sample_region3ColorMap(uv) vtLookup(m_region3ColorMap, uv, m_Vtregion3ColorMap)
#else
    #define sample_region3ColorMap(uv) texture2D(m_region3ColorMap, uv)
#endif

#if defined(VT_ENABLED) && defined(VT_region4ColorMap)
    uniform vec4 m_Vtregion4ColorMap;
    #define sample_region4ColorMap(uv) vtLookup(m_region4ColorMap, uv, m_Vtregion4ColorMap)
#else
    #define sample_region4ColorMap(uv) texture2D(m_region4ColorMap, uv)
#endif

#if defined(VT_ENABLED) && defined(VT_slopeColorMap)
    uniform vec4 m_VtslopeColorMap;
    #define sample_slopeColorMap(uv) vtLookup(m_slopeColorMap, uv, m_VtslopeColorMap)
#else
    #define sample_slopeColorMap(uv) texture2D(m_slopeColorMap, uv)
#endif

uniform sampler2D m_region1ColorMap;
uniform sampler2D m_region2ColorMap;
uniform sampler2D m_region3ColorMap;
uniform sampler2D m_region4ColorMap;
uniform sampler2D m_slopeColorMap;

uniform float m_slopeTileFactor;
uniform float m_terrainSize;

varying vec3 normal;
varying vec4 position;

vec4 GenerateTerrainColor() {
    float height = position.y;
    vec4 p = position / m_terrainSize;

    vec3 blend = abs( normal );
    blend = (blend -0.2) * 0.7;
    blend = normalize(max(blend, 0.00001));      // Force weights to sum to 1.0 (very important!)
    float b = (blend.x + blend.y + blend.z);
    blend /= vec3(b, b, b);

    vec4 terrainColor = vec4(0.0, 0.0, 0.0, 1.0);

    float m_regionMin = 0.0;
    float m_regionMax = 0.0;
    float m_regionRange = 0.0;
    float m_regionWeight = 0.0;

    vec4 slopeCol1 = sample_slopeColorMap(p.yz * m_slopeTileFactor);
    vec4 slopeCol2 = sample_slopeColorMap(p.xy * m_slopeTileFactor);

    // Terrain m_region 1.
    m_regionMin = m_region1.x;
    m_regionMax = m_region1.y;
    m_regionRange = m_regionMax - m_regionMin;
    m_regionWeight = (m_regionRange - abs(height - m_regionMax)) / m_regionRange;
    m_regionWeight = max(0.0, m_regionWeight);
    terrainColor += m_regionWeight * sample_region1ColorMap(p.xz * m_region1.z);

    // Terrain m_region 2.
    m_regionMin = m_region2.x;
    m_regionMax = m_region2.y;
    m_regionRange = m_regionMax - m_regionMin;
    m_regionWeight = (m_regionRange - abs(height - m_regionMax)) / m_regionRange;
    m_regionWeight = max(0.0, m_regionWeight);
    terrainColor += m_regionWeight * (sample_region2ColorMap(p.xz * m_region2.z));

    // Terrain m_region 3.
    m_regionMin = m_region3.x;
    m_regionMax = m_region3.y;
    m_regionRange = m_regionMax - m_regionMin;
    m_regionWeight = (m_regionRange - abs(height - m_regionMax)) / m_regionRange;
    m_regionWeight = max(0.0, m_regionWeight);
    terrainColor += m_regionWeight * sample_region3ColorMap(p.xz * m_region3.z);

    // Terrain m_region 4.
    m_regionMin = m_region4.x;
    m_regionMax = m_region4.y;
    m_regionRange = m_regionMax - m_regionMin;
    m_regionWeight = (m_regionRange - abs(height - m_regionMax)) / m_regionRange;
    m_regionWeight = max(0.0, m_regionWeight);
    terrainColor += m_regionWeight * sample_region4ColorMap(p.xz * m_region4.z);

    return (blend.y * terrainColor + blend.x * slopeCol1 + blend.z * slopeCol2);
}

#import "Common/ShaderLib/TemporalFragment.glsllib"
void main() {
    #ifdef TEMPORAL_VELOCITY
        outTemporalVelocity = temporalMotion();
    #endif
    writeTerrainColor(GenerateTerrainColor());
}
