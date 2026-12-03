package com.jme3.scene.vegetation;

import com.jme3.scene.Node;
import com.jme3.scene.Spatial;

/**
 * Collision-only branch of a vegetation placement, independent of render sources.
 * Contains ordinary nodes and independently cloned static physics controls, never
 * geometry, local lights or material overrides. Adjacent render branches retain
 * GPU-instancing compatibility. This class has no Bullet dependency.
 * <pre>{@code
 * // 第一步：在 SDK 添加模型时勾选独立碰撞，刷实例并保存 J3O。
 * Spatial scene = assetManager.loadModel("Scenes/Forest.j3o");
 * rootNode.attachChild(scene);
 * // 第二步：SimpleApplication 的默认 SceneServicesState 自动注册和移除物理体。
 * // 第三步：移除单实例；自动服务会在下一次更新清理其物理体。
 * // collection.removeInstance(id);
 * // 若禁用了自动服务，则手动 addAll(scene)，删除前先 removeAll(instance)。
 * // 第四步：世界流送通过 WorldPhysicsLifecycle 管理载入/卸载。
 * }</pre>
 * Scene mutation and physics registration require the owning thread. Serialized
 * controls/shapes are data; unattached assets do not start physics. SimpleApplication
 * uses its existing automatic scene-physics bridge; LegacyApplication hosts must
 * register/unregister with their physics space explicitly.
 */
public final class VegetationCollisionNode extends Node {
    public VegetationCollisionNode() {
        super("Vegetation collision");
    }

    /** Checks that collision proxies cannot accidentally submit rendering work. */
    public void validateCollisionTree() {
        validate(this);
    }

    private static void validate(Spatial spatial) {
        if (!(spatial instanceof Node) || spatial.getLocalLightList().size() != 0
                || !spatial.getLocalMatParamOverrides().isEmpty()) {
            throw new IllegalArgumentException("Vegetation collision branches must contain only collision nodes");
        }
        for (Spatial child : ((Node) spatial).getChildren()) {
            validate(child);
        }
    }
}
