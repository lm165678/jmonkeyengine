/*
 * Copyright (c) 2009-2026 jMonkeyEngine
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
package com.jme3.renderer.rgi.pso;

/**
 * Device-specific part of pipeline preloading. Calls run on the owning device
 * thread, outside a render pass. Each manager is bound to one device lifetime.
 * A backend may transfer a prepared object to its ordinary resource owner once.
 * <pre>{@code
 * // 第一步：后端为当前设备创建实现，交给通用管理器。
 * RGIPSOManager manager = new RGIPSOManager(directory, backend, 64);
 * // 第二步：在设备线程预热，使用者无需知道实际的原生管线类型。
 * manager.preloadPSOList("scenes/atrium");
 * // 第三步：释放清单引用，退出时先关闭管理器，再销毁设备。
 * manager.releasePSOList("scenes/atrium");
 * manager.close();
 * }</pre>
 */
public interface RGIPSOBackend {
    /**
     * @return whether this process was configured to track pipeline use
     * across multiple development captures
     */
    default boolean supportsCollection() {
        return true;
    }

    /**
     * Called only when a list requests an entry that was previously prepared.
     * Backends which transfer ownership can detect resources retired since then.
     * @param key previously prepared content identity
     * @return whether the entry is still available
     */
    default boolean isPrepared(String key) {
        return true;
    }

    /** @return one-time transfers since device creation, zero without diagnostics */
    default long hitCount() {
        return 0;
    }

    /**
     * Prepare a pipeline from its portable description, reusing a compatible
     * program. A failed preparation must leave normal on-demand creation usable.
     *
     * @param description validated, device-independent description
     */
    void prepare(RGIPSODescriptor description);

    /**
     * Discard only unused preload state. Resources already handed to the
     * renderer must continue to use the renderer's normal retirement path.
     *
     * @param key content identity of a previously prepared entry
     */
    void discard(String key);
}
