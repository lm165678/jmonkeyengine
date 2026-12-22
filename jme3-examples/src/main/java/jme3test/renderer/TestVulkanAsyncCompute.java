/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.renderer.Caps;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;

/**
 * Offscreen Vulkan 1.0 queue acquisition check. Requires jme3-vulkan and a
 * graphics/compute device. A second compute queue is optional. No keyboard
 * controls. With no arguments the project defaults apply. Use --on or --off
 * to override before startup. This checks availability, not GPU overlap.
 * <pre>{@code
 * // 第一步：把项目 assets 加入运行时类路径，省略参数验证项目默认值。
 * java -cp <runtime-classpath> jme3test.renderer.TestVulkanAsyncCompute
 * // 第二步：分别强制开启和关闭。只有申请成功才会输出 active=true。
 * java -cp <runtime-classpath> jme3test.renderer.TestVulkanAsyncCompute --on
 * java -cp <runtime-classpath> jme3test.renderer.TestVulkanAsyncCompute --off
 * // 第三步：下次启动不传参数，恢复项目设置。
 * }</pre>
 */
public final class TestVulkanAsyncCompute extends SimpleApplication {
    private boolean requested;
    private volatile boolean verified;

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setAudioRenderer(null);
        settings.setRenderer(AppSettings.VULKAN_10);
        settings.setResolution(64, 64);
        if (args.length == 1 && ("--on".equals(args[0]) || "--off".equals(args[0]))) {
            settings.setVulkanAsyncComputeEnabled("--on".equals(args[0]));
        } else if (args.length != 0) {
            throw new IllegalArgumentException("Expected --on, --off or no arguments");
        }
        TestVulkanAsyncCompute app = new TestVulkanAsyncCompute();
        app.requested = settings.isVulkanAsyncComputeEnabled();
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface, true);
        app.stop(true);
        if (!app.verified) {
            throw new IllegalStateException("Vulkan queue check failed");
        }
    }

    @Override
    public void simpleInitApp() {
        boolean active = renderer.getCaps().contains(Caps.AsyncComputeQueue);
        System.out.println("Vulkan compute queue requested=" + requested + " active=" + active);
        verified = requested || !active;
    }
}
