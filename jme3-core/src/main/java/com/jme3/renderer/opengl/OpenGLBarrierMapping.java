/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.opengl;

/** Maps neutral shader-write domains to OpenGL once, outside frame submission. */
public final class OpenGLBarrierMapping {
    private static final int[] MASKS = new int[1 << 10];

    static {
        int[] domains = {0x400, 0x8, 0x20, 0x2000, 0x1, 0x2, 0x4, 0x40, 0x100, 0x200};
        for (int mask = 0; mask < MASKS.length; mask++) {
            int nativeMask = 0;
            for (int bit = 0; bit < domains.length; bit++) {
                if ((mask & (1 << bit)) != 0) {
                    nativeMask |= domains[bit];
                }
            }
            MASKS[mask] = nativeMask;
        }
    }

    private OpenGLBarrierMapping() {
    }

    /**
     * Compatibility conversion for legacy Renderer implementations.
     * @param domains neutral RGIBarrier mask
     * @return OpenGL shader-write barrier mask
     */
    public static int toNative(int domains) {
        if (domains == -1) {
            return -1;
        }
        if (domains < 0 || domains >= MASKS.length) {
            throw new IllegalArgumentException("Unknown RGI barrier domains: " + domains);
        }
        return MASKS[domains];
    }
}
