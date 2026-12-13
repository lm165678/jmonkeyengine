/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.rgi;

import com.jme3.texture.FrameBuffer;
import java.util.Objects;

/**
 * Common owned-thread dispatch, with one reused callback view and no default
 * per-frame resource copies. Native hosts call surfaceChanging/surfaceChanged
 * around actual replacement. A failure during replacement leaves this endpoint
 * unavailable until surfaceChanged succeeds. See {@link RGIPresent} for provider
 * installation, defaults and restoration. The driver outlives active callbacks.
 */
public final class RGIPresentController implements RGIPresent {
    private final Thread owner = Thread.currentThread();
    private final RGIPresentDriver driver;
    private Surface surface;
    private RGICustomPresent custom;
    private long frameNumber;
    private int syncInterval;
    private boolean callback;
    private boolean lifecycle;
    private boolean changing;
    private boolean closed;
    private final Frame frame = new Frame() {
        @Override
        public long getRenderedFrameNumber() {
            requireCallback();
            return frameNumber;
        }

        @Override
        public Surface getSurface() {
            requireCallback();
            return surface;
        }

        @Override
        public FrameBuffer getSourceFrameBuffer() {
            requireCallback();
            return driver.getSourceFrameBuffer();
        }

        @Override
        public int getSyncInterval() {
            requireCallback();
            return syncInterval;
        }

        @Override
        public void setSyncInterval(int interval) {
            requireCallback();
            if (interval < 0 || interval > 4) {
                throw new IllegalArgumentException("Sync interval must be0..4");
            }
            syncInterval = interval;
        }

        @Override
        public <T> T getNativeAccess(Class<T> type) {
            requireCallback();
            return driver.getNativeAccess(Objects.requireNonNull(type));
        }
    };

    public RGIPresentController(RGIPresentDriver driver, Surface initialSurface) {
        this.driver = Objects.requireNonNull(driver);
        surface = Objects.requireNonNull(initialSurface);
    }

    private void requireOwner() {
        if (Thread.currentThread() != owner || closed) {
            throw new IllegalStateException("Presentation endpoint is closed or used from another thread");
        }
    }

    private void requireCallback() {
        requireOwner();
        if (!callback) {
            throw new IllegalStateException("Presentation frame is borrowed only for its callback");
        }
    }

    private void requireBoundary() {
        requireOwner();
        if (callback || lifecycle) {
            throw new IllegalStateException("Cannot replace presentation ownership from a presentation callback");
        }
    }

    @Override
    public Surface getSurface() {
        requireOwner();
        return surface;
    }

    @Override
    public RGICustomPresent getCustomPresent() {
        requireOwner();
        return custom;
    }

    @Override
    public <T> T getNativeAccess(Class<T> type) {
        requireOwner();
        return driver.getNativeAccess(Objects.requireNonNull(type));
    }

    @Override
    public void setCustomPresent(RGICustomPresent provider) {
        requireBoundary();
        if (changing) {
            throw new IllegalStateException("Cannot install a provider during surface replacement");
        }
        if (custom == provider) {
            return;
        }
        lifecycle = true;
        try {
            driver.awaitIdle();
            RGICustomPresent previous = custom;
            custom = null;
            if (previous != null) {
                detachAndRestore(previous);
            }
            if (provider != null) {
                try {
                    provider.attached(this);
                    provider.surfaceChanged(surface);
                    custom = provider;
                } catch (RuntimeException | Error failure) {
                    try {
                        detachAndRestore(provider);
                    } catch (RuntimeException | Error cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                    throw failure;
                }
            }
        } finally {
            lifecycle = false;
        }
    }

    private void detachAndRestore(RGICustomPresent provider) {
        Throwable failure = null;
        try {
            provider.detached();
        } catch (RuntimeException | Error problem) {
            failure = problem;
        }
        try {
            driver.customPresentDetached();
        } catch (RuntimeException | Error problem) {
            if (failure == null) {
                failure = problem;
            } else if (failure != problem) {
                failure.addSuppressed(problem);
            }
        }
        if (failure instanceof Error) {
            throw (Error) failure;
        }
        if (failure != null) {
            throw (RuntimeException) failure;
        }
    }

    /** Host call before destroying/replacing native backbuffers; blocks only for active custom ownership. */
    public void surfaceChanging() {
        requireBoundary();
        if (changing) {
            throw new IllegalStateException("Surface replacement already began");
        }
        if (custom != null) {
            lifecycle = true;
            try {
                driver.awaitIdle();
                custom.beforeSurfaceChange(surface);
            } finally {
                lifecycle = false;
            }
        }
        changing = true;
    }

    /** Publish a new generation only after the native replacement completed. */
    public void surfaceChanged(Surface replacement) {
        requireBoundary();
        Objects.requireNonNull(replacement);
        if (!changing || replacement.generation <= surface.generation || replacement.backend != surface.backend) {
            throw new IllegalArgumentException("Expected a newer generation of the same presentation backend");
        }
        surface = replacement;
        if (custom != null) {
            lifecycle = true;
            try {
                custom.surfaceChanged(replacement);
            } finally {
                lifecycle = false;
            }
        }
        changing = false;
    }

    @Override
    public Outcome present() {
        requireBoundary();
        if (changing) {
            throw new IllegalStateException("Surface replacement is incomplete");
        }
        frameNumber++;
        RGICustomPresent provider = custom;
        if (provider == null) {
            return driver.present(driver.getSyncInterval()) ? Outcome.NATIVE_PRESENTED : Outcome.SKIPPED;
        }
        syncInterval = driver.getSyncInterval();
        callback = true;
        try {
            RGICustomPresent.Action action = Objects.requireNonNull(provider.present(frame));
            Outcome outcome;
            if (action == RGICustomPresent.Action.NATIVE) {
                outcome = driver.present(syncInterval) ? Outcome.NATIVE_PRESENTED : Outcome.SKIPPED;
            } else {
                if (provider.needsBackbufferAdvance()) {
                    driver.advanceBackbuffer();
                }
                outcome = Outcome.CUSTOM_HANDLED;
            }
            provider.afterPresent(frame, outcome);
            return outcome;
        } finally {
            callback = false;
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        requireBoundary();
        closed = true;
        Throwable failure = null;
        try {
            if (custom != null) {
                driver.awaitIdle();
                custom.detached();
            }
        } catch (RuntimeException | Error problem) {
            failure = problem;
        }
        try {
            custom = null;
            driver.close();
        } catch (RuntimeException | Error problem) {
            if (failure == null) {
                failure = problem;
            } else if (failure != problem) {
                failure.addSuppressed(problem);
            }
        }
        if (failure instanceof Error) {
            throw (Error) failure;
        }
        if (failure != null) {
            throw (RuntimeException) failure;
        }
    }
}
