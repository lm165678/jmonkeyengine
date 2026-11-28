package com.jme3.material;

import com.jme3.asset.AssetManager;
import com.jme3.light.LightList;
import com.jme3.material.logic.TechniqueDefLogic;
import com.jme3.material.logic.DefaultTechniqueDefLogic;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.scene.Node;
import com.jme3.shader.DefineList;
import com.jme3.shader.Shader;
import com.jme3.shader.UniformBinding;
import com.jme3.shader.VarType;
import com.jme3.system.NullRenderer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.util.SafeArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.EnumMap;
import org.junit.Test;
import static org.junit.Assert.*;

/** Geometry specialization must not change authored material or capture transport. */
public class TechniqueStaticProbeGiTest {
    private static final String GUARD = "#ifdef GI_STATIC_RECEIVER\n#endif\n";

    @Test
    public void sharedMaterialAlternatesStaticDynamicAndUnknownDraws() {
        Fixture fixture = new Fixture();
        Geometry geometry = new Geometry();
        Shader specialized = fixture.select(geometry, null, null);
        assertNotSame(fixture.original, specialized);
        assertTrue(specialized.getSources().iterator().next().getDefines().contains("#define GI_STATIC_RECEIVER 1"));
        geometry.setMobility(Mobility.Dynamic);
        assertSame(fixture.original, fixture.select(geometry, null, null));
        geometry.setMobility(Mobility.LocalDynamic);
        assertSame(fixture.original, fixture.select(geometry, null, null));
        geometry.setMobility(Mobility.Static);
        assertSame(specialized, fixture.select(geometry, null, null));
        assertSame(fixture.original, fixture.select(null, null, null));
        assertSame(fixture.original, fixture.technique.makeCurrent(fixture.manager, null, null,
                new LightList(null), EnumSet.noneOf(Caps.class)));
    }

    @Test
    public void inheritedMobilitySelectsTheResolvedReceiverPolicy() {
        Fixture fixture = new Fixture();
        Node parent = new Node();
        Geometry geometry = new Geometry();
        parent.attachChild(geometry);
        parent.setMobility(Mobility.Dynamic);
        assertSame(fixture.original, fixture.select(geometry, null, null));
        parent.setMobility(Mobility.Static);
        assertNotSame(fixture.original, fixture.select(geometry, null, null));
    }

    @Test
    public void ownerWorldAndForcedBounceRespectUniformPrecedence() {
        Fixture fixture = new Fixture();
        Geometry geometry = new Geometry();
        fixture.material.setBoolean("GiBakeBounce", true);
        assertSame(fixture.original, fixture.select(geometry, null, null));
        Shader specialized = fixture.select(geometry, overrides(false), null);
        assertNotSame(fixture.original, specialized);
        assertSame(fixture.original, fixture.select(geometry, overrides(false), overrides(true)));
        assertSame(specialized, fixture.select(geometry, overrides(true), overrides(false)));
        fixture.material.setBoolean("GiBakeBounce", false);
        assertSame(fixture.original, fixture.select(geometry, overrides(true), null));
    }

    @Test
    public void disabledOrMistypedBounceOverridesDoNotChangeSelection() {
        Fixture fixture = new Fixture();
        SafeArrayList<MatParamOverride> world = overrides(true);
        world.getArray()[0].setEnabled(false);
        world.add(new MatParamOverride(VarType.Float, "GiBakeBounce", 1f));
        assertNotSame(fixture.original, fixture.select(new Geometry(), world, null));
    }

    @Test
    public void ambiguousNullBounceOverrideKeepsTheCompleteShader() {
        Fixture fixture = new Fixture();
        SafeArrayList<MatParamOverride> world = overrides(null);
        assertSame(fixture.original, fixture.select(new Geometry(), world, null));
        assertNotSame(fixture.original, fixture.select(new Geometry(), world, overrides(false)));
    }

    @Test
    public void absentLiveProbeDefineRetainsTheOrdinaryShader() {
        Fixture fixture = new Fixture();
        fixture.material.clearParam("GiIrradiance");
        fixture.technique.notifyTechniqueSwitched();
        Shader ordinary = fixture.select(null, null, null);
        assertSame(ordinary, fixture.select(new Geometry(), null, null));
    }

