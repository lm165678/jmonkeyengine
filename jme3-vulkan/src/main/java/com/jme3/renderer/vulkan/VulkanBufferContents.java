/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.nio.ByteBuffer;

/** Owner-thread mirror of the last CPU upload, invalidated by possible GPU writes. */
final class VulkanBufferContents {
    private final ByteBuffer bytes;
    private long offset;
    private int length;

    VulkanBufferContents(int capacity) {
        bytes = ByteBuffer.allocate(capacity);
    }

    int capacity() {
        return bytes.capacity();
    }

    boolean matches(long candidateOffset, ByteBuffer source) {
        long relative = candidateOffset - offset;
        int size = source.remaining();
        if (relative < 0 || relative > length - (long) size || size == 0) {
            return false;
        }
        bytes.limit((int) relative + size).position((int) relative);
        return bytes.mismatch(source) < 0;
    }

    void remember(long destinationOffset, ByteBuffer source) {
        // Only this range becomes known. A partial upload must never establish
        // validity for bytes a shader may have changed elsewhere in the buffer.
        bytes.clear();
        bytes.put(source.duplicate());
        offset = destinationOffset;
        length = source.remaining();
    }

    void invalidate() {
        length = 0;
    }
}
