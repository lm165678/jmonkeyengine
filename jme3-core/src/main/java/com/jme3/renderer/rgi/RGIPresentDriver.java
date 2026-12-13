/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.rgi;

import com.jme3.texture.FrameBuffer;

/**
 * Host/native bridge for {@link RGIPresentController}. Implementations preserve
 * their existing target, color encoding, synchronization and swap behavior.
 * Presentation resources belong to this driver; the context/device itself does
 * not. Providers must not destroy borrowed objects. Native calls run on the
 * owner thread. A standalone usage example is in {@link RGIPresent}.
 */
public interface RGIPresentDriver extends AutoCloseable {
    int getSyncInterval();

    FrameBuffer getSourceFrameBuffer();

    <T> T getNativeAccess(Class<T> type);

    /** Exactly one ordinary native presentation, or false for a transient/hidden surface. */
    boolean present(int syncInterval);

    /** Wait only during provider replacement, surface replacement or cleanup, never per frame. */
    void awaitIdle();

    /** Restore native ownership after a provider detached, before another attaches. */
    default void customPresentDetached() {
    }

    /** Called only when a HANDLED provider explicitly requests host advancement. */
    default void advanceBackbuffer() {
        throw new UnsupportedOperationException("Independent backbuffer advancement is unavailable");
    }

    @Override
    void close();
}