    @Test
    public void customMaterialWithoutGeometryReceiverUniformContractKeepsItsShader() {
        Fixture fixture = new Fixture(false);
        assertSame(fixture.original, fixture.select(new Geometry(), null, null));
    }

    @Test
    public void customLogicRetainsItsUnboundUniformsAndShaderIdentity() throws Exception {
        Fixture fixture = new Fixture();
        Shader custom = new Shader();
        custom.addSource(Shader.ShaderType.Fragment, "Custom.frag", GUARD, "", "GLSL100");
        custom.getUniform("g_CustomTransport").setValue(VarType.Float, .5f);
        fixture.definition.setLogic(new TechniqueDefLogic() {
            public Shader makeCurrent(AssetManager assets, RenderManager manager, EnumSet<Caps> caps,
                    LightList lights, DefineList defines) {
                return custom;
            }
            public void render(RenderManager manager, Shader shader, Geometry geometry,
                    LightList lights, Material.BindUnits units) {
                manager.getRenderer().setShader(shader);
            }
        });
        assertSame(custom, fixture.select(new Geometry(), null, null));
        java.lang.reflect.Field active = Material.class.getDeclaredField("technique");
        active.setAccessible(true);
        active.set(fixture.material, fixture.technique);
        fixture.material.render(new Geometry(), new LightList(null), fixture.manager);
        assertSame(custom, fixture.renderer.last);
        assertEquals(.5f, (Float) custom.getUniform("g_CustomTransport").getValue(), 0f);
        fixture.definition.setLogic(new DefaultTechniqueDefLogic(fixture.definition) {
            @Override
            public Shader makeCurrent(AssetManager assets, RenderManager manager, EnumSet<Caps> caps,
                    LightList lights, DefineList defines) {
                return custom;
            }
        });
        assertSame(custom, fixture.select(new Geometry(), null, null));
    }

    @Test
    public void customTechniqueDefinitionRetainsItsShader() {
        Fixture fixture = new Fixture(true, new TechniqueDef(TechniqueDef.DEFAULT_TECHNIQUE_NAME, 23) {
            @Override
            public Shader getShader(AssetManager assets, EnumSet<Caps> caps, DefineList defines) {
                Shader shader = super.getShader(assets, caps, defines);
                shader.getUniform("g_CustomTransport").setValue(VarType.Float, .75f);
                return shader;
            }
        });
        assertSame(fixture.original, fixture.select(new Geometry(), null, null));
        assertEquals(.75f, (Float) fixture.original.getUniform("g_CustomTransport").getValue(), 0f);
    }

    @Test
    public void specializationPreservesMappedDefinesSortAndMaterialContent() {
        Fixture fixture = new Fixture();
        fixture.select(null, null, null);
        String[] names = fixture.definition.getDefineNames();
        VarType[] types = fixture.definition.getDefineTypes();
        String defines = fixture.defines();
        int sort = fixture.technique.getSortId();
        long revision = fixture.material.getContentRevision();
        int parameters = fixture.material.getParams().size();
        fixture.select(new Geometry(), null, null);
        assertArrayEquals(names, fixture.definition.getDefineNames());
        assertArrayEquals(types, fixture.definition.getDefineTypes());
        assertEquals(defines, fixture.defines());
        assertEquals(sort, fixture.technique.getSortId());
        assertEquals(revision, fixture.material.getContentRevision());
        assertEquals(parameters, fixture.material.getParams().size());
    }

    @Test
    public void preloadAndRealDrawUseTheSameStaticVariant() throws Exception {
        Fixture fixture = new Fixture();
        java.lang.reflect.Field active = Material.class.getDeclaredField("technique");
        active.setAccessible(true);
        active.set(fixture.material, fixture.technique);
        Geometry geometry = new Geometry();
        fixture.material.preload(fixture.manager, geometry);
        Shader preloaded = fixture.renderer.last;
        assertNotSame(fixture.original, preloaded);
        fixture.material.render(geometry, new LightList(null), fixture.manager);
        assertSame(preloaded, fixture.renderer.last);
        MatParamOverride bounce = new MatParamOverride(VarType.Boolean, "GiBakeBounce", true);
        fixture.manager.addForcedMatParam(bounce);
        fixture.material.preload(fixture.manager, geometry);
        assertSame(fixture.original, fixture.renderer.last);
        assertEquals(Boolean.TRUE, fixture.original.getUniform("m_GiBakeBounce").getValue());
        fixture.material.render(geometry, new LightList(null), fixture.manager);
        assertSame(fixture.original, fixture.renderer.last);
        fixture.manager.removeForcedMatParam(bounce);
        fixture.material.preload(fixture.manager, geometry);
        assertSame(preloaded, fixture.renderer.last);
        assertEquals(Boolean.FALSE, preloaded.getUniform("m_GiBakeBounce").getValue());
    }

