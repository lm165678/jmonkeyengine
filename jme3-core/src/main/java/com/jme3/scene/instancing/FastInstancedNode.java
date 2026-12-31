package com.jme3.scene.instancing;

import com.jme3.bounding.BoundingBox;
import com.jme3.bounding.BoundingSphere;
import com.jme3.bounding.BoundingVolume;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.material.Material;
import com.jme3.math.Ray;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.RayFluxMode;
import com.jme3.util.clone.Cloner;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.util.function.IntConsumer;

/**
 * One shared static mesh and material with editable local transforms. Each XZ
 * cell owns pages of 64 independent instances. One draw child exists by default.
 * {@link InstanceLightmaps} can partition the draw by atlas without renumbering
 * handles. A moved or reused ID leaves its stale tile and renders unbaked.
 * Leave that child attached. Edit instances on the scene thread before
 * geometric update, and save the node normally with BinaryExporter.
 * <p>
 * GPU Scene culls opaque indexed batches by page and then by instance. The
 * fallback builds a matrix cache on first use and tests whole cells only.
 * A cell crossing the frustum or distance boundary is submitted in full.
 * Edits invalidate only affected cells. Moving the layer rebuilds its cache.
 * This is a static ground-cover batch, with no per-instance controls, physics,
 * picking, object motion history or RayFlux voxelization. Camera motion still
 * applies. Shadow mode defaults to Receive. Distance defaults to inheritance.
 * <pre>{@code
 * // 第一步：准备支持 UseInstancing 的材质和共享网格，默认分块边长为 16。
 * FastInstancedNode grass = new FastInstancedNode("Grass", mesh, material);
 * grass.setDistanceCull(32f);
 * rootNode.attachChild(grass);
 * // 第二步：在场景线程按节点局部坐标编辑。移动到另一个分块仍使用原 ID。
 * int id = grass.addInstance(new Transform(new Vector3f(1, 0, 2)));
 * Transform saved = grass.getInstanceTransform(id, null);
 * grass.setInstanceTransform(id, new Transform(new Vector3f(24, 0, 2)));
 * // 第三步：删除不会移动其他实例。立即重新添加可恢复原槽位。
 * grass.removeInstance(id);
 * int restored = grass.addInstance(saved);
 * grass.setDistanceCull(-1f); // 恢复继承，0 表示关闭距离剔除。
 * }</pre>
 */
public final class FastInstancedNode extends Node {
    private Batch batch;
    InstanceLightmaps lightmaps;
    private transient Batch[] partitions;

    Batch sourceBatch() {
        return batch;
    }

    // Public IDs always address the authored storage. Local partition slots
    // are private and are populated in atlas order, never in camera order.
    void bindPages(InstanceLightmaps next, boolean stable) {
        if (stable && partitions != null) {
            for (int index = 0; index < next.pages.length; index++) {
                configure(partitions[index], next.pages[index], next.isEnabled());
            }
            lightmaps = next;
            showPartitions(next.isEnabled());
            return;
        }
        if (partitions != null) {
            for (Batch part : partitions) {
                detachChild(part);
            }
            partitions = null;
        }
        lightmaps = next;
        if (next == null) {
            attachChild(batch);
            return;
        }
        detachChild(batch);
        var used = new java.util.BitSet();
        var result = new java.util.ArrayList<Batch>();
        Transform transform = new Transform();
        for (InstanceLightmaps.Page page : next.pages) {
            Batch part = newPartition(page.mesh);
            for (int id : page.ids) {
                used.set(id);
                part.storage.add(getInstanceTransform(id, transform));
            }
            configure(part, page, next.isEnabled());
            result.add(part);
        }
        if (used.cardinality() != getInstanceCount()) {
            Batch rest = newPartition(batch.getMesh());
            rest.setMaterial(batch.getMaterial());
            for (int id = 0; id < getSlotCount(); id++) {
                if (!used.get(id) && hasInstance(id)) {
                    rest.storage.add(getInstanceTransform(id, transform));
                }
            }
            result.add(rest);
        }
        partitions = result.toArray(Batch[]::new);
        showPartitions(next.isEnabled());
    }

    // Keep the derived partitions for reactivation but render the original
    // authored storage whenever the lightmap preview is disabled.
    private void showPartitions(boolean enabled) {
        if (enabled) {
            detachChild(batch);
            for (Batch part : partitions) {
                if (part.getParent() == null) {
                    attachChild(part);
                }
            }
        } else {
            for (Batch part : partitions) {
                detachChild(part);
            }
            if (batch.getParent() == null) {
                attachChild(batch);
            }
        }
    }

