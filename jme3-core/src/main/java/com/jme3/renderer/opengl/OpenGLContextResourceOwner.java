/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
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

import com.jme3.renderer.rgi.RGIResource;

/**
 * Device-thread lifecycle for one bounded collection of recorded legacy mirrors.
 * Checks are pure: they must not close caches, change flags, or call GL. The
 * producer must be stopped and its state safely published before checkCanClose
 * succeeds; registry CPU/GPU holds are checked separately by the driver.
 *
 * <p>Cleanup is retryable. Each successful deletion must be forgotten before a
 * later deletion can throw. Context abandonment must stop playback and discard
 * old native identities without calling GL, including failed partial creations.
 * It may release independently owned CPU allocations. Abandonment and close
 * callbacks must accept retries after partial cleanup.</p>
 *
 * <pre>{@code
 * // 第一步：设备线程登记 owner；registry 与 driver 共用完成信号和 context generation。
 * OpenGLResourceRetention versions = driver.createLegacyResourceRetention(owner, producerThread, 4096);
 * // 第二步：安全发布 registry，生产线程登记和持有不可变版本。
 * // 第三步：停止 producer，并完成其发布；设备线程关闭此 owner。
 * driver.closeLegacyResourceOwner(owner);
 * // 其他 owner 的待完成 GPU use 不会因此关闭；context loss 由 driver 统一处理。
 * }</pre>
 */
interface OpenGLContextResourceOwner {
    void checkCanClose();

    /** Reclaims one version after both CPU and successful GPU holds end. */
    void destroyResource(RGIResource resource);

    /** Finishes cleanup of allocations not attached to a registered version. */
    void closeResources();

    void checkCanAbandon();

    /** Invalidates this owner permanently, without deleting old GL names. */
    void abandonResources();
}
