package com.jme3.terrain.geomipmap;

import com.jme3.app.Application;
import com.jme3.app.state.BaseAppState;
import com.jme3.math.Quaternion;
import com.jme3.scene.Node;
import com.jme3.scene.SceneChangeListener;
import com.jme3.scene.Spatial;
import com.jme3.scene.world.WorldStreamingState;
import com.jme3.terrain.geomipmap.lodcalc.DistanceLodCalculator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Joint LOD and neighbour registration for independently streamed terrain tiles.
 * TerrainGrid is unnecessary. Tiles must share axis alignment, dimensions, sample
 * spacing and patch size, and have unique names (patch updates use names as keys).
 * Heights on shared boundaries must already match; this service never changes heights.
 * Add/remove and neighbour changes wait for the previous LOD worker to complete.
 * Registration lives on the nonpersistent runtime root, not in authored payloads.
 * <pre>{@code
 * // 第一步：挂载世界流送状态；地块资产不要保存相机或独立 TerrainLodControl。
 * WorldStreamingState streaming = new WorldStreamingState(world);
 * stateManager.attach(streaming);
 * // 第二步：注册共享地形 LOD；默认使用当前应用相机及 2.7 的距离倍率。
 * WorldTerrainState terrain = new WorldTerrainState(streaming);
 * stateManager.attach(terrain);
 * // 第三步：编辑高度后强制重算；共享边缘需由同一笔刷事务共同更新。
 * terrain.forceUpdate();
 * // 第四步：离开世界先移除此服务，再移除 streaming。
 * stateManager.detach(terrain);
 * stateManager.detach(streaming);
 * }</pre>
 */
public final class WorldTerrainState extends BaseAppState {
    private final WorldStreamingState streaming;
    private CoordinatedLod lod;
    private boolean dirty = true;
    private String problem;
    private boolean normalsDirty = true;
    private TerrainEdgeNormals.Prepared edgeTopology;
    private long edgeGeneration = Long.MIN_VALUE;
    private long edgeTopologyBuilds;
    private final Map<TerrainQuad, Spatial.CullHint> hidden = new IdentityHashMap<>();
    private final SceneChangeListener listener = (spatial, change) -> {
        if (change == SceneChangeListener.Change.ATTACHED || change == SceneChangeListener.Change.DETACHING
                || change == SceneChangeListener.Change.TRANSFORM && (spatial instanceof TerrainQuad
                    || spatial instanceof com.jme3.scene.world.WorldContent)) {
            dirty = true;
            normalsDirty = true;
        } else if ((spatial instanceof TerrainPatch || spatial instanceof TerrainQuad)
                && change == SceneChangeListener.Change.BOUNDS) {
            normalsDirty = true;
        }
    };

    public WorldTerrainState(WorldStreamingState streaming) {
        super("world-terrain-" + streaming.getId());
        this.streaming = java.util.Objects.requireNonNull(streaming, "streaming");
    }

    /** Scene-thread edit notification; preserves a pending request while the LOD worker is busy. */
    public void forceUpdate() {
        if (lod != null) {
            lod.forceUpdate();
            normalsDirty = true;
        }
    }

    /** @return the last tile-layout problem, or null; unsupported layouts stay at full detail */
    public String getProblem() {
        return problem;
    }

    /** @return derived boundary topology builds; repeated height edits reuse the current topology */
    public long getEdgeTopologyBuildCount() {
        return edgeTopologyBuilds;
    }

    /** @return registered terrain tiles, not the number of streaming cells */
    public int getTerrainCount() {
        return lod == null ? 0 : lod.current.size();
    }

    @Override
    protected void initialize(Application application) {
        lod = new CoordinatedLod(application);
    }

    @Override
    protected void onEnable() {
        if (lod.stopped) {
            lod = new CoordinatedLod(getApplication());
        }
        streaming.getRuntimeRoot().addSceneChangeListener(listener);
        streaming.getRuntimeRoot().addControl(lod);
        dirty = true;
    }