    private Batch newPartition(Mesh mesh) {
        Batch part = new Batch();
        part.setName(batch.getName());
        part.setMesh(mesh);
        part.storage = new InstancePages(getCellSize());
        part.setShadowMode(batch.getLocalShadowMode());
        return part;
    }

    private void configure(Batch part, InstanceLightmaps.Page page, boolean enabled) {
        part.setLightmapPage(enabled ? page : null);
        part.setMaterial(page.material);
        part.fallback = null;
    }

    private void invalidateBakedSlot(int id) {
        if (lightmaps != null) {
            lightmaps = lightmaps.without(id);
            bindPages(lightmaps, false);
        }
    }

    /** For serialization. */
    protected FastInstancedNode() {
    }

    /** Creates a layer with 16-unit cells. The supplied material is cloned. */
    public FastInstancedNode(String name, Mesh mesh, Material material) {
        this(name, mesh, material, 16f);
    }

    /** Creates a layer with a fixed positive local XZ cell size. */
    public FastInstancedNode(String name, Mesh mesh, Material material, float cellSize) {
        super(name);
        if (mesh.getBound() == null || material.getMaterialDef().getMaterialParam("UseInstancing") == null) {
            throw new IllegalArgumentException("Expected a bounded mesh and an instancing material");
        }
        setRayFluxMode(RayFluxMode.Disabled);
        setShadowMode(RenderQueue.ShadowMode.Receive);
        setBatchHint(BatchHint.Never);
        batch = new Batch();
        batch.setName(name + " instances");
        batch.storage = new InstancePages(cellSize);
        batch.setMesh(mesh);
        Material shared = material.clone();
        shared.setBoolean("UseInstancing", true);
        batch.setMaterial(shared);
        attachChild(batch);
    }

    /** Adds a local transform and returns the most recently freed ID, or a new ID. */
    public int addInstance(Transform local) {
        int id = batch.storage.add(local);
        batch.changed();
        if (lightmaps != null) {
            bindPages(lightmaps, false);
        }
        return id;
    }

    /**
     * Removes a live ID. Removal in authored storage is constant time.
     * Baked layers also rebuild their affected partition layout. A reused
     * ID refers to a new instance with no inherited baked lighting.
     */
    public void removeInstance(int id) {
        batch.storage.remove(id);
        batch.changed();
        invalidateBakedSlot(id);
    }

    /** Replaces a live transform without changing its ID, including across cells. */
    public void setInstanceTransform(int id, Transform local) {
        batch.storage.change(id, local);
        batch.changed();
        invalidateBakedSlot(id);
    }

    /** Returns a copy in store (or a new transform when null). Invalid IDs throw. */
    public Transform getInstanceTransform(int id, Transform store) {
        return batch.storage.get(id, store == null ? new Transform() : store);
    }

    /** Tests whether an ID currently contains an instance. */
    public boolean hasInstance(int id) {
        return batch.storage.contains(id);
    }

    /** Returns the live count, excluding free slots. */
    public int getInstanceCount() {
        return batch.storage.count;
    }

    /** Changes on any slot edit. Use it to reject stale editor snapshots. */
    public long getInstanceRevision() {
        return batch.revision();
    }

    /** Exclusive upper bound for iterating IDs with hasInstance. */
    public int getSlotCount() {
        return batch.storage.limit;
    }

    /** Number of occupied spatial cells. */
    public int getCellCount() {
        return batch.storage.cells.size();
    }

    /** Side length of each square cell in local space. */
    public float getCellSize() {
        return batch.storage.size;
    }

    /**
     * Repartitions this layer on the scene thread. Changing the size costs one
     * pass over its slots and invalidates its draw caches. IDs, free-list order
     * and transforms are preserved. An unchanged size does nothing.
     * <pre>{@code
     * // 第一步：记录原边长。仅在用户确认时应用，避免拖动控件时重复重建。
     * float previous = grass.getCellSize();
     * grass.setCellSize(8f);
     * // 第二步：需要撤销时恢复原边长，下次绘制自动刷新该层。
     * grass.setCellSize(previous);
     * }</pre>
     * @param cellSize positive finite side of each local XZ cell (default 16)
     */
    public void setCellSize(float cellSize) {
        if (cellSize != getCellSize()) {
            batch.storage = batch.storage.repartition(cellSize);
            batch.fallback = null;
            batch.changed();
            if (lightmaps != null) {
                bindPages(lightmaps, false);
            }
        }
    }

