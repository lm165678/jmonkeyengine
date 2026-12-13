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

import com.jme3.material.RenderState;
import com.jme3.renderer.rgi.RGIRenderTarget;
import com.jme3.scene.Mesh;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;

/** Internal allocation epochs and immutable framebuffer layouts; GPU contents follow ordered commands. */
final class LegacyRenderTargets {
    private LegacyRenderTargets() {
    }

    static final class Output implements RGIRenderTarget {
        final int width;
        final int height;
        final long epoch;
        final boolean generateMipmaps;
        final boolean mainFrameBufferSrgb;
        volatile boolean active = true;

        Output(int width, int height, long epoch, boolean generateMipmaps) {
            this(width, height, epoch, generateMipmaps, false);
        }

        Output(int width, int height, long epoch, boolean generateMipmaps, boolean mainFrameBufferSrgb) {
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("Output extent must be positive");
            }
            this.width = width;
            this.height = height;
            this.epoch = epoch;
            this.generateMipmaps = generateMipmaps;
            this.mainFrameBufferSrgb = mainFrameBufferSrgb;
        }
    }

    static final class Storage implements LegacyTextureStorage {
        // Producer-only; playback always uses the captured version regardless of replacement.
        boolean currentVersion;
        final LegacyImageSnapshot allocation;
        final long estimatedBytes;
        final boolean localUndefinedAllocation;
        private final WeakReference<Image> source;
        private final long revision;
        private final int[] mips;
        private final boolean[][] known;
        private final boolean[] colorDrawProduced;
        private final boolean[] colorRasterProduced;

        Storage(Image image, Texture.Type type, long budget) {
            source = new WeakReference<>(image);
            boolean noCpuPixels = true;
            if (image.getData() != null) {
                for (ByteBuffer data : image.getData()) {
                    noCpuPixels &= data == null;
                }
            }
            localUndefinedAllocation = image.getId() < 0 && noCpuPixels;
            revision = image.getContentRevision();
            mips = image.getMipMapSizes() == null ? null : image.getMipMapSizes().clone();
            int planes = type == Texture.Type.CubeMap ? 6
                    : type == Texture.Type.TwoDimensionalArray ? (image.getData() == null ? 0 : image.getData().size()) : 1;
            if (planes < 1 || image.getMultiSamples() != 1) {
                throw new UnsupportedOperationException("Recorded GPU storage requires declared layers and single sampling");
            }
            boolean cpu = image.getId() < 0 && image.getData() != null && image.getData().size() == planes;
            for (int i = 0; cpu && i < planes; i++) {
                cpu = image.getData(i) != null;
            }
            if (cpu) {
                allocation = LegacyImageSnapshot.capture(image, type, budget);
            } else {
                ArrayList<ByteBuffer> empty = new ArrayList<>();
                for (int i = 0; i < planes; i++) {
                    empty.add(null);
                }
                Image metadata = new Image(image.getFormat(), image.getWidth(), image.getHeight(), image.getDepth(),
                        empty, mips, image.getColorSpace());
                allocation = LegacyImageSnapshot.capture(metadata, type, 0);
            }
            int maximum = Math.max(image.getWidth(), Math.max(image.getHeight(), image.getDepth()));
            int levels = 32 - Integer.numberOfLeadingZeros(maximum);
            int subresources = Math.multiplyExact(Math.multiplyExact(levels, planes), Math.max(1, image.getDepth()));
            if (subresources > 65536) {
                throw new IllegalArgumentException("GPU image subresource-directory budget exceeded");
            }
            known = new boolean[3][subresources];
            colorDrawProduced = new boolean[subresources];
            colorRasterProduced = new boolean[subresources];
            long total = 0;
            for (int mip = 0; mip < levels; mip++) {
                long pixels = (long) Math.max(1, image.getWidth() >> mip) * Math.max(1, image.getHeight() >> mip);
                if (type == Texture.Type.ThreeDimensional) {
                    pixels = Math.multiplyExact(pixels, Math.max(1, image.getDepth() >> mip));
                }
                total = Math.addExact(total, Math.multiplyExact(pixels * planes,
                        Math.max(4, (image.getFormat().getBitsPerPixel() + 7) / 8)));
            }
            if (total > budget) {
                throw new IllegalStateException("Recorded GPU image-storage budget exhausted: "
                        + image.getWidth() + "x" + image.getHeight() + " " + image.getFormat()
                        + " needs " + total + " bytes; remaining=" + budget);
            }
            estimatedBytes = total;
            if (cpu) {
                for (boolean[] aspect : known) {
                    Arrays.fill(aspect, true);
                }
            }
        }

        @Override
        public LegacyImageSnapshot imageSnapshot() {
            return allocation;
        }

        boolean matches(Image image, Texture.Type type) {
            return source.get() == image && revision == image.getContentRevision()
                    && allocation.type() == type && allocation.format() == image.getFormat()
                    && allocation.width() == image.getWidth() && allocation.height() == image.getHeight()
                    && allocation.depth() == image.getDepth() && allocation.samples() == image.getMultiSamples()
                    && allocation.colorSpace() == image.getColorSpace() && Arrays.equals(mips, image.getMipMapSizes());
        }

        private int index(int mip, int slice) {
            int slices = allocation.planeCount() * Math.max(1, allocation.depth());
            if (mip < 0 || mip >= known[0].length / slices || slice < 0 || slice >= slices) {
                throw new IllegalArgumentException("Invalid recorded attachment subresource");
            }
            return mip * slices + slice;
        }

        @Override
        public void define(int aspect, int mip, int face, int layer) {
            int slice = allocation.type() == Texture.Type.CubeMap ? face : layer;
            int count = allocation.type() == Texture.Type.ThreeDimensional ? Math.max(1, allocation.depth() >> mip)
                    : allocation.planeCount();
            if (slice < 0) {
                for (int i = 0; i < count; i++) {
                    known[aspect][index(mip, i)] = true;
                }
            } else {
                known[aspect][index(mip, slice)] = true;
            }
        }

        @Override
        public void require(int aspect, int mip, int face, int layer) {
            int slice = allocation.type() == Texture.Type.CubeMap ? face : layer;
            int count = allocation.type() == Texture.Type.ThreeDimensional ? Math.max(1, allocation.depth() >> mip)
                    : allocation.planeCount();
            for (int i = 0; i < count; i++) {
                if ((slice < 0 || i == slice) && !known[aspect][index(mip, i)]) {
                    throw new IllegalStateException("GPU contents are undefined; clear/copy/CPU-initialize before reading");
                }
            }
        }

        /** Records GPU production intent, not proof of full fragment coverage. */
        void recordColorDraw(int mip, int face, int layer) {
            recordColorRaster(mip, face, layer);
            int slice = allocation.type() == Texture.Type.CubeMap ? face : layer;
            colorDrawProduced[index(mip, slice)] = true;
        }

        /** Records a nonempty raster destination, without claiming fragment or UV coverage. */
        void recordColorRaster(int mip, int face, int layer) {
            int slice = allocation.type() == Texture.Type.CubeMap ? face : layer;
            if (slice < 0) {
                throw new IllegalArgumentException("Draw provenance requires one explicit attachment view");
            }
            colorRasterProduced[index(mip, slice)] = true;
        }

        void requireColorReadback(int mip, int face, int layer) {
            int slice = allocation.type() == Texture.Type.CubeMap ? face : layer;
            if (slice < 0) {
                // Ordinary 2D views have no face/layer selector.
                slice = 0;
            }
            int subresource = index(mip, slice);
            if (!known[0][subresource] && !colorDrawProduced[subresource]) {
                throw new IllegalStateException("Readback needs initialized contents or an ordered local producing draw");
            }
        }

        void requireImageRead(int mip, int layer) {
            int count = allocation.type() == Texture.Type.ThreeDimensional
                    ? Math.max(1, allocation.depth() >> mip) : allocation.planeCount();
            for (int slice = 0; slice < count; slice++) {
                if (layer < 0 || slice == layer) {
                    int subresource = index(mip, slice);
                    if (!known[0][subresource] && !colorRasterProduced[subresource]) {
                        throw new IllegalStateException("Image reads need initialized contents or ordered local GPU production");
                    }
                }
            }
        }

        /** Shader writes record production intent; arbitrary invocation coverage is not proven. */
        void recordImageWrite(int mip, int layer) {
            int count = allocation.type() == Texture.Type.ThreeDimensional
                    ? Math.max(1, allocation.depth() >> mip) : allocation.planeCount();
            for (int slice = 0; slice < count; slice++) {
                if (layer < 0 || slice == layer) {
                    colorRasterProduced[index(mip, slice)] = true;
                }
            }
        }

        @Override
        public void generatedMipmaps() {
            int aspect = allocation.format().isDepthFormat() ? 1 : 0;
            int count = allocation.type() == Texture.Type.ThreeDimensional ? allocation.depth() : allocation.planeCount();
            for (int slice = 0; slice < count; slice++) {
                if (!known[aspect][index(0, slice)]) {
                    return;
                }
            }
            Arrays.fill(known[aspect], true);
        }

        /**
         * Legacy samplers may consume local raster output even for partial atlas
         * writes. Unwritten texels remain undefined; this is not a coverage proof.
         * Every sampled face/layer/mip still needs initialization or production.
         */
        @Override
        public void requireSampled(boolean mipmaps) {
            int aspect = allocation.format().isDepthFormat() ? 1 : 0;
            int levels = mipmaps ? (allocation.mipCount() > 1 ? allocation.mipCount()
                    : known[0].length / (allocation.planeCount() * Math.max(1, allocation.depth()))) : 1;
            for (int mip = 0; mip < levels; mip++) {
                if (aspect != 0) {
                    require(aspect, mip, -1, -1);
                    continue;
                }
                int count = allocation.type() == Texture.Type.ThreeDimensional
                        ? Math.max(1, allocation.depth() >> mip) : allocation.planeCount();
                for (int slice = 0; slice < count; slice++) {
                    int subresource = index(mip, slice);
                    if (!known[0][subresource] && !colorRasterProduced[subresource]) {
                        throw new IllegalStateException("Sampling needs initialized contents or an ordered local producing draw");
                    }
                }
            }
        }
    }

    static final class Layout implements RGIRenderTarget {
        final LegacyFrameBufferSnapshot<LegacyTextureStorage> snapshot;
        final boolean generateMipmaps;
        final long renderbufferBytes;
        private final boolean[][] renderbufferKnown;
        private final boolean[] renderbufferColorDrawProduced;

        Layout(LegacyFrameBufferSnapshot<LegacyTextureStorage> snapshot, boolean defaultMipmaps) {
            this.snapshot = snapshot;
            generateMipmaps = snapshot.mipmapHint() == null ? defaultMipmaps : snapshot.mipmapHint();
            renderbufferKnown = new boolean[3][snapshot.colors().size() + 1];
            renderbufferColorDrawProduced = new boolean[snapshot.colors().size()];
            long renderbuffers = 0;
            for (LegacyFrameBufferSnapshot.Attachment<LegacyTextureStorage> attachment : snapshot.colors()) {
                renderbuffers += attachment.version == null ? 1 : 0;
            }
            renderbuffers += snapshot.depth() != null && snapshot.depth().version == null ? 1 : 0;
            renderbufferBytes = Math.multiplyExact(Math.multiplyExact((long) snapshot.width() * snapshot.height(),
                    snapshot.samples() * 16L), renderbuffers);
            for (LegacyFrameBufferSnapshot.Attachment<LegacyTextureStorage> attachment : snapshot.colors()) {
                validate(attachment);
            }
            if (snapshot.depth() != null) {
                validate(snapshot.depth());
            }
        }

        private void validate(LegacyFrameBufferSnapshot.Attachment<LegacyTextureStorage> attachment) {
            if (attachment.version != null) {
                LegacyImageSnapshot image = attachment.version.imageSnapshot();
                if (image.type() == Texture.Type.CubeMap && (attachment.face < 0 || attachment.face >= 6 || attachment.layer >= 0)
                        || image.type() == Texture.Type.ThreeDimensional && (attachment.layer < 0 || attachment.layer >= Math.max(1, image.depth() >> attachment.level))
                        || image.type() == Texture.Type.TwoDimensionalArray && (attachment.layer < 0 || attachment.layer >= image.planeCount())
                        || image.type() == Texture.Type.TwoDimensional && attachment.layer >= 0) {
                    throw new UnsupportedOperationException("Recorded attachment requires a supported explicit face/layer view");
                }
                if (Math.max(1, image.width() >> attachment.level) != snapshot.width()
                        || Math.max(1, image.height() >> attachment.level) != snapshot.height()
                        || attachment.level >= image.mipCount()) {
                    throw new IllegalArgumentException("Framebuffer view extent/mip differs from its allocation");
                }
            }
        }

        void finish() {
            if (generateMipmaps) {
                for (LegacyFrameBufferSnapshot.Attachment<LegacyTextureStorage> attachment : snapshot.colors()) {
                    if (attachment.version != null && attachment.sampling.usesMipmaps()) {
                        attachment.version.generatedMipmaps();
                    }
                }
            }
        }

        void clear(int mask, boolean scissor, int x, int y, int width, int height) {
            if (scissor && (x > 0 || y > 0 || (long) x + width < snapshot.width() || (long) y + height < snapshot.height())) {
                return;
            }
            access(mask, false);
        }

        void require(int mask) {
            access(mask, true);
        }

        /**
         * Compatibility readback may consume an ordered local GPU draw result.
         * It does not promise that arbitrary shader/geometry covered every pixel:
         * discarded or uncovered fragments retain OpenGL's undefined contents.
         * Copying and load dependencies continue to require fully known
         * initialization through require(); draw provenance never sets those bits.
         */
        void requireReadback(int mask) {
            require(mask & ~1);
            if ((mask & 1) == 0) {
                return;
            }
            for (int i = 0; i < snapshot.colors().size(); i++) {
                if (snapshot.targetIndex() == -1 || snapshot.targetIndex() == i) {
                    LegacyFrameBufferSnapshot.Attachment<LegacyTextureStorage> view = snapshot.colors().get(i);
                    if (view.version instanceof Storage) {
                        ((Storage) view.version).requireColorReadback(view.level, view.face, view.layer);
                    } else if (view.version != null) {
                        view.version.require(0, view.level, view.face, view.layer);
                    } else if (!renderbufferKnown[0][i] && !renderbufferColorDrawProduced[i]) {
                        throw new IllegalStateException("Readback needs an initialized renderbuffer or a producing draw");
                    }
                }
            }
        }

        /**
         * Records ordered raster production, not initialized texel coverage.
         * A partial atlas write permits legacy sampling of this subresource;
         * callers remain responsible for not reading unwritten texels. Readback
         * keeps its narrower full-viewport eligibility. No shader/UV inference or
         * implicit clear is involved, and copy/load initialization is unchanged.
         */
        void recordDraw(RenderState state, Mesh.Mode topology, int count, int instances,
                int x, int y, int width, int height, boolean scissor,
                int clipX, int clipY, int clipWidth, int clipHeight) {
            if (!hasRasterPrimitive(topology, count) || instances < 1
                    || !state.isColorWrite()
                    || state.getFaceCullMode() == RenderState.FaceCullMode.FrontAndBack
                    || state.getBlendMode() != RenderState.BlendMode.Off
                    || snapshot.colors().size() != 1 && snapshot.targetIndex() == -1) {
                return;
            }
            long left = Math.max(0L, x);
            long bottom = Math.max(0L, y);
            long right = Math.min(snapshot.width(), (long) x + width);
            long top = Math.min(snapshot.height(), (long) y + height);
            if (width <= 0 || height <= 0) {
                return;
            }
            if (scissor) {
                if (clipWidth <= 0 || clipHeight <= 0) {
                    return;
                }
                left = Math.max(left, clipX);
                bottom = Math.max(bottom, clipY);
                right = Math.min(right, (long) clipX + clipWidth);
                top = Math.min(top, (long) clipY + clipHeight);
            }
            if (left >= right || bottom >= top) {
                return;
            }
            boolean fullReadback = (topology == Mesh.Mode.Triangles || topology == Mesh.Mode.TriangleStrip
                    || topology == Mesh.Mode.TriangleFan) && !state.isWireframe()
                    && x == 0 && y == 0 && width == snapshot.width() && height == snapshot.height()
                    && left == 0 && bottom == 0 && right == snapshot.width() && top == snapshot.height();
            // A depth/stencil test may consume prior values. Never manufacture
            // those values merely because this draw has a full viewport.
            require((state.isDepthTest() ? 2 : 0) | (state.isStencilTest() ? 4 : 0));
            for (int i = 0; i < snapshot.colors().size(); i++) {
                if (snapshot.targetIndex() == -1 || snapshot.targetIndex() == i) {
                    LegacyFrameBufferSnapshot.Attachment<LegacyTextureStorage> view = snapshot.colors().get(i);
                    if (view.version instanceof Storage) {
                        int layer = view.layer < 0 && view.version.imageSnapshot().type() == Texture.Type.TwoDimensional
                                ? 0 : view.layer;
                        Storage storage = (Storage) view.version;
                        if (fullReadback) {
                            storage.recordColorDraw(view.level, view.face, layer);
                        } else {
                            storage.recordColorRaster(view.level, view.face, layer);
                        }
                    } else if (view.version == null && fullReadback) {
                        renderbufferColorDrawProduced[i] = true;
                    }
                }
            }
        }

        private boolean hasRasterPrimitive(Mesh.Mode topology, int count) {
            switch (topology) {
                case Points:
                    return count >= 1;
                case Lines:
                case LineStrip:
                case LineLoop:
                    return count >= 2;
                case Triangles:
                case TriangleStrip:
                case TriangleFan:
                    return count >= 3;
                default:
                    return false;
            }
        }

        void define(int mask) {
            access(mask, false);
        }

        private void access(int mask, boolean read) {
            if ((mask & 1) != 0) {
                for (int i = 0; i < snapshot.colors().size(); i++) {
                    if (snapshot.targetIndex() == -1 || snapshot.targetIndex() == i) {
                        attachment(snapshot.colors().get(i), 0, i, read);
                    }
                }
            }
            if (snapshot.depth() != null) {
                if ((mask & 2) != 0) {
                    attachment(snapshot.depth(), 1, snapshot.colors().size(), read);
                }
                if ((mask & 4) != 0) {
                    attachment(snapshot.depth(), 2, snapshot.colors().size(), read);
                }
            }
        }

        private void attachment(LegacyFrameBufferSnapshot.Attachment<LegacyTextureStorage> view, int aspect, int index, boolean read) {
            if (view.version == null) {
                if (read && !renderbufferKnown[aspect][index]) {
                    throw new IllegalStateException("Renderbuffer contents need initialization before copying");
                }
                if (!read) {
                    renderbufferKnown[aspect][index] = true;
                }
            } else if (read) {
                view.version.require(aspect, view.level, view.face, view.layer);
            } else {
                view.version.define(aspect, view.level, view.face, view.layer);
            }
        }
    }

    static final class Target implements RGIRenderTarget {
        final Layout layout;
        final Output output;
        final LegacyRecordingBackend.UniformChain chain;
        final long sequence;
        final LegacyRecordingSession session;
        final com.jme3.renderer.rgi.RGIResource inlineRoot;

        Target(Layout layout, Output output, LegacyRecordingBackend.UniformChain chain, long sequence) {
            this(layout, output, chain, sequence, null);
        }

        Target(Layout layout, Output output, LegacyRecordingBackend.UniformChain chain, long sequence, LegacyRecordingSession session) {
            this(layout, output, chain, sequence, session, false);
        }

        Target(Layout layout, Output output, LegacyRecordingBackend.UniformChain chain, long sequence,
                LegacyRecordingSession session, boolean inline) {
            this.session = session;
            this.layout = layout;
            this.output = output;
            this.chain = chain;
            this.sequence = sequence;
            // Command descriptors own no native allocation. Readback requests
            // retain registered descriptors through their existing dependency graph.
            inlineRoot = inline && session != null ? output == null ? layout : session.outputLease(output) : null;
        }

        int width() {

            return output == null ? layout.snapshot.width() : output.width;

        }
        int height() {
            return output == null ? layout.snapshot.height() : output.height;
        }
    }
}
