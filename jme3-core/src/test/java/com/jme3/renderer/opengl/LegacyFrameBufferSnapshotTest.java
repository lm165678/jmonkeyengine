/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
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

import com.jme3.texture.FrameBuffer;
import com.jme3.texture.FrameBuffer.FrameBufferTarget;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureArray;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.image.ColorSpace;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyFrameBufferSnapshotTest {
    @Test
    void imageReplacementAndLayoutMutationCannotRetargetRecordedAttachments() {
        Texture2D sourceTexture = new Texture2D(16, 16, Image.Format.RGBA8);
        Image original = sourceTexture.getImage();
        FrameBuffer source = new FrameBuffer(16, 16, 1);
        source.addColorTarget(FrameBufferTarget.newTarget(sourceTexture));
        source.setDepthTarget(FrameBufferTarget.newTarget(Image.Format.Depth24));
        source.setName("captured");
        source.setSrgb(true);
        source.setMipMapsGenerationHint(false);
        source.setId(41);
        source.getDepthTarget().setId(42);
        source.clearUpdateNeeded();
        Object version = new Object();
        LegacyFrameBufferSnapshot<Object> snapshot = LegacyFrameBufferSnapshot.capture(source,
                (image, type) -> {
                    assertSame(original, image);
                    assertEquals(Texture.Type.TwoDimensional, type);
                    return version;
                });
        assertFalse(source.isUpdateNeeded());
        assertEquals(41, source.getId());
        sourceTexture.setImage(new Texture2D(32, 32, Image.Format.RGB16F).getImage());
        source.clearColorTargets();
        source.setName("changed");
        source.setSrgb(false);
        source.setMipMapsGenerationHint(true);
        Texture2D executionTexture = new Texture2D(16, 16, Image.Format.RGBA8);
        FrameBuffer execution = snapshot.createExecutionFrameBuffer(key -> {
            assertSame(version, key);
            return executionTexture;
        });
        assertSame(executionTexture, execution.getColorTarget().getTexture());
        assertEquals(Image.Format.Depth24, execution.getDepthTarget().getFormat());
        assertEquals(-1, execution.getId());
        assertEquals(-1, execution.getDepthTarget().getId());
        assertEquals("captured", execution.getName());
        assertTrue(execution.isSrgb());
        assertEquals(Boolean.FALSE, execution.getMipMapsGenerationHint());
    }

    @Test
    void independentFramebuffersShareTheResolvedTextureButNeverTargetsOrNativeIds() {
        Texture2D texture = new Texture2D(16, 16, Image.Format.RGBA8);
        FrameBuffer source = new FrameBuffer(16, 16, 1);
        source.addColorTarget(FrameBufferTarget.newTarget(texture));
        source.addColorTarget(FrameBufferTarget.newTarget(texture));
        source.setMultiTarget(true);
        Object version = new Object();
        LegacyFrameBufferSnapshot<Object> snapshot = LegacyFrameBufferSnapshot.capture(source,
                (image, type) -> version);
        Texture2D executionTexture = new Texture2D(16, 16, Image.Format.RGBA8);
        FrameBuffer first = snapshot.createExecutionFrameBuffer(key -> executionTexture);
        FrameBuffer second = snapshot.createExecutionFrameBuffer(key -> executionTexture);
        assertTrue(first.isMultiTarget());
        assertEquals(2, first.getNumColorTargets());
        assertSame(first.getColorTarget(0).getTexture(), first.getColorTarget(1).getTexture());
        assertSame(first.getColorTarget().getTexture(), second.getColorTarget().getTexture());
        assertNotSame(first.getColorTarget(), second.getColorTarget());
        first.getColorTarget().setId(77);
        assertEquals(-1, second.getColorTarget().getId());
    }

    @Test
    void cubeFaceArrayLayerAndMipSelectionSurviveTargetMutation() {
        TextureCubeMap cube = new TextureCubeMap(new Image(Image.Format.RGBA8,
                16, 16, 0, new ArrayList<ByteBuffer>(), ColorSpace.Linear));
        TextureArray array = new TextureArray();
        array.setImage(new Image(Image.Format.RGBA8,
                16, 16, 4, new ArrayList<ByteBuffer>(), ColorSpace.Linear));
        FrameBuffer source = new FrameBuffer(8, 8, 1);
        var cubeTarget = FrameBufferTarget.newTarget(cube).face(4).level(1);
        var arrayTarget = FrameBufferTarget.newTarget(array).layer(3).level(1);
        source.addColorTarget(cubeTarget);
        source.addColorTarget(arrayTarget);
        source.setTargetIndex(1);
        LegacyFrameBufferSnapshot<Texture.Type> snapshot = LegacyFrameBufferSnapshot.capture(source,
                (image, type) -> type);
        cubeTarget.face(0).level(0);
        arrayTarget.layer(0).level(0);
        source.setMultiTarget(true);
        FrameBuffer execution = snapshot.createExecutionFrameBuffer(
                type -> type == Texture.Type.CubeMap ? cube : array);
        assertEquals(4, execution.getColorTarget(0).getFace());
        assertEquals(3, execution.getColorTarget(1).getLayer());
        assertEquals(1, execution.getColorTarget(0).getLevel());
        assertEquals(1, execution.getColorTarget(1).getLevel());
        assertEquals(1, execution.getTargetIndex());
    }

    @Test
    void depthOnlyMultisampleRenderbufferNeedsNoTextureResolverCall() {
        FrameBuffer source = new FrameBuffer(20, 12, 4);
        source.setDepthTarget(FrameBufferTarget.newTarget(Image.Format.Depth24Stencil8));
        LegacyFrameBufferSnapshot<Object> snapshot = LegacyFrameBufferSnapshot.capture(source,
                (image, type) -> {
                    throw new AssertionError("No texture attachment");
                });
        FrameBuffer execution = snapshot.createExecutionFrameBuffer(
                version -> {
                    throw new AssertionError("No texture version");
                });
        assertEquals(20, execution.getWidth());
        assertEquals(12, execution.getHeight());
        assertEquals(4, execution.getSamples());
        assertEquals(0, execution.getNumColorTargets());
        assertEquals(FrameBuffer.SLOT_DEPTH_STENCIL, execution.getDepthTarget().getSlot());
        assertNull(execution.getMipMapsGenerationHint());
    }

    @Test
    void missingOrIncompatibleVersionsFailInsteadOfUsingMutableSourceWrappers() {
        FrameBuffer source = new FrameBuffer(16, 16, 1);
        Texture2D texture = new Texture2D(16, 16, Image.Format.RGBA8);
        source.addColorTarget(FrameBufferTarget.newTarget(texture));
        assertThrows(NullPointerException.class,
                () -> LegacyFrameBufferSnapshot.capture(source, (image, type) -> null));
        LegacyFrameBufferSnapshot<Integer> snapshot = LegacyFrameBufferSnapshot.capture(source,
                (image, type) -> 1);
        assertThrows(IllegalArgumentException.class, () -> snapshot.createExecutionFrameBuffer(
                version -> new Texture2D(16, 16, Image.Format.RGB16F)));
        assertThrows(IllegalArgumentException.class, () -> snapshot.createExecutionFrameBuffer(
                version -> new Texture2D(32, 32, Image.Format.RGBA8)));
        texture.setImage(new Texture2D(16, 16, Image.Format.RGB16F).getImage());
        assertThrows(IllegalArgumentException.class,
                () -> LegacyFrameBufferSnapshot.capture(source, (image, type) -> 1));
    }

    @Test
    void arrayLayerCountUsesDataDirectoryAndRejectsSameDepthWrongLayerCount() {
        TextureArray original = arrayTexture(4);
        FrameBuffer source = new FrameBuffer(16, 16, 1);
        source.addColorTarget(FrameBufferTarget.newTarget(original).layer(3));
        LegacyFrameBufferSnapshot<Integer> snapshot = LegacyFrameBufferSnapshot.capture(source,
                (image, type) -> 1);
        // All other metadata, including depth=0, agrees. Actual GPU array depth does not.
        assertThrows(IllegalArgumentException.class,
                () -> snapshot.createExecutionFrameBuffer(version -> arrayTexture(1)));
        original.getImage().getData().clear();
        FrameBuffer execution = snapshot.createExecutionFrameBuffer(version -> arrayTexture(4));
        assertEquals(3, execution.getColorTarget().getLayer());
        assertEquals(4, execution.getColorTarget().getTexture().getImage().getData().size());
    }

    private static TextureArray arrayTexture(int layers) {
        TextureArray texture = new TextureArray();
        texture.setImage(new Image(Image.Format.RGBA8, 16, 16, 0,
                new ArrayList<>(Collections.nCopies(layers, (ByteBuffer) null)), ColorSpace.Linear));
        return texture;
    }
}
