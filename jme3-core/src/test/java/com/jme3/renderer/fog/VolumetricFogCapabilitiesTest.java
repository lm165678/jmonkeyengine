package com.jme3.renderer.fog;

import com.jme3.renderer.Caps;
import com.jme3.renderer.Renderer;
import java.lang.reflect.Proxy;
import java.util.EnumSet;
import org.junit.Test;
import static org.junit.Assert.*;

public class VolumetricFogCapabilitiesTest {
    private static boolean supported(EnumSet<Caps> caps) {
        Renderer renderer = (Renderer) Proxy.newProxyInstance(Renderer.class.getClassLoader(),
                new Class<?>[]{Renderer.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("getCaps")) {
                        return caps;
                    }
                    throw new AssertionError("Capability check executed renderer operation: " + method);
                });
        return VolumetricFogRenderer.isSupported(renderer);
    }

    @Test
    public void nativeComputeDoesNotRequireAnOpenGlVersion() {
        assertTrue(supported(EnumSet.of(Caps.ComputeShader, Caps.ShaderStorageBufferObject, Caps.HalfFloatColorBufferRGBA)));
        assertTrue(supported(EnumSet.of(Caps.OpenGL43, Caps.ShaderStorageBufferObject, Caps.HalfFloatColorBufferRGBA)));
    }

    @Test
    public void everyRequiredFacilityMustBePresent() {
        EnumSet<Caps> complete = EnumSet.of(Caps.ComputeShader, Caps.ShaderStorageBufferObject, Caps.HalfFloatColorBufferRGBA);
        for (Caps missing : complete) {
            EnumSet<Caps> incomplete = complete.clone();
            incomplete.remove(missing);
            assertFalse(missing.toString(), supported(incomplete));
        }
    }
}
