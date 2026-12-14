/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.gpuscene;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.scene.shape.Box;
import com.jme3.shader.VarType;
import com.jme3.system.NullRenderer;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public class GpuSceneMaterialReplacementTest {
    private final Node root = new Node();
    private final Geometry first = new Geometry("first", new Box(1, 1, 1));
    private final Geometry second = new Geometry("second", first.getMesh());
    private GpuScenePipeline pipeline;
    private GpuSceneGeometry proxy;
    private Material original;
    private Material replacement;

    @Before
    public void register() throws Exception {
        MaterialDef definition = new MaterialDef(null, "Surface");
        definition.addMaterialParam(VarType.Boolean, "UseInstancing", false);
        definition.addMaterialParam(VarType.Float, "Strength", null);
        original = new Material(definition);
        original.setFloat("Strength", 1f);
        replacement = original.clone();
        replacement.setFloat("Strength", 2f);
        first.setMaterial(original);
        second.setMaterial(original);
        root.attachChild(first);
        root.attachChild(second);
        root.updateGeometricState();
        pipeline = new GpuScenePipeline(new DesktopAssetManager(true), root);
        pipeline.initialize(new RenderManager(new NullRenderer()), new ViewPort("test", new Camera(8, 8)));
        // Build a real packet without a graphics context or visibility dispatch.
        var collect = GpuScenePipeline.class.getDeclaredMethod("collect", Spatial.class);
        collect.setAccessible(true);
        collect.invoke(pipeline, root);
        var rebuild = GpuScenePipeline.class.getDeclaredField("rebuild");
        rebuild.setAccessible(true);
        rebuild.setBoolean(pipeline, false);
        var batches = GpuScenePipeline.class.getDeclaredField("batches");
        batches.setAccessible(true);
        Object batch = ((List<?>) batches.get(pipeline)).get(0);
        var initialize = batch.getClass().getDeclaredMethod("initializeDraws");
        initialize.setAccessible(true);
        initialize.invoke(batch);
        var packet = batch.getClass().getDeclaredField("proxy");
        packet.setAccessible(true);
        proxy = (GpuSceneGeometry) packet.get(batch);
    }

    @After
    public void cleanup() {
        pipeline.cleanup();
    }

    private Set<?> pending() throws Exception {
        var changes = GpuScenePipeline.class.getDeclaredField("structuralChanges");
        changes.setAccessible(true);
        return (Set<?>) changes.get(pipeline);
    }

    @Test
    public void refreshPacketAndTransferWatch() throws Exception {
        pipeline.replaceMaterials(Map.of(first, replacement, second, replacement));
        assertTrue(pending().isEmpty());
        assertNotSame(replacement, proxy.getMaterial());
        assertEquals(Boolean.TRUE, proxy.getMaterial().getParamValue("UseInstancing"));
        assertEquals(Float.valueOf(2f), proxy.getMaterial().getParamValue("Strength"));
        original.setFloat("Strength", 3f);
        pipeline.prepareSceneQueue();
        assertTrue(pending().isEmpty());
        replacement.setFloat("Strength", 4f);
        pipeline.prepareSceneQueue();
        assertEquals(Set.of(first, second), pending());
    }

    @Test
    public void preservePendingMeshChanges() throws Exception {
        first.setMesh(new Box(2, 1, 1));
        pipeline.replaceMaterials(Map.of(first, replacement, second, replacement));
        assertEquals(Set.of(first, second), pending());
    }

    @Test
    public void splitAndPartialBatchesRebuild() throws Exception {
        pipeline.replaceMaterials(Map.of(first, replacement));
        assertEquals(Set.of(first), pending());
    }

    @Test
    public void differentBindingsCannotShareOneDraw() throws Exception {
        pipeline.replaceMaterials(Map.of(first, replacement, second, original));
        assertEquals(Set.of(first, second), pending());
    }

    @Test
    public void lossOfEligibilityRebuilds() throws Exception {
        replacement.setTransparent(true);
        pipeline.replaceMaterials(Map.of(first, replacement, second, replacement));
        assertEquals(Set.of(first, second), pending());
    }
}