    @Override
    protected void onDisable() {
        streaming.getRuntimeRoot().removeSceneChangeListener(listener);
        restoreVisibility();
        edgeTopology = null;
        edgeGeneration = Long.MIN_VALUE;
        lod.stop();
    }

    @Override
    protected void cleanup(Application application) {
        streaming.getRuntimeRoot().removeSceneChangeListener(listener);
        restoreVisibility();
        lod.stop();
    }

    @Override
    public void update(float tpf) {
        if (!dirty) {
            return;
        }
        dirty = false;
        Node runtime = streaming.getRuntimeRoot();
        Spatial scene = runtime;
        while (scene.getParent() != null) {
            scene = scene.getParent();
        }
        scene.updateGeometricState();
        List<TerrainQuad> tiles = new ArrayList<>();
        collect(runtime, tiles);
        try {
            Neighbours neighbours = new Neighbours(tiles);
            for (TerrainQuad tile : tiles) {
                if (!lod.current.contains(tile) && !hidden.containsKey(tile)) {
                    hidden.put(tile, tile.getLocalCullHint());
                    tile.setCullHint(Spatial.CullHint.Always);
                }
            }
            lod.replace(tiles, neighbours);
            problem = null;
        } catch (IllegalArgumentException unsupported) {
            problem = unsupported.getMessage();
            lod.replace(Collections.emptyList(), new Neighbours(Collections.emptyList()));
            restoreVisibility();
        }
    }

    @Override
    public void render(com.jme3.renderer.RenderManager manager) {
        if (lod.pending != null || lod.appliedGeneration < lod.currentGeneration) {
            return;
        }
        if (normalsDirty) {
            try {
                if (edgeTopology == null || edgeGeneration != lod.currentGeneration) {
                    edgeTopology = TerrainEdgeNormals.prepare(lod.current);
                    edgeGeneration = lod.currentGeneration;
                    edgeTopologyBuilds++;
                }
                edgeTopology.apply();
                normalsDirty = false;
            } catch (IllegalArgumentException invalidEdges) {
                problem = invalidEdges.getMessage();
                return;
            }
        }
        restoreVisibility();
    }

    private void restoreVisibility() {
        for (Map.Entry<TerrainQuad, Spatial.CullHint> entry : hidden.entrySet()) {
            if (entry.getKey().getLocalCullHint() == Spatial.CullHint.Always) {
                entry.getKey().setCullHint(entry.getValue());
            }
        }
        hidden.clear();
    }

    private static void collect(Spatial spatial, List<TerrainQuad> result) {
        if (spatial instanceof TerrainQuad) {
            result.add((TerrainQuad) spatial);
        } else if (spatial instanceof Node) {
            for (Spatial child : ((Node) spatial).getChildren()) {
                collect(child, result);
            }
        }
    }

    private static final class CoordinatedLod extends MultiTerrainLodControl {
        private static final Map<TerrainQuad, java.lang.ref.WeakReference<CoordinatedLod>> OWNERS = new java.util.WeakHashMap<>();
        private final Application application;
        private List<TerrainQuad> current = Collections.emptyList();
        private List<TerrainQuad> pending;
        private Neighbours neighbours;
        private Neighbours appliedNeighbours;
        private volatile boolean stopped;
        private long requestedGeneration;
        private long currentGeneration;
        private long scheduledGeneration;
        private long appliedGeneration;

        CoordinatedLod(Application application) {
            super(application.getCamera());
            this.application = application;
            setUseRenderCamera(false);
        }

        void replace(List<TerrainQuad> tiles, Neighbours neighbours) {
            pending = new ArrayList<>(tiles);
            requestedGeneration++;
            this.neighbours = neighbours;
            forceUpdate();
        }

