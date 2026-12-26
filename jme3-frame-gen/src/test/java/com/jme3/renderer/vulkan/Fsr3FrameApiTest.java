/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.vulkan.Fsr3FrameLibrary.Bundle;
import com.jme3.renderer.vulkan.VulkanNativeCompute.Image;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.Callback;
import org.lwjgl.system.JNI;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.*;

/** CPU checks for the 64-bit FidelityFX ABI. No graphics device or AMD library is loaded. */
class Fsr3FrameApiTest {
    private static ByteBuffer descriptor(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    @Test
    void lwjglCanBindAndInvokeTheDeviceProcSignature() {
        // LWJGL's JDK 25+ upcall implementation requires @FunctionalInterface.
        Fsr3FrameLibrary.DeviceProc callback = (device, name) -> device + 2 * name;
        long entry = callback.address();
        try {
            assertNotEquals(0L, entry);
            assertEquals(555L, JNI.invokePPP(111L, 222L, entry));
        } finally {
            Callback.free(entry);
        }
    }

    @Test
    void cacheRejectsModifiedLibraryBeforeLoading(@TempDir Path cache) throws IOException {
        for (Bundle bundle : Bundle.values()) {
            assertSame(bundle, Bundle.select(bundle.platform, bundle.architecture));
            Path folder = Files.createDirectory(cache.resolve(bundle.name()));
            Path file = folder.resolve(bundle.name);
            try (FidelityFxLibrary ignored = open(folder, bundle)) {
                assertTrue(Files.isRegularFile(file));
            }
            Files.write(file, new byte[]{0, 1, 2});
            assertThrows(IOException.class, () -> open(folder, bundle));
        }
        assertThrows(UnsupportedOperationException.class,
                () -> Bundle.select(org.lwjgl.system.Platform.WINDOWS, org.lwjgl.system.Platform.Architecture.ARM64));
    }

    private static FidelityFxLibrary open(Path cache, Bundle bundle) throws IOException {
        return FidelityFxLibrary.open(cache, bundle.root, bundle.name, bundle.hash);
    }

    @Test
    void configurationSkipsProxyAndOptionalHudlessColor() {
        ByteBuffer desc = descriptor(144);
        long id = 0x1020304050607080L;
        Fsr3FrameApi.configuration(desc, 640, 360, 0L, id);
        assertEquals(0x20002L, desc.getLong(0));
        assertEquals(0L, desc.getLong(16));
        assertEquals(1, desc.get(56));
        assertEquals(0, desc.get(57));
        assertEquals(0L, desc.getLong(64));
        assertEquals(8, desc.getInt(112));
        assertEquals(640, desc.getInt(128));
        assertEquals(360, desc.getInt(132));
        assertEquals(id, desc.getLong(136));

        Fsr3FrameApi.configuration(desc, 640, 360, 0x1122334455667788L, id);
        assertEquals(0x1122334455667788L, desc.getLong(64));
        assertEquals(10, desc.getInt(76)); // RGBA8_UNORM
        assertEquals(4, desc.getInt(104)); // compute read
    }

    @Test
    void interpolationDispatchUsesOneOutputAndReset() {
        ByteBuffer desc = descriptor(312);
        Fsr3FrameApi.interpolation(desc, 11L, 12L, 13L, 1280, 720, true, 100L);
        assertEquals(0x20003L, desc.getLong(0));
        assertEquals(11L, desc.getLong(16));
        assertEquals(12L, desc.getLong(24));
        assertEquals(4, desc.getInt(64));
        assertEquals(13L, desc.getLong(72));
        assertEquals(2, desc.getInt(108)); // UAV
        assertEquals(2, desc.getInt(112)); // unordered access
        assertEquals(0L, desc.getLong(120)); // unused second output
        assertEquals(1, desc.getInt(264));
        assertEquals(1, desc.get(268));
        assertEquals(0, desc.getInt(272));
        assertEquals(1280, desc.getInt(292));
        assertEquals(720, desc.getInt(296));
        assertEquals(100L, desc.getLong(304));
    }

    @Test
    void cameraBasisUsesRightAndActualWorldPosition() {
        Camera camera = new Camera(640, 360);
        camera.setLocation(new Vector3f(2, 3, 4));
        camera.lookAtDirection(new Vector3f(0, 0, -1), Vector3f.UNIT_Y);
        ByteBuffer desc = descriptor(64);
        Fsr3FrameApi.cameraInfo(desc, camera, new Vector3f());
        assertEquals(0x2000aL, desc.getLong(0));
        assertEquals(2f, desc.getFloat(16));
        assertEquals(3f, desc.getFloat(20));
        assertEquals(4f, desc.getFloat(24));
        assertEquals(1f, desc.getFloat(32));
        assertEquals(1f, desc.getFloat(40));
        assertEquals(-1f, desc.getFloat(60));
    }

    @Test
    void rawPackedDepthMismatchedMotionAndAliasingAreRejected() {
        Image depth = new Image(11L, 1L, VK_FORMAT_R32_SFLOAT, VK_IMAGE_USAGE_SAMPLED_BIT, 640, 360);
        Image motion = new Image(12L, 2L, VK_FORMAT_R16G16_SFLOAT, VK_IMAGE_USAGE_SAMPLED_BIT, 640, 360);
        Fsr3FrameApi.checkInputs(depth, motion, 640, 360);
        Image packed = new Image(13L, 3L, VK_FORMAT_D24_UNORM_S8_UINT, VK_IMAGE_USAGE_SAMPLED_BIT, 640, 360);
        assertThrows(IllegalArgumentException.class, () -> Fsr3FrameApi.checkInputs(packed, motion, 640, 360));
        Image other = new Image(14L, 4L, VK_FORMAT_R16G16_SFLOAT, VK_IMAGE_USAGE_SAMPLED_BIT, 1280, 720);
        assertThrows(IllegalArgumentException.class, () -> Fsr3FrameApi.checkInputs(depth, other, 640, 360));
        Image alias = new Image(11L, 5L, VK_FORMAT_R16G16_SFLOAT, VK_IMAGE_USAGE_SAMPLED_BIT, 640, 360);
        assertThrows(IllegalArgumentException.class, () -> Fsr3FrameApi.checkInputs(depth, alias, 640, 360));
    }
}
