package com.jme3.vt;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Supplies exactly one bordered page per call, advancing the destination.
 * Readers run on IO workers and must never call the renderer. The owner
 * closes the source on retirement. Implementations must tolerate concurrent
 * reads and close. See {@link VirtualTextures} for registration.
 */
public interface PageSource extends AutoCloseable {
    PageLayout layout();

    void read(int index, ByteBuffer destination) throws IOException;

    @Override
    default void close() throws IOException {
    }
}
