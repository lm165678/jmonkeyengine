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
        MatParam[] inputs = shadow.shadowParameters(shader);
        assertTrue(Arrays.asList(inputs).contains(material.getParam("Shininess")));
        assertTrue(Arrays.asList(inputs).contains(material.getParam("DiffuseMap")));
        assertFalse(Arrays.asList(inputs).contains(material.getParam("UseMaterialColors")));
        material.selectTechnique("Default", manager);
        material.selectTechnique("PreShadow", manager);
        assertSame(inputs, shadow.shadowParameters(shader));
        material.getParam("UseMaterialColors").setValue(false);
        material.selectTechnique("Default", manager);
        assertNotEquals(withColors, material.getActiveTechnique().getSortId());
        material.selectTechnique("PreShadow", manager);
        Shader.ShaderSource stage = shader.getSources().iterator().next();
        stage.setSource("uniform bool m_UseMaterialColors;");
        assertTrue(Arrays.asList(shadow.shadowParameters(shader)).contains(material.getParam("UseMaterialColors")));
        stage.setSource("#define PARAM(n) m_ ## n");
        assertNull(shadow.shadowParameters(shader));
        material.clearParam("DiffuseMap");
        stage.setSource("void main() {}");
        assertNull(shadow.shadowParameters(shader));
        material.selectTechnique("Default", manager);
        material.selectTechnique("PreShadow", manager);
        assertEquals(0, shadow.shadowParameters(shader).length);
    }
}
