package com.jme3.terrain;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.material.Material;
import com.jme3.material.TechniqueDef;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TerrainMaterialTechniquesTest {
    @Test
    void allBuiltInTerrainMaterialsDeclareDepthAndDeferredReceivers() {
        var assets = new DesktopAssetManager(true);
        for (String name : List.of("Terrain", "TerrainLighting", "HeightBasedTerrain",
                "PBRTerrain", "AdvancedPBRTerrain")) {
            Material material = new Material(assets, "Common/MatDefs/Terrain/" + name + ".j3md");
            var definition = material.getMaterialDef();
            assertTrue(Boolean.TRUE.equals(material.getParamValue("EnvironmentLighting")), name);
            assertFalse(Boolean.TRUE.equals(material.getParamValue("GiEnabled")), name);
            assertNull(material.getParam("DeferredGiInLighting"), name);
            assertNotNull(definition.getMaterialParam("GiSkyVisibility"), name);
            assertNotNull(definition.getMaterialParam("GiVolumeData"), name);
            assertNotNull(definition.getTechniqueDefs("SceneDepth"), name);
            for (TechniqueDef technique : definition.getTechniqueDefs("SceneDepth")) {
                assertNull(technique.getShaderParamDefine("GiIrradiance"), name);
                assertNull(technique.getShaderParamDefine("VtTable"), name);
                if (name.contains("PBR")) {
                    assertEquals("USE_FIRST_LAYER_AS_TRANSPARENCY",
                            technique.getShaderParamDefine("UseFirstLayerAsTransparency"), name);
                    assertEquals("ALPHAMAP", technique.getShaderParamDefine("AlphaMap"), name);
                }
            }
            for (String pass : List.of(TechniqueDef.DEFAULT_TECHNIQUE_NAME, "GBuffer")) {
                assertNotNull(definition.getTechniqueDefs(pass), name);
                for (TechniqueDef technique : definition.getTechniqueDefs(pass)) {
                    assertEquals("GI_PROBES", technique.getShaderParamDefine("GiIrradiance"), name);
                    assertEquals("ENVIRONMENT_LIGHTING", technique.getShaderParamDefine("EnvironmentLighting"), name);
                    if (pass.equals("GBuffer")) {
                        assertEquals("DEFERRED_GI_PAYLOAD", technique.getShaderParamDefine("DeferredGiPayload"), name);
                        assertEquals("DEFERRED_GI_LIGHT", technique.getShaderParamDefine("DeferredGiInLighting"), name);
                    } else {
                        // GiSceneBaker uses a Forward viewport for directional sky capture.
                        assertEquals("GI_CAPTURE_SKY", technique.getShaderParamDefine("GiCaptureSkyDepth"), name);
                    }
                }
            }
        }
    }
}
