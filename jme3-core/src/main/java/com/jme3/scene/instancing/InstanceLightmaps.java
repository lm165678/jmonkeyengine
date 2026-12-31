package com.jme3.scene.instancing;

import com.jme3.export.*;
import com.jme3.material.Material;
import com.jme3.scene.*;
import com.jme3.texture.Texture2D;
import com.jme3.util.clone.Cloner;
import com.jme3.util.clone.JmeCloneable;
import java.io.IOException;
import java.util.Arrays;
import java.util.IdentityHashMap;

/**
 * One baked layout per instance owner. The atlas is shared by a render batch.
 * No instance attribute or per-frame material update is required. The scene
 * thread publishes a complete layout only after all tiles have succeeded.
 * <pre>{@code
 * // 第一步：保存旧布局，收集静态实例的独立烘焙结果。
 * InstanceLightmaps old = InstanceLightmaps.get(plants);
 * InstanceLightmapBuilder bake = new InstanceLightmapBuilder(plants, 2048);
 * bake.add(source, uvMesh, indirect, null);
 * // 第二步：成功后一次发布。取消时只丢弃 builder。
 * InstanceLightmaps pages = bake.build();
 * InstanceLightmaps.install(plants, pages);
 * // 第三步：临时停用再恢复，保留分组。撤销时恢复旧布局，null 表示清除。
 * InstanceLightmaps.setEnabled(plants, false);
 * InstanceLightmaps.setEnabled(plants, true);
 * InstanceLightmaps.install(plants, old);
 * }</pre>
 * Playback defaults to enabled. Keep the source transforms fixed after baking.
 * Fast layers retain their original public IDs independently of the draw order.
 */
public final class InstanceLightmaps implements Savable, JmeCloneable {
    Page[] pages;
    private boolean enabled = true;
    private transient IdentityHashMap<Geometry, Integer> indices;
    private transient IdentityHashMap<Geometry, Page> groups;

    /** For the binary importer. */
    public InstanceLightmaps() {
    }

    InstanceLightmaps(Page[] pages) {
        this.pages = pages;
    }

    /** Returns the layout for an instance owner, or null for an unbaked spatial. */
    public static InstanceLightmaps get(Spatial owner) {
        if (owner instanceof FastInstancedNode) {
            return ((FastInstancedNode) owner).lightmaps;
        }
        return owner instanceof InstancedNode ? ((InstancedNode) owner).lightmaps : null;
    }

    /** Number of atlas groups, independent of pass count and GPU LOD. */
    public int size() {
        return pages.length;
    }

    /** Whether the baked pages are currently sampled. */
    public boolean isEnabled() {
        return enabled;
    }

    /** Rebinds whole batches on the scene thread. A disabled layout keeps its partition. */
    public static void setEnabled(Node owner, boolean enabled) {
        InstanceLightmaps layout = get(owner);
        if (layout != null && layout.enabled != enabled) {
            layout.enabled = enabled;
            layout.bind(owner, layout);
        }
    }

    /** Installs a finished bake or restores an earlier snapshot on the scene thread. See class example. */
    public static void install(Node owner, InstanceLightmaps next) {
        InstanceLightmaps old = get(owner);
        if (old == next) {
            return;
        }
        if (next != null) {
            next.validate(owner);
            if (old != null) {
                next.enabled = old.enabled;
            }
            next.bind(owner, old);
        } else if (owner instanceof FastInstancedNode) {
            ((FastInstancedNode) owner).bindPages(null, false);
        } else if (owner instanceof InstancedNode) {
            InstancedNode node = (InstancedNode) owner;
            node.lightmaps = null;
            old.restoreSources(node, null);
        }
    }

    InstanceLightmaps without(int id) {
        var remaining = new java.util.ArrayList<Page>();
        for (Page page : pages) {
            Page changed = page.without(id);
            if (changed != null) {
                remaining.add(changed);
            }
        }
        if (remaining.isEmpty()) {
            return null;
        }
        InstanceLightmaps result = new InstanceLightmaps(remaining.toArray(Page[]::new));
        result.enabled = enabled;
        return result;
    }

    private void validate(Node owner) {
        for (Page page : pages) {
            if (owner instanceof FastInstancedNode) {
                FastInstancedNode fast = (FastInstancedNode) owner;
                if (page.ids == null || page.source != fast.sourceBatch().getMesh()
                        || fast.getMobility() != Mobility.Static) {
                    throw new IllegalArgumentException("Wrong fast instance layer");
                }
                for (int id : page.ids) {
                    if (!fast.hasInstance(id)) {
                        throw new IllegalArgumentException("Removed instance " + id);
                    }
                }
            } else if (owner instanceof InstancedNode && page.sources != null) {
                InstancedNode node = (InstancedNode) owner;
                for (Geometry g : page.sources) {
                    if (node.getInstanceBatch(g) == null || g.getMobility() != Mobility.Static) {
                        throw new IllegalArgumentException("Expected a grouped static receiver");
                    }
                }
            } else {
                throw new IllegalArgumentException("Wrong instance owner");
            }
        }
    }

