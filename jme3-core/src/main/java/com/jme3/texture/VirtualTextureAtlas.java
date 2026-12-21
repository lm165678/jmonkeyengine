package com.jme3.texture;

import com.jme3.math.Vector4f;

/**
 * Optional render-thread access to the coarse color mip of a virtual texture.
 * The view is owned by the active atlas. Never bind it for rendering or retain
 * it across sessions. Ordinary textures need no implementation.
 * <pre>{@code
 * // 第一步：在渲染线程读取当前 VT 材质的图集及对应描述符。
 * Texture map = material.getParamValue("BaseColorMap");
 * Vector4f descriptor = material.getParamValue("VtBaseColorMap");
 * // 第二步：构建 CPU 快照时只读粗级别，缺失时使用材质颜色。
 * if (map instanceof VirtualTextureAtlas && descriptor != null) {
 *     Texture2D mip = ((VirtualTextureAtlas) map).coarseColor(descriptor);
 *     if (mip != null) {
 *         Image image = mip.getImage();
 *     }
 * }
 * // 第三步：关闭 VT 后重新读取普通材质，不再访问图集。
 * }</pre>
 */
public interface VirtualTextureAtlas {
    /** Returns a CPU-only view with the original wrap and orientation, or null if unavailable. */
    Texture2D coarseColor(Vector4f descriptor);
}
