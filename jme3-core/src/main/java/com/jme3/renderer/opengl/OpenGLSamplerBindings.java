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

import com.jme3.renderer.rgi.RGISampler;
import com.jme3.util.BufferUtils;
import com.jme3.util.IntMap;
import java.nio.IntBuffer;
import java.util.Arrays;

/**
 * Owner-thread sampler allocation and temporary binding for the explicit path.
 * The driver retains native lifetime separately and calls clear in draw/dispatch
 * finally blocks, so sampler objects cannot override subsequent legacy Texture
 * parameters. Bind/clear use fixed primitive storage and perform no queries or
 * allocation. Context loss discards names through invalidate without deleting
 * them in a replacement context.
 */
final class OpenGLSamplerBindings {
    private final GL gl;
    private final Thread thread = Thread.currentThread();
    private final IntBuffer integer = BufferUtils.createIntBuffer(1);
    private final IntMap<RGISampler.Descriptor> samplers = new IntMap<>();
    private final int[] bound;
    private final int[] touched;
    private int touchedCount;

    OpenGLSamplerBindings(GL gl, int maximumUnits) {
        if (gl == null || maximumUnits <= 0) {
            throw new IllegalArgumentException("GL context and positive texture-unit capacity are required");
        }
        this.gl = gl;
        bound = new int[maximumUnits];
        touched = new int[maximumUnits];
    }

    int create(RGISampler.Descriptor descriptor) {
        checkThread();
        if (descriptor == null) {
            throw new IllegalArgumentException("Sampler description is required");
        }
        integer.clear();
        integer.put(0, 0);
        boolean newName = false;
        try {
            gl.glGenSamplers(integer);
            int sampler = integer.get(0);
            if (sampler == 0 || sampler == -1 || samplers.get(sampler) != null) {
                throw new IllegalStateException("Native sampler creation returned an invalid name");
            }
            newName = true;
            gl.glSamplerParameteri(sampler, GL.GL_TEXTURE_MIN_FILTER, filter(descriptor.minFilter));
            gl.glSamplerParameteri(sampler, GL.GL_TEXTURE_MAG_FILTER, filter(descriptor.magFilter));
            gl.glSamplerParameteri(sampler, GL.GL_TEXTURE_WRAP_S, wrap(descriptor.wrapU));
            gl.glSamplerParameteri(sampler, GL.GL_TEXTURE_WRAP_T, wrap(descriptor.wrapV));
            samplers.put(sampler, descriptor);
            return sampler;
        } catch (RuntimeException | Error failure) {
            int created = integer.get(0);
            // A debug wrapper can throw after glGenSamplers has written the name.
            if (created != 0 && created != -1 && (newName || samplers.get(created) == null)) {
                samplers.remove(created);
                try {
                    integer.position(0).limit(1);
                    gl.glDeleteSamplers(integer);
                } catch (RuntimeException | Error cleanupFailure) {
                    if (cleanupFailure != failure) {
                        failure.addSuppressed(cleanupFailure);
                    }
                }
            }
            throw failure;
        }
    }

    void bind(int unit, int sampler) {
        checkThread();
        if (unit < 0 || unit >= bound.length || samplers.get(sampler) == null) {
            throw new IllegalArgumentException("Sampler or texture unit does not belong to this helper");
        }
        if (bound[unit] == sampler) {
            return;
        }
        if (bound[unit] == 0) {
            touched[touchedCount++] = unit;
        }
        // Keep cleanup responsibility even when a native/debug call fails halfway.
        bound[unit] = sampler;
        gl.glBindSampler(unit, sampler);
    }

    void clear() {
        checkThread();
        clearMatching(0);
    }

    void delete(int sampler) {
        checkThread();
        if (samplers.get(sampler) == null) {
            throw new IllegalArgumentException("Sampler is destroyed or belongs to another helper");
        }
        clearMatching(sampler);
        integer.clear();
        integer.put(0, sampler);
        gl.glDeleteSamplers(integer);
        samplers.remove(sampler);
    }

    void invalidate() {
        checkThread();
        samplers.clear();
        Arrays.fill(bound, 0);
        touchedCount = 0;
    }

    private void clearMatching(int sampler) {
        Throwable failure = null;
        for (int i = touchedCount - 1; i >= 0; i--) {
            int unit = touched[i];
            if (sampler != 0 && bound[unit] != sampler) {
                continue;
            }
            try {
                gl.glBindSampler(unit, 0);
                bound[unit] = 0;
                touched[i] = touched[--touchedCount];
            } catch (RuntimeException | Error problem) {
                if (failure == null) {
                    failure = problem;
                } else if (failure != problem) {
                    failure.addSuppressed(problem);
                }
            }
        }
        if (failure instanceof Error) {
            throw (Error) failure;
        }
        if (failure != null) {
            throw (RuntimeException) failure;
        }
    }

    private void checkThread() {
        if (thread != Thread.currentThread()) {
            throw new IllegalStateException("Sampler operations belong to the creating GL context thread");
        }
    }

    private static int filter(RGISampler.Filter value) {
        return value == RGISampler.Filter.NEAREST ? GL.GL_NEAREST : GL.GL_LINEAR;
    }

    private static int wrap(RGISampler.Wrap value) {
        switch (value) {
            case CLAMP_TO_EDGE:
                return GL.GL_CLAMP_TO_EDGE;
            case REPEAT:
                return GL.GL_REPEAT;
            case MIRRORED_REPEAT:
                return GL.GL_MIRRORED_REPEAT;
            default:
                throw new IllegalArgumentException("Unknown sampler addressing mode");
        }
    }
}
