package com.jme3.app.state;

import com.jme3.app.Application;

/**
 * Startup hook for optional modules on the application's class path.
 * Providers run once after device creation, before user initialization or
 * the first AppState update. They must respect explicitly attached states.
 * Register implementations in META-INF/services/com.jme3.app.state.ProjectAppStateProvider.
 * <pre>{@code
 * // 第一步：检查项目配置和已显式挂载的状态。
 * AppStateManager manager = app.getStateManager();
 * if (enabled && manager.getState(MyState.class) == null) {
 *     // 第二步：注册可选功能，正常的 initialize 仍在第一帧执行。
 *     manager.attach(new MyState());
 * }
 * }</pre>
 */
public interface ProjectAppStateProvider {
    /** Configure this application on its render thread. */
    void configure(Application app);

    /**
     * Called on the render thread when a different world becomes active.
     * Never re-enable a state that the game explicitly disabled.
     */
    default void worldChanged(Application app, com.jme3.post.WorldSettings world) {
    }
}
