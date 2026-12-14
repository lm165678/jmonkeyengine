package com.jme3.material;

import com.jme3.asset.AssetManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.environment.gi.GiProbeData;
import com.jme3.environment.gi.GiProbeGrid;
import com.jme3.environment.gi.GiProbeSet;
import com.jme3.light.EnvironmentLight;
import com.jme3.light.LightList;
import com.jme3.material.logic.TechniqueDefLogic;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.shader.DefineList;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.system.NullRenderer;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import java.util.Arrays;
import java.util.EnumSet;
import org.junit.Test;
import static org.junit.Assert.*;

public class GiEnvironmentSpecularTechniqueTest {
    @Test
    public void automaticMacroRestoresLegacySourceWithoutAuthoringMaterialParameters() throws Exception {
        MaterialDef definition = definition(true);
        Material material = new Material(definition);
        TechniqueDef techniqueDef = definition.getTechniqueDefs("Default").get(0);
        Technique technique = new Technique(material, techniqueDef);
        TechniqueDef oldDef = definition(false).getTechniqueDefs("Default").get(0);
        assertEquals(oldDef.getShaderParamDefineId("GiIrradiance"), techniqueDef.getShaderParamDefineId("GiIrradiance"));
        DefineList oldDefines = oldDef.createDefineList();
        oldDefines.set(oldDef.getShaderParamDefineId("GiIrradiance"), true);
        String oldSource = oldDefines.generateSource(Arrays.asList(oldDef.getDefineNames()), Arrays.asList(oldDef.getDefineTypes()));
        Geometry receiver = new Geometry("receiver", new com.jme3.scene.shape.Box(1, 1, 1));
        receiver.setMaterial(material);
        receiver.setMobility(Mobility.Dynamic);
        EnvironmentLight environment = new EnvironmentLight();
        environment.setReady(true);
        receiver.addLight(environment);
        receiver.updateGeometricState();
        RenderManager manager = new RenderManager(new NullRenderer()) {
            @Override
            public boolean allowsGiEnvironmentSpecular() {
                return true;
            }
        };
        var constructor = GiProbeData.class.getDeclaredConstructor(GiProbeGrid.class, int.class, float[][].class, float[][].class);
        constructor.setAccessible(true);
        GiProbeData data = constructor.newInstance(new GiProbeGrid(Vector3f.ZERO, Vector3f.UNIT_XYZ, 2, 2, 2),
                2, new float[8][27], new float[8][8]);
        for (float gain : new float[]{1f, 0.05f, 1f}) {
            GiProbeSet.Entry entry = new GiProbeSet.Entry(data, Vector3f.ZERO, 0f, 1f, false, false, false, false, gain);
            try (GiProbeSet set = new GiProbeSet(java.util.Collections.singletonList(entry), 64, 150000);
                    GiProbeSet.Binding binding = set.bind(material, 0.05f)) {
                technique.notifyParamChanged("GiIrradiance", VarType.Texture2D, material.getParamValue("GiIrradiance"));
                technique.makeCurrent(manager, receiver.getWorldMatParamOverrides(), manager.getForcedMatParams(),
                        receiver.getWorldLightList(), EnumSet.noneOf(Caps.class), receiver);
                assertEquals(gain != 1f, technique.getDynamicDefines().isSet(techniqueDef.getShaderParamDefineId("GiEnvironmentSpecular")));
                assertNull(material.getParam("GiEnvironmentSpecular"));
                if (gain == 1f) {
                    String source = technique.getDynamicDefines().generateSource(Arrays.asList(techniqueDef.getDefineNames()), Arrays.asList(techniqueDef.getDefineTypes()));
                    assertEquals(oldSource, source);
                    assertEquals(oldDefines.hashCode(), technique.getDynamicDefines().hashCode());
                }
                material.setBoolean("GiEnabled", false);
                technique.makeCurrent(manager, receiver.getWorldMatParamOverrides(), manager.getForcedMatParams(),
                        receiver.getWorldLightList(), EnumSet.noneOf(Caps.class), receiver);
                assertFalse(technique.getDynamicDefines().isSet(techniqueDef.getShaderParamDefineId("GiEnvironmentSpecular")));
            }
        }
        data.dispose();
    }

    private MaterialDef definition(boolean feature) {
        MaterialDef definition = new MaterialDef(new DesktopAssetManager(false), "GlobalSpecular");
        for (String name : new String[]{"GiIrradiance", "GiMoments", "GiSkyVisibility", MaterialParams.GI_VOLUME_DATA}) {
            definition.addMaterialParamTexture(VarType.Texture2D, name, ColorSpace.Linear, null);
        }
        definition.addMaterialParam(VarType.Int, MaterialParams.GI_VOLUME_COUNT, 0);
        definition.addMaterialParam(VarType.Int, "GiVolumeDataHeight", 0);
        definition.addMaterialParam(VarType.Vector4, "GiTextureSize", null);
        definition.addMaterialParam(VarType.Float, "GiBias", 0.05f);
        definition.addMaterialParam(VarType.Boolean, "GiEnabled", false);
        definition.addMaterialParam(VarType.Boolean, "GiBakeBounce", false);
        TechniqueDef technique = new TechniqueDef("Default", 0);
        technique.addShaderParamDefine("GiIrradiance", VarType.Texture2D, "GI_PROBES");
        if (feature) {
            definition.addMaterialParam(VarType.Boolean, "GiEnvironmentSpecular", null);
            technique.addShaderParamDefine("GiEnvironmentSpecular", VarType.Boolean, "GI_ENVIRONMENT_SPECULAR");
        }
        technique.setLogic(new TechniqueDefLogic() {
            @Override
            public Shader makeCurrent(AssetManager assets, RenderManager manager, EnumSet<Caps> capabilities,
                    LightList lights, DefineList defines) {
                return new Shader();
            }

            @Override
            public void render(RenderManager manager, Shader shader, Geometry geometry, LightList lights, Material.BindUnits units) {
            }
        });
        definition.addTechniqueDef(technique);
        return definition;
    }
}
