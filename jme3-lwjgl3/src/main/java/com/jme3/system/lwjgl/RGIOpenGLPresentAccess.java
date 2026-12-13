/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.system.lwjgl;

/**
 * Borrowed SDL/OpenGL presentation handles, valid only on their owning context
 * thread and until surface replacement/detachment. These are SDL handles, not
 * Win32 HWNDs. Canvas hosts need not expose this extension. Never destroy them.
 * See RGIPresent for full provider installation and restoration usage.
 * <pre>{@code
 * // 第一步：在自定义呈现提供者的 attached 回调中查询实际后端扩展。
 * RGIOpenGLPresentAccess gl = output.getNativeAccess(RGIOpenGLPresentAccess.class);
 * // 第二步：非 null 时，借用原生句柄进行 SDK 互操作；不要释放宿主的窗口/上下文。
 * long sdlWindow = gl.getSdlWindow();
 * // 第三步：surfaceChanged 后重新查询资源，在 detached 中释放提供者自己的引用。
 * }</pre>
 */
public interface RGIOpenGLPresentAccess {
    long getSdlWindow();

    long getGlContext();
}
