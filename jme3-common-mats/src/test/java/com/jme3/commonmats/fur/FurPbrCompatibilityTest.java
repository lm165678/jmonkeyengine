package com.jme3.commonmats.fur;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.material.MatParam;
import com.jme3.material.MatParamTexture;
import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.material.TechniqueDef;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Catch drift when the engine changes its PBR parameters or pass selection. */
class FurPbrCompatibilityTest {
    private final DesktopAssetManager assets = new DesktopAssetManager(true);
    private final MaterialDef pbr = new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md").getMaterialDef();
    private final MaterialDef fur = new Material(assets, FurControl.DEFINITION).getMaterialDef();

    @Test
    void inheritsPbrInputsExceptObjectInstancing() {
        assertEquals(pbr.getShadingId(), fur.getShadingId());
        assertEquals(pbr.getTechniqueDefsNames(), fur.getTechniqueDefsNames());
        for (MatParam expected : pbr.getMaterialParams()) {
            String name = expected.getName();
            MatParam actual = fur.getMaterialParam(name);
            if ("UseInstancing".equals(name)) {
                assertNull(actual, "TexCoord8 belongs to shell instances");
                continue;
            }
            assertNotNull(actual, name);
            assertEquals(expected.getVarType(), actual.getVarType(), name);
            if (expected instanceof MatParamTexture) {
                assertEquals(((MatParamTexture) expected).getColorSpace(),
                        ((MatParamTexture) actual).getColorSpace(), name);
            }
            // A new coat defaults to dielectric even when the engine defaults to metal.
            assertEquals("Metallic".equals(name) ? Float.valueOf(0f) : expected.getValue(),
                    actual.getValue(), name);
        }
    }

    @Test
    void usesEngineLightingAndCaptureBindings() {
        for (String pass : new String[]{"Default", "GBuffer", "Voxelization", "SurfaceCapture"}) {
            TechniqueDef expected = pbr.getTechniqueDefs(pass).get(0);
            TechniqueDef actual = fur.getTechniqueDefs(pass).get(0);
            assertEquals(expected.getLightMode(), actual.getLightMode(), pass);
            assertEquals(expected.getWorldBindingsView(), actual.getWorldBindingsView(), pass);
            for (MatParam input : pbr.getMaterialParams()) {
                String name = input.getName();
                if (!"UseInstancing".equals(name)) {
                    assertEquals(expected.getShaderParamDefine(name), actual.getShaderParamDefine(name),
                            pass + " " + name);
                }
            }
            if ("Voxelization".equals(pass) || "SurfaceCapture".equals(pass)) {
                assertEquals(expected.getFragmentShaderName(), actual.getFragmentShaderName(), pass);
            } else {
                assertEquals("FUR_NOISE", actual.getShaderParamDefine("FurNoise"), pass);
            }
        }
    }
}