    private void index() {
        indices = new IdentityHashMap<>();
        groups = new IdentityHashMap<>();
        for (Page page : pages) {
            for (int i = 0; i < page.sources.length; i++) {
                indices.put(page.sources[i], i);
                groups.put(page.sources[i], page);
            }
        }
    }

    private void restoreSources(InstancedNode node, InstanceLightmaps next) {
        for (Page page : pages) {
            for (Geometry g : page.sources) {
                if (node.getInstanceBatch(g) != null && (next == null || !next.indices.containsKey(g))) {
                    g.setMaterial(page.original);
                    if (g.getMesh() != page.source) {
                        g.setMesh(page.source);
                    }
                }
            }
        }
    }

    private boolean samePartition(InstanceLightmaps old) {
        if (old == null || pages.length != old.pages.length) {
            return false;
        }
        for (int i = 0; i < pages.length; i++) {
            Page a = pages[i];
            Page b = old.pages[i];
            if (a.mesh != b.mesh || !Arrays.equals(a.sources, b.sources) || !Arrays.equals(a.ids, b.ids)
                    || !Arrays.equals(a.slots, b.slots) || a.columns != b.columns || a.rows != b.rows) {
                return false;
            }
        }
        return true;
    }

    private void bind(Node owner, InstanceLightmaps old) {
        boolean stable = samePartition(old);
        for (Page page : pages) {
            page.bind(enabled);
        }
        if (owner instanceof FastInstancedNode) {
            ((FastInstancedNode) owner).bindPages(this, stable);
            return;
        }
        InstancedNode node = (InstancedNode) owner;
        index();
        if (old != null && !stable) {
            old.restoreSources(node, this);
        }
        node.lightmaps = this;
        for (Page page : pages) {
            InstancedGeometry batch = node.getInstanceBatch(page.sources[0]);
            if (!stable || batch.getNumInstances() != page.sources.length
                    || !node.replaceInstanceMaterial(batch, page.material)) {
                for (Geometry g : page.sources) {
                    if (g.getMesh() != page.mesh) {
                        g.setMesh(page.mesh);
                    }
                    g.setMaterial(page.material);
                }
            }
            for (Geometry g : page.sources) {
                InstancedGeometry target = node.getInstanceBatch(g);
                target.setMobility(Mobility.Static);
                target.setLightmapPage(enabled ? page : null);
            }
        }
    }

    void reconnect(InstancedNode owner) {
        index();
        for (Page page : pages) {
            for (Geometry source : page.sources) {
                InstancedGeometry group = owner.getInstanceBatch(source);
                page.material = group.getMaterial();
                group.setMobility(Mobility.Static);
                group.setLightmapPage(enabled ? page : null);
            }
        }
    }

    Page find(Geometry source) {
        return groups == null ? null : groups.get(source);
    }

    InstanceLightmaps detach(Geometry source) {
        Page removed = find(source);
        if (removed == null) {
            return this;
        }
        var retained = new java.util.ArrayList<Page>();
        for (Page page : pages) {
            if (page != removed) {
                retained.add(page);
            } else if (page.sources.length > 1) {
                retained.add(page.excluding(indices.get(source)));
            }
        }
        if (retained.isEmpty()) {
            return null;
        }
        InstanceLightmaps layout = new InstanceLightmaps(retained.toArray(Page[]::new));
        layout.enabled = enabled;
        layout.index();
        return layout;
    }

    int slot(Geometry source) {
        return groups.get(source).tileAt(indices.get(source));
    }

    @Override
    public Object jmeClone() {
        return new InstanceLightmaps();
    }

    @Override
    public void cloneFields(Cloner cloner, Object original) {
        InstanceLightmaps from = (InstanceLightmaps) original;
        enabled = from.enabled;
        pages = cloner.clone(from.pages);
    }

    @Override
    public void write(JmeExporter ex) throws IOException {
        OutputCapsule out = ex.getCapsule(this);
        out.write(pages, "pages", null);
        out.write(enabled, "enabled", true);
    }

    @Override
    public void read(JmeImporter im) throws IOException {
        InputCapsule in = im.getCapsule(this);
        Savable[] list = in.readSavableArray("pages", null);
        pages = Arrays.copyOf(list, list.length, Page[].class);
        enabled = in.readBoolean("enabled", true);
    }

    /** Serialized once per atlas. Tiles are addressed in bake order, never in visibility order. */
    public static final class Page implements Savable, JmeCloneable {
        Geometry[] sources;
        int[] ids;
        int[] slots;

        int tileAt(int index) {
            return slots == null ? index : slots[index];
        }

        private Page without(int id) {
            int removed = -1;
            for (int i = 0; i < ids.length; i++) {
                if (ids[i] == id) {
                    removed = i;
                    break;
                }
            }
            if (removed < 0) {
                return this;
            }
            if (ids.length == 1) {
                return null;
            }
            return excluding(removed);
        }

