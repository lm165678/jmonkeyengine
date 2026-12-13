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

/**
 * Holds device resources while a CPU command list awaits execution. Retention of
 * a binding, pipeline or vertex input includes the resources it references.
 * Implementations preserve the referenced resource version, including native
 * storage, until release. Retention does not freeze mutable shader parameters.
 *
 * <p>Retain runs on the recording thread. Release runs on the executing thread,
 * or on the thread discarding an unexecuted list. Implementations must support
 * those threads without performing context-bound native operations on the wrong
 * thread. A successful retain has exactly one matching release. A failed retain
 * must leave the retention count unchanged. Release should not throw.</p>
 *
 * <p>CPU execution completion is not GPU completion. The device must keep a
 * submitted resource in flight until the GPU has finished using it, even after
 * the command list releases its CPU reference. Deferred deletion and pool reuse
 * must respect both owners.</p>
 */
public interface RGIResourceRetention {
    /**
     * Acquires one reference, or throws without acquiring one.
     *
     * @param resource the device resource to hold (not null)
     */
    void retain(RGIResource resource);

    /**
     * Releases one previously acquired CPU reference.
     *
     * @param resource the previously retained resource (not null)
     */
    void release(RGIResource resource);

    /**
     * Returns an explicit caller-owned lifetime policy for low-level operations.
     * The caller must keep every resource and its dependencies valid through both
     * command execution and GPU completion, including failure recovery. This
     * policy performs no device retention and does not permit early destruction.
     *
     * <pre>{@code
     * // 第一步：仅在调用者管理全部资源寿命时选择此策略。
     * RGICommandList list = new RGICommandList(RGIResourceRetention.callerOwned());
     * // 第二步：录制、封存，再在拥有后端上下文的线程执行。
     * list.begin();
     * list.RGISetGraphicsPipeline(pipeline);
     * list.RGISetShaderBindings(bindings);
     * list.RGISetVertexInput(input);
     * list.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
     * list.seal();
     * list.execute(device.RGIGetCommandContext());
     * // 第三步：结束相应 pass 并等待 GPU，之后才可释放这些资源。
     * device.RGIEndResourcePass();
     * device.RGIWaitResourceCommands();
     * }</pre>
     *
     * @return the stateless caller-owned policy
     */
    static RGIResourceRetention callerOwned() {
        return CallerOwned.INSTANCE;
    }
}

final class CallerOwned implements RGIResourceRetention {
    static final CallerOwned INSTANCE = new CallerOwned();

    private CallerOwned() {
    }

    @Override
    public void retain(RGIResource resource) {
    }

    @Override
    public void release(RGIResource resource) {
    }
}
