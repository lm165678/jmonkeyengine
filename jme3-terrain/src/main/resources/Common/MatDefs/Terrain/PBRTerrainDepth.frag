#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/MatDefs/Terrain/Modular/PBRTerrainCoverage.glsllib"

#if defined(USE_FIRST_LAYER_AS_TRANSPARENCY) && defined(ALBEDOMAP_0) && defined(ALPHAMAP)
    uniform sampler2D m_AlphaMap;
    varying vec2 texCoord;
#endif

void main() {
    // Match PBRTerrainUtils_readAlphaMaps without fetching the other layers.
    float firstWeight = 1.0;
    #if defined(USE_FIRST_LAYER_AS_TRANSPARENCY) && defined(ALBEDOMAP_0) && defined(ALPHAMAP)
        firstWeight = texture2D(m_AlphaMap, texCoord).r;
    #endif
    terrainCoverage(firstWeight);
}
