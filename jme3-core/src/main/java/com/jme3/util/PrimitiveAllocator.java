/*
 * Copyright (c) 2009-2020 jMonkeyEngine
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
package com.jme3.util;

import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * Portable direct-buffer allocator whose memory is reclaimed by the JVM.
 * Explicit destruction is unavailable. The first destruction request on each
 * allocator logs a warning; subsequent requests remain no-ops without logging.
 * Release all buffer and view references when they are no longer used. This
 * allocator cannot provide deterministic native-memory reclamation.
 *
 * <pre>{@code
 * // 第一步：分配缓冲并完成使用；分配器不要求固定的调用线程。
 * PrimitiveAllocator allocator = new PrimitiveAllocator();
 * ByteBuffer buffer = allocator.allocate(1024);
 * buffer.putInt(42);
 * // 第二步：此回退实现只在首次销毁请求时警告，不会主动释放内存。
 * allocator.destroyDirectBuffer(buffer);
 * // 第三步：所有使用者结束后，释放 buffer 及其视图引用，等待 JVM 回收。
 * buffer = null;
 * }</pre>
 */
public final class PrimitiveAllocator implements BufferAllocator {
    private static final Logger LOGGER = Logger.getLogger(PrimitiveAllocator.class.getName());
    private final AtomicBoolean destructionWarning = new AtomicBoolean();

    /**
     * Leaves reclamation to the JVM, warning once per allocator. This method
     * does not invalidate the buffer and is safe to call from different threads.
     *
     * @param toBeDestroyed ignored
     */
    @Override
    public void destroyDirectBuffer(Buffer toBeDestroyed) {
        // no exception by intent, as this way naively written java7/8
        // applications won't crash on 9 assuming they can dispose buffers
        if (!destructionWarning.get() && destructionWarning.compareAndSet(false, true)) {
            LOGGER.warning("Explicit direct-buffer destruction is not supported by PrimitiveAllocator; "
                    + "release all buffer/view references and let the JVM reclaim their memory.");
        }
    }

    /**
     * Allocate a direct ByteBuffer of the specified size.
     *
     * @param size in bytes (&ge;0)
     * @return a new direct buffer
     */
    @Override
    public ByteBuffer allocate(int size) {
        return ByteBuffer.allocateDirect(size);
    }
}
