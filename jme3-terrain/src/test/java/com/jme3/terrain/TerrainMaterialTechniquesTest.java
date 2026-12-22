package com.jme3.terrain;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.material.Material;
import com.jme3.material.MaterialParams;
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
            assertTrue(definition.supportsSdfGi(false), name);
            assertTrue(definition.supportsSdfGi(true), name);
            if (name.contains("PBR")) {
                assertTrue(definition.supportsDeferredBakedDirect(), name);
            }
            assertNull(material.getParam("ForwardSdfGi"), name);
            assertNull(material.getParam("DeferredSdfGi"), name);
            assertTrue(Boolean.TRUE.equals(material.getParamValue("EnvironmentLighting")), name);
            assertFalse(Boolean.TRUE.equals(material.getParamValue("GiEnabled")), name);
            assertNull(material.getParam(MaterialParams.DEFERRED_GI_IN_LIGHTING), name);
            assertNotNull(definition.getMaterialParam("GiSkyVisibility"), name);
            assertNotNull(definition.getMaterialParam(MaterialParams.GI_VOLUME_DATA), name);
            assertNotNull(definition.getTechniqueDefs(TechniqueDef.SCENE_DEPTH), name);
            for (TechniqueDef technique : definition.getTechniqueDefs(TechniqueDef.SCENE_DEPTH)) {
                assertNull(technique.getShaderParamDefine("GiIrradiance"), name);
                assertNull(technique.getShaderParamDefine(MaterialParams.VT_TABLE), name);
                if (name.contains("PBR")) {
                    assertEquals("USE_FIRST_LAYER_AS_TRANSPARENCY",
                            technique.getShaderParamDefine("UseFirstLayerAsTransparency"), name);
                    assertEquals("ALPHAMAP", technique.getShaderParamDefine("AlphaMap"), name);
                }
            }
            for (String pass : List.of(TechniqueDef.DEFAULT_TECHNIQUE_NAME, TechniqueDef.G_BUFFER)) {
                assertNotNull(definition.getTechniqueDefs(pass), name);
                for (TechniqueDef technique : definition.getTechniqueDefs(pass)) {
                    assertEquals("GI_PROBES", technique.getShaderParamDefine("GiIrradiance"), name);
                    assertEquals("STATIC_PROBE_LIGHTMAP", technique.getShaderParamDefine("GiStaticLightmap"), name);
                    assertEquals("DIRECTIONAL_PROBE_LIGHTMAP", technique.getShaderParamDefine("GiDirectionalLightmap"), name);
                    assertEquals("ENVIRONMENT_LIGHTING", technique.getShaderParamDefine("EnvironmentLighting"), name);
                    if (pass.equals(TechniqueDef.G_BUFFER)) {
                        assertNotNull(definition.getMaterialParam("TemporalRigid"), name);
                        assertEquals("TEMPORAL_VELOCITY", technique.getShaderParamDefine("TemporalVelocity"), name);
                        assertEquals("DEFERRED_SDF_GI", technique.getShaderParamDefine("DeferredSdfGi"), name);
                        assertEquals("DEFERRED_GI_PAYLOAD", technique.getShaderParamDefine(MaterialParams.DEFERRED_GI_PAYLOAD), name);
                        assertEquals("DEFERRED_GI_LIGHT", technique.getShaderParamDefine(MaterialParams.DEFERRED_GI_IN_LIGHTING), name);
                    } else {
                        assertNull(technique.getShaderParamDefine("TemporalVelocity"), name);
                        assertEquals("FORWARD_SDF_GI", technique.getShaderParamDefine("ForwardSdfGi"), name);
                        assertEquals("SDFGI_FEATURES", technique.getShaderParamDefine("SdfGiFeatures"), name);
                        // GiSceneBaker uses a Forward viewport for directional sky capture.
                        assertEquals("GI_CAPTURE_SKY", technique.getShaderParamDefine("GiCaptureSkyDepth"), name);
                    }
                }
            }
        }
    }
}
