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

import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * One immutable CPU texture upload version, with weak producer-only cache keys.
 * Device playback uses snapshot only. Source bytes are copied on version change,
 * never merely because the source dirty flag has not been consumed by a renderer.
 * Raw pixel writes must call Image.setUpdateNeeded, as with ordinary uploads.
 * This immutable payload defines initial contents; ordered recorded patches and
 * framebuffer views may share its execution allocation. Such GPU writes never
 * alter this payload or another CPU revision's allocation. Already-existing GPU
 * contents cannot be imported through it or substituted with stale CPU pixels.
 */
final class LegacyImageVersion implements LegacyTextureStorage {
    final LegacyImageSnapshot snapshot;
    private final WeakReference<Image> source;
    private final List<WeakReference<ByteBuffer>> planes;
    private final int[] mipSizes;
    private long observedRevision;
    private boolean gpuWritten;
    // Producer-only: a cached sampler may outlive this image's canonical version.
    boolean currentVersion;

    private LegacyImageVersion(Image image, Texture.Type type, long maximumBytes) {
        source = new WeakReference<>(image);
        snapshot = LegacyImageSnapshot.capture(image, type, maximumBytes);
        observedRevision = snapshot.sourceRevision();
        List<ByteBuffer> data = image.getData();
        planes = new ArrayList<>(data == null ? 0 : data.size());
        if (data != null) {
            for (ByteBuffer plane : data) {
                planes.add(new WeakReference<>(plane));
            }
        }
        int[] sizes = image.getMipMapSizes();
        mipSizes = sizes == null ? null : sizes.clone();
        if (!matches(image, type)) {
            throw new java.util.ConcurrentModificationException("Image changed during version capture");
        }
    }

    static LegacyImageVersion capture(Image image, Texture.Type type, long maximumBytes) {
        return new LegacyImageVersion(image, type, maximumBytes);
    }

    @Override
    public LegacyImageSnapshot imageSnapshot() {
        return snapshot;
    }

    /** Producer-only, allocation-free cache validation; ignores source native IDs. */
    boolean matches(Image image, Texture.Type type) {
        return image != null && observedRevision == image.getContentRevision() && matchesLayout(image, type);
    }

    /**
     * Repeated dirty notifications may upload identical small CPU data textures.
     * Reuse is bounded to64KiB and forbidden after an ordered GPU write. Callers
     * must also exclude storage exposed to a framebuffer or shader-image view.
     * Only producer metadata advances; the frozen bytes/revision remain immutable.
     */
    boolean reuseUnchangedPixels(Image image, Texture.Type type) {
        if (gpuWritten || snapshot.byteSize() > 64 * 1024L || !matchesLayout(image, type)) {
            return false;
        }
        long revision = image.getContentRevision();
        if (!snapshot.matchesPixels(image) || revision != image.getContentRevision()) {
            return false;
        }
        observedRevision = revision;
        return true;
    }

    @Override
    public void define(int aspect, int mip, int face, int layer) {
        gpuWritten = true;
    }

    private boolean matchesLayout(Image image, Texture.Type type) {
        if (image == null || source.get() != image || snapshot.type() != type
                || snapshot.format() != image.getFormat() || snapshot.colorSpace() != image.getColorSpace()
                || snapshot.width() != image.getWidth() || snapshot.height() != image.getHeight()
                || snapshot.depth() != image.getDepth() || snapshot.samples() != image.getMultiSamples()
                || snapshot.generatedMipsRequested() != image.isGeneratedMipmapsRequired()
                || !Arrays.equals(mipSizes, image.getMipMapSizes())) {
            return false;
        }
        List<ByteBuffer> data = image.getData();
        int count = data == null ? 0 : data.size();
        if (count != planes.size()) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            if (snapshot.hasData(i) != (data.get(i) != null)
                    || data.get(i) != planes.get(i).get()) {
                return false;
            }
        }
        return true;
    }
}
