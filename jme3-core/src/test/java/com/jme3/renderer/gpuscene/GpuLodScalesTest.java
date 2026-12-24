package com.jme3.renderer.gpuscene;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.post.WorldSettings;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ProjectRenderSettings;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Node;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class GpuLodScalesTest {
    @Rule
    public TemporaryFolder project = new TemporaryFolder();

    @Test
    public void loadDefaultsAndResetWhenSwitchingProjects() throws IOException {
        DesktopAssetManager assets = new DesktopAssetManager(false);
        File render = project.newFolder("Render");
        Files.writeString(render.toPath().resolve("project.properties"),
                "gpuScene.lodThresholdScaleEnabled=true\ngpuScene.lodThresholdScale=1.25\n");
        assets.registerLocator(project.getRoot().getPath(), FileLocator.class);
        ViewPort view = new ViewPort("LOD", new Camera(640, 480));
        Properties settings = ProjectRenderSettings.load(assets);
        ProjectRenderSettings.apply(view, settings);
        assertEquals(1.25f, view.getProjectGpuLodThresholdScale(), 0f);
        settings.setProperty(ProjectRenderSettings.GPU_LOD_SCALE_ENABLED, "false");
        ProjectRenderSettings.apply(view, settings);
        assertEquals(1f, view.getProjectGpuLodThresholdScale(), 0f);
        for (String invalid : Arrays.asList("0", "-1", "NaN", "Infinity", "bad")) {
            settings.setProperty(ProjectRenderSettings.GPU_LOD_SCALE, invalid);
            assertEquals(1f, ProjectRenderSettings.gpuLodThresholdScale(settings), 0f);
        }
        view.setProjectGpuLodThresholdScale(1.5f);
        ProjectRenderSettings.apply(view, new Properties());
        assertEquals(1f, view.getProjectGpuLodThresholdScale(), 0f);
    }

    @Test
    public void nearestEnabledOverrideReplacesParentEvenWhenEqualToProject() {
        Node outer = new Node();
        Node inner = new Node();
        Node model = new Node();
        outer.attachChild(inner);
        inner.attachChild(model);
        WorldSettings parent = new WorldSettings();
        WorldSettings child = new WorldSettings();
        outer.addControl(parent);
        inner.addControl(child);
        parent.setGpuLodThresholdScale(1.25f);
        child.setGpuLodThresholdScale(1f);
        List<WorldSettings> worlds = Arrays.asList(parent, child);
        GpuLodScales scales = new GpuLodScales();
        assertTrue(scales.update(worlds, 1f));
        assertFalse(scales.update(worlds, 1f));
        float[] base = {80f, 30f};
        assertEquals(80f, scales.thresholds(base, scales.slot(model))[0], 0f);
        child.setEnabled(false);
        assertTrue(scales.update(worlds, 1f));
        assertEquals(100f, scales.thresholds(base, scales.slot(model))[0], 0f);
        child.setEnabled(true);
        child.clearGpuLodThresholdScale();
        parent.clearGpuLodThresholdScale();
        assertTrue(scales.update(worlds, .5f));
        assertEquals(40f, scales.thresholds(base, scales.slot(model))[0], 0f);
        assertArrayEquals(new float[]{80f, 30f}, base, 0f);
        assertThrows(IllegalArgumentException.class, () -> child.setGpuLodThresholdScale(Float.NaN));
        assertThrows(IllegalArgumentException.class, () -> child.setGpuLodThresholdScale(0f));
    }
}
