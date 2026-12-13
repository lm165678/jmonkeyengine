package com.jme3.renderer.gpuscene;

import com.jme3.system.AppSettings;
import org.junit.Test;
import static org.junit.Assert.*;

public class GpuSceneSettingsTest {
    @Test
    public void backendEligibilityAcceptsNeutralCapabilitiesAndRejectsMissingRequirements() {
        com.jme3.renderer.Renderer renderer = org.mockito.Mockito.mock(com.jme3.renderer.Renderer.class);
        java.util.EnumSet<com.jme3.renderer.Caps> requirements = java.util.EnumSet.of(
                com.jme3.renderer.Caps.ComputeShader, com.jme3.renderer.Caps.ShaderStorageBufferObject,
                com.jme3.renderer.Caps.MeshInstancing, com.jme3.renderer.Caps.IndirectDraw,
                com.jme3.renderer.Caps.GLSL430);
        org.mockito.Mockito.when(renderer.getCaps()).thenReturn(requirements);
        assertTrue(GpuScenePipeline.supportsBackend(renderer));
        for (com.jme3.renderer.Caps required : requirements) {
            java.util.EnumSet<com.jme3.renderer.Caps> missing = requirements.clone();
            missing.remove(required);
            org.mockito.Mockito.when(renderer.getCaps()).thenReturn(missing);
            assertFalse(GpuScenePipeline.supportsBackend(renderer));
        }
        org.mockito.Mockito.when(renderer.getCaps()).thenReturn(java.util.EnumSet.of(com.jme3.renderer.Caps.OpenGL43));
        assertTrue(GpuScenePipeline.supportsBackend(renderer));
    }

    @Test
    public void oldSettingsWithoutNewKeysUseAutomaticPolicy() {
        AppSettings settings = new AppSettings(false);
        assertTrue(settings.isGpuSceneEnabled());
        assertTrue(settings.isGpuSceneBindlessEnabled());
    }

    @Test
    public void explicitOptOutSurvivesSettingsCopy() {
        AppSettings source = new AppSettings(true);
        source.setGpuSceneEnabled(false);
        source.setGpuSceneBindlessEnabled(false);
        AppSettings copy = new AppSettings(true);
        copy.copyFrom(source);
        assertFalse(copy.isGpuSceneEnabled());
        assertFalse(copy.isGpuSceneBindlessEnabled());
        copy.setGpuSceneEnabled(true);
        assertTrue(copy.isGpuSceneEnabled());
        assertFalse(copy.isGpuSceneBindlessEnabled());
    }
}
