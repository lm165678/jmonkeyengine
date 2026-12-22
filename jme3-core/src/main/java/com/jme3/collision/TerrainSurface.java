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
    /**
     * Opt-in for square height-field geometries whose row-major vertices
     * (X fastest, then Z) remain available across render LOD changes.
     * RayFlux samples up to 16 cells per edge including both endpoints.
     * Update the position buffer revision after editing heights on the update
     * thread. Ordinary strips without this contract follow their draw indices.
     * <pre>
     * // 第一步：创建标准地形，TerrainPatch 已实现 GridPatch。
     * TerrainQuad terrain = new TerrainQuad("Hills", 65, 129, heights);
     * // 第二步：挂入 RayFlux 的不透明场景，渲染 LOD 仍由地形控制。
     * rootNode.attachChild(terrain);
     * // 第三步：通过地形 API 更新高度，移除地形时解除挂接。
     * terrain.setHeight(new Vector2f(0, 0), 3f);
     * terrain.removeFromParent();
     * </pre>
     */
    interface GridPatch {
        /** @return number of vertices per edge (a power of two plus one) */
        int getSize();
    }
}
