package com.jme3.scene.world;

import com.jme3.app.Application;
import com.jme3.app.state.AppState;
import com.jme3.app.state.BaseAppState;
import com.jme3.scene.Node;
import com.jme3.scene.SceneChangeListener;
import com.jme3.scene.Spatial;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;

/**
 * Automatic services for attached WorldNode assets. SimpleApplication installs
 * this state by default. Loading an unattached J3O has no side effects; ordinary
 * scenes create no world services. Discovery is cached, never camera-driven.
 * Defaults: active 3x3, prefetch 5x5, retain 7x7, two workers/eight in-flight loads,
 * two activations/2ms soft budget and 512MiB estimated residency reservation.
 * Optional jme3-terrain supplies terrain coordination through ServiceLoader.
 * Explicit streaming states take precedence and keep their caller-owned lifecycle.
 * Queries and configuration belong to the application thread.
 * <pre>{@code
 * // 第一步：加载并挂入场景，下一帧自动创建流送和可用的地形服务。
 * WorldNode world = (WorldNode) assetManager.loadModel("Worlds/World.j3o");
 * rootNode.attachChild(world);
 * // 第二步：如需立即配置，查询会同步发现已挂入的世界。
 * WorldStreamingState streaming = getWorldServices().getStreaming(world);
 * streaming.setActivationBudget(2, 2_000_000);
 * streaming.setResidencyBudget(256, 512L * 1024 * 1024, 16L * 1024 * 1024);
 * // 第三步：查询可选模块，无需手动创建 WorldTerrainState。
 * // WorldTerrainState terrain = getWorldServices().getService(world, WorldTerrainState.class);
 * // 第四步：移除世界会释放自动服务；全局关闭/恢复自动发现如下。
 * world.removeFromParent();
 * getWorldServices().setEnabled(false);
 * getWorldServices().setEnabled(true);
 * }</pre>
 * LegacyApplication hosts may attach new WorldServicesState(root) explicitly.
 * SDK LegacyApplication keeps its own manual WorldEditSession and does not
 * install this state. No service or camera is serialized into the world entry.
 */
public final class WorldServicesState extends BaseAppState {
    private final Node root;
    private com.jme3.app.state.AppStateManager manager;
    private final Map<WorldNode, Services> worlds = new IdentityHashMap<>();
    private final List<WorldStreamingExtension> extensions = new ArrayList<>();
    private boolean dirty = true;
    private boolean extensionsLoaded;
    private final SceneChangeListener listener = (spatial, change) -> {
        if (change == SceneChangeListener.Change.ATTACHED || change == SceneChangeListener.Change.DETACHING) {
            for (Spatial ancestor = spatial; ancestor != null; ancestor = ancestor.getParent()) {
                if (ancestor instanceof WorldContent) {
                    return;
                }
            }
            dirty = true;
        }
    };

    public WorldServicesState(Node root) {
        this.root = java.util.Objects.requireNonNull(root, "root");
    }

    /** Host constructor supporting configuration during simpleInitApp, before the first update. */
    public WorldServicesState(Node root, com.jme3.app.state.AppStateManager manager) {
        this(root);
        this.manager = java.util.Objects.requireNonNull(manager, "manager");
    }

    /** Gets the attached world's service lazily, or null when unavailable/disabled. */
    public WorldStreamingState getStreaming(WorldNode world) {
        if (!isEnabled()) {
            return null;
        }
        dirty |= !isInitialized();
        refresh();
        Services services = worlds.get(world);
        return services == null ? null : services.streaming;
    }

    /** Gets a per-world optional service, or null when its module is unavailable. */
    public <T extends AppState> T getService(WorldNode world, Class<T> type) {
        if (!isEnabled()) {
            return null;
        }
        dirty |= !isInitialized();
        refresh();
        Services services = worlds.get(world);
        if (services != null) {
            if (type.isInstance(services.streaming)) {
                return type.cast(services.streaming);
            }
            for (AppState state : services.extensions) {
                if (type.isInstance(state)) {
                    return type.cast(state);
                }
            }
        }
        return null;
    }

    @Override
    protected void initialize(Application app) {
        manager = getStateManager();
        if (!isEnabled()) {
            worlds.values().forEach(this::release);
            worlds.clear();
        }
    }

    @Override
    protected void onEnable() {
        root.addSceneChangeListener(listener);
        dirty = true;
    }

    @Override
    public void update(float tpf) {
        refresh();
    }

    private void refresh() {
        if (manager == null || !isEnabled() || !dirty) {
            return;
        }
        if (!extensionsLoaded) {
            ServiceLoader.load(WorldStreamingExtension.class).forEach(extensions::add);
            extensionsLoaded = true;
        }
        dirty = false;
        Set<WorldNode> attached = Collections.newSetFromMap(new IdentityHashMap<>());
        discover(root, attached);
        for (WorldNode previous : new ArrayList<>(worlds.keySet())) {
            if (!attached.contains(previous)) {
                release(worlds.remove(previous));
            }
        }
        for (WorldNode world : attached) {
            if (worlds.containsKey(world)) {
                continue;
            }
            WorldStreamingState streaming = manager.getState(WorldStreamingState.idFor(world), WorldStreamingState.class);
            boolean owned = streaming == null;
            if (owned) {
                streaming = new WorldStreamingState(world);
                manager.attach(streaming);
            }
            Services services = new Services(streaming, owned);
            worlds.put(world, services);
            for (WorldStreamingExtension extension : extensions) {
                AppState service = extension.find(manager, streaming);
                if (service == null && owned) {
                        service = extension.create(streaming);
                        services.ownedExtensions.add(service);
                        manager.attach(service);
                }
                if (service != null) {
                    services.extensions.add(service);
                }
            }
        }
    }

    private static void discover(Spatial spatial, Set<WorldNode> result) {
        if (spatial instanceof WorldNode) {
            result.add((WorldNode) spatial);
        } else if (spatial instanceof Node) {
            for (Spatial child : ((Node) spatial).getChildren()) {
                discover(child, result);
            }
        }
    }

    private void release(Services services) {
        for (AppState service : services.ownedExtensions) {
            manager.detach(service);
        }
        if (services.owned) {
            manager.detach(services.streaming);
        }
    }

    @Override
    protected void onDisable() {
        root.removeSceneChangeListener(listener);
        worlds.values().forEach(this::release);
        worlds.clear();
        dirty = true;
    }

    @Override
    protected void cleanup(Application app) {
        extensions.clear();
    }

    private static final class Services {
        final WorldStreamingState streaming;
        final boolean owned;
        final List<AppState> extensions = new ArrayList<>();
        final List<AppState> ownedExtensions = new ArrayList<>();

        Services(WorldStreamingState streaming, boolean owned) {
            this.streaming = streaming;
            this.owned = owned;
        }
    }
}
