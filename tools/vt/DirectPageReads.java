package com.jme3.vt;

import com.sun.nio.file.ExtendedOpenOption;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Benchmark only. Align pack reads to disk sectors to bypass the OS file
 * cache. This also reads padding, and does not invalidate device caches.
 */
final class DirectPageReads {
    private static final int ALIGNMENT = 4096;
    private static final ThreadLocal<ByteBuffer> BUFFERS = new ThreadLocal<>();

    static FileChannel open(Path path) throws IOException {
        return FileChannel.open(path, StandardOpenOption.READ, ExtendedOpenOption.DIRECT);
    }

    static void load(FileChannel channel, long offset, ByteBuffer dst) throws IOException {
        int pad = (int) (offset % ALIGNMENT);
        int end = pad + dst.remaining();
        int length = (end + ALIGNMENT - 1) & -ALIGNMENT;
        ByteBuffer data = BUFFERS.get();
        if (data == null || data.capacity() < length) {
            data = ByteBuffer.allocateDirect(length + ALIGNMENT).alignedSlice(ALIGNMENT);
            BUFFERS.set(data);
        }
        data.clear().limit(length);
        if (channel.read(data, offset - pad) < end) {
            throw new IOException("Short direct VT read");
        }
        data.flip().position(pad).limit(end);
        dst.put(data);
    }
}
