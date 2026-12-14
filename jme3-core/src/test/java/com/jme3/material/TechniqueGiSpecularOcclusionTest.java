package com.jme3.material;

import com.jme3.asset.AssetInfo;
import com.jme3.asset.AssetKey;
import com.jme3.asset.AssetLocator;
import com.jme3.asset.AssetManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.light.LightList;
import com.jme3.material.logic.TechniqueDefLogic;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.Vector2f;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.scene.Geometry;
import com.jme3.shader.DefineList;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.system.NullRenderer;
import com.jme3.util.SafeArrayList;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.EnumSet;
import org.junit.Test;
import static org.junit.Assert.*;

/** Authored GI tuning cannot change legacy disabled GBuffer variants or sorting. */
public class TechniqueGiSpecularOcclusionTest {
    private static final String STOCK = "Common/MatDefs/Light/PBRLighting.j3md";
    private static final String[] GI_PARAMS = {"GiSpecularOcclusion", "GiSpecularOcclusionStrength",
        "GiSpecularOcclusionLuminance", "GiSpecularOcclusionRoughness"};

    @Test
    public void disabledStockGBufferRetainsLegacyDefinesAndSortWithAuthoredTuning() {
        Material oldMaterial = stock(true);
        Material currentMaterial = stock(false);
        tune(oldMaterial);
        tune(currentMaterial);
        Technique oldTechnique = technique(oldMaterial, TechniqueDef.G_BUFFER);
        Technique currentTechnique = technique(currentMaterial, TechniqueDef.G_BUFFER);
        for (MatParam param : oldMaterial.getMaterialDef().getMaterialParams()) {
            if (Arrays.asList(GI_PARAMS).contains(param.getName())) {
                assertNull(oldTechnique.getDef().getShaderParamDefineId(param.getName()));
                continue;
            }
            assertEquals(param.getName(), oldTechnique.getDef().getShaderParamDefineId(param.getName()),
                    currentTechnique.getDef().getShaderParamDefineId(param.getName()));
        }
        // The legacy GBuffer ignored all four material parameters entirely.
        assertEquals(oldTechnique.getSortId(), currentTechnique.getSortId());
        PolicyManager manager = new PolicyManager();
        select(oldTechnique, manager, null, null);
        SafeArrayList<MatParamOverride> overrides = new SafeArrayList<>(MatParamOverride.class);
        overrides.add(new MatParamOverride(VarType.Float, "GiSpecularOcclusionStrength", 0.8f));
        overrides.add(new MatParamOverride(VarType.Float, "GiSpecularOcclusionLuminance", 0.7f));
        overrides.add(new MatParamOverride(VarType.Vector2, "GiSpecularOcclusionRoughness", new Vector2f(0.3f, 0.9f)));
        select(currentTechnique, manager, overrides, overrides);
        assertEquals(defines(oldTechnique), defines(currentTechnique));
        for (String name : GI_PARAMS) {
            assertFalse(currentTechnique.getDynamicDefines().isSet(currentTechnique.getDef().getShaderParamDefineId(name)));
        }
        assertEquals(oldTechnique.getSortId(), currentTechnique.getSortId());
    }

    @Test
    public void enabledStockGBufferAppliesOwnerThenOverridesWithoutChangingSort() {
        Material material = stock(false);
        tune(material);
        Technique technique = technique(material, TechniqueDef.G_BUFFER);
        int sort = technique.getSortId();
        PolicyManager manager = new PolicyManager();
        manager.enabled = true;
        select(technique, manager, null, null);
        assertEquals(0.25f, value(technique, "GiSpecularOcclusionStrength"), 0f);
        assertEquals(0.5f, value(technique, "GiSpecularOcclusionLuminance"), 0f);
        SafeArrayList<MatParamOverride> world = new SafeArrayList<>(MatParamOverride.class);
        world.add(new MatParamOverride(VarType.Float, "GiSpecularOcclusionStrength", 0.4f));
        SafeArrayList<MatParamOverride> forced = new SafeArrayList<>(MatParamOverride.class);
        forced.add(new MatParamOverride(VarType.Float, "GiSpecularOcclusionStrength", 0.75f));
        forced.add(new MatParamOverride(VarType.Boolean, "GiSpecularOcclusion", false));
        forced.add(new MatParamOverride(VarType.Vector2, "GiSpecularOcclusionRoughness", null));
        select(technique, manager, world, forced);
        assertEquals(0.75f, value(technique, "GiSpecularOcclusionStrength"), 0f);
        assertTrue(technique.getDynamicDefines().isSet(technique.getDef().getShaderParamDefineId("GiSpecularOcclusion")));
        assertTrue(technique.getDynamicDefines().isSet(technique.getDef().getShaderParamDefineId("GiSpecularOcclusionRoughness")));
        assertEquals(sort, technique.getSortId());
        manager.enabled = false;
        select(technique, manager, world, forced);
        for (String name : GI_PARAMS) {
            assertFalse(technique.getDynamicDefines().isSet(technique.getDef().getShaderParamDefineId(name)));
        }
        assertEquals(sort, technique.getSortId());
    }

