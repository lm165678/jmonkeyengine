package com.jme3.scene.world;

import com.jme3.app.Application;
import com.jme3.app.state.BaseAppState;
import com.jme3.scene.Spatial;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Optional static distant tier coordinated with a detailed world streamer.
 * Both tiers keep separate bounded IO/residency budgets. A ready detailed payload
 * always suppresses its proxy before rendering; while detail services are pending,
 * a proxy can remain visible. Proxies never make gameplay/collision regions ready.
 * No proxy is invented for legacy descriptors. Bake static mesh proxies separately;
 * controls and lights are rejected rather than duplicated across distance tiers.
 * All configuration and queries belong to the application's update thread.
 * <pre>{@code
 * // 第一步：离线生成同世界/对象 ID 的静态代理，登记 withDistantAsset 引用。
 * WorldStreamingState near = new WorldStreamingState(world);
 * near.setContentLifecycle(physics); // 可选；近景服务完成后才会替换远景。
 * stateManager.attach(near);
 * // 第二步：近景先挂载，远景后挂载；默认远景半径 8 个单元。
 * WorldDistantState distant = new WorldDistantState(world, near);
 * distant.getStreaming().setResidencyBudget(256, 128L * 1024 * 1024, 1024 * 1024);
 * stateManager.attach(distant);
 * // 第三步：退出时先移除 distant，再移除 near；光照仍由原世界父级继承。
 * stateManager.detach(distant);
 * stateManager.detach(near);
 * }</pre>
 */
public final class WorldDistantState extends BaseAppState {
    private final WorldNode world;
    private final WorldStreamingState near;
    private final WorldNode view;
    private final WorldStreamingState distant;
    private WorldSpatialIndex index;
    private long revision = Long.MIN_VALUE;
    private long membership = Long.MIN_VALUE;
    private long centerX = Long.MIN_VALUE;
    private long centerZ = Long.MIN_VALUE;
    private int radius = 8;
    private Map<String, WorldObject> proxies = new LinkedHashMap<>();

    public WorldDistantState(WorldNode world, WorldStreamingState near) {
        this.world = Objects.requireNonNull(world, "world");
        this.near = Objects.requireNonNull(near, "near");
        if (!world.getWorldId().equals(near.getWorldId())) {
            throw new IllegalArgumentException("Detailed and distant streamers require the same world");
        }
        view = world.streamingView();
        distant = new WorldStreamingState(view, world);
        distant.setRadius(radius);
        distant.setResidencyBudget(256, 128L * 1024 * 1024, 1024 * 1024);
        distant.setContentLifecycle((object, content) -> {
            validateProxy(content);
            return WorldContentLifecycle.Prepared.EMPTY;
        });
    }

    /**
     * Returns the owned streamer for budgets/diagnostics only; do not attach it or
     * change its lifecycle/selection. It is attached automatically after this state.
     */
    public WorldStreamingState getStreaming() {
        return distant;
    }

    /** Sets camera-following proxy coverage, 0..16 cells; defaults to 8. */
    public void setRadius(int radius) {
        distant.setRadius(radius);
        this.radius = radius;
        revision = Long.MIN_VALUE;
    }

    private static void validateProxy(Spatial spatial) throws IOException {
        if (spatial.getNumControls() != 0 || spatial.getLocalLightList().size() != 0) {
            throw new IOException("Distant proxies must contain static visuals without controls or lights");
        }
        if (spatial instanceof com.jme3.scene.Node) {
            for (Spatial child : ((com.jme3.scene.Node) spatial).getChildren()) {
                validateProxy(child);
            }
        }
    }

    @Override
    protected void initialize(Application app) {
        if (!near.isInitialized()) {
            throw new IllegalStateException("Attach the detailed streamer before the distant tier");
        }
        app.getStateManager().attach(distant);
    }

    @Override
    protected void onEnable() {
        distant.setEnabled(near.isEnabled());
        revision = Long.MIN_VALUE;
    }

    @Override
    protected void onDisable() {
        distant.setEnabled(false);
    }

    @Override
    protected void cleanup(Application app) {
        app.getStateManager().detach(distant);
    }

    @Override
    public void update(float tpf) {
        boolean enabled = near.isInitialized() && near.isEnabled();
        distant.setEnabled(enabled);
        if (!enabled) {
            return;
        }
        boolean changed = revision != world.getRevision();
        if (changed) {
            index = new WorldSpatialIndex(world);
            revision = world.getRevision();
        }
        long x = index.cell(getApplication().getCamera().getLocation().x);
        long z = index.cell(getApplication().getCamera().getLocation().z);
        if (!changed && x == centerX && z == centerZ && membership == near.getMembershipRevision()) {
            return;
        }
        centerX = x;
        centerZ = z;
        membership = near.getMembershipRevision();
        // Query spatial metadata only when demand/readiness changes, never scan the full scene each frame.
        Set<WorldObject> candidates = index.around(x, z, radius + 2);
        Map<String, WorldObject> next = new LinkedHashMap<>();
        for (WorldObject object : candidates) {
            if (object.getDistantAsset() != null && near.findActiveContent(object.getId()) == null) {
                WorldObject old = proxies.get(object.getId());
                if (old != null && old.getAsset().equals(object.getDistantAsset())
                        && old.getMinX() == object.getMinX() && old.getMinZ() == object.getMinZ()
                        && old.getMaxX() == object.getMaxX() && old.getMaxZ() == object.getMaxZ()
                        && old.getEstimatedResidentBytes() == object.getDistantResidentBytes()) {
                    next.put(old.getId(), old);
                } else {
                    next.put(object.getId(), new WorldObject(object.getId(), object.getDistantAsset(),
                            object.getMinX(), object.getMinZ(), object.getMaxX(), object.getMaxZ(),
                            object.getDistantResidentBytes()));
                }
            }
        }
        ArrayList<WorldObject> replacements = new ArrayList<>();
        for (String id : proxies.keySet()) {
            if (!next.containsKey(id)) {
                view.removeObject(id);
            }
        }
        for (WorldObject object : next.values()) {
            if (!proxies.containsKey(object.getId())) {
                view.addObject(object);
            } else if (proxies.get(object.getId()) != object) {
                replacements.add(object);
            }
        }
        view.updateObjects(replacements);
        proxies = next;
    }
}
