package com.jme3.renderer.deferred;

import com.jme3.renderer.Caps;
import com.jme3.renderer.Limits;
import com.jme3.renderer.Renderer;
import java.util.EnumMap;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GpuLightCullingCapabilitiesTest {
    @Test
    void acceptsNeutralAndLegacyComputeWhileKeepingStorageBudgetChecks() {
        Renderer renderer = mock(Renderer.class);
        EnumSet<Caps> caps = EnumSet.of(Caps.ComputeShader, Caps.ShaderStorageBufferObject);
        EnumMap<Limits, Integer> limits = new EnumMap<>(Limits.class);
        limits.put(Limits.ShaderStorageBufferObjectMaxBlockSize, 64);
        when(renderer.getCaps()).thenReturn(caps);
        when(renderer.getLimits()).thenReturn(limits);
        assertTrue(GpuLightCullingBackend.supported(renderer, 16));
        assertFalse(GpuLightCullingBackend.supported(renderer, 17));
        caps.remove(Caps.ComputeShader);
        assertFalse(GpuLightCullingBackend.supported(renderer, 16));
        caps.add(Caps.OpenGL43);
        assertTrue(GpuLightCullingBackend.supported(renderer, 16));
        caps.remove(Caps.ShaderStorageBufferObject);
        assertFalse(GpuLightCullingBackend.supported(renderer, 16));
    }
}