    /**
     * Visits live IDs whose mesh-local pivot lies inside a world-space vertical
     * cylinder. Call on the scene thread. Selection uses page bounds and a lazy
     * reverse ID index, which costs one integer per lane after the first query.
     * Do not edit the layer from inside the visitor.
     * <pre>{@code
     * // 第一步：查询笔刷内的实例，默认以网格原点为锚点。
     * var ids = new java.util.ArrayList<Integer>();
     * grass.forEachInstanceInCylinder(new Vector3f(1, 0, 2), 3f, Vector3f.ZERO, ids::add);
     * // 第二步：查询完成后再修改。撤销删除时按相反次序添加以恢复原 ID。
     * for (int id : ids) {
     *     grass.removeInstance(id);
     * }
     * }</pre>
     * @param center world center (Y is ignored)
     * @param radius nonnegative horizontal world radius
     * @param pivot point in mesh space, usually Vector3f.ZERO
     * @param visitor receives each matching ID once in unspecified order
     */
    public void forEachInstanceInCylinder(Vector3f center, float radius, Vector3f pivot, IntConsumer visitor) {
        if (!Vector3f.isValidVector(center) || !Vector3f.isValidVector(pivot)
                || !Float.isFinite(radius) || radius < 0) {
            throw new IllegalArgumentException("Invalid instance query");
        }
        InstancePages data = batch.storage;
        Transform world = lightmaps == null ? batch.getWorldTransform() : getWorldTransform();
        float scale = InstancePages.largest(world.getScale());
        float extra = pivot.length() * data.maxScale;
        Vector3f point = new Vector3f();
        Transform local = new Transform();
        for (InstancePages.Page page : data.pages) {
            if (page.mask == 0) {
                continue;
            }
            // A query may follow an edit before the next geometric update.
            if (page.version <= batch.boundsRevision) {
                point.set(page.data[0], page.data[1], page.data[2]);
                world.transformVector(point, point);
                double reach = radius + (page.data[3] + extra) * scale;
                if (horizontalDistanceSquared(point, center) > reach * reach) {
                    continue;
                }
            }
            for (long bits = page.mask; bits != 0; bits &= bits - 1) {
                int lane = Long.numberOfTrailingZeros(bits);
                InstancePages.decode(page.data, InstancePages.HEADER + lane * InstancePages.STRIDE, local);
                local.transformVector(pivot, point);
                world.transformVector(point, point);
                if (horizontalDistanceSquared(point, center) <= (double) radius * radius) {
                    visitor.accept(data.idAt(page.index * InstancePages.WIDTH + lane));
                }
            }
        }
    }

    /**
     * Visits candidates for an explicit picking ray on the scene thread. Tests
     * page and instance spheres, including the layer's distance cutoff. The
     * visitor performs the mesh test. No work is scheduled between queries.
     * The first match builds the same reverse ID index as the brush. Do not
     * mutate the layer during the visit. Mesh deformation is not evaluated.
     * <pre>{@code
     * // 第一步：由视口点击位置生成单位方向射线，限制到前景遮挡物。
     * Vector3f near = cam.getWorldCoordinates(pointer, 0f);
     * Ray ray = new Ray(near, cam.getWorldCoordinates(pointer, .5f).subtractLocal(near).normalizeLocal());
     * ray.setLimit(cam.getFrustumFar());
     * // 第二步：仅查询选中层，使用候选 ID 读取变换并进行网格检测。
     * java.util.List<Integer> candidates = new java.util.ArrayList<>();
     * grass.forEachInstanceAlongRay(ray, cam.getLocation(), candidates::add);
     * }</pre>
     * @param ray world ray with normalized direction and nonnegative limit
     * @param eye world camera position for distance culling
     * @param visitor receives potentially hit live slots in unspecified order
     */
    public void forEachInstanceAlongRay(Ray ray, Vector3f eye, IntConsumer visitor) {
        InstancePages data = batch.storage;
        Transform world = lightmaps == null ? batch.getWorldTransform() : getWorldTransform();
        float scale = InstancePages.largest(world.getScale());
        float cutoff = lightmaps == null ? batch.getDistanceCull() : getDistanceCull();
        float radius = batch.radiusOfMesh();
        Vector3f point = new Vector3f();
        for (InstancePages.Page page : data.pages) {
            if (page.mask == 0) {
                continue;
            }
            float[] values = page.data;
            if (page.version <= batch.boundsRevision && radius == batch.modelRadius) {
                point.set(values[0], values[1], values[2]);
                world.transformVector(point, point);
                if (!intersects(ray, eye, cutoff, point, values[3] * scale)) {
                    continue;
                }
            }
            for (long bits = page.mask; bits != 0; bits &= bits - 1) {
                int lane = Long.numberOfTrailingZeros(bits);
                int offset = InstancePages.HEADER + lane * InstancePages.STRIDE;
                point.set(values[offset], values[offset + 1], values[offset + 2]);
                world.transformVector(point, point);
                float extent = Math.max(Math.abs(values[offset + 7]),
                        Math.max(Math.abs(values[offset + 8]), Math.abs(values[offset + 9])));
                if (intersects(ray, eye, cutoff, point, radius * scale * extent)) {
                    visitor.accept(data.idAt(page.index * InstancePages.WIDTH + lane));
                }
            }
        }
    }

