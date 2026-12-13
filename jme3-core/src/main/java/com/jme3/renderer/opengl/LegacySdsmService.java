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
import com.jme3.renderer.rgi.RGIReadback;
import com.jme3.renderer.rgi.RGIResource;
import com.jme3.renderer.rgi.RGISdsmFitter;
import com.jme3.shadow.SdsmFitter.SplitFitResult;
import com.jme3.texture.Texture;

/** Producer handle and device-owned implementation of the existing SDSM service. */
final class LegacySdsmService implements RGISdsmFitter, RGIResource {
    static final class Operation implements RGIReadback {
        final LegacySdsmService service;
        final LegacyTextureSnapshot<LegacyTextureStorage> depth;
        final Matrix4f matrix;
        final int splits;
        final float near;
        final float far;
        final int lag;
        final LegacyRecordingBackend.UniformChain chain;
        final long sequence;

        Operation(LegacySdsmService service, LegacyTextureSnapshot<LegacyTextureStorage> depth,
                Matrix4f matrix, int splits, float near, float far, int lag) {
            this(service, depth, matrix, splits, near, far, lag, null, 0);
        }

        Operation(LegacySdsmService service, LegacyTextureSnapshot<LegacyTextureStorage> depth,
                Matrix4f matrix, int splits, float near, float far, int lag,
                LegacyRecordingBackend.UniformChain chain, long sequence) {
            this.service = service;
            this.depth = depth;
            this.matrix = matrix == null ? null : matrix.clone();
            this.splits = splits;
            this.near = near;
            this.far = far;
            this.lag = lag;
            this.chain = chain;
            this.sequence = sequence;
        }
    }

    final LegacyRecordingBackend backend;
    final LegacyRecordingSession session;
    private final AssetManager assets;
    private RGISdsmFitter device;
    private GL4 deviceGl;
    private volatile SplitFitResult published;
    private volatile boolean invalid;
    private boolean closed;
    private int lag = 3;
    com.jme3.renderer.rgi.RGICommandList.RecordingStatus lastFit;

    LegacySdsmService(LegacyRecordingBackend backend, LegacyRecordingSession session, AssetManager assets) {
        this.backend = backend;
        this.session = session;
        this.assets = java.util.Objects.requireNonNull(assets, "assets");
    }

    private void checkProducer() {
        if (Thread.currentThread() != session.producer || closed || invalid || session.isLost()) {
            throw new IllegalStateException("SDSM service belongs to its active producer");
        }
    }

    @Override
    public void RGIFit(Texture depth, int splits, Matrix4f matrix, float near, float far) {
        checkProducer();
        if (depth == null || matrix == null || splits < 1 || splits > 4
                || !Float.isFinite(near) || !Float.isFinite(far) || near <= 0 || far <= near) {
            throw new IllegalArgumentException("Invalid SDSM fit parameters");
        }
        backend.recordSdsmFit(this, depth, matrix, splits, near, far, lag);
    }

    @Override
    public SplitFitResult RGIGetResult(boolean wait) {
        checkProducer();
        if (lastFit != null && (lastFit.getState() == com.jme3.renderer.rgi.RGICommandList.State.EMPTY
                || lastFit.getState() == com.jme3.renderer.rgi.RGICommandList.State.FAILED)) {
            throw new IllegalStateException("SDSM fit recording was cancelled or failed");
        }
        if (wait && lastFit == null) {
            throw new IllegalStateException("Submit a fit before waiting for its result");
        }
        if (wait && published == null) {
            backend.waitSdsm(this);
        }
        synchronized (this) {
            SplitFitResult result = published;
            published = null;
            return result;
        }
    }

    @Override
    public void RGISetMaxFrameLag(int value) {
        checkProducer();
        if (value < 1 || value > 64) {
            throw new IllegalArgumentException("Recorded SDSM frame lag must be 1..64");
        }
        lag = value;
    }

    @Override
    public void RGICleanup() {
        if (Thread.currentThread() != session.producer) {
            throw new IllegalStateException("SDSM cleanup belongs to its producer");
        }
        if (!closed) {
            session.retire(this);
            closed = true;
        }
    }

    void fitOnDevice(OpenGLDrv driver, Operation operation, Texture depth) {
        if (device == null) {
            device = driver.RGICreateSdsmFitter(assets);
            deviceGl = driver.RGIGetGl4();
        }
        try {
            device.RGISetMaxFrameLag(operation.lag);
            device.RGIFit(depth, operation.splits, operation.matrix, operation.near, operation.far);
        } finally {
            driver.RGIInvalidateState();
        }
    }

    void pollOnDevice(boolean wait) {
        if (device == null || invalid) {
            return;
        }
        if (wait && published != null) {
            return;
        }
        long deadline = System.nanoTime() + 5_000_000_000L;
        if (wait) {
            // This wait runs inside the submitted prefix, before its outer fence.
            // Explicitly flush so a driver cannot leave the fit buffered forever.
            GLFence flushFence = deviceGl.glFenceSync(GL4.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            try {
                int status;
                do {
                    status = deviceGl.glClientWaitSync(flushFence, 0x00000001, 1_000_000L);
                    if (status == GL4.GL_WAIT_FAILED || System.nanoTime() >= deadline) {
                        throw new IllegalStateException("SDSM GPU wait failed or exceeded its finite deadline");
                    }
                } while (status == GL4.GL_TIMEOUT_EXPIRED);
            } finally {
                deviceGl.glDeleteSync(flushFence);
            }
        }
        do {
            SplitFitResult result = device.RGIGetResult(false);
            if (result != null) {
                synchronized (this) {
                    published = result;
                }
                return;
            }
            if (!wait) {
                return;
            }
            if (System.nanoTime() >= deadline) {
                throw new IllegalStateException("SDSM fit exceeded its finite completion deadline");
            }
            Thread.yield();
        } while (true);
    }

    void destroyOnDevice(boolean abandon) {
        if (!abandon && device != null) {
            device.RGICleanup();
        }
        device = null;
        deviceGl = null;
        published = null;
        invalid = true;
    }
}
