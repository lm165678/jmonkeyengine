package com.jme3.renderer.fog;

import com.jme3.scene.Node;
import com.jme3.scene.SceneChangeListener;
import com.jme3.scene.Spatial;
import com.jme3.scene.control.FogVolume;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** Tracks local volume controls without scanning the whole scene on camera or transform changes. */
final class FogVolumeCatalog implements AutoCloseable {
    private final List<Spatial> scenes = new ArrayList<>();
    private final List<Spatial> sceneRoots = new ArrayList<>();
    private final Set<Spatial> observedRoots = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<FogVolume> volumes = new ArrayList<>();
    private final Set<FogVolume> unique = Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean dirty = true;

    private final SceneChangeListener listener = (spatial, change) -> {
        if (change == SceneChangeListener.Change.ATTACHED || change == SceneChangeListener.Change.DETACHING
                || change == SceneChangeListener.Change.RENDERING) {
            dirty = true;
        }
    };

    List<FogVolume> refresh(List<Spatial> attachedScenes) {
        if (!matches(attachedScenes)) {
            detachRoots();
            for (Spatial scene : attachedScenes) {
                scenes.add(scene);
                Spatial root = rootOf(scene);
                sceneRoots.add(root);
                if (observedRoots.add(root)) {
                    root.addSceneChangeListener(listener);
                }
            }
            dirty = true;
        }
        if (dirty) {
            volumes.clear();
            for (Spatial scene : scenes) {
                index(scene);
            }
            unique.clear();
            dirty = false;
        }
        return volumes;
    }

    private boolean matches(List<Spatial> attachedScenes) {
        if (attachedScenes.size() != scenes.size()) {
            return false;
        }
        for (int i = 0; i < attachedScenes.size(); i++) {
            Spatial scene = attachedScenes.get(i);
            if (scene != scenes.get(i) || rootOf(scene) != sceneRoots.get(i)) {
                return false;
            }
        }
        return true;
    }

    private static Spatial rootOf(Spatial scene) {
        Spatial root = scene;
        while (root.getParent() != null) {
            root = root.getParent();
        }
        return root;
    }

    private void index(Spatial spatial) {
        if (spatial.getCullHint() == Spatial.CullHint.Always) {
            return;
        }
        for (int i = 0; i < spatial.getNumControls(); i++) {
            if (spatial.getControl(i) instanceof FogVolume) {
                FogVolume fog = (FogVolume) spatial.getControl(i);
                if (unique.add(fog)) {
                    volumes.add(fog);
                }
            }
        }
        if (spatial instanceof Node) {
            for (Spatial child : ((Node) spatial).getChildren()) {
                index(child);
            }
        }
    }

    private void detachRoots() {
        for (Spatial root : observedRoots) {
            root.removeSceneChangeListener(listener);
        }
        observedRoots.clear();
        scenes.clear();
        sceneRoots.clear();
    }

    @Override
    public void close() {
        detachRoots();
        volumes.clear();
        dirty = true;
    }
}
