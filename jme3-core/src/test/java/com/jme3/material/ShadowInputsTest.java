package com.jme3.material;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.renderer.RenderManager;
import com.jme3.shader.Shader;
import com.jme3.system.NullRenderer;
import com.jme3.texture.Texture2D;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class ShadowInputsTest {
    @Test
    public void geometryPassInputsFollowUniformAndParameterReplacement() {
        Material material = new Material(new DesktopAssetManager(true), "Common/MatDefs/Light/Lighting.j3md");
        RenderManager manager = new RenderManager(new NullRenderer());
        material.setFloat("Shininess", 4f);
        for (String pass : new String[]{TechniqueDef.SCENE_DEPTH, TechniqueDef.G_BUFFER}) {
            material.selectTechnique(pass, manager);
            Technique technique = material.getActiveTechnique();
            Shader shader = new Shader();
            shader.addSource(Shader.ShaderType.Vertex, "test.vert", "uniform float m_Shininess;", "", "GLSL330");
            shader.addSource(Shader.ShaderType.Fragment, "test.frag", "void main() {}", "", "GLSL330");
            MatParam[] inputs = technique.passParameters(shader);
            int index = Arrays.asList(inputs).indexOf(material.getParam("Shininess"));
            assertTrue(index >= 0);
            var old = shader.getUniform("m_Shininess");
            assertSame(old, technique.passUniforms(shader)[index]);
            shader.removeUniform("m_Shininess");
            assertNull(technique.passUniforms(shader)[index]);
            var replacement = shader.getUniform("m_Shininess");
            assertNotSame(old, replacement);
            assertSame(replacement, technique.passUniforms(shader)[index]);
            material.selectTechnique("Default", manager);
            material.clearParam("Shininess");
            material.setFloat("Shininess", 12f);
            material.selectTechnique(pass, manager);
            MatParam[] changed = technique.passParameters(shader);
            assertNotSame(inputs, changed);
            assertTrue(Arrays.asList(changed).contains(material.getParam("Shininess")));
        }
    }

    @Test
    public void colorSwitchKeepsVerifiedShadowRestoreUntilMaterialChanges() {
        class CountingMaterial extends Material {
            int lookups;

            CountingMaterial() {
                super(new DesktopAssetManager(true), "Common/MatDefs/Light/Lighting.j3md");
            }

            @Override
            public MatParam getParam(String name) {
                lookups++;
                return super.getParam(name);
            }
        }
        CountingMaterial material = new CountingMaterial();
        RenderManager manager = new RenderManager(new NullRenderer());
        material.setBoolean("UseMaterialColors", true);
        material.selectTechnique("Default", manager);
        int withColors = material.getActiveTechnique().getSortId();
        material.selectTechnique("PreShadow", manager);
        material.selectTechnique("Default", manager);
        material.selectTechnique("Glow", manager);
        material.selectTechnique("Default", manager);
        material.lookups = 0;
        material.selectTechnique("PreShadow", manager);
        material.selectTechnique("Default", manager);
        assertEquals(0, material.lookups);
        assertEquals(withColors, material.getActiveTechnique().getSortId());

        material.selectTechnique("Glow", manager);
        material.getParam("UseMaterialColors").setValue(false);
        material.selectTechnique("Default", manager);
        material.selectTechnique("PreShadow", manager);
        material.selectTechnique("Default", manager);
        assertNotEquals(withColors, material.getActiveTechnique().getSortId());
    }

    @Test
    public void shadowSwitchReusesBindingsButPreservesEditsAndShaderChanges() {
        Material material = new Material(new DesktopAssetManager(true), "Common/MatDefs/Light/Lighting.j3md");
        RenderManager manager = new RenderManager(new NullRenderer());
        material.setFloat("Shininess", 1f);
        material.setBoolean("UseMaterialColors", true);
        material.setTexture("DiffuseMap", new Texture2D());
        material.selectTechnique("Default", manager);
        int withColors = material.getActiveTechnique().getSortId();
        material.selectTechnique("PreShadow", manager);
        Technique shadow = material.getActiveTechnique();
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "test.vert", "uniform float m_Shininess;", "", "GLSL150");
        shader.addSource(Shader.ShaderType.Fragment, "test.frag", "void main() {}", "", "GLSL150");
        MatParam[] inputs = shadow.passParameters(shader);
        assertTrue(Arrays.asList(inputs).contains(material.getParam("Shininess")));
        assertTrue(Arrays.asList(inputs).contains(material.getParam("DiffuseMap")));
        assertFalse(Arrays.asList(inputs).contains(material.getParam("UseMaterialColors")));
        material.selectTechnique("Default", manager);
        material.selectTechnique("PreShadow", manager);
        assertSame(inputs, shadow.passParameters(shader));
        material.getParam("UseMaterialColors").setValue(false);
        material.selectTechnique("Default", manager);
        assertNotEquals(withColors, material.getActiveTechnique().getSortId());
        material.selectTechnique("PreShadow", manager);
        Shader.ShaderSource stage = shader.getSources().iterator().next();
        stage.setSource("uniform bool m_UseMaterialColors;");
        assertTrue(Arrays.asList(shadow.passParameters(shader)).contains(material.getParam("UseMaterialColors")));
        stage.setSource("#define PARAM(n) m_ ## n");
        assertNull(shadow.passParameters(shader));
        material.clearParam("DiffuseMap");
        stage.setSource("void main() {}");
        assertNull(shadow.passParameters(shader));
        material.selectTechnique("Default", manager);
        material.selectTechnique("PreShadow", manager);
        assertEquals(0, shadow.passParameters(shader).length);
    }
}
