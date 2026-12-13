/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.RenderManager;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.renderer.rgi.RGIShaderBindings;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.texture.FrameBuffer;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import java.util.function.Predicate;

/**
 * Static-input diagnostic for replaying complete CPU draw records before Material
 * preparation. Used by RgiSceneBenchmark, not an engine cache or application API.
 * It retains the existing sorted/cull-tested Geometry traversal and native draw
 * validation, but bypasses light filtering, material/transform uniform filling,
 * compatibility import and parameter upload after a warm frame. Native Vulkan
 * commands are still recorded each frame. No VkCommandBuffer replay is claimed.
 *
 * <p>Only the benchmark's controlled, immutable independent-draw fixture is
 * supported. Shader/state/resource/camera changes and additional passes are not
 * supported: the benchmark rejects dynamic modes. Prepared cache ownership must
 * remain active until device shutdown. Reflection occurs only during capture and
 * final verification, never for individual draw fields on the hot path. The pass
 * entry is resolved to a typed method handle once, leaving production APIs intact.
 * The ordinary native path still checks target compatibility and resource life.</p>
 * <pre>{@code
 * // 第一步：用 tools/rgi 的编译脚本编译诊断类和 RgiSceneBenchmark。
 * // 第二步：固定相机、材质和资源，预热后冻结完整 CPU Draw 记录。
 * // java -cp <runtime> -Dbackend=vulkan -DrgiBypass=true
 * //   -Djme.vulkan.preparedDraws=true -DdiagnosticFrozenDraws=true
 * //   <benchmark-properties> jme3tools.rgi.RgiSceneBenchmark
 * // 第三步：删除 diagnosticFrozenDraws 重跑，逐字节比较 rgba 与帧时间。
 * // 本实验没有自动失效机制，不能替代动态场景与生产缓存验收。
 * }</pre>
 */
public final class VulkanFrozenDrawReplay implements Predicate<Geometry> {
    private static final class Packet {
        final VulkanDrv.PreparedSubmission submission;
        final RGIShaderBindings bindings;
        final FrameBuffer target;
        final int count;
        final int instances;
        final int lod;

        Packet(Object draw, Geometry geometry) throws ReflectiveOperationException {
            submission = (VulkanDrv.PreparedSubmission) field(draw, "submission");
            bindings = (RGIShaderBindings) field(draw, "cachedBindings");
            target = (FrameBuffer) field(draw, "target");
            count = (Integer) field(draw, "count");
            instances = (Integer) field(draw, "instances");
            lod = geometry.getLodLevel();
            if (submission == null || bindings == null || target == null || count <= 0 || instances <= 0) {
                throw new IllegalStateException("Draw record was not completely prepared");
            }
        }
    }

    private final VulkanLegacyAdapter adapter;
    private final VulkanDrv device;
    private final MethodHandle beginPass;
    private final IdentityHashMap<Geometry, Packet> packets = new IdentityHashMap<>();
    private final long captureHits;
    private final long captureMisses;
    private final long captureBuilds;
    private long submitted;

    private VulkanFrozenDrawReplay(RenderManager manager, Node scene, int expected)
            throws ReflectiveOperationException {
        if (manager.getRenderFilter() != null || manager.getForcedMaterial() != null
                || manager.getForcedTechnique() != null || manager.getForcedRenderState() != null) {
            throw new IllegalArgumentException("Frozen diagnostic requires the ordinary scene route");
        }
        adapter = (VulkanLegacyAdapter) ((RGIRenderer) manager.getRenderer()).getRGI();
        device = (VulkanDrv) field(adapter, "device");
        Method begin = VulkanLegacyAdapter.class.getDeclaredMethod("begin");
        begin.setAccessible(true);
        beginPass = MethodHandles.lookup().unreflect(begin).bindTo(adapter);
        VulkanDrawCache<Geometry, ?> cache = (VulkanDrawCache<Geometry, ?>) field(adapter, "preparedDraws");
        scene.depthFirstTraversal(spatial -> {
            if (spatial.getNumControls() != 0) {
                throw new IllegalArgumentException("Frozen diagnostic does not support scene controls");
            }
            if (!(spatial instanceof Geometry)) {
                return;
            }
            Geometry geometry = (Geometry) spatial;
            VulkanDrawCache.Group<?> group = cache.source(geometry);
            if (!group.active || group.records.size() != 1) {
                throw new IllegalStateException("Each frozen geometry requires exactly one prepared draw");
            }
            try {
                packets.put(geometry, new Packet(group.records.get(0), geometry));
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException(failure);
            }
        });
        if (packets.size() != expected) {
            throw new IllegalStateException("Frozen draw count differs: " + packets.size() + " != " + expected);
        }
        captureHits = (Long) field(adapter, "preparedDrawHits");
        captureMisses = (Long) field(adapter, "preparedDrawMisses");
        captureBuilds = (Long) field(adapter, "preparedSubmissionBuilds");
        manager.setRenderFilter(this);
        System.out.println("FROZEN_CAPTURE draws=" + packets.size() + " submissionBuilds=" + captureBuilds);
    }

    public static VulkanFrozenDrawReplay install(RenderManager manager, Node scene, int expected)
            throws ReflectiveOperationException {
        return new VulkanFrozenDrawReplay(manager, scene, expected);
    }

    @Override
    public boolean test(Geometry geometry) {
        Packet packet = packets.get(geometry);
        if (packet == null) {
            throw new IllegalStateException("Unexpected geometry entered the frozen diagnostic");
        }
        if (adapter.RGIGetCurrentFrameBuffer() != packet.target) {
            throw new IllegalStateException("A frozen draw cannot be replayed into another pass");
        }
        try {
            beginPass.invokeExact();
        } catch (Throwable failure) {
            throw new IllegalStateException("Cannot enter frozen draw pass", failure);
        }
        device.drawPrepared(packet.submission, packet.bindings, packet.count, packet.instances);
        adapter.RGIGetStatistics().onMeshDrawn(geometry.getMesh(), packet.lod, packet.instances);
        submitted++;
        return false;
    }

    public void verify(long expectedFrames) throws ReflectiveOperationException {
        if ((Long) field(adapter, "preparedDrawHits") != captureHits
                || (Long) field(adapter, "preparedDrawMisses") != captureMisses
                || (Long) field(adapter, "preparedSubmissionBuilds") != captureBuilds
                || submitted != expectedFrames * packets.size()) {
            throw new IllegalStateException("Frozen replay re-entered preparation or changed the draw workload");
        }
        System.out.println("FROZEN_REPLAY draws=" + submitted + " frames=" + expectedFrames
                + " compatibilityImports=0 submissionRebuilds=0 nativeCommandBufferReuse=false");
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        Class<?> type = owner.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(owner);
            } catch (NoSuchFieldException missing) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }
}
