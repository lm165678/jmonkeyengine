package com.jme3.scene.plugins.sdf;

import com.jme3.app.Application;
import com.jme3.app.SimpleApplication;
import com.jme3.app.state.ProjectAppStateProvider;

/**
 * Project startup for {@link SDFGIAppState}. The selected WorldSettings can
 * opt a scene in even when the project is off. Explicitly attached states and
 * editor previews retain control of their viewport.
 */
public final class SDFGIProject implements ProjectAppStateProvider {
    @Override
    public void configure(Application app) {
        if (!(app instanceof SimpleApplication)
                || app.getStateManager().getState(SDFGIAppState.class) != null) {
            return;
        }
        SimpleApplication game = (SimpleApplication) app;
        SDFGISettings project = SDFGISettings.load(app.getAssetManager());
        SDFGIAppState automatic = new SDFGIAppState(game.getRootNode(), app.getViewPort(), project);
        if (project.isEnabled()) {
            app.getStateManager().attach(automatic);
        }
        game.getSceneServices().setSdfGiOverrideHandler(overrides -> {
            SDFGIAppState current = app.getStateManager().getState(SDFGIAppState.class);
            if (current != automatic && (current != null || automatic.needsAutomaticState())) {
                // The application supplied a state or detached the automatic one.
                return;
            }
            automatic.applySceneOverrides(overrides);
            if (current == null && automatic.isEnabled()) {
                app.getStateManager().attach(automatic);
            } else if (current == automatic && !automatic.needsAutomaticState()) {
                app.getStateManager().detach(automatic);
            }
        });
    }
}
