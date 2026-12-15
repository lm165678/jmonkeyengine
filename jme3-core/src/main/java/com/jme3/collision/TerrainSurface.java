package com.jme3.collision;

/**
 * Marks a spatial that handles terrain ray tests for its entire subtree.
 * This lets core collision queries recognize optional terrain implementations.
 * <pre>
 * // 第一步：使用 jme3-terrain 的 TerrainQuad，或让自定义地形实现 TerrainSurface。
 * // 第二步：把地形与角色挂入同一个场景，选择只检测地形的贴地方式。
 * rootNode.attachChild(terrain);
 * foot.groundMode = CharacterRig.GroundMode.TERRAIN;
 * composer.setRig(rig);
 * </pre>
 */
public interface TerrainSurface {
}