    @Test
    public void preloadAppliesForcedTextureDefinesAndRestoresThem() throws Exception {
        Fixture fixture = new Fixture();
        fixture.material.clearParam("GiIrradiance");
        fixture.technique.notifyTechniqueSwitched();
        java.lang.reflect.Field active = Material.class.getDeclaredField("technique");
        active.setAccessible(true);
        active.set(fixture.material, fixture.technique);
        MatParamOverride irradiance = new MatParamOverride(VarType.Texture2D, "GiIrradiance",
                new Texture2D(1, 1, Image.Format.RGBA8));
        MatParamOverride bounce = new MatParamOverride(VarType.Boolean, "GiBakeBounce", true);
        fixture.manager.addForcedMatParam(irradiance);
        fixture.manager.addForcedMatParam(bounce);
        fixture.material.preload(fixture.manager, new Geometry());
        assertSame(fixture.original, fixture.renderer.last);
        assertTrue(fixture.technique.getDynamicDefines().isSet(
                fixture.definition.getShaderParamDefineId("GiIrradiance")));
        assertEquals(Boolean.TRUE, fixture.original.getUniform("m_GiBakeBounce").getValue());
        fixture.manager.removeForcedMatParam(irradiance);
        fixture.manager.removeForcedMatParam(bounce);
        fixture.material.preload(fixture.manager, new Geometry());
        assertFalse(fixture.technique.getDynamicDefines().isSet(
                fixture.definition.getShaderParamDefineId("GiIrradiance")));
        assertEquals(Boolean.FALSE, fixture.renderer.last.getUniform("m_GiBakeBounce").getValue());
    }

    @Test
    public void oldShaderSourcesFallBackAndCanLaterReloadWithSupport() {
        Fixture fixture = new Fixture();
        Shader.ShaderSource source = fixture.source();
        source.setSource("void main() {}\n");
        assertSame(fixture.original, fixture.select(new Geometry(), null, null));
        source.setSource(GUARD);
        assertNotSame(fixture.original, fixture.select(new Geometry(), null, null));
    }

    @Test
    public void specializedSourceChangesInvalidateOnlyTheDerivedCache() {
        Fixture fixture = new Fixture();
        Shader first = fixture.select(new Geometry(), null, null);
        Shader.ShaderSource original = fixture.source();
        original.setSource(new String(GUARD));
        Shader second = fixture.select(new Geometry(), null, null);
        assertNotSame(first, second);
        assertSame(original.getSource(), second.getSources().iterator().next().getSource());
        original.setDefines("#define RELOADED 1\n");
        Shader third = fixture.select(new Geometry(), null, null);
        assertNotSame(second, third);
        assertTrue(third.getSources().iterator().next().getDefines().contains("RELOADED"));
        original.setLanguage("GLSL150");
        Shader fourth = fixture.select(new Geometry(), null, null);
        assertNotSame(third, fourth);
        assertEquals("GLSL150", fourth.getSources().iterator().next().getLanguage());
        original.setName("Reloaded.frag");
        Shader fifth = fixture.select(new Geometry(), null, null);
        assertNotSame(fourth, fifth);
        fixture.original.addSource(Shader.ShaderType.Vertex, "Test.vert", "void main() {}", "", "GLSL100");
        Shader sixth = fixture.select(new Geometry(), null, null);
        assertNotSame(fifth, sixth);
        assertEquals(2, sixth.getSources().size());
    }

