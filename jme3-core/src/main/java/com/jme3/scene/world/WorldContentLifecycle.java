package com.jme3.scene.world;

import java.io.IOException;

/**
 * Optional content preparation/readiness bridge for physics or other world services.
 * Preparation runs on a streaming worker with exclusive ownership of the detached
 * payload. It must not call a renderer, attach live scene nodes or mutate shared
 * cached assets. A failed prepare must release its own partial resources.
 * <p>activate/deactivate/isReady run on the application update thread. Activation
 * receives content under a detached staging parent with the runtime host's world
 * transform; it does not render or receive ordinary logical updates before readiness.
 * activate
 * may enqueue physics work; isReady remains false until that work is complete.
 * deactivate must undo even a partially completed activation, without blocking.
 * close runs exactly once on either worker or update thread after retirement and
 * must also handle a late cancelled preparation. Asynchronous service removal
 * must retain its own resources until its removal queue has completed.</p>
 * <pre>{@code
 * // 第一步：创建流送器，在 attach 前设置所需服务；默认不额外准备外部服务。
 * WorldStreamingState streaming = new WorldStreamingState(world);
 * streaming.setContentLifecycle((descriptor, detached) -> {
 *     // 第二步：此处为工作线程；默认空准备不代表已经生成物理碰撞。
 *     return WorldContentLifecycle.Prepared.EMPTY;
 * });
 * stateManager.attach(streaming);
 * // 第三步：游戏逻辑通过已就绪查询，避免将正在准备的区域当作可通行区域。
 * WorldContent ready = streaming.findActiveContent(objectId);
 * // 第四步：detach 自动取消、停用、释放；不能在已初始化时更换服务。
 * stateManager.detach(streaming);
 * }</pre>
 * The empty default preserves ordinary scene loading; it makes no physics or GPU
 * residency guarantee. Use a concrete physics service when collision readiness is
 * required. Custom lifecycle services cannot be combined with editor prepared-object
 * injection; the editor uses its existing physics preview and the empty lifecycle.
 */
@FunctionalInterface
public interface WorldContentLifecycle {
    WorldContentLifecycle NONE = (descriptor, content) -> Prepared.EMPTY;

    Prepared prepare(WorldObject descriptor, WorldContent detached) throws IOException;

    interface Prepared extends AutoCloseable {
        Prepared EMPTY = new Prepared() { };

        default void activate(WorldContent content) throws IOException {
        }

        default boolean isReady() throws IOException {
            return true;
        }

        default void deactivate() {
        }

        @Override
        default void close() {
        }
    }
}
