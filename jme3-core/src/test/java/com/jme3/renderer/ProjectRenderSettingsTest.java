package com.jme3.renderer;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.FileLocator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ProjectRenderSettingsTest {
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
