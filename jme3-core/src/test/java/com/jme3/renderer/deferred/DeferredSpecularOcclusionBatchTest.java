package com.jme3.renderer.deferred;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.material.MatParamOverride;
import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.material.TechniqueDef;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.framegraph.FrameGraph;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.shader.VarType;
import com.jme3.system.NullRenderer;
import java.lang.reflect.Field;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class DeferredSpecularOcclusionBatchTest {
    private static final class PolicyManager extends RenderManager {
        boolean enabled;

        PolicyManager(NullRenderer renderer) {
            super(renderer);
        }

        @Override
        public boolean isGiSpecularOcclusionEnabled() {
            return enabled;
        }
    }

    private static final class TrackingMaterial extends Material {
        int tuningReads;

        TrackingMaterial(MaterialDef definition) {
            super(definition);
        }

        @Override
        public <T> T getParamValue(String name) {
            if ("GiSpecularOcclusionStrength".equals(name)
                    || "GiSpecularOcclusionLuminance".equals(name)) {
                tuningReads++;
            }
            return super.getParamValue(name);
        }
    }

    @Test
    public void disabledPolicyIgnoresTuningAndDefaultPolicyKeepsOneBatch() throws Exception {
        try (Fixture fixture = new Fixture()) {
            TrackingMaterial first = fixture.add();
            TrackingMaterial second = fixture.add();
            second.setFloat("GiSpecularOcclusionStrength", 0.5f);
            fixture.append();
            assertEquals(1, fixture.batchCount());
            assertEquals(0, first.tuningReads);
            assertEquals(0, second.tuningReads);

            second.clearParam("GiSpecularOcclusionStrength");
            fixture.manager.enabled = true;
            fixture.append();
            assertEquals(1, fixture.batchCount());
            assertTrue(first.tuningReads > 0);
            assertTrue(second.tuningReads > 0);
            assertEquals(1f, fixture.batches().get(0).giSpecularOcclusionStrength, 0f);
            assertEquals(0.125f, fixture.batches().get(0).giSpecularOcclusionLuminance, 0f);
        }
    }

    @Test
    public void enabledPolicySplitsCustomTuningIncludingSpatialOverridesAndRestores() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.add();
            TrackingMaterial second = fixture.add();
            second.setFloat("GiSpecularOcclusionStrength", 0.5f);
            second.setFloat("GiSpecularOcclusionLuminance", 0.25f);
            TrackingMaterial third = fixture.add();
            Geometry overridden = fixture.viewport.getQueue().getOpaqueQueue().get(2);
            overridden.addMatParamOverride(new MatParamOverride(VarType.Float, "GiSpecularOcclusionStrength", 0.5f));
            overridden.addMatParamOverride(new MatParamOverride(VarType.Float, "GiSpecularOcclusionLuminance", 0.25f));
            overridden.updateGeometricState();
            fixture.manager.enabled = true;
            fixture.append();
            assertEquals(2, fixture.batchCount());
            List<DeferredBatch> batches = fixture.batches();
            assertEquals(2, batches.get(1).geometries.size());
            assertEquals(0.5f, batches.get(1).giSpecularOcclusionStrength, 0f);
            assertEquals(0.25f, batches.get(1).giSpecularOcclusionLuminance, 0f);
            assertNull(third.getParam("GiSpecularOcclusionStrength"));
            fixture.manager.enabled = false;
            second.tuningReads = 0;
            third.tuningReads = 0;
            fixture.append();
            assertEquals(1, fixture.batchCount());
            assertEquals(0, second.tuningReads);
            assertEquals(0, third.tuningReads);
        }
    }

    private static final class Fixture implements AutoCloseable {
        final DesktopAssetManager assets = new DesktopAssetManager(false);
        final NullRenderer renderer = new NullRenderer();
        final PolicyManager manager;
        final ViewPort viewport;
        final DeferredPipeline pipeline;
        final MaterialDef definition;

        Fixture() {
            renderer.initialize();
            manager = new PolicyManager(renderer);
            viewport = manager.createMainView("batch-policy", new Camera(64, 48));
            viewport.setClearFlags(true, true, true);
            pipeline = new DeferredPipeline(assets);
            pipeline.initialize(manager, viewport);
            definition = new MaterialDef(assets, "BatchPolicyPbr");
            definition.setShadingId(2);
            definition.addTechniqueDef(new TechniqueDef(TechniqueDef.G_BUFFER, 0));
            definition.addMaterialParam(VarType.Float, "GiSpecularOcclusionStrength", null);
            definition.addMaterialParam(VarType.Float, "GiSpecularOcclusionLuminance", null);
        }

        TrackingMaterial add() {
            TrackingMaterial material = new TrackingMaterial(definition);
            Geometry geometry = new Geometry("receiver", new Box(1f, 1f, 1f));
            geometry.setMaterial(material);
            geometry.updateGeometricState();
            viewport.getQueue().getOpaqueQueue().add(geometry);
            return material;
        }

        void append() {
            try (FrameGraph graph = new FrameGraph()) {
                pipeline.appendPasses(graph, viewport.getQueue());
                assertEquals("", pipeline.getFallbackReason());
            }
        }

        int batchCount() throws Exception {
            Field field = DeferredPipeline.class.getDeclaredField("batchCount");
            field.setAccessible(true);
            return field.getInt(pipeline);
        }

        @SuppressWarnings("unchecked")
        List<DeferredBatch> batches() throws Exception {
            Field field = DeferredPipeline.class.getDeclaredField("batches");
            field.setAccessible(true);
            return (List<DeferredBatch>) field.get(pipeline);
        }

        @Override
        public void close() {
            pipeline.cleanup();
        }
    }
}
