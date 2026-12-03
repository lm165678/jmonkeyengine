package com.jme3.scene.world;

import com.jme3.app.state.AppState;
import com.jme3.app.state.AppStateManager;

/** Optional module service, discovered once by an application's WorldServicesState. */
public interface WorldStreamingExtension {
    /** Finds an already attached or pending service, or returns null. */
    AppState find(AppStateManager manager, WorldStreamingState streaming);

    /** Creates a service on the scene thread without attaching it. */
    AppState create(WorldStreamingState streaming);
}