        private Page excluding(int removed) {
            Page result = new Page();
            result.original = original;
            result.material = material;
            result.source = source;
            result.mesh = mesh;
            result.atlas = atlas;
            result.directional = directional;
            result.sky = sky;
            result.columns = columns;
            result.rows = rows;
            result.tile = tile;
            int length = (ids == null ? sources.length : ids.length) - 1;
            if (ids == null) {
                result.sources = new Geometry[length];
            } else {
                result.ids = new int[length];
            }
            result.slots = new int[length];
            for (int j = 0; j < length; j++) {
                int from = j < removed ? j : j + 1;
                if (ids == null) {
                    result.sources[j] = sources[from];
                } else {
                    result.ids[j] = ids[from];
                }
                result.slots[j] = tileAt(from);
            }
            return result;
        }

        Mesh source;
        Mesh mesh;
        Material original;
        Material material;
        Texture2D atlas;
        Texture2D directional;
        boolean sky;
        int columns;
        int rows;
        int tile;

        void bind(boolean enabled) {
            material = original.clone();
            material.setKey(null);
            if (enabled) {
                material.setBoolean("UseInstanceLightmap", true);
                material.setTexture("GiStaticLightmap", atlas);
                material.setFloat("GiLightmapAtlasInset", sky ? .5f / atlas.getImage().getHeight() : 0f);
                if (directional != null) {
                    material.setTexture("GiDirectionalLightmap", directional);
                }
            }
        }

        void writeRect(int index, int[] metadata, int offset) {
            float w = 1f / columns;
            float h = 1f / rows;
            metadata[offset] = Float.floatToIntBits((index % columns + .5f / tile) * w);
            metadata[offset + 1] = Float.floatToIntBits((index / columns + .5f / tile) * h);
            metadata[offset + 2] = Float.floatToIntBits((1f - 1f / tile) * h);
            metadata[offset + 3] = Float.floatToIntBits((1f - 1f / tile) * w);
        }

        void pack(int index, float[] data) {
            pack(index, data, 0);
        }

        void pack(int index, float[] data, int offset) {
            float w = 1f / columns;
            float h = 1f / rows;
            // Include half a texel at both ends to isolate bilinear samples.
            data[offset + 3] = (index % columns + .5f / tile) * w;
            data[offset + 7] = (index / columns + .5f / tile) * h;
            data[offset + 11] = (1f - 1f / tile) * h;
            data[offset + 15] = (1f - 1f / tile) * w;
        }

        @Override
        public Object jmeClone() {
            return new Page();
        }

        @Override
        public void cloneFields(Cloner cloner, Object originalPage) {
            Page from = (Page) originalPage;
            sources = cloner.clone(from.sources);
            ids = cloner.clone(from.ids);
            slots = cloner.clone(from.slots);
            original = cloner.clone(from.original);
            material = cloner.clone(from.material);
            source = cloner.clone(from.source);
            mesh = cloner.clone(from.mesh);
            atlas = from.atlas;
            directional = from.directional;
            sky = from.sky;
            columns = from.columns;
            rows = from.rows;
            tile = from.tile;
        }

        @Override
        public void write(JmeExporter ex) throws IOException {
            OutputCapsule out = ex.getCapsule(this);
            out.write(sources, "sources", null);
            out.write(ids, "ids", null);
            out.write(slots, "slots", null);
            out.write(source, "source", null);
            out.write(mesh, "mesh", null);
            out.write(original, "original", null);
            out.write(atlas, "atlas", null);
            out.write(directional, "directional", null);
            out.write(sky, "sky", false);
            out.write(columns, "columns", 1);
            out.write(rows, "rows", 1);
            out.write(tile, "tile", 0);
        }

        @Override
        public void read(JmeImporter im) throws IOException {
            InputCapsule in = im.getCapsule(this);
            Savable[] list = in.readSavableArray("sources", null);
            sources = list == null ? null : Arrays.copyOf(list, list.length, Geometry[].class);
            ids = in.readIntArray("ids", null);
            slots = in.readIntArray("slots", null);
            source = (Mesh) in.readSavable("source", null);
            mesh = (Mesh) in.readSavable("mesh", null);
            original = (Material) in.readSavable("original", null);
            atlas = (Texture2D) in.readSavable("atlas", null);
            directional = (Texture2D) in.readSavable("directional", null);
            sky = in.readBoolean("sky", false);
            columns = in.readInt("columns", 1);
            rows = in.readInt("rows", 1);
            tile = in.readInt("tile", 0);
            if (tile < 2 || columns < 1 || rows < 1 || (ids == null) == (sources == null)
                    || atlas == null || mesh == null || original == null
                    || (ids == null ? sources.length : ids.length) > (long) columns * rows) {
                throw new IOException("Invalid instance lightmap atlas");
            }
            if (slots != null) {
                if (slots.length != (ids != null ? ids.length : sources.length)) {
                    throw new IOException("Incorrect instance slot count");
                }
                for (int slot : slots) {
                    if (slot < 0 || slot >= (long) columns * rows) {
                        throw new IOException("Invalid instance lightmap slot");
                    }
                }
            }
        }
    }
}
