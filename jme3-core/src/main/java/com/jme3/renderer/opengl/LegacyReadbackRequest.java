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

import com.jme3.renderer.Caps;
import com.jme3.renderer.rgi.RGIReadback;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.EnumSet;

/** Immutable read description; only the device writes its privately owned result. */
final class LegacyReadbackRequest implements RGIReadback {
    static final int MAXIMUM_BYTES = 16 * 1024 * 1024;
    final LegacyRecordingSession session;
    final LegacyRenderTargets.Target target;
    final Image.Format format;
    final int x;
    final int y;
    final int width;
    final int height;
    final int byteSize;
    final LegacyBufferStorage buffer;
    final long bufferOffset;
    final LegacyRecordingBackend.UniformChain chain;
    final long sequence;
    private ByteBuffer pendingAllocation;
    private volatile byte[] result;
    private boolean attempted;

    LegacyReadbackRequest(LegacyRecordingSession session, LegacyRenderTargets.Target target,
            Image.Format format, int x, int y, int width, int height, int byteSize) {
        this.session = session;
        this.target = target;
        this.format = format;
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.byteSize = byteSize;
        buffer = null;
        bufferOffset = 0;
        chain = target.chain;
        sequence = target.sequence;
    }

    LegacyReadbackRequest(LegacyRecordingSession session, LegacyBufferStorage buffer,
            long byteOffset, int byteSize, LegacyRecordingBackend.UniformChain chain, long sequence) {
        this.session = session;
        this.buffer = buffer;
        this.bufferOffset = byteOffset;
        this.byteSize = byteSize;
        this.chain = chain;
        this.sequence = sequence;
        target = null;
        format = null;
        x = 0;
        y = 0;
        width = 0;
        height = 0;
    }

    static int byteSize(EnumSet<Caps> caps, Image.Format format, int width, int height) {
        if (format == null || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Readback requires a format and positive viewport");
        }
        GLImageFormat nativeFormat = GLImageFormats.getFormatsForCaps(caps)[0][format.ordinal()];
        if (nativeFormat == null || nativeFormat.compressed) {
            throw new UnsupportedOperationException("Unsupported recorded readback format: " + format);
        }
        int components;
        switch (nativeFormat.format) {
            case 0x1903: // RED
            case 0x1902: // DEPTH_COMPONENT
            case 0x1906: // ALPHA
            case 0x1909: // LUMINANCE
            case 0x8D94: // RED_INTEGER
                components = 1;
                break;
            case 0x8227: // RG
            case 0x8228: // RG_INTEGER
            case 0x190A: // LUMINANCE_ALPHA
                components = 2;
                break;
            case GL.GL_RGB:
            case 0x80E0: // BGR
            case 0x8D98: // RGB_INTEGER
                components = 3;
                break;
            case GL.GL_RGBA:
            case 0x80E1: // BGRA
            case 0x8D99: // RGBA_INTEGER
            case 0x84F9: // DEPTH_STENCIL (packed)
                components = 4;
                break;
            default:
                throw new UnsupportedOperationException("Unsupported recorded pixel component format");
        }
        int pixelBytes;
        switch (nativeFormat.dataType) {
            case GL.GL_BYTE:
            case GL.GL_UNSIGNED_BYTE:
                pixelBytes = components;
                break;
            case GL.GL_SHORT:
            case GL.GL_UNSIGNED_SHORT:
            case GLExt.GL_HALF_FLOAT_ARB:
            case GLExt.GL_HALF_FLOAT_OES:
                pixelBytes = components * 2;
                break;
            case GL.GL_INT:
            case GL.GL_UNSIGNED_INT:
            case GL.GL_FLOAT:
                pixelBytes = components * 4;
                break;
            case 0x8033: // UNSIGNED_SHORT_4_4_4_4
            case GL.GL_UNSIGNED_SHORT_5_5_5_1:
            case GL.GL_UNSIGNED_SHORT_5_6_5:
                pixelBytes = 2;
                break;
            case 0x8036: // UNSIGNED_INT_10_10_10_2
            case 0x8367: // UNSIGNED_INT_8_8_8_8_REV
            case 0x8368: // UNSIGNED_INT_2_10_10_10_REV
            case 0x84FA: // UNSIGNED_INT_24_8
            case GLExt.GL_UNSIGNED_INT_10F_11F_11F_REV_EXT:
            case GLExt.GL_UNSIGNED_INT_5_9_9_9_REV_EXT:
                pixelBytes = 4;
                break;
            default:
                throw new UnsupportedOperationException("Unsupported recorded pixel data type");
        }
        long row = Math.multiplyExact((long) width, pixelBytes);
        // The driver uses default GL_PACK_ALIGNMENT=4. Reject padding ambiguity
        // before any prefix executes rather than reading beyond the caller range.
        if ((row & 3) != 0) {
            throw new UnsupportedOperationException("Recorded readback rows must be four-byte aligned");
        }
        long size = Math.multiplyExact(row, height);
        if (size > MAXIMUM_BYTES) {
            throw new IllegalArgumentException("Recorded readback exceeds the 16 MiB request budget");
        }
        return (int) size;
    }

    void execute(OpenGLDrv driver, FrameBuffer framebuffer) {
        execute(driver, framebuffer, null);
    }

    void executeBuffer(OpenGLDrv driver, com.jme3.shader.bufferobject.BufferObject execution) {
        execute(driver, null, execution);
    }

    private void execute(OpenGLDrv driver, FrameBuffer framebuffer,
            com.jme3.shader.bufferobject.BufferObject execution) {
        if (attempted) {
            throw new IllegalStateException("A synchronous readback request may execute only once");
        }
        attempted = true;
        pendingAllocation = BufferUtils.createByteBuffer(byteSize);
        Throwable failure = null;
        byte[] completed = null;
        try {
            if (buffer == null) {
                driver.readRecordedFrameBuffer(framebuffer, pendingAllocation, format, x, y, width, height);
            } else {
                driver.RGIReadBufferData(execution, bufferOffset, pendingAllocation);
            }
            completed = new byte[byteSize];
            pendingAllocation.clear();
            pendingAllocation.get(completed);
        } catch (RuntimeException | Error problem) {
            failure = problem;
            throw problem;
        } finally {
            try {
                releaseAllocation();
            } catch (RuntimeException | Error cleanup) {
                if (failure == null) {
                    throw cleanup;
                }
                if (failure != cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
        }
        result = completed;
    }

    void copyResult(ByteBuffer destination) {
        byte[] completed = result;
        if (completed == null) {
            throw new IllegalStateException("Readback host returned without a successful native result");
        }
        destination.duplicate().put(completed);
    }

    void releaseResult() {
        releaseAllocation();
        result = null;
    }

    private void releaseAllocation() {
        if (pendingAllocation != null) {
            BufferUtils.destroyDirectBuffer(pendingAllocation);
            pendingAllocation = null;
        }
    }
}
