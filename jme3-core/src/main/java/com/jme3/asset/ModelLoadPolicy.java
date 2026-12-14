package com.jme3.asset;

import com.jme3.scene.Spatial;
import com.jme3.texture.Texture;

/**
 * Opt-in substitutions for top-level standard model loads. A non-null
 * scope isolates that model and its nested materials from the shared cache.
 * Texture lookups outside the scope are unchanged. Each scope belongs to
 * the loading thread and must not allocate resources requiring disposal.
 * <pre>{@code
 * // 第一步：在加载前为该资源管理器安装策略。
 * if (manager.replaceModelLoadPolicy(null, policy)) {
 *     try {
 *         Spatial scene = manager.loadModel("Scenes/World.j3o");
 *     } finally {
 *         // 第二步：移除自己的策略，不影响其他资源管理器。
 *         manager.replaceModelLoadPolicy(policy, null);
 *     }
 * }
 * }</pre>
 */
public interface ModelLoadPolicy {
    /** Return a fresh scope or null to keep normal cache and loading behavior. */
    Scope begin(ModelKey key);

    /** One synchronous load, including its material dependencies. */
    interface Scope {
        /** Return a private texture or null to use the ordinary asset manager. */
        Texture resolve(TextureKey key);

        /** Called after a successful load, outside the substitution scope. */
        void loaded(Spatial scene);
    }
}
