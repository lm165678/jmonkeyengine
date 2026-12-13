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
package com.jme3.renderer.rgi;

import java.nio.ByteBuffer;

/**
 * Optional retention policy for ordered buffer uploads within a command list.
 * Each list obtains its own scope through {@link #openRecordingScope()}; scopes
 * share the device's lifetime registry but track their own transitive references.
 * Ordinary {@link RGIResourceRetention} providers do not authorize recorded writes.
 *
 * <p>An upload may mutate a retained buffer only when all outstanding CPU holds
 * on that version belong to the executing scope. This test and the native upload
 * must be atomic with respect to other threads acquiring resource holds. Holds
 * must not be temporarily released to bypass the device's update guard. Another
 * batch retaining the same version causes the upload to fail; use separate
 * buffer versions for concurrently queued batches that require different data.
 * Submitted GPU reads remain the device's synchronization responsibility.
 * Optional {@link RGIGpuResourceRetention} scopes additionally protect GPU versions
 * through completion when used by RGICommandList.tryExecuteTrackedResources.</p>
 *
 * <pre>{@code
 * // 第一步：在设备线程取得支持录制上传的 provider。
 * RGIResourceRetention provider = device.RGIGetResourceRetention();
 * // 第二步：每个列表自动创建独立 scope，不能把两个列表当作同一批持有者。
 * RGICommandList first = new RGICommandList(provider);
 * RGICommandList second = new RGICommandList(provider);
 * // 第三步：录制时复制源数据；回放时才按顺序更新该批独占的缓冲版本。
 * first.begin();
 * first.RGIUpdateBufferResource(buffer, 0, directBytes);
 * // Record the resource pass and draw commands using buffer here.
 * first.seal();
 * first.executeResources(device);
 * // 第四步：另一在途列表需独立版本；执行完成后可以复用列表及上传存储。
 * }</pre>
 */
public interface RGIRecordedResourceRetention extends RGIResourceRetention {
    /**
     * Creates an empty, independent recording scope without native operations.
     * Calling this method on an existing scope also returns a new scope. Creation
     * may run on a recording thread after the device provider is safely published.
     * The returned scope follows retain/release thread rules of the parent policy.
     *
     * @return a new scope, never this instance or null
     */
    RGIRecordedResourceRetention openRecordingScope();

    /**
     * Optionally releases every CPU hold owned by this scope in one operation.
     * This consumes all successful retains, including repeated logical references;
     * neither other scopes nor submitted GPU holds are released. The scope remains
     * reusable. The default returns false without changing anything, so command
     * lists fall back to their individual releases. Global providers return false.
     * A supporting scope rejects calls during protected replay before changing
     * ownership. This method follows the same thread rules as {@link #release}.
     *
     * <p>Command lists invoke this only when consuming/discarding the entire list.
     * Partial recording rollback still releases each affected reference. Applications
     * normally use list lifecycle methods rather than calling this directly.</p>
     *
     * <pre>{@code
     * // 第一步：每个列表取得独立 scope，照常录制资源使用。
     * RGICommandList list = new RGICommandList(device.RGIGetResourceRetention());
     * list.begin();
     * list.RGISetVertexInput(input);
     * list.seal();
     * // 第二步：discard 自动归还整个 scope 的 CPU 引用；不支持时逐个归还。
     * list.discard();
     * // 第三步：可重新 begin；GPU 完成信号仍独立管理已提交批次的资源。
     * list.begin();
     * list.discard();
     * }</pre>
     *
     * @return true if all CPU holds were released, false if unsupported and unchanged
     */
    default boolean tryReleaseRecordingScope() {
        return false;
    }

    /**
     * Executes an ordered upload on the device's native owner thread. The target
     * must belong to this provider's device. The buffer must have an active hold
     * in this scope; its dependency holds in other scopes or the unscoped provider
     * prevent the write. A pending destroy may coexist with this already retained
     * use, but must not permit new retains. The upload consumes source bytes before
     * returning and must not retain or modify the source, its position or limit.
     * Global providers should reject this call; only a recording scope may upload.
     *
     * @param target the resource commands for the same device
     * @param buffer retained destination buffer
     * @param offset byte offset within that buffer
     * @param snapshot direct, list-owned snapshot of the bytes to upload
     */
    void updateBuffer(RGICommands target, RGIBuffer buffer, long offset, ByteBuffer snapshot);
}