    private static boolean intersects(Ray ray, Vector3f eye, float cutoff, Vector3f point, float radius) {
        float reach = cutoff + radius;
        if (cutoff > 0 && point.distanceSquared(eye) > reach * reach) {
            return false;
        }
        Vector3f direction = ray.getDirection();
        point.subtractLocal(ray.getOrigin());
        float along = Math.min(ray.getLimit(), Math.max(0f, direction.dot(point)));
        float x = point.x - along * direction.x;
        float y = point.y - along * direction.y;
        float z = point.z - along * direction.z;
        return x * x + y * y + z * z <= radius * radius;
    }

    private static double horizontalDistanceSquared(Vector3f a, Vector3f b) {
        double x = a.x - b.x;
        double z = a.z - b.z;
        return x * x + z * z;
    }

    @Override
    public void cloneFields(Cloner cloner, Object original) {
        super.cloneFields(cloner, original);
        batch = cloner.clone(batch);
        if (lightmaps != null) {
            partitions = cloner.clone(partitions);
            lightmaps = cloner.clone(lightmaps);
            for (int j = 0; j < lightmaps.pages.length; j++) {
                partitions[j].setLightmapPage(lightmaps.isEnabled() ? lightmaps.pages[j] : null);
            }
        }
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        // Derived pages are reconstructed from the source snapshot and layout.
        var saved = children;
        try {
            if (lightmaps != null && lightmaps.isEnabled()) {
                children = new com.jme3.util.SafeArrayList<>(com.jme3.scene.Spatial.class, saved);
                for (Batch part : partitions) {
                    children.remove(part);
                }
                children.add(batch);
            }
            super.write(exporter);
            exporter.getCapsule(this).write(lightmaps, "instanceLightmaps", null);
        } finally {
            children = saved;
        }
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        super.read(importer);
        for (var child : getChildren()) {
            if (child instanceof Batch) {
                batch = (Batch) child;
                InstanceLightmaps loaded = (InstanceLightmaps) importer.getCapsule(this)
                        .readSavable("instanceLightmaps", null);
                if (loaded != null) {
                    for (InstanceLightmaps.Page page : loaded.pages) {
                        page.bind(loaded.isEnabled());
                    }
                    bindPages(loaded, false);
                }
                return;
            }
        }
        throw new IOException("Missing fast instance batch");
    }

    /** Internal draw child. Applications edit its parent, never the page layout. */
    public static final class Batch extends InstancedGeometry {
        public static final int PAGE_WORDS = InstancePages.WORDS;
        private InstancePages storage;
        private long boundsRevision = -1;
        private float modelRadius;
        private int visible;
        private transient Camera camera;
        private transient FastCellDraws fallback;

        /** For serialization. */
        public Batch() {
            setRayFluxMode(RayFluxMode.Disabled);
        }

        private void changed() {
            if ((refreshFlags & RF_BOUND) == 0) {
                setBoundRefresh();
            }
        }

        @Override
        public int getNumInstances() {
            return storage == null ? 0 : storage.count;
        }

        @Override
        public int getNumVisibleInstances() {
            return visible;
        }

        /** Revision of the packed source, shared by independent GPU Scene views. */
        public long revision() {
            return storage.revision;
        }

        /** Returns the GPU page count, including any vacated pages. */
        public int pageCount() {
            return storage.pages.size();
        }

        /** Last version that modified this page. */
        public long pageRevision(int index) {
            return storage.pages.get(index).version;
        }

        /** Writes a local bounding sphere followed by 64 TRS records for GPU Scene. */
        public void writePage(int index, FloatBuffer dest) {
            dest.put(storage.pages.get(index).data);
        }

        /** Writes baked UV rectangles in physical page order for GPU compaction. */
        public void writeLightmapRects(int[] metadata, int offset) {
            for (InstancePages.Page page : storage.pages) {
                for (long bits = page.mask; bits != 0; bits &= bits - 1) {
                    int address = page.index * InstancePages.WIDTH + Long.numberOfTrailingZeros(bits);
                    int index = storage.idAt(address);
                    lightmapPage.writeRect(lightmapPage.tileAt(index), metadata, offset + address * 4);
                }
            }
        }