    @Test
    public void nullPrologueAndWorldBindingsSurviveDerivationAndContextReset() {
        Fixture fixture = new Fixture();
        Shader original = new Shader();
        original.addSource(Shader.ShaderType.Fragment, "Test.frag", GUARD, null, "GLSL100");
        Shader beforeBinding = fixture.definition.getStaticGiShader(original);
        original.addUniformBinding(UniformBinding.WorldViewProjectionMatrix);
        Shader specialized = fixture.definition.getStaticGiShader(original);
        assertNotSame(beforeBinding, specialized);
        assertFalse(specialized.getSources().iterator().next().getDefines().startsWith("null"));
        assertEquals(1, specialized.getBoundUniforms().size());
        assertEquals(UniformBinding.WorldViewProjectionMatrix,
                specialized.getBoundUniforms().get(0).getBinding());
        Shader replacementBinding = new Shader();
        replacementBinding.addUniformBinding(UniformBinding.NormalMatrix);
        original.getBoundUniforms().set(0, replacementBinding.getBoundUniforms().get(0));
        Shader rebound = fixture.definition.getStaticGiShader(original);
        assertNotSame(specialized, rebound);
        assertEquals(UniformBinding.NormalMatrix, rebound.getBoundUniforms().get(0).getBinding());
        original.setId(41);
        specialized.setId(42);
        original.resetObject();
        assertEquals(42, specialized.getId());
        specialized.resetObject();
        assertEquals(-1, original.getId());
        assertEquals(-1, specialized.getId());
    }

    private static SafeArrayList<MatParamOverride> overrides(Boolean value) {
        SafeArrayList<MatParamOverride> result = new SafeArrayList<>(MatParamOverride.class);
        result.add(new MatParamOverride(VarType.Boolean, "GiBakeBounce", value));
        return result;
    }

    private static final class Fixture {
        final RecordingRenderer renderer = new RecordingRenderer();
        final RenderManager manager = new RenderManager(renderer);
        final TechniqueDef definition;
        final Shader original;
        final Material material;
        final Technique technique;

        Fixture() {
            this(true);
        }

        Fixture(boolean receiverContract) {
            this(receiverContract, new TechniqueDef(TechniqueDef.DEFAULT_TECHNIQUE_NAME, 23));
        }

        Fixture(boolean receiverContract, TechniqueDef definition) {
            this.definition = definition;
            AssetManager assets = (AssetManager) java.lang.reflect.Proxy.newProxyInstance(
                    AssetManager.class.getClassLoader(), new Class<?>[]{AssetManager.class},
                    (proxy, method, arguments) -> {
                        if (method.getName().equals("loadAsset")) {
                            return GUARD;
                        }
                        throw new AssertionError("Unexpected asset call " + method);
                    });
            MaterialDef materialDefinition = new MaterialDef(assets, "ProbeGI");
            materialDefinition.addMaterialParam(VarType.Boolean, "GiBakeBounce", false);
            if (receiverContract) {
                materialDefinition.addMaterialParam(VarType.Boolean, "GiEnabled", true);
            }
            materialDefinition.addMaterialParamTexture(VarType.Texture2D, "GiIrradiance", null, null);
            definition.addShaderParamDefine("GiIrradiance", VarType.Texture2D, "GI_PROBES");
            definition.addShaderParamDefine("Unrelated", VarType.Boolean, "UNRELATED");
            EnumMap<Shader.ShaderType, String> names = new EnumMap<>(Shader.ShaderType.class);
            names.put(Shader.ShaderType.Fragment, "Test.frag");
            EnumMap<Shader.ShaderType, String> languages = new EnumMap<>(Shader.ShaderType.class);
            languages.put(Shader.ShaderType.Fragment, "GLSL100");
            definition.setShaderFile(names, languages);
            definition.setLogic(new DefaultTechniqueDefLogic(definition));
            materialDefinition.addTechniqueDef(definition);
            material = new Material(materialDefinition);
            material.setTexture("GiIrradiance", new Texture2D(1, 1, Image.Format.RGBA8));
            technique = new Technique(material, definition);
            technique.notifyTechniqueSwitched();
            original = select(null, null, null);
        }

        Shader select(Geometry geometry, SafeArrayList<MatParamOverride> world,
                SafeArrayList<MatParamOverride> forced) {
            return technique.makeCurrent(manager, world, forced, new LightList(null),
                    EnumSet.noneOf(Caps.class), geometry);
        }

        Shader.ShaderSource source() {
            return original.getSources().iterator().next();
        }

        String defines() {
            return technique.getDynamicDefines().generateSource(Arrays.asList(definition.getDefineNames()),
                    Arrays.asList(definition.getDefineTypes()));
        }
    }

    private static final class RecordingRenderer extends NullRenderer {
        Shader last;
        @Override
        public void setShader(Shader shader) {
            last = shader;
        }
    }
}
