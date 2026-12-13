/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.material.MatParam;
import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.shader.VarType;
import java.lang.management.ManagementFactory;
import java.util.Arrays;

/**
 * CPU-only diagnostic for concentrated material notification bursts. It measures
 * queue publication and reconciliation, not GPU rendering or full Draw rebuilds.
 * All arrays and parameter values are allocated before timing. A material's
 * parameters change several times and return to the captured value in each round.
 * Every affected Draw must become dirty exactly until consumption. Defaults:
 * 3200 Draws, 3200 materials, 16 parameters, 300 warmup and 300 measured bursts.
 * Use -Dmaterials=32 for shared materials. No SDK or graphics context is required.
 * <pre>{@code
 * // 第一步：用当前引擎/Vulkan 类路径编译本工具，资源准备不计入测量。
 * javac -cp <runtime> -d <classes> tools/rgi/VulkanInputBurstBenchmark.java
 * // 第二步：测试大量独立材质集中变更，再测试多个 Draw 共享材质。
 * java -cp <classes>;<runtime> com.jme3.renderer.vulkan.VulkanInputBurstBenchmark
 * java -Dmaterials=32 -cp <classes>;<runtime> com.jme3.renderer.vulkan.VulkanInputBurstBenchmark
 * // 第三步：核对 queue_ms 和 allocated_bytes；这不是整帧卡顿验收。
 * }</pre>
 */
public final class VulkanInputBurstBenchmark {
    private static final Float INITIAL = 0f;
    private static final Float CHANGED = 1f;

    public static void main(String[] args) {
        int draws = Integer.getInteger("draws", 3200);
        int materials = Integer.getInteger("materials", 3200);
        int count = Integer.getInteger("parameters", 16);
        int warmup = Integer.getInteger("warmup", 300);
        int samples = Integer.getInteger("samples", 300);
        if (draws < 1 || materials < 1 || materials > draws || count < 1 || warmup < 1 || samples < 2) {
            throw new IllegalArgumentException("Invalid burst sizes");
        }
        MaterialDef definition = new MaterialDef(null, "notification burst");
        String[] names = new String[count];
        for (int i = 0; i < count; i++) {
            names[i] = "P" + i;
            definition.addMaterialParam(VarType.Float, names[i], null);
        }
        MatParam[][] parameters = new MatParam[materials][count];
        VulkanMaterialInputs[] inputs = new VulkanMaterialInputs[materials];
        VulkanInputDependencies[] records = new VulkanInputDependencies[draws];
        long[] versions = new long[draws];
        try {
            for (int i = 0; i < materials; i++) {
                Material material = new Material(definition);
                for (int p = 0; p < count; p++) {
                    material.setParam(names[p], VarType.Float, INITIAL);
                    parameters[i][p] = material.getParam(names[p]);
                }
                inputs[i] = new VulkanMaterialInputs(material);
            }
            for (int i = 0; i < draws; i++) {
                records[i] = new VulkanInputDependencies();
                records[i].addInput(inputs[i % materials].changes());
                versions[i] = records[i].version();
            }
            for (int i = 0; i < warmup; i++) {
                burst(parameters, inputs, records, versions);
            }
            var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
            if (!bean.isThreadAllocatedMemorySupported()) {
                throw new UnsupportedOperationException("Thread allocation accounting unavailable");
            }
            bean.setThreadAllocatedMemoryEnabled(true);
            long thread = Thread.currentThread().getId();
            double[] durations = new double[samples];
            long allocated = 0;
            for (int i = 0; i < samples; i++) {
                long beforeBytes = bean.getThreadAllocatedBytes(thread);
                long before = System.nanoTime();
                burst(parameters, inputs, records, versions);
                durations[i] = (System.nanoTime() - before) / 1e6;
                allocated += bean.getThreadAllocatedBytes(thread) - beforeBytes;
            }
            Arrays.sort(durations);
            System.out.printf(java.util.Locale.ROOT,
                    "INPUT_BURST draws=%d materials=%d parameters=%d samples=%d allocated_bytes=%d "
                    + "queue_ms_p50=%.6f queue_ms_p95=%.6f queue_ms_p99=%.6f queue_ms_max=%.6f%n",
                    draws, materials, count, samples, allocated, durations[samples / 2],
                    durations[(int) (samples * .95)], durations[(int) (samples * .99)], durations[samples - 1]);
            if (allocated != 0) {
                throw new AssertionError("Warmed notification/reconciliation allocated " + allocated + " bytes");
            }
        } finally {
            for (VulkanInputDependencies record : records) {
                if (record != null) {
                    record.close();
                }
            }
            for (VulkanMaterialInputs input : inputs) {
                if (input != null) {
                    input.close();
                }
            }
        }
    }

    private static void burst(MatParam[][] parameters, VulkanMaterialInputs[] inputs,
            VulkanInputDependencies[] records, long[] versions) {
        for (MatParam[] material : parameters) {
            for (MatParam parameter : material) {
                parameter.setValue(CHANGED);
                parameter.setValue(INITIAL);
            }
        }
        for (VulkanMaterialInputs input : inputs) {
            if (!input.matches()) {
                throw new AssertionError("A restored material did not reconcile");
            }
        }
        for (int i = 0; i < records.length; i++) {
            if (records[i].isCurrent(versions[i])) {
                throw new AssertionError("A changed Draw did not become dirty");
            }
            long next = records[i].version();
            if (next != versions[i] + 1 || !records[i].isCurrent(next)) {
                throw new AssertionError("A Draw did not consume its changes once");
            }
            versions[i] = next;
        }
    }
}