        @Override
        protected void controlUpdate(float tpf) {
            // The base class clears forceUpdate before its busy check. Retain
            // registration requests and cached neighbour links until the job ends.
            if (indexer != null && !indexer.isDone()) {
                return;
            }
            if (pending != null) {
                synchronized (OWNERS) {
                    for (TerrainQuad tile : pending) {
                        java.lang.ref.WeakReference<CoordinatedLod> reference = OWNERS.get(tile);
                        CoordinatedLod owner = reference == null ? null : reference.get();
                        if (owner != null && owner != this && (!owner.stopped
                                || owner.indexer != null && !owner.indexer.isDone())) {
                            return;
                        }
                    }
                }
                if (!pending.isEmpty()) {
                    setLodCalculator(new DistanceLodCalculator(pending.get(0).getPatchSize(), 2.7f));
                }
            }
            boolean completed = indexer != null && indexer.isDone();
            long completedGeneration = scheduledGeneration;
            super.controlUpdate(tpf);
            if (completed) {
                appliedGeneration = completedGeneration;
            }
        }

        @Override
        protected void prepareTerrain() {
            if (pending != null) {
                Set<TerrainQuad> next = Collections.newSetFromMap(new IdentityHashMap<>());
                next.addAll(pending);
                Set<TerrainQuad> previous = Collections.newSetFromMap(new IdentityHashMap<>());
                previous.addAll(current);
                for (TerrainQuad tile : current) {
                    if (!next.contains(tile)) {
                        removeTerrain(tile);
                        release(tile);
                    }
                }
                current = pending;
                currentGeneration = requestedGeneration;
                pending = null;
                appliedNeighbours = neighbours;
                for (TerrainQuad tile : current) {
                    if (!previous.contains(tile)) {
                        addTerrain(tile);
                    }
                    synchronized (OWNERS) {
                        OWNERS.put(tile, new java.lang.ref.WeakReference<>(this));
                    }
                    tile.setNeighbourFinder(neighbours);
                    tile.recalculateAllNormals();
                }
            }
            super.prepareTerrain();
        }

        @Override
        protected UpdateLOD createLodUpdateTask(final List<com.jme3.math.Vector3f> locations,
                final com.jme3.terrain.geomipmap.lodcalc.LodCalculator calculator) {
            scheduledGeneration = currentGeneration;
            return new UpdateMultiLOD(locations, calculator) {
                @Override
                public HashMap<String, UpdatedTerrainPatch> call() throws Exception {
                    try {
                        return super.call();
                    } finally {
                        lodCalcRunning.set(false);
                    }
                }
            };
        }

        void stop() {
            if (stopped) {
                return;
            }
            stopped = true;
            Spatial host = getSpatial();
            if (host != null) {
                host.removeControl(this);
            }
            // Do not clear a neighbour graph while a worker is reading it.
            // The tiny retirement task owns the old references until completion.
            java.util.concurrent.Future<?> retiring = indexer;
            Runnable release = () -> {
                for (TerrainQuad tile : current) {
                    release(tile);
                }
                current = Collections.emptyList();
                pending = null;
            };
            if (retiring == null || retiring.isDone()) {
                release.run();
            } else {
                Thread retirement = new Thread(() -> {
                    try {
                        retiring.get();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    } catch (java.util.concurrent.ExecutionException failed) {
                        // Release still runs after a failed LOD job.
                    }
                    application.enqueue(release);
                }, "jME-terrain-lod-retirement");
                retirement.setDaemon(true);
                retirement.start();
            }
        }

        private void release(TerrainQuad tile) {
            synchronized (OWNERS) {
                java.lang.ref.WeakReference<CoordinatedLod> reference = OWNERS.get(tile);
                if (reference != null && reference.get() == this) {
                    OWNERS.remove(tile);
                    if (tile.neighbourFinder == appliedNeighbours) {
                        tile.setNeighbourFinder(null);
                        restoreFullDetail(tile);
                    }
                }
            }
        }

