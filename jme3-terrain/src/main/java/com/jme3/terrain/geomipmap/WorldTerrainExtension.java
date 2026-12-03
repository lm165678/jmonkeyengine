package com.jme3.terrain.geomipmap;

import com.jme3.app.state.AppState;
import com.jme3.app.state.AppStateManager;
import com.jme3.scene.world.WorldStreamingExtension;
import com.jme3.scene.world.WorldStreamingState;

/** Optional automatic world terrain service; ordinary terrain and lighting stay unchanged. */
public final class WorldTerrainExtension implements WorldStreamingExtension {
    @Override
    public AppState find(AppStateManager manager, WorldStreamingState streaming) {
        return manager.getState("world-terrain-" + streaming.getId(), WorldTerrainState.class);
    }

    @Override
    public AppState create(WorldStreamingState streaming) {
        return new WorldTerrainState(streaming);
    }
}
