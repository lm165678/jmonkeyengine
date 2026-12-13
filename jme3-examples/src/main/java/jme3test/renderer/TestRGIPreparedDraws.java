/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

/**
 * Runs the native material parity suite through persistent Vulkan draw records.
 * Entry: main; no controls. Requires desktop OpenGL4.3 and Vulkan1.0, using the
 * same assets, cameras and source shaders for both backends. Checks ordinary
 * Lighting/PBR materials, moving instances, textures and framebuffer replacement.
 * The existing suite compares fixed outputs byte-for-byte; mismatch fails the run.
 * This is correctness validation, not an FPS benchmark or complete Vulkan acceptance.
 *
 * <pre>{@code
 * // 第一步：用 examples runtimeClasspath 运行。RenderManager 自动提供物体来源。
 * java -cp <examples-runtime-classpath> jme3test.renderer.TestRGIPreparedDraws
 * // 第二步：缓存 Pipeline、绑定、顶点/索引输入和绘制范围；动态值仍更新。
 * // 第三步：默认测试启用缓存；用 --ordinary 重跑原路径并对比输出。
 * java -cp <examples-runtime-classpath> jme3test.renderer.TestRGIPreparedDraws --ordinary
 * // 第四步：实际应用在创建设备前设置选项；下一次启动删除选项可恢复默认关闭。
 * // -Djme.vulkan.preparedDraws=true
 * }</pre>
 *
 * <p>Source mutation/preparation remains on the rendering owner thread. Unsupported
 * or unscoped draws fall back to ordinary preparation. Scalar/matrix state is kept
 * per source; arrays retain zero tails after shortening. Compatibility texture
 * and mutable-input checks remain.
 * Source collection/cache eviction retire bindings behind GPU completion. The
 * cache bounds record count/estimated CPU bytes and separately counts actual
 * referenced parameter-page allocations. See VulkanDrv for defaults and limits.
 * The command prints cache hit/miss counts on device shutdown. Output is selected
 * through -Drgi.lighting.output=PATH; no SDK is built or started.</p>
 */
public final class TestRGIPreparedDraws {
    private TestRGIPreparedDraws() {
    }

    public static void main(String[] args) {
        boolean ordinary = java.util.Arrays.asList(args).contains("--ordinary");
        System.setProperty("jme.vulkan.preparedDraws", Boolean.toString(!ordinary));
        System.setProperty("jme.vulkan.preparedDrawDiagnostics", "true");
        TestRGILightingMaterials.main(new String[0]);
    }
}