        private static void restoreFullDetail(TerrainQuad tile) {
            tile.depthFirstTraversal(spatial -> {
                if (spatial instanceof TerrainPatch) {
                    TerrainPatch patch = (TerrainPatch) spatial;
                    UpdatedTerrainPatch change = new UpdatedTerrainPatch(patch, 0);
                    change.setPreviousLod(patch.getLod());
                    change.setFixEdges(true);
                    HashMap<String, UpdatedTerrainPatch> changes = new HashMap<>();
                    changes.put(patch.getName(), change);
                    patch.reIndexGeometry(changes, false);
                    change.updateAll();
                }
            });
        }
    }

    static final class Neighbours implements NeighbourFinder {
        private final Map<TerrainQuad, Cell> locations = new IdentityHashMap<>();
        private final Map<Cell, TerrainQuad> tiles = new HashMap<>();

        Neighbours(List<TerrainQuad> sources) {
            if (sources.isEmpty()) {
                return;
            }
            TerrainQuad first = sources.get(0);
            float spanX = (first.getTerrainSize() - 1) * first.getWorldScale().x;
            float spanZ = (first.getTerrainSize() - 1) * first.getWorldScale().z;
            Set<String> patchNames = new HashSet<>();
            for (TerrainQuad tile : sources) {
                if (!tile.getWorldRotation().equals(Quaternion.IDENTITY) || spanX <= 0 || spanZ <= 0
                        || tile.getTerrainSize() != first.getTerrainSize() || tile.getPatchSize() != first.getPatchSize()
                        || !tile.getWorldScale().equals(first.getWorldScale()) || tile.getControl(TerrainLodControl.class) != null) {
                    throw new IllegalArgumentException("Streamed terrain tiles require uniform dimensions and one shared LOD service");
                }
                double x = (tile.getWorldTranslation().x - first.getWorldTranslation().x) / spanX;
                double z = (tile.getWorldTranslation().z - first.getWorldTranslation().z) / spanZ;
                if (Math.abs(x - Math.rint(x)) > .0001 || Math.abs(z - Math.rint(z)) > .0001) {
                    throw new IllegalArgumentException("Streamed terrain tiles must align to the same sample grid");
                }
                Cell key = new Cell(Math.round(x), Math.round(z));
                if (tiles.put(key, tile) != null) {
                    throw new IllegalArgumentException("Overlapping terrain tiles");
                }
                tile.depthFirstTraversal(spatial -> {
                    if (spatial instanceof TerrainPatch && !patchNames.add(spatial.getName())) {
                        throw new IllegalArgumentException("Streamed terrain patch names must be unique");
                    }
                });
                locations.put(tile, key);
            }
        }

        private TerrainQuad neighbour(TerrainQuad center, long x, long z) {
            Cell key = locations.get(center);
            return key == null ? null : tiles.get(new Cell(key.x + x, key.z + z));
        }

        @Override
        public TerrainQuad getRightQuad(TerrainQuad center) {
            return neighbour(center, 1, 0);
        }

        @Override
        public TerrainQuad getLeftQuad(TerrainQuad center) {
            return neighbour(center, -1, 0);
        }

        @Override
        public TerrainQuad getTopQuad(TerrainQuad center) {
            return neighbour(center, 0, -1);
        }

        @Override
        public TerrainQuad getDownQuad(TerrainQuad center) {
            return neighbour(center, 0, 1);
        }
    }

    private static final class Cell {
        final long x;
        final long z;

        Cell(long x, long z) {
            this.x = x;
            this.z = z;
        }

        @Override
        public int hashCode() {
            return Long.hashCode(x) * 31 + Long.hashCode(z);
        }

        @Override
        public boolean equals(Object value) {
            if (!(value instanceof Cell)) {
                return false;
            }
            Cell cell = (Cell) value;
            return cell.x == x && cell.z == z;
        }
    }
}
