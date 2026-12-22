package com.jme3.renderer;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.system.AppSettings;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ProjectRenderSettingsTest {
    @Test
    void vulkanQueueStartupAndOverrides(@TempDir Path root) throws IOException {
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(new URL[]{root.toUri().toURL()}, null)) {
            thread.setContextClassLoader(loader);
            AppSettings settings = new AppSettings(true);
            assertFalse(settings.isVulkanAsyncComputeEnabled());
            Path file = root.resolve(ProjectRenderSettings.ASSET);
            Files.createDirectories(file.getParent());
            Files.writeString(file, "vulkan.asyncCompute= true \n");
            assertTrue(settings.isVulkanAsyncComputeEnabled());
            settings.setVulkanAsyncComputeEnabled(false);
            assertFalse(settings.isVulkanAsyncComputeEnabled());
            settings.remove("VulkanAsyncCompute");
            assertTrue(settings.isVulkanAsyncComputeEnabled());
            Files.writeString(file, "vulkan.asyncCompute=bad");
            assertFalse(settings.isVulkanAsyncComputeEnabled());
            settings.setVulkanAsyncComputeEnabled(true);
            assertTrue(settings.isVulkanAsyncComputeEnabled());
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    @Test
    void projectChangesAndExplicitOverrides(@TempDir Path root) throws IOException {
        DesktopAssetManager assets = new DesktopAssetManager(false);
        assets.registerLocator(root.toString(), FileLocator.class);
        ViewPort view = new ViewPort("main", new Camera(640, 480));
        assertNull(ProjectRenderSettings.loadDepthMode(assets));
        Path file = root.resolve(ProjectRenderSettings.ASSET);
        Files.createDirectories(file.getParent());
        for (DepthPrePassMode mode : DepthPrePassMode.values()) {
            Files.writeString(file, "depthPrePass=" + mode.name());
            view.setProjectDepthPrePassMode(ProjectRenderSettings.loadDepthMode(assets));
            assertEquals(mode, view.getDepthPrePassMode());
            assertEquals(mode == DepthPrePassMode.Disabled, view.isDepthPrePassDisabled());
            view.setDepthPrePassMode(DepthPrePassMode.Disabled);
            assertTrue(view.isDepthPrePassDisabled());
            view.setDepthPrePassMode(null);
            assertEquals(mode, view.getDepthPrePassMode());
        }
        Files.writeString(file, "depthPrePass=Auto");
        assertNull(ProjectRenderSettings.loadDepthMode(assets));
        Files.writeString(file, "depthPrePass=Unsupported");
        assertNull(ProjectRenderSettings.loadDepthMode(assets));
    }
}
