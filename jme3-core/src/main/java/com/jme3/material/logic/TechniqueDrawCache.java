/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.material.logic;

import com.jme3.light.LightList;
import com.jme3.renderer.RenderManager;
import com.jme3.scene.Geometry;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Extra dependencies of a custom Java technique's reusable draw sequence.
 * This contract concerns Java callbacks, not shader file names. Ordinary authored
 * material parameters, automatic uniforms, mesh inputs and resource lifetimes are
 * tracked separately by the rendering backend. A renderer may still decline a
 * sequence containing unsupported operations or writable-resource hazards.
 *
 * <p>Callbacks must only prepare/draw the supplied geometry and may consume entries
 * from the supplied light list. They must not perform unrelated application side
 * effects, Material/scene edits, framebuffer clears, dispatches or external native calls when declaring
 * this contract. The dependency must cover every additional value read by the
 * callback, including external buffers, light selection, time and private state.
 * An unchanged Material alone does not establish that those inputs are unchanged.
 * Automatic uniforms keep their engine-defined meaning: callbacks must not
 * override them. Use a distinct custom uniform and an extra dependency instead.
 * All methods run on the rendering owner thread, never a native recording worker.
 * Snapshots must not retain Geometry or its owning LightList; caches use weak source
 * identities. Close is called on replacement/eviction/device shutdown.</p>
 *
 * <pre>{@code
 * // 第一步：为自定义 Java 绘制逻辑声明额外输入的版本，在渲染线程修改它。
 * long[] effectRevision = {0};
 * material.selectTechnique("Default", renderManager);
 * TechniqueDef definition = material.getActiveTechnique().getDef();
 * definition.setDrawCachePolicy(TechniqueDrawCache.byRevision(() -> effectRevision[0]));
 * // 第二步：正常绘制。材质、网格和资源仍由引擎验证，不必手动复制绘制参数。
 * renderManager.renderGeometry(geometry);
 * // 第三步：自定义回调读取的外部数据改变时，先更新数据，再使依赖失效。
 * updateCustomEffectData();
 * effectRevision[0]++;
 * renderManager.renderGeometry(geometry);
 * // 第四步：取消声明，恢复自定义回调的普通准备；内置逻辑仍由后端策略决定。
 * definition.setDrawCachePolicy(null);
 * }</pre>
 */
public interface TechniqueDrawCache {
    /** Captures extra inputs before rendering; null requests ordinary preparation. */
    Snapshot capture(Geometry geometry, LightList lights, RenderManager manager);

    /** Lifetime-owned dependency state for one cached sequence. */
    interface Snapshot extends AutoCloseable {
        /** Tests current inputs without drawing or changing scene state. */
        boolean matches(Geometry geometry, LightList lights, RenderManager manager);

        /** Conservative retained CPU storage charge, including referenced private data. */
        long estimatedBytes();

        /** Releases private dependency resources on the rendering owner thread. */
        @Override
        void close();
    }

    /**
     * Declares a monotonic revision maintained by the application for extra inputs.
     * Equal revisions promise equal callback inputs. Do not reset/reuse a revision
     * while cached records remain live. Automatic camera/time uniforms need no
     * revision bump, but a callback's own reads of camera/time do.
     * @param revision owner-thread supplier of the extra-input revision
     * @return policy; see the class example for registration and restoration
     */
    static TechniqueDrawCache byRevision(LongSupplier revision) {
        Objects.requireNonNull(revision, "revision");
        return (geometry, lights, manager) -> {
            long captured = revision.getAsLong();
            return new Snapshot() {
                @Override
                public boolean matches(Geometry current, LightList currentLights, RenderManager currentManager) {
                    return captured == revision.getAsLong();
                }

                @Override
                public long estimatedBytes() {
                    return 32;
                }

                @Override
                public void close() {
                    // This policy owns no native or external resources.
                }
            };
        };
    }
}
