package com.jme3.scene.plugins.sdf;

import com.jme3.app.Application;
import com.jme3.app.SimpleApplication;
import com.jme3.app.state.ProjectAppStateProvider;

/** Project startup for {@link SDFGIAppState}. Editor hosts own their preview lifecycle. */
public final class SDFGIProject implements ProjectAppStateProvider {
    @Override
    public void configure(Application app) {
        if (!(app instanceof SimpleApplication)
                || app.getStateManager().getState(SDFGIAppState.class) != null) {
            return;
        }
        SDFGISettings settings = SDFGISettings.load(app.getAssetManager());
        if (settings.isEnabled()) {
            app.getStateManager().attach(new SDFGIAppState(
                    ((SimpleApplication) app).getRootNode(), app.getViewPort(), settings));
        }
    }
}
