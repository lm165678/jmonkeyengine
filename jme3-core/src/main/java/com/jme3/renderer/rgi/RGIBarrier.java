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
package com.jme3.renderer.rgi;

/**
 * Backend-neutral consumer domains for publishing shader writes.
 * These flags describe usage, not native graphics API constants. This legacy
 * whole-resource publication contract does not replace image layout transitions
 * or queue synchronization. The explicit resource API uses RGITransitionResource.
 *
 * <pre>{@code
 * // 第一步：compute 写入缓冲后，声明下一阶段的读取用途。
 * material.dispatchCompute(renderManager, groups, 1, 1);
 * // 第二步：一次发布到顶点读取和间接命令读取，调用不创建临时对象。
 * renderer.resourceBarrier(RGIBarrier.VERTEX_BUFFER | RGIBarrier.INDIRECT_COMMAND);
 * // 第三步：再提交依赖它的绘制；使用 FrameGraph 时由图根据用途自动发布。
 * renderer.renderMeshIndirect(mesh, 0, commands, 0);
 * }</pre>
 */
public final class RGIBarrier {
    public static final int ALL = -1;
    public static final int FRAMEBUFFER = 1;
    public static final int SAMPLED_TEXTURE = 1 << 1;
    public static final int STORAGE_IMAGE = 1 << 2;
    public static final int STORAGE_BUFFER = 1 << 3;
    public static final int VERTEX_BUFFER = 1 << 4;
    public static final int INDEX_BUFFER = 1 << 5;
    public static final int UNIFORM_BUFFER = 1 << 6;
    public static final int INDIRECT_COMMAND = 1 << 7;
    public static final int TEXTURE_TRANSFER = 1 << 8;
    public static final int BUFFER_TRANSFER = 1 << 9;

    private RGIBarrier() {
    }
}
