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

import com.jme3.renderer.RendererException;
import com.jme3.renderer.rgi.RGICommandContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GlRendererRecordedTargetTest extends FrameBufferTestSupport {
    @Test
    void explicitPhysicalOutputIgnoresButPreservesTheMutableMainOverride() {
        initializeRenderer(77);
        FrameBuffer override = framebuffer(texture());
        renderer.setMainFrameBufferOverride(override);
        OpenGLDrv backend = (OpenGLDrv) renderer.getRGI();
        backend.setRecordedFrameBuffer(null);
        assertEquals(77, driver.drawFramebuffer);
        assertNull(renderer.getCurrentFrameBuffer());
        renderer.setFrameBuffer(null);
        assertSame(override, renderer.getCurrentFrameBuffer());
        assertEquals(override.getId(), driver.drawFramebuffer);
    }

    @Test
    void rectangleCopyUsesFrozenEndpointsWithoutViewportOrMipmapSideEffects() {
        initializeRenderer(77);
        Texture2D texture = texture();
        texture.setMinFilter(Texture.MinFilter.Trilinear);
        FrameBuffer previous = framebuffer(texture);
        previous.setSrgb(true);
        renderer.setFrameBuffer(previous);
        renderer.setViewPort(3, 4, 5, 6);
        int viewports = driver.viewportCalls;
        int mipmaps = driver.mipmapGenerations.size();
        boolean srgb = driver.srgbEnabled;
        OpenGLDrv backend = (OpenGLDrv) renderer.getRGI();
        backend.copyFrameBufferRegions(previous, null, -2, 3, 6, 8, 10, 11, 12, 13,
                RGICommandContext.COLOR_ATTACHMENT | RGICommandContext.DEPTH_ATTACHMENT);
        assertArrayEquals(new int[]{-2, 3, 6, 8, 10, 11, 12, 13}, driver.blitCoordinates);
        assertEquals(GL.GL_COLOR_BUFFER_BIT | GL.GL_DEPTH_BUFFER_BIT, driver.blitMask);
        assertEquals(previous.getId(), driver.blitReadFramebuffer);
        assertEquals(77, driver.blitDrawFramebuffer);
        assertEquals(previous.getId(), driver.drawFramebuffer);
        assertEquals(previous.getId(), driver.readFramebuffer);
        assertSame(previous, renderer.getCurrentFrameBuffer());
        assertEquals(viewports, driver.viewportCalls);
        assertEquals(mipmaps, driver.mipmapGenerations.size());
        assertEquals(srgb, driver.srgbEnabled);
    }

    @Test
    void failedCopyRestoresTargetViewportAndOutputColorSpace() {
        FrameBuffer previous = framebuffer(texture());
        FrameBuffer destination = framebuffer(texture());
        previous.setSrgb(true);
        destination.setSrgb(false);
        renderer.setFrameBuffer(previous);
        renderer.setViewPort(2, 3, 4, 5);
        int viewports = driver.viewportCalls;
        boolean srgb = driver.srgbEnabled;
        driver.failNextBlit = true;
        OpenGLDrv backend = (OpenGLDrv) renderer.getRGI();
        assertThrows(RendererException.class, () -> backend.copyFrameBufferRegions(
                previous, destination, 0, 0, 8, 8, 0, 0, 8, 8, RGICommandContext.COLOR_ATTACHMENT));
        assertSame(previous, renderer.getCurrentFrameBuffer());
        assertEquals(previous.getId(), driver.drawFramebuffer);
        assertEquals(previous.getId(), driver.readFramebuffer);
        assertEquals(viewports, driver.viewportCalls);
        assertEquals(srgb, driver.srgbEnabled);
    }
}
