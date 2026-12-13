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

import com.jme3.renderer.Caps;
import com.jme3.renderer.Limits;
import com.jme3.scene.VertexBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.EnumMap;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyRecordingBudgetTest {
    @Test
    void distinctImageVersionsShareOneProducerBudgetAndUnchangedBindingsAreFree() {
        try (LegacyRecordingBackend backend = backend(32, 8)) {
            Image image = new Image(Image.Format.RGBA8, 1, 1, ByteBuffer.allocate(4), ColorSpace.Linear);
            Texture2D texture = new Texture2D(image);
            backend.RGISetTexture(0, texture);
            backend.RGISetTexture(1, texture);
            texture.setWrap(Texture.WrapMode.Repeat);
            backend.RGISetTexture(0, texture);
            assertEquals(1, backend.capturedImageVersions());
            assertEquals(4, backend.capturedImageBytes());
            image.setUpdateNeeded();
            backend.RGISetTexture(0, texture);
            assertEquals(1, backend.capturedImageVersions());
            image.getData(0).put(0, (byte) 1);
            image.setUpdateNeeded();
            backend.RGISetTexture(0, texture);
            assertEquals(2, backend.capturedImageVersions());
            assertEquals(8, backend.capturedImageBytes());
            image.getData(0).put(0, (byte) 2);
            image.setUpdateNeeded();
            assertThrows(IllegalArgumentException.class, () -> backend.RGISetTexture(0, texture));
            assertEquals(2, backend.capturedImageVersions());
            assertEquals(8, backend.capturedImageBytes());
        }
    }

    @Test
    void vertexVersionsShareOneBudgetWithoutDirtyFlagRecapture() {
        try (LegacyRecordingBackend backend = backend(32, 0)) {
            VertexBuffer buffer = new VertexBuffer(VertexBuffer.Type.Position);
            buffer.setupData(VertexBuffer.Usage.Dynamic, 4, VertexBuffer.Format.Float, FloatBuffer.allocate(4));
            VertexBuffer[] inputs = {buffer};
            Object first = backend.RGILegacyVertexInput(inputs, null, null, null);
            assertSame(first, backend.RGILegacyVertexInput(inputs, null, null, null));
            buffer.setUpdateNeeded();
            Object second = backend.RGILegacyVertexInput(inputs, null, null, null);
            assertNotSame(first, second);
            assertEquals(32, backend.capturedVertexBytes());
            buffer.setUpdateNeeded();
            assertThrows(IllegalArgumentException.class,
                    () -> backend.RGILegacyVertexInput(inputs, null, null, null));
            assertEquals(2, backend.capturedVertexVersions());
            assertEquals(32, backend.capturedVertexBytes());
        }
    }

    private static LegacyRecordingBackend backend(long vertexBytes, long imageBytes) {
        EnumMap<Limits, Integer> limits = new EnumMap<>(Limits.class);
        limits.put(Limits.FragmentTextureUnits, 8);
        return new LegacyRecordingBackend(EnumSet.of(Caps.OpenGL43), limits, false, vertexBytes, imageBytes);
    }
}
