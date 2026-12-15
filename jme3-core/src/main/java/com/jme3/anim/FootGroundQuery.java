package com.jme3.anim;

import com.jme3.math.Ray;
import com.jme3.math.Vector3f;
import com.jme3.scene.Spatial;

/**
 * Runtime bridge to a collision world for foot placement. Invoked on the
 * logical update thread. An explicit {@link AnimComposer#setFootGroundQuery}
 * takes precedence over the nearest control implementing this interface
 * on the owner or its ancestors. Identical rays from duplicated skins of
 * one composer can share a result within one pose update.
 * <pre>
 * // 第一步：让场景物理控制器实现 FootGroundQuery，在逻辑更新线程挂到角色的父级。
 * rootNode.addControl(groundControl);
 * // 第二步：新加载角色的 Auto 和 Physics 约束会自动使用这个世界。
 * rootNode.attachChild(actor);
 * // 第三步：关闭物理世界前移除控制器。Auto 会继续使用场景碰撞。
 * rootNode.removeControl(groundControl);
 * </pre>
 */
@FunctionalInterface
public interface FootGroundQuery {
    /**
     * Find the closest walkable surface on the supplied downward segment.
     * Exclude the actor. Do not modify the ray or retain the supplied objects.
     *
     * @param owner composer spatial
     * @param ray world-space ray with finite limit
     * @param point store for the world-space hit position
     * @param normal store for the world-space unit surface normal
     * @return true if both outputs were written
     */
    boolean cast(Spatial owner, Ray ray, Vector3f point, Vector3f normal);
}
