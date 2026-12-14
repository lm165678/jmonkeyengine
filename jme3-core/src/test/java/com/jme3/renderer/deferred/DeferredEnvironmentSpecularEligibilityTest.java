package com.jme3.renderer.deferred;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.light.EnvironmentLight;
import com.jme3.light.LightProbe;
import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.material.MaterialParams;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.scene.shape.Box;
import com.jme3.shader.VarType;
import com.jme3.texture.Texture2D;
import org.junit.Test;
import static org.junit.Assert.*;

public class DeferredEnvironmentSpecularEligibilityTest {
    @Test
    public void combinedLocalAndSkyUsesLightingGi() {
        Material material = material();
        Geometry mixed = receiver(material);
        EnvironmentLight sky = new EnvironmentLight();
        sky.setReady(true);
        mixed.addLight(sky);
        LightProbe local = new LightProbe();
        local.setReady(true);
        mixed.addLight(local);
        mixed.updateGeometricState();
        DeferredBatch batch = new DeferredBatch();
        batch.geometries.add(mixed);
        DeferredProbeGi selected = DeferredProbeGi.select(batch);
        assertNotNull(selected);
        assertTrue(selected.includes(mixed));
        mixed.setMobility(Mobility.Static);
        assertNull(DeferredProbeGi.select(batch));
    }

    @Test
    public void localOnlyAndSkyReceiversCanShareLightingGiInEitherOrder() {
        Material material = material();
        EnvironmentLight sky = new EnvironmentLight();
        sky.setReady(true);
        Geometry skyOnly = receiver(material);
        skyOnly.addLight(sky);
        skyOnly.updateGeometricState();
        Geometry localOnly = receiver(material);
        LightProbe local = new LightProbe();
        local.setReady(true);
        localOnly.addLight(local);
        localOnly.updateGeometricState();
        DeferredBatch batch = new DeferredBatch();
        batch.geometries.add(localOnly);
        batch.geometries.add(skyOnly);
        DeferredProbeGi selected = DeferredProbeGi.select(batch);
        assertNotNull(selected);
        assertTrue(selected.includes(skyOnly));
        assertTrue(selected.includes(localOnly));
        batch.geometries.clear();
        batch.geometries.add(skyOnly);
        batch.geometries.add(localOnly);
        Geometry other = receiver(material);
        EnvironmentLight otherSky = new EnvironmentLight();
        otherSky.setReady(true);
        other.addLight(otherSky);
        other.addLight(local);
        other.updateGeometricState();
        batch.geometries.add(other);
        selected = DeferredProbeGi.select(batch);
        assertNotNull(selected);
        assertTrue(selected.includes(skyOnly));
        assertTrue(selected.includes(localOnly));
        assertFalse(selected.includes(other));
    }

    @Test
    public void singleGridIgnoresUnusedArraySamplerButMultiVolumeRequiresSharedMetadata() {
        Material plain = material();
        plain.getMaterialDef().addMaterialParam(VarType.Int, MaterialParams.GI_VOLUME_COUNT, 0);
        plain.getMaterialDef().addMaterialParamTexture(VarType.Texture2D, MaterialParams.GI_VOLUME_DATA,
                com.jme3.texture.image.ColorSpace.Linear, null);
        plain.setInt(MaterialParams.GI_VOLUME_COUNT, 0);
        Material array = plain.clone();
        array.setTexture(MaterialParams.GI_VOLUME_DATA, new Texture2D(1, 1, com.jme3.texture.Image.Format.RGBA32F));
        Geometry first = receiver(plain);
        Geometry second = receiver(array);
        DeferredBatch batch = new DeferredBatch();
        batch.geometries.add(first);
        batch.geometries.add(second);
        assertTrue(DeferredProbeGi.select(batch).includes(second));
        batch.geometries.clear();
        batch.geometries.add(second);
        batch.geometries.add(first);
        assertTrue(DeferredProbeGi.select(batch).includes(first));
        plain.setInt(MaterialParams.GI_VOLUME_COUNT, 1);
        array.setInt(MaterialParams.GI_VOLUME_COUNT, 1);
        plain.setTexture(MaterialParams.GI_VOLUME_DATA, new Texture2D(1, 1, com.jme3.texture.Image.Format.RGBA32F));
        assertFalse(DeferredProbeGi.select(batch).includes(first));
    }

    private Material material() {
        MaterialDef definition = new MaterialDef(new DesktopAssetManager(false), "Eligibility");
        definition.addMaterialParam(VarType.Boolean, MaterialParams.DEFERRED_GI_PAYLOAD, null);
        definition.addMaterialParam(VarType.Boolean, "GiEnabled", true);
        definition.addMaterialParam(VarType.Boolean, "GiBakeBounce", false);
        definition.addMaterialParamTexture(VarType.Texture2D, "GiIrradiance", com.jme3.texture.image.ColorSpace.Linear, null);
        definition.addMaterialParamTexture(VarType.Texture2D, "GiMoments", com.jme3.texture.image.ColorSpace.Linear, null);
        Material material = new Material(definition);
        material.setTexture("GiIrradiance", new Texture2D(1, 1, com.jme3.texture.Image.Format.RGBA32F));
        material.setTexture("GiMoments", new Texture2D(1, 1, com.jme3.texture.Image.Format.RGBA32F));
        return material;
    }

    private Geometry receiver(Material material) {
        Geometry geometry = new Geometry("Receiver", new Box(1, 1, 1));
        geometry.setMaterial(material);
        geometry.setMobility(Mobility.Dynamic);
        return geometry;
    }
}
