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

import com.jme3.shader.bufferobject.BufferObject;
import java.util.ArrayList;
import java.util.List;

/**
 * Device-owned cache of superseded allocations whose CPU/GPU holds have ended.
 * Fresh epochs still require full initialization. Cached bytes count against the
 * playback allocation budget and are evicted before rejecting a new allocation.
 * Closing any session drains the idle cache; context loss abandons native names.
 */
final class LegacyBufferStoragePool {
    private static final int MAX_ENTRIES = 32;
    private static final long MAX_BYTES = 1024 * 1024;
    private final OpenGLDrv driver;
    private final Thread owner = Thread.currentThread();
    private final List<Entry> entries = new ArrayList<>();
    private long bytes;

    private static final class Entry {
        final LegacyBufferStorage storage;
        final BufferObject buffer;

        Entry(LegacyBufferStorage storage, BufferObject buffer) {
            this.storage = storage;
            this.buffer = buffer;
        }
    }

    LegacyBufferStoragePool(OpenGLDrv driver) {
        this.driver = driver;
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("Idle buffer allocations belong to their device owner");
        }
    }

    boolean offer(LegacyBufferStorage storage, BufferObject buffer) {
        checkOwner();
        if (!storage.isSuperseded() || entries.size() >= MAX_ENTRIES
                || storage.byteSize() > MAX_BYTES - bytes
                || !LegacyBufferStorage.canRecycleExecutionBuffer(buffer)) {
            return false;
        }
        entries.add(new Entry(storage, buffer));
        bytes += storage.byteSize();
        return true;
    }

    BufferObject take(LegacyBufferStorage storage) {
        checkOwner();
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (storage.sameAllocationLayout(entry.storage)) {
                storage.reuseExecutionBuffer(entry.buffer);
                entries.remove(i);
                bytes -= entry.storage.byteSize();
                return entry.buffer;
            }
        }
        return null;
    }

    /** Idle allocations never reduce the existing live allocation limit. */
    void makeRoom(long requestedBytes, long liveBytes, int liveCount) {
        checkOwner();
        while (!entries.isEmpty() && (liveCount + entries.size() >= 1024
                || requestedBytes > 64 * 1024 * 1024L - liveBytes - bytes)) {
            removeFirst(false);
        }
    }

    void clear(boolean abandon) {
        checkOwner();
        while (!entries.isEmpty()) {
            removeFirst(abandon);
        }
    }

    private void removeFirst(boolean abandon) {
        Entry entry = entries.get(0);
        if (abandon) {
            entry.buffer.resetObject();
        } else {
            driver.RGIDeleteBuffer(entry.buffer);
        }
        LegacyBufferStorage.releaseExecutionData(entry.buffer);
        entries.remove(0);
        bytes -= entry.storage.byteSize();
    }

    long byteSize() {
        return bytes;
    }

    int size() {
        return entries.size();
    }
}
