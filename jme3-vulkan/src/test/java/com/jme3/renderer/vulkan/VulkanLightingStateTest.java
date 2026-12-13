/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.light.LightList;
import com.jme3.light.PointLight;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.scene.Geometry;
import com.jme3.system.NullRenderer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanLightingStateTest {
    @Test
    void bulkComparisonPreservesSignedZeroAndCanonicalNan() {
        RenderManager manager = new RenderManager(new NullRenderer());
        LightList lights = new LightList(new Geometry());
        PointLight point = new PointLight();
        lights.add(point);
        try (VulkanLightingState saved = new VulkanLightingState(lights, manager, false)) {
            point.getPosition().x = -0.0f;
            assertFalse(saved.matches(lights, manager));
        }
        point.getPosition().x = Float.intBitsToFloat(0x7fc00001);
        try (VulkanLightingState saved = new VulkanLightingState(lights, manager, false)) {
            point.getPosition().x = Float.intBitsToFloat(0x7fc00002);
            assertTrue(saved.matches(lights, manager));
        }
    }

    @Test
    void directLightEditsAndListChangesInvalidateWithoutMaterialChanges() {
        RenderManager manager = new RenderManager(new NullRenderer());
        LightList lights = new LightList(new Geometry());
        PointLight point = new PointLight();
        lights.add(point);
        try (VulkanLightingState saved = new VulkanLightingState(lights, manager, false)) {
            assertTrue(saved.matches(lights, manager));
            point.getPosition().x = 2;
            assertFalse(saved.matches(lights, manager));
            point.getPosition().x = 0;
            assertTrue(saved.matches(lights, manager));
            point.getColor().g = .25f;
            assertFalse(saved.matches(lights, manager));
            point.setColor(ColorRGBA.White.clone());
            assertTrue(saved.matches(lights, manager));
            point.setIntensity(2);
            assertFalse(saved.matches(lights, manager));
        }
        try (VulkanLightingState saved = new VulkanLightingState(lights, manager, false)) {
            lights.add(new AmbientLight());
            assertFalse(saved.matches(lights, manager));
        }
    }

    @Test
    void consumedIndirectEntriesAreRestoredAfterReplay() {
        RenderManager manager = new RenderManager(new NullRenderer());
        LightList lights = new LightList(new Geometry());
        AmbientLight ambient = new AmbientLight();
        DirectionalLight sun = new DirectionalLight();
        lights.add(ambient);
        lights.add(sun);
        try (VulkanLightingState saved = new VulkanLightingState(lights, manager, false)) {
            lights.remove(ambient);
            saved.captureRemaining(lights);
            lights.clear();
            lights.add(ambient);
            lights.add(sun);
            assertTrue(saved.matches(lights, manager));
            saved.restoreRemaining(lights);
            assertEquals(1, lights.size());
            assertSame(sun, lights.get(0));
            saved.restoreRemaining(lights);
            assertEquals(1, lights.size());
        }
    }

    @Test
    void cameraOnlyInvalidatesViewSpaceLightValues() {
        RenderManager manager = new RenderManager(new NullRenderer());
        Camera camera = new Camera(64, 64);
        manager.setCamera(camera, false);
        LightList lights = new LightList(new Geometry());
        lights.add(new DirectionalLight());
        try (VulkanLightingState world = new VulkanLightingState(lights, manager, false);
                VulkanLightingState view = new VulkanLightingState(lights, manager, true)) {
            camera.setLocation(new Vector3f(2, 1, 0));
            assertTrue(world.matches(lights, manager));
            assertFalse(view.matches(lights, manager));
        }
    }
}
