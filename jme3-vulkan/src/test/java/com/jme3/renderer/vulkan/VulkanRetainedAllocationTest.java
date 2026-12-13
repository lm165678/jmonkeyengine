/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.material.TechniqueDef;
import com.jme3.material.logic.DefaultTechniqueDefLogic;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.system.NullRenderer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanRetainedAllocationTest {
    @Test
    void stableMatchingDoesNotAllocateInAnUninstrumentedVm() throws Exception {
        // Mockito's inline agent transforms real Material methods in the suite.
        // Allocation accounting must run without that instrumentation.
        String executable = java.nio.file.Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        Process process = new ProcessBuilder(executable, "-cp", System.getProperty("java.class.path"),
                getClass().getName()).inheritIO().start();
        try {
            assertTrue(process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    public static void main(String[] args) {
        VulkanRetainedAllocationTest probe = new VulkanRetainedAllocationTest();
        probe.checkStableAllocations();
        probe.checkBatchedPublications();
    }

    private void checkBatchedPublications() {
        com.jme3.util.ListMap<String, com.jme3.material.MatParam> values = new com.jme3.util.ListMap<>();
        com.jme3.material.MatParam[] parameters = new com.jme3.material.MatParam[2048];
        for (int i = 0; i < parameters.length; i++) {
            parameters[i] = new com.jme3.material.MatParam(VarType.Float, "P" + i, (float) i);
            values.put(parameters[i].getName(), parameters[i]);
        }
        com.sun.management.ThreadMXBean accounting =
                (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        try (VulkanMaterialInputs inputs = new VulkanMaterialInputs(values)) {
            int[] publications = {0};
            inputs.changes().addListener(() -> publications[0]++);
            for (int burst = 0; burst < 300; burst++) {
                for (com.jme3.material.MatParam parameter : parameters) {
                    parameter.markValueUpdated();
                    parameter.markValueUpdated();
                    parameter.markValueUpdated();
                }
                assertTrue(inputs.matches());
            }
            publications[0] = 0;
            long thread = Thread.currentThread().getId();
            long[] times = new long[64];
            long before = accounting.getThreadAllocatedBytes(thread);
            boolean matched = true;
            for (int burst = 0; burst < times.length; burst++) {
                long start = System.nanoTime();
                for (com.jme3.material.MatParam parameter : parameters) {
                    parameter.markValueUpdated();
                    parameter.markValueUpdated();
                    parameter.markValueUpdated();
                }
                matched &= inputs.matches();
                times[burst] = System.nanoTime() - start;
            }
            long allocated = accounting.getThreadAllocatedBytes(thread) - before;
            assertTrue(matched);
            assertEquals(times.length, publications[0]);
            assertEquals(0, allocated, "Repeated publications must reuse existing dependency storage");
            java.util.Arrays.sort(times);
            System.out.println("MUTATION_BURST parameters=2048 repeats=3 batches=64 allocationBytes="
                    + allocated + " medianNs=" + times[32] + " p95Ns=" + times[60] + " maxNs=" + times[63]);
        }
    }

    private void checkStableAllocations() {
        java.lang.management.ThreadMXBean platform = java.lang.management.ManagementFactory.getThreadMXBean();
        org.junit.jupiter.api.Assumptions.assumeTrue(platform instanceof com.sun.management.ThreadMXBean);
        com.sun.management.ThreadMXBean allocations = (com.sun.management.ThreadMXBean) platform;
        org.junit.jupiter.api.Assumptions.assumeTrue(allocations.isThreadAllocatedMemorySupported());
        allocations.setThreadAllocatedMemoryEnabled(true);
        Geometry geometry = geometry();
        com.jme3.scene.Mesh mesh = new com.jme3.scene.Mesh();
        mesh.setBuffer(com.jme3.scene.VertexBuffer.Type.Position, 3,
                new float[] {0, 0, 0, 1, 0, 0, 0, 1, 0});
        geometry.setMesh(mesh);
        try (VulkanRetainedMaterial saved = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of("m_Color"))) {
            saved.captureDrawInputs(geometry);
            for (int i = 0; i < 20000; i++) {
                assertTrue(saved.matchesTrackedInputs(geometry, manager));
            }
            long thread = Thread.currentThread().getId();
            long before = allocations.getThreadAllocatedBytes(thread);
            boolean matched = true;
            for (int i = 0; i < 50000; i++) {
                matched &= saved.matchesTrackedInputs(geometry, manager);
            }
            long allocated = allocations.getThreadAllocatedBytes(thread) - before;
            assertTrue(matched);
            assertEquals(0, allocated, "Unchanged input matching must not allocate or rebuild subscriptions");
        }
    }

    private final RenderManager manager = new RenderManager(new NullRenderer() {
        @Override
        public EnumSet<Caps> getCaps() {
            return EnumSet.allOf(Caps.class);
        }
    });

    private Geometry geometry() {
        MaterialDef definition = new MaterialDef(null, "Retained test");
        definition.addMaterialParam(VarType.Vector4, "Color", null);
        definition.addMaterialParamTexture(VarType.Texture2D, "ColorMap", ColorSpace.Linear, null);
        TechniqueDef technique = new TechniqueDef("Default", 0);
        technique.setShaderFile("test.vert", "test.frag", "GLSL100", "GLSL100");
        technique.setLogic(new DefaultTechniqueDefLogic(technique));
        definition.addTechniqueDef(technique);
        Material material = new Material(definition);
        material.setColor("Color", ColorRGBA.Red.clone());
        material.selectTechnique("Default", manager);
        Geometry geometry = new Geometry("test", new Box(1, 1, 1));
        geometry.setMaterial(material);
        geometry.updateGeometricState();
        return geometry;
    }

}
