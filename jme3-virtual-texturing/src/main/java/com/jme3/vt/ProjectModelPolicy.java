package com.jme3.vt;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.ModelKey;
import com.jme3.asset.ModelLoadPolicy;
import com.jme3.asset.TextureKey;
import com.jme3.material.MatParam;
import com.jme3.renderer.Caps;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.vt.StreamedModel.Deferred;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Load coarse images only inside a single J3O read. A load need never enter a viewport. */
final class ProjectModelPolicy implements ModelLoadPolicy {
    private final DesktopAssetManager assets;
    private final TextureCatalog catalog;
    private final Set<Caps> caps;
    private final Map<Spatial, Map<Texture, Deferred>> pending = new WeakHashMap<>();
    private boolean closed;

    ProjectModelPolicy(DesktopAssetManager assets, TextureCatalog catalog, Set<Caps> caps) {
        this.assets = assets;
        this.catalog = catalog;
        this.caps = caps;
    }

    @Override
    public Scope begin(ModelKey key) {
        if (!"j3o".equalsIgnoreCase(key.getExtension())) {
            return null;
        }
        return new Scope() {
            private final Set<Image> previews = Collections.newSetFromMap(new IdentityHashMap<>());

            @Override
            public Texture resolve(TextureKey key) {
                Texture texture = StreamedModel.preview(key, catalog, caps);
                if (texture != null) {
                    previews.add(texture.getImage());
                }
                return texture;
            }

            @Override
            public void loaded(Spatial scene) {
                if (previews.isEmpty()) {
                    return;
                }
                // J3O deserialization copies the image into its own texture instance.
                Map<Texture, Deferred> deferred = new IdentityHashMap<>();
                scene.depthFirstTraversal(spatial -> {
                    if (spatial instanceof Geometry) {
                        Geometry geometry = (Geometry) spatial;
                        if (geometry.getMaterial() != null) {
                            for (MatParam param : geometry.getMaterial().getParams()) {
                                if (param.getValue() instanceof Texture) {
                                    Texture texture = (Texture) param.getValue();
                                    if (previews.contains(texture.getImage())) {
                                        deferred.computeIfAbsent(texture, Deferred::new);
                                    }
                                }
                            }
                        }
                    }
                });
                synchronized (ProjectModelPolicy.this) {
                    if (!closed) {
                        pending.put(scene, deferred);
                        return;
                    }
                }
                deferred.values().forEach(ProjectModelPolicy.this::restore);
            }
        };
    }

    synchronized boolean hasPreview(Spatial model) {
        Map<Texture, Deferred> textures = pending.get(model);
        return textures != null && !textures.isEmpty();
    }

    // Only the render thread mutates a completed model. A shared texture stays
    // full-size if any sampler needs it for coverage, displacement or fallback.
    void checkBindings(Spatial model, VirtualTextures vt) {
        Map<Texture, Deferred> deferred;
        synchronized (this) {
            deferred = pending.get(model);
        }
        if (deferred == null || deferred.isEmpty()) {
            return;
        }
        Set<Texture> replaced = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Texture> ordinary = Collections.newSetFromMap(new IdentityHashMap<>());
        var replaces = vt.replacementCheck();
        model.depthFirstTraversal(spatial -> {
            if (spatial instanceof Geometry) {
                Geometry geometry = (Geometry) spatial;
                if (geometry.getMaterial() != null) {
                    for (MatParam param : geometry.getMaterial().getParams()) {
                        if (param.getValue() instanceof Texture) {
                            Texture texture = (Texture) param.getValue();
                            if (deferred.containsKey(texture)) {
                                if (replaces.test(geometry, param.getName())) {
                                    replaced.add(texture);
                                } else {
                                    ordinary.add(texture);
                                }
                            }
                        }
                    }
                }
            }
        });
        deferred.values().removeIf(slot -> {
            if (ordinary.contains(slot.texture) || !replaced.contains(slot.texture)) {
                restore(slot);
                return true;
            }
            slot.usePreview();
            return false;
        });
    }

    synchronized void restoreModel(Spatial scene) {
        Map<Texture, Deferred> deferred = pending.remove(scene);
        if (deferred != null) {
            deferred.values().forEach(this::restore);
        }
    }

    private void restore(Deferred slot) {
        slot.install(slot.load(assets));
    }

    void close() {
        assets.replaceModelLoadPolicy(this, null);
        synchronized (this) {
            closed = true;
            for (Map<Texture, Deferred> deferred : pending.values()) {
                deferred.values().forEach(this::restore);
            }
            pending.clear();
        }
    }
}
