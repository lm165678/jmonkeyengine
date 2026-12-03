package com.jme3.material;

import com.jme3.shader.VarType;
import org.junit.Test;
import static org.junit.Assert.*;

/** Disabled and auxiliary terrain variants must omit optional detail bindings. */
public class TerrainDetailBindingsTest {
    @Test
    public void disabledSurfaceAndAuxiliaryTechniquesOmitOnlyNewTextures() {
        MaterialDef definition = new MaterialDef(null, "Terrain binding policy");
        definition.addMaterialParam(VarType.Boolean, "TerrainDetailPreservation", false);
        Material material = new Material(definition);
        TechniqueDef surface = new TechniqueDef("Default", 0);
        surface.addShaderParamDefine("TerrainDetailPreservation", VarType.Boolean,
                "TERRAIN_DETAIL_PRESERVATION");
        int detail = surface.getShaderParamDefineId("TerrainDetailPreservation");
        Technique technique = new Technique(material, surface);
        assertTrue(technique.omitsTerrainDetailTexture("DetailMap_0"));
        assertTrue(technique.omitsTerrainDetailTexture("DetailTextureArray"));
        assertFalse(technique.omitsTerrainDetailTexture("NormalMap_0"));
        assertFalse(technique.omitsTerrainDetailTexture("HeightTextureArray"));
        technique.getDynamicDefines().set(detail, true);
        assertFalse(technique.omitsTerrainDetailTexture("DetailTextureArray"));
        Technique auxiliary = new Technique(material, new TechniqueDef("PreShadow", 0));
        assertTrue(auxiliary.omitsTerrainDetailTexture("DetailTextureArray"));
        Material ordinary = new Material(new MaterialDef(null, "Unrelated custom material"));
        assertFalse(new Technique(ordinary, surface).omitsTerrainDetailTexture("DetailMap_0"));
    }
}