    @Test
    public void forwardRetainsItsExistingAuthoredTuningDefinesWhileDisabled() {
        Material oldMaterial = stock(true);
        Material currentMaterial = stock(false);
        tune(oldMaterial);
        tune(currentMaterial);
        Technique oldTechnique = technique(oldMaterial, TechniqueDef.DEFAULT_TECHNIQUE_NAME);
        Technique currentTechnique = technique(currentMaterial, TechniqueDef.DEFAULT_TECHNIQUE_NAME);
        PolicyManager manager = new PolicyManager();
        select(oldTechnique, manager, null, null);
        select(currentTechnique, manager, null, null);
        assertEquals(defines(oldTechnique), defines(currentTechnique));
        assertEquals(oldTechnique.getSortId(), currentTechnique.getSortId());
        assertFalse(currentTechnique.getDynamicDefines().isSet(currentTechnique.getDef().getShaderParamDefineId("GiSpecularOcclusion")));
        assertTrue(currentTechnique.getDynamicDefines().isSet(currentTechnique.getDef().getShaderParamDefineId("GiSpecularOcclusionStrength")));
        assertTrue(currentTechnique.getDynamicDefines().isSet(currentTechnique.getDef().getShaderParamDefineId("GiSpecularOcclusionLuminance")));
        assertTrue(currentTechnique.getDynamicDefines().isSet(currentTechnique.getDef().getShaderParamDefineId("GiSpecularOcclusionRoughness")));
    }

    private static Material stock(boolean legacy) {
        DesktopAssetManager assets = new DesktopAssetManager(false);
        assets.registerLoader(J3MLoader.class, "j3md");
        assets.registerLocator(legacy ? "legacy" : "current", StockLocator.class);
        assets.registerLocator("/", ClasspathLocator.class);
        return new Material(assets, STOCK);
    }

    private static void tune(Material material) {
        material.setBoolean("GiSpecularOcclusion", true);
        material.setFloat("GiSpecularOcclusionStrength", 0.25f);
        material.setFloat("GiSpecularOcclusionLuminance", 0.5f);
        material.setVector2("GiSpecularOcclusionRoughness", new Vector2f(0.2f, 0.6f));
        material.setBoolean("UseFog", true);
    }

    private static Technique technique(Material material, String name) {
        TechniqueDef definition = material.getMaterialDef().getTechniqueDefs(name).get(0);
        definition.setLogic(new TechniqueDefLogic() {
            @Override
            public Shader makeCurrent(AssetManager assets, RenderManager manager, EnumSet<Caps> caps,
                    LightList lights, DefineList defines) {
                return new Shader();
            }
            @Override
            public void render(RenderManager manager, Shader shader, Geometry geometry,
                    LightList lights, Material.BindUnits units) {
                throw new AssertionError("CPU variant test must not draw");
            }
        });
        Technique technique = new Technique(material, definition);
        technique.notifyTechniqueSwitched();
        return technique;
    }

    private static void select(Technique technique, RenderManager manager,
            SafeArrayList<MatParamOverride> world, SafeArrayList<MatParamOverride> forced) {
        technique.makeCurrent(manager, world, forced, new LightList(null), EnumSet.noneOf(Caps.class));
    }

    private static String defines(Technique technique) {
        return technique.getDynamicDefines().generateSource(Arrays.asList(technique.getDef().getDefineNames()),
                Arrays.asList(technique.getDef().getDefineTypes()));
    }

    private static float value(Technique technique, String parameter) {
        return technique.getDynamicDefines().getFloat(technique.getDef().getShaderParamDefineId(parameter));
    }

    private static final class PolicyManager extends RenderManager {
        boolean enabled;
        PolicyManager() {
            super(new NullRenderer());
        }
        @Override
        public boolean isGiSpecularOcclusionEnabled() {
            return enabled;
        }
    }

    public static final class StockLocator implements AssetLocator {
        private boolean legacy;
        @Override
        public void setRootPath(String root) {
            legacy = root.equals("legacy");
        }
        @Override
        public AssetInfo locate(AssetManager assets, AssetKey key) {
            if (!STOCK.equals(key.getName())) {
                return null;
            }
            try (InputStream stream = TechniqueGiSpecularOcclusionTest.class.getClassLoader().getResourceAsStream(STOCK)) {
                String source = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
                if (legacy) {
                    int start = source.indexOf("    Technique GBuffer {");
                    int end = source.indexOf("    Technique SurfaceCapture {", start);
                    String block = source.substring(start, end);
                    block = block.replaceAll("(?m)^.*GI_SPECULAR_OCCLUSION[^\\r\\n]*[\\r\\n]+", "");
                    source = source.substring(0, start) + block + source.substring(end);
                }
                byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
                return new AssetInfo(assets, key) {
                    @Override
                    public InputStream openStream() {
                        return new ByteArrayInputStream(bytes);
                    }
                };
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
            }
        }
    }
}
