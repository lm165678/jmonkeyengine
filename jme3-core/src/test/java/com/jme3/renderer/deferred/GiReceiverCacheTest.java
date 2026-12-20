/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.deferred;

import com.jme3.material.MatParam;
import com.jme3.material.MatParamOverride;
import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.material.MaterialParams;
import com.jme3.material.TechniqueDef;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.shader.VarType;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class GiReceiverCacheTest {
    private static class Definition extends MaterialDef {
        int lookups;

        Definition() {
            super(null, "custom");
            addMaterialParam(VarType.Boolean, MaterialParams.DEFERRED_SDF_GI, null);
            addMaterialParam(VarType.Boolean, MaterialParams.FORWARD_SDF_GI, null);
            addMaterialParam(VarType.Boolean, "GiBakeBounce", null);
            addMaterialParam(VarType.Int, "DebugValuesMode", null);
            addMaterialParam(VarType.Float, "Time", null);
        }

        @Override
        public MatParam getMaterialParam(String name) {
            lookups++;
            return super.getMaterialParam(name);
        }

        @Override
        public List<TechniqueDef> getTechniqueDefs(String name) {
            lookups++;
            return super.getTechniqueDefs(name);
        }
    }

    private static class Receiver extends Material {
        int reads;

        Receiver(Definition definition) {
            super(definition);
        }

        @Override
        public MatParam getParam(String name) {
            reads++;
            return super.getParam(name);
        }
    }

    private static Definition custom() {
        Definition def = new Definition();
        TechniqueDef writer = new TechniqueDef(TechniqueDef.G_BUFFER, 1) {
            @Override
            public String getShaderParamDefine(String name) {
                def.lookups++;
                return super.getShaderParamDefine(name);
            }
        };
        writer.addShaderParamDefine(MaterialParams.DEFERRED_SDF_GI, VarType.Boolean, "DEFERRED_SDF_GI");
        def.addTechniqueDef(writer);
        return def;
    }

    private static Geometry draw(Material material) {
        Geometry geometry = new Geometry("draw");
        geometry.setMaterial(material);
        return geometry;
    }

    @Test
    public void sharedDefinitionsAndUnchangedDrawsDoNotQueryNamesAgain() {
        Definition def = custom();
        Receiver first = new Receiver(def);
        Receiver second = new Receiver(def);
        first.setFloat("Time", 0f);
        second.setBoolean("GiBakeBounce", true);
        DeferredBatch batch = new DeferredBatch();
        for (int i = 0; i < 10000; i++) {
            batch.geometries.add(draw(i % 2 == 0 ? first : second));
        }
        first.getParams().size();
        first.getGiReceiverState();
        second.getGiReceiverState();
        first.getParam("Time").setValue(2f);
        def.lookups = 0;
        first.reads = 0;
        second.reads = 0;
        for (int frame = 0; frame < 10; frame++) {
            for (int i = 0; i < batch.geometries.size(); i++) {
                assertEquals(i % 2 == 0, SdfGiLighting.accepts(batch.geometries.get(i), batch));
                assertFalse(def.supportsSdfGi(false));
            }
        }
        assertEquals(0, def.lookups);
        assertEquals(0, first.reads);
        assertEquals(0, second.reads);
        assertSame(first.getGiReceiverState(), batch.geometries.get(0).getGiReceiverState());
        assertSame(first.getGiReceiverState(), batch.geometries.get(2).getGiReceiverState());
    }

    @Test
    public void definitionEditsAndReplacementsDoNotReuseOldCapabilities() {
        Definition def = custom();
        Geometry geometry = draw(new Receiver(def));
        assertTrue(SdfGiLighting.accepts(geometry, new DeferredBatch()));
        geometry.setMaterial(new Receiver(new Definition()));
        assertFalse(SdfGiLighting.accepts(geometry, new DeferredBatch()));
        TechniqueDef forward = new TechniqueDef(TechniqueDef.DEFAULT_TECHNIQUE_NAME, 2);
        def.addTechniqueDef(forward);
        assertFalse(def.supportsSdfGi(false));
        forward.addShaderParamDefine(MaterialParams.FORWARD_SDF_GI, VarType.Boolean, "FORWARD_SDF_GI");
        assertTrue(def.supportsSdfGi(false));
        def.addMaterialParam(VarType.Int, MaterialParams.FORWARD_SDF_GI, null);
        assertFalse(def.supportsSdfGi(false));
        def.addMaterialParam(VarType.Boolean, "GiEnabled", null);
        def.addMaterialParam(VarType.Boolean, MaterialParams.DEFERRED_GI_PAYLOAD, null);
        def.addMaterialParamTexture(VarType.Texture2D, "GiBakedDirect", null, null);
        def.addMaterialParamTexture(VarType.Texture2D, "GiStaticLightmap", null, null);
        def.addMaterialParam(VarType.Float, "GiLightmapAtlasInset", null);
        assertTrue(def.supportsProbeGi());
        assertTrue(def.hasDeferredGiPayload());
        assertTrue(def.supportsBakedDirect());
        assertTrue(def.supportsProbeLightmapAtlas());
        def.getTechniqueDefs(TechniqueDef.G_BUFFER).get(0)
                .addShaderParamDefine("GiBakedDirect", VarType.Texture2D, "BAKED_DIRECT_LIGHTMAP");
        assertTrue(def.supportsDeferredBakedDirect());
        TechniqueDef writer = def.getTechniqueDefs(TechniqueDef.G_BUFFER).get(0);
        def.getTechniqueDefs(TechniqueDef.G_BUFFER).set(0, new TechniqueDef(TechniqueDef.G_BUFFER, 3));
        assertFalse(def.supportsSdfGi(true));
        assertFalse(def.supportsDeferredBakedDirect());
        def.getTechniqueDefs(TechniqueDef.G_BUFFER).set(0, writer);
        assertTrue(def.supportsSdfGi(true));
        def.getTechniqueDefsNames().remove(TechniqueDef.G_BUFFER);
        assertFalse(def.hasGBufferTechnique());
        assertFalse(def.supportsDeferredBakedDirect());
        assertFalse(def.supportsSdfGi(true));
    }

    @Test
    public void parameterEditsCloneAndForeignBindingsRemainIndependent() {
        Receiver material = new Receiver(custom());
        Geometry geometry = draw(material);
        material.setBoolean("GiBakeBounce", true);
        assertFalse(SdfGiLighting.accepts(geometry, new DeferredBatch()));
        Material clone = material.clone();
        material.getParam("GiBakeBounce").setValue(false);
        assertTrue(SdfGiLighting.accepts(geometry, new DeferredBatch()));
        geometry.setMaterial(clone);
        assertFalse(SdfGiLighting.accepts(geometry, new DeferredBatch()));
        clone.clearParam("GiBakeBounce");
        assertTrue(SdfGiLighting.accepts(geometry, new DeferredBatch()));
        clone.setInt("DebugValuesMode", 0);
        assertTrue(geometry.getGiReceiverState().debug());
        clone.getParams().remove(clone.getParam("DebugValuesMode"));
        assertFalse(geometry.getGiReceiverState().debug());
        MatParam foreign = new MatParam(VarType.Boolean, "GiBakeBounce", true);
        material.getParamsMap().put("GiBakeBounce", foreign);
        geometry.setMaterial(material);
        assertFalse(SdfGiLighting.accepts(geometry, new DeferredBatch()));
        foreign.setValue(false);
        assertTrue(SdfGiLighting.accepts(geometry, new DeferredBatch()));
        material.getParamsMap().entrySet().iterator().next()
                .setValue(new MatParam(VarType.Boolean, "GiBakeBounce", true));
        assertFalse(SdfGiLighting.accepts(geometry, new DeferredBatch()));
    }

    @Test
    public void deferredBatchReusesTheInspectedPrefixOnlyUntilReset() {
        class CountedDraw extends Geometry {
            int visits;

            CountedDraw(Material material) {
                super("receiver");
                setMaterial(material);
            }

            @Override
            public com.jme3.material.GiReceiverState getGiReceiverState() {
                visits++;
                return super.getGiReceiverState();
            }
        }
        Definition definition = custom();
        CountedDraw first = new CountedDraw(new Material(definition));
        CountedDraw second = new CountedDraw(new Material(definition));
        CountedDraw third = new CountedDraw(second.getMaterial());
        first.getMaterial().setBoolean("GiBakeBounce", true);
        DeferredBatch batch = new DeferredBatch();
        batch.geometries.add(first);
        batch.geometries.add(second);
        batch.geometries.add(third);
        batch.selectSdfGi(null);
        assertFalse(batch.receivesSdfGi(0, first));
        assertTrue(batch.receivesSdfGi(1, second));
        assertTrue(batch.receivesSdfGi(2, third));
        assertEquals(1, first.visits);
        assertEquals(1, second.visits);
        assertEquals(1, third.visits);
        batch.reset();
        first.getMaterial().clearParam("GiBakeBounce");
        batch.geometries.add(first);
        assertTrue(batch.receivesSdfGi(0, first));
        assertEquals(2, first.visits);
    }

    @Test
    public void inheritedOverridesRespectOrderToggleAndRemoval() {
        Node parent = new Node();
        Geometry child = draw(new Receiver(custom()));
        child.setMesh(new com.jme3.scene.shape.Box(1f, 1f, 1f));
        parent.attachChild(child);
        MatParamOverride inherited = new MatParamOverride(VarType.Boolean, "GiBakeBounce", true);
        MatParamOverride local = new MatParamOverride(VarType.Boolean, "GiBakeBounce", false);
        parent.addMatParamOverride(inherited);
        child.addMatParamOverride(local);
        parent.updateGeometricState();
        assertTrue(SdfGiLighting.accepts(child, new DeferredBatch()));
        local.setEnabled(false);
        assertFalse(SdfGiLighting.accepts(child, new DeferredBatch()));
        inherited.setValue(false);
        assertTrue(SdfGiLighting.accepts(child, new DeferredBatch()));
        inherited.setValue(true);
        parent.removeMatParamOverride(inherited);
        parent.updateGeometricState();
        assertTrue(SdfGiLighting.accepts(child, new DeferredBatch()));
    }
}
