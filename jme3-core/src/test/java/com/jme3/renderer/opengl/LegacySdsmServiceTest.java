/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors may
 *   be used to endorse or promote products derived from this software without
 *   specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.opengl;

import com.jme3.asset.AssetManager;
import com.jme3.math.Matrix4f;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacySdsmServiceTest {
    private static AssetManager assets() {
        return (AssetManager) Proxy.newProxyInstance(AssetManager.class.getClassLoader(),
                new Class<?>[]{AssetManager.class}, (proxy, method, args) -> {
                    throw new AssertionError("Producer must not compile SDSM assets: " + method.getName());
                });
    }

    @Test
    void serviceCreationAndCancellationDoNotAllocateNativeResources() {
        try (var f = new LegacyIndirectRecordingTest.Fixture(false)) {
            LegacySdsmService service = (LegacySdsmService) f.backend.RGICreateSdsmFitter(assets());
            assertNull(service.RGIGetResult(false));
            assertThrows(IllegalStateException.class, () -> service.RGIGetResult(true));
            RGICommandList list = f.begin();
            Texture2D depth = new Texture2D(new Image(Image.Format.Depth32F, 128, 64,
                    ByteBuffer.allocateDirect(128 * 64 * 4), ColorSpace.Linear));
            service.RGIFit(depth, 4, new Matrix4f(), 0.1f, 100f);
            assertEquals(-1, depth.getImage().getId());
            assertThrows(UnsupportedOperationException.class, () -> service.RGIGetResult(true));
            assertEquals(RGICommandList.State.RECORDING, list.getState());
            f.backend.cancel();
            assertThrows(IllegalStateException.class, () -> service.RGIGetResult(false));
            service.RGICleanup();
            service.RGICleanup();
            f.playback.drainRetiredResources();
            assertTrue(f.session.sdsmServices.isEmpty());
        }
    }

    @Test
    void frozenOperationOwnsItsMatrixAndValidatesParameters() {
        try (var f = new LegacyIndirectRecordingTest.Fixture(false)) {
            LegacySdsmService service = (LegacySdsmService) f.backend.RGICreateSdsmFitter(assets());
            Matrix4f matrix = new Matrix4f();
            var operation = new LegacySdsmService.Operation(service, null, matrix, 4, 0.1f, 100f, 3);
            matrix.m00 = 17;
            assertEquals(1f, operation.matrix.m00);
            assertThrows(IllegalArgumentException.class, () -> service.RGISetMaxFrameLag(0));
            assertThrows(IllegalArgumentException.class, () -> service.RGIFit(null, 4, matrix, 0.1f, 100));
            service.RGICleanup();
        }
    }

    @Test
    void directLowLevelBufferDeletionUnregistersItsOriginalNativeName() {
        var gl = new LegacyIndirectRecordingTest.Mock();
        int id;
        try (var f = new LegacyIndirectRecordingTest.Fixture(false, gl)) {
            ShaderStorageBufferObject buffer = new ShaderStorageBufferObject(gl.proxy(GL4.class));
            id = buffer.getId();
            f.driver.RGIRegisterNativeObject(buffer);
            buffer.deleteObject(f.deviceRenderer);
            assertEquals(-1, buffer.getId());
        }
        assertEquals(1, gl.deletes.get(id));
    }
}