        /** Mesh sphere about the local origin, before instance and parent scales. */
        public float modelRadius() {
            return modelRadius;
        }

        /** Conservative upper bound on visible instances for each indirect LOD. */
        public int capacity(float distance) {
            Vector3f scale = getWorldScale();
            float min = Math.min(Math.abs(scale.x), Math.abs(scale.z));
            if (min == 0f || distance <= 0f) {
                return storage.count;
            }
            double radius = distance + modelRadius * storage.maxScale * InstancePages.largest(scale);
            double across = Math.ceil(2.0 * radius / (min * storage.size)) + 2;
            return (int) Math.min(storage.count, across * across * storage.maxPopulation);
        }

        private float radiusOfMesh() {
            BoundingVolume model = getMesh().getBound();
            return model.getCenter().length() + (model instanceof BoundingBox
                    ? ((BoundingBox) model).getExtent(null).length() : ((BoundingSphere) model).getRadius());
        }

        @Override
        protected void updateWorldBound() {
            refreshFlags &= ~RF_BOUND;
            float radius = radiusOfMesh();
            BoundingBox bounds = null;
            BoundingSphere sphere = new BoundingSphere();
            for (InstancePages.Page page : storage.pages) {
                if (page.mask == 0) {
                    page.data[3] = -1f;
                    continue;
                }
                if (page.version > boundsRevision || radius != modelRadius) {
                    boundPage(page, radius);
                }
                float[] data = page.data;
                sphere.getCenter().set(data[0], data[1], data[2]);
                sphere.setRadius(data[3]);
                if (bounds == null) {
                    bounds = new BoundingBox(sphere.getCenter(), data[3], data[3], data[3]);
                } else {
                    bounds.mergeLocal(sphere);
                }
            }
            boundsRevision = storage.revision;
            modelRadius = radius;
            worldBound = bounds == null ? new BoundingBox(getWorldTranslation(), 0, 0, 0)
                    : bounds.transform(getWorldTransform(), worldBound);
        }

        private static void boundPage(InstancePages.Page page, float radius) {
            float[] d = page.data;
            float x = Float.POSITIVE_INFINITY;
            float y = x;
            float z = x;
            float u = -x;
            float v = -y;
            float w = -z;
            for (long bits = page.mask; bits != 0; bits &= bits - 1) {
                int i = 4 + 10 * Long.numberOfTrailingZeros(bits);
                float r = radius * Math.max(Math.abs(d[i + 7]), Math.max(Math.abs(d[i + 8]), Math.abs(d[i + 9])));
                x = Math.min(x, d[i] - r);
                y = Math.min(y, d[i + 1] - r);
                z = Math.min(z, d[i + 2] - r);
                u = Math.max(u, d[i] + r);
                v = Math.max(v, d[i + 1] + r);
                w = Math.max(w, d[i + 2] + r);
            }
            d[0] = (x + u) * .5f;
            d[1] = (y + v) * .5f;
            d[2] = (z + w) * .5f;
            d[3] = .5f * (float) Math.sqrt((u - x) * (u - x) + (v - y) * (v - y) + (w - z) * (w - z));
        }

        @Override
        public boolean checkCulling(Camera cam) {
            camera = cam;
            return !isEmpty() && super.checkCulling(cam);
        }

        @Override
        public void prepareForDraw() {
            updateInstances(camera);
        }

        @Override
        public void updateInstances(Camera cam) {
            if (fallback == null) {
                fallback = new FastCellDraws();
            }
            visible = fallback.prepare(this, storage, cam);
        }

        @Override
        public void cloneFields(Cloner cloner, Object original) {
            super.cloneFields(cloner, original);
            camera = null;
            fallback = null;
            boundsRevision = -1;
            try {
                storage = InstancePages.restore(storage.size, storage.snapshot(), storage.holes());
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void write(JmeExporter exporter) throws IOException {
            super.write(exporter);
            var out = exporter.getCapsule(this);
            out.write(storage.size, "cellSize", 16f);
            out.write(storage.snapshot(), "transforms", null);
            out.write(storage.holes(), "freeIds", null);
        }

        @Override
        public void read(JmeImporter importer) throws IOException {
            super.read(importer);
            var in = importer.getCapsule(this);
            storage = InstancePages.restore(in.readFloat("cellSize", 16f),
                    in.readFloatArray("transforms", null), in.readIntArray("freeIds", null));
            boundsRevision = -1;
        }
    }
}
