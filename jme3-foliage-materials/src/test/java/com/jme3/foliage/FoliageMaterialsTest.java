package com.jme3.foliage;

import com.jme3.app.LegacyApplication;
import com.jme3.app.state.AppStateManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.ShaderNodeDefinitionKey;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.material.Material;
import com.jme3.material.MaterialParams;
import com.jme3.math.Vector3f;
import com.jme3.system.NanoTimer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FoliageMaterialsTest {
    @Test
    void contactSettingsRoundTripIndependentlyOfRuntimeHistory() throws Exception {
        var assets = new DesktopAssetManager(true);
        var grass = FoliageMaterials.create(assets, FoliageMaterials.Kind.GRASS);
        for (String option : List.of("FoliageInteraction", "LeafResponse", "WindVertexRed")) {
            assertFalse(Boolean.TRUE.equals(grass.getParamValue(option)));
            grass.setBoolean(option, true);
        }
        assertNull(grass.getParam("FoliageContactMap"));
        var actor = new com.jme3.scene.Node("actor");
        var contact = new FoliageInteractorControl();
        assertThrows(IllegalArgumentException.class, () -> contact.setRadius(0f));
        assertThrows(IllegalArgumentException.class, () -> contact.setStrength(Float.NaN));
        contact.setRadius(0.3f);
        contact.setStrength(0.75f);
        actor.addControl(contact);
        var out = new ByteArrayOutputStream();
        new BinaryExporter().save(actor, out);
        var importer = new BinaryImporter();
        importer.setAssetManager(assets);
        var copy = (com.jme3.scene.Node) importer.load(new ByteArrayInputStream(out.toByteArray()));
        var saved = copy.getControl(FoliageInteractorControl.class);
        assertSame(copy, saved.getSpatial());
        assertEquals(0.3f, saved.getRadius());
        assertEquals(0.75f, saved.getStrength());
    }

    @Test
    void twoMeshTreeSharesBranchMotionButOnlyLeavesFlutter() {
        DesktopAssetManager assets = new DesktopAssetManager(true);
        Material leaves = FoliageMaterials.create(assets, FoliageMaterials.Kind.LEAF);
        Material bark = FoliageMaterials.create(assets, FoliageMaterials.Kind.BARK);
        leaves.setFloat("FoliageSeed", 17f);
        FoliageMaterials.configureTreeWind(leaves, bark, Vector3f.UNIT_Z, -100f, 120000f);
        for (String name : new String[]{"WindHeightAxis", "WindRootHeight", "WindHeight",
            "WindBendStart", "WindBranchStrength", "WindSpatialFrequency", "FoliageSeed"}) {
            assertEquals((Object) leaves.getParamValue(name), (Object) bark.getParamValue(name));
        }
        assertEquals(false, leaves.getParamValue("FoliageRootFromUV"));
        assertEquals(false, bark.getParamValue("FoliageRootFromUV"));
        assertEquals(0f, (Float) bark.getParamValue("WindFlutter"));
        assertTrue((Float) leaves.getParamValue("WindFlutter") > 0f);
        assertThrows(IllegalArgumentException.class, () ->
                FoliageMaterials.configureTreeWind(leaves, leaves, Vector3f.UNIT_Y, 0f, 1f));
        assertThrows(IllegalArgumentException.class, () ->
                FoliageMaterials.configureTreeWind(leaves, bark, Vector3f.ZERO, 0f, 1f));
        assertThrows(IllegalArgumentException.class, () ->
                FoliageMaterials.configureTreeWind(leaves, bark, Vector3f.UNIT_Y, 0f, 0f));
    }

    @Test
    void materialsRetainGiAndLightmapBindingsAcrossSerialization() throws Exception {
        DesktopAssetManager assets = new DesktopAssetManager(true);
        for (FoliageMaterials.Kind kind : FoliageMaterials.Kind.values()) {
            Material material = FoliageMaterials.create(assets, kind);
            material.setFloat("WindStrength", 0.2f);
            material.setFloat("FoliageSeed", 13f);
            assertEquals(Vector3f.UNIT_Y, material.getParamValue("WindHeightAxis"));
            material.setVector3("WindHeightAxis", Vector3f.UNIT_Z.clone());
            material.setFloat("WindHeight", 127221.68f);
            material.setTexture("LightMap", assets.loadTexture("Textures/Foliage/White.png"));
            for (String parameter : new String[]{"GiIrradiance", "GiMoments", "GiStaticLightmap",
                "GiDirectionalLightmap", "GiBakedDirect"}) {
                assertNotNull(material.getMaterialDef().getMaterialParam(parameter));
                material.setTexture(parameter, assets.loadTexture("Textures/Foliage/White.png"));
            }
            material.setBoolean("GiEnabled", true);
            assertNotNull(material.getMaterialDef().getMaterialParam(MaterialParams.DEFERRED_GI_PAYLOAD));
            assertNotNull(material.getMaterialDef().getMaterialParam(MaterialParams.DEFERRED_GI_IN_LIGHTING));
            assertNull(material.getParam(MaterialParams.DEFERRED_GI_PAYLOAD));
            assertNull(material.getParam(MaterialParams.DEFERRED_GI_IN_LIGHTING));
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            BinaryExporter.getInstance().save(material, output);
            BinaryImporter importer = new BinaryImporter();
            importer.setAssetManager(assets);
            Material loaded = (Material) importer.load(new ByteArrayInputStream(output.toByteArray()));
            assertEquals(0.2f, (Float) loaded.getParamValue("WindStrength"));
            assertEquals(13f, (Float) loaded.getParamValue("FoliageSeed"));
            assertEquals(Vector3f.UNIT_Z, loaded.getParamValue("WindHeightAxis"));
            assertEquals(127221.68f, (Float) loaded.getParamValue("WindHeight"));
            assertNotNull(loaded.getTextureParam("LightMap"));
            assertEquals(true, loaded.getParamValue("GiEnabled"));
            assertTrue(loaded.getMaterialDef().hasDeformationVelocity());
            for (String parameter : new String[]{"GiIrradiance", "GiMoments", "GiStaticLightmap",
                "GiDirectionalLightmap", "GiBakedDirect"}) {
                assertNotNull(loaded.getTextureParam(parameter));
            }
        }
    }

    @Test
    void nodeDefinitionsLoadAndHaveOutputs() {
        DesktopAssetManager assets = new DesktopAssetManager(true);
        for (String name : List.of("Wind", "LeafNormal", "Transmission", "DistanceFade", "Variation", "AlphaClip")) {
            var definitions = assets.loadAsset(new ShaderNodeDefinitionKey(
                    "Common/MatDefs/ShaderNodes/Foliage/" + name + ".j3sn"));
            assertEquals(1, definitions.size());
            assertFalse(definitions.get(0).getOutputs().isEmpty());
        }
    }

    @Test
    void windUpdatesDoNotChangeMaterialBatchIdentity() {
        DesktopAssetManager assets = new DesktopAssetManager(true);
        Material material = FoliageMaterials.create(assets, FoliageMaterials.Kind.GRASS);
        LegacyApplication app = new LegacyApplication();
        app.setTimer(new NanoTimer());
        FoliageWindState wind = new FoliageWindState();
        wind.initialize(new AppStateManager(app), app);
        wind.add(material);
        wind.setWind(Vector3f.UNIT_X, 0.3f, 1f, 0.5f);
        Material before = material.clone();
        for (int i = 0; i < 10; i++) {
            wind.update(1f / 60f);
        }
        assertTrue(before.contentEquals(material));
        wind.setEnabled(false);
        assertEquals(true, material.getParamValue("FoliageManualTime"));
        wind.setEnabled(true);
        assertEquals(false, material.getParamValue("FoliageManualTime"));
        assertThrows(IllegalArgumentException.class, () -> wind.setWind(Vector3f.UNIT_X, Float.NaN, 1, 0));
        wind.cleanup();
    }
}
