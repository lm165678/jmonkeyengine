package com.jme3.material;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.RenderManager;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.system.NullRenderer;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class TerrainInputsTest {
    @Test
    public void gBufferTracksScalarEditsButDoesNotSnapshotMutableInputs() {
        Material material = new Material(new DesktopAssetManager(true), "Common/MatDefs/Light/Lighting.j3md");
        material.getMaterialDef().addMaterialParam(VarType.Boolean, "TerrainDetailPreservation", false);
        material.setFloat("Shininess", 4f);
        material.setColor("Diffuse", ColorRGBA.White.clone());
        RenderManager manager = new RenderManager(new NullRenderer());
        material.selectTechnique(TechniqueDef.G_BUFFER, manager);
        Technique technique = material.getActiveTechnique();
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "test.vert", "void main() {}", "", "GLSL330");
        shader.addSource(Shader.ShaderType.Fragment, "test.frag",
                "uniform float m_Shininess; uniform vec4 m_Diffuse;", "", "GLSL330");
        MatParam[] parameters = technique.passParameters(shader);
        int scalar = Arrays.asList(parameters).indexOf(material.getParam("Shininess"));
        int color = Arrays.asList(parameters).indexOf(material.getParam("Diffuse"));
        Technique.TerrainScalars cached = technique.terrainScalars();
        assertEquals(4f, cached.values[scalar]);
        assertNull(cached.values[color]);
        assertSame(cached, technique.terrainScalars());
        material.getParam("Shininess").setValue(9f);
        assertEquals(9f, technique.terrainScalars().values[scalar]);
        material.setFloat("Shininess", 12f);
        assertEquals(12f, technique.terrainScalars().values[scalar]);
        material.selectTechnique(TechniqueDef.SCENE_DEPTH, manager);
        assertNull(material.getActiveTechnique().terrainScalars());
    }
}
