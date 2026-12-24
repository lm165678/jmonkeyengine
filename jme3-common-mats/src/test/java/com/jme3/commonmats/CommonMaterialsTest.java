package com.jme3.commonmats;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.material.Material;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CommonMaterialsTest {
    @Test
    void presetsLoadAsIndependentPbrMaterials() {
        DesktopAssetManager assets = new DesktopAssetManager(true);
        Material matte = assets.loadMaterial(CommonMaterials.MATTE);
        assertEquals("Common/MatDefs/Light/PBRLighting.j3md", matte.getMaterialDef().getAssetName());
        assertEquals(0f, (Float) matte.getParamValue("Metallic"));
        matte.setFloat("Roughness", 0.4f);
        assertEquals(0.85f, (Float) assets.loadMaterial(CommonMaterials.MATTE).getParamValue("Roughness"));
    }

    @Test
    void metalSurvivesBinaryRoundTrip() throws IOException {
        DesktopAssetManager assets = new DesktopAssetManager(true);
        Material metal = assets.loadMaterial(CommonMaterials.POLISHED_METAL);
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(metal, data);
        BinaryImporter importer = BinaryImporter.getInstance();
        importer.setAssetManager(assets);
        Material loaded = (Material) importer.load(data.toByteArray());
        assertEquals("Common/MatDefs/Light/PBRLighting.j3md", loaded.getMaterialDef().getAssetName());
        assertEquals(1f, (Float) loaded.getParamValue("Metallic"));
        assertEquals(0.2f, (Float) loaded.getParamValue("Roughness"));
    }
}
