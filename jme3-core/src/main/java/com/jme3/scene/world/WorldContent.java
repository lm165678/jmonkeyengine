package com.jme3.scene.world;

import com.jme3.asset.*;
import com.jme3.export.*;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.scene.Node;
import com.jme3.scene.Geometry;
import com.jme3.material.Material;
import com.jme3.texture.Texture;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.nio.ByteBuffer;

/**
 * World-owned scene payload. Direct import is deliberately rejected before loading children.
 * This is an ownership/lifecycle guard, not a security boundary for untrusted J3O files.
 * Mutable terrain weight images are copied on the loading worker; editing a live
 * payload cannot change the asset cache's image for a previous saved generation.
 * Only private .j3o.world-data weight keys are evicted after copying. Shared base,
 * normal, lightmap and other ordinary asset caches retain their normal behavior.
 * <pre>{@code
 * // 第一步：在世界编辑上下文创建内容，保留模型、灯光和组件的常规场景结构。
 * WorldContent content = new WorldContent(world.getWorldId(), "house-1");
 * content.attachChild(model);
 * // 第二步：写入独立 J3O，并在 WorldNode 登记其资产路径和包围范围。
 * BinaryExporter.getInstance().save(content, outputFile);
 * // 第三步：工作线程只用受控加载接口读取未挂载内容；激活由场景线程处理。
 * WorldContent loaded = WorldContent.load(assetManager, assetKey, world.getWorldId(), "house-1");
 * // 普通 loadModel/编辑器不能独立打开该数据；普通共享模型仍正常加载。
 * }</pre>
 */
public final class WorldContent extends Node {
    private static final ThreadLocal<LoadContext> OWNER = new ThreadLocal<>();
    private String worldId;
    private String objectId;

    public WorldContent() {
        // BinaryImporter tolerates read failures. Reject before it can register a
        // partially read instance in its cyclic-reference table.
        LoadContext context = OWNER.get();
        if (context == null) {
            throw new IllegalStateException("WORLD_INTERNAL: Open the owning world to access this J3O");
        }
        if (context.constructed) {
            context.invalid = true;
            throw new IllegalStateException("WORLD_INTERNAL: Nested world payloads are not supported");
        }
        context.constructed = true;
    }

    public WorldContent(String worldId, String objectId) {
        super(objectId);
        this.worldId = Objects.requireNonNull(worldId, "worldId");
        this.objectId = Objects.requireNonNull(objectId, "objectId");
    }

    public String getWorldId() {
        return worldId;
    }
    public String getObjectId() {
        return objectId;
    }

    static void rejectNestedEntry() throws IOException {
        LoadContext context = OWNER.get();
        if (context != null) {
            context.invalid = true;
            throw new IOException("WORLD_INTERNAL: A private payload cannot contain a world entry");
        }
    }

    /** Loads a fresh detached payload without caching private content or opening an editor. */
    public static WorldContent load(AssetManager assets, String key, String worldId, String objectId) throws IOException {
        AssetInfo info = assets.locateAsset(new AssetKey<>(key));
        if (info == null) {
            throw new IOException("Missing world content: " + key);
        }
        LoadContext previous = OWNER.get();
        LoadContext context = new LoadContext(Objects.requireNonNull(worldId, "worldId"), objectId);
        OWNER.set(context);
        try (InputStream stream = info.openStream()) {
            BinaryImporter importer = new BinaryImporter();
            importer.setFailOnReadError(true);
            importer.setClassFilter(name -> !name.equals(WorldNode.class.getName()));
            importer.setAssetManager(assets);
            Savable value = importer.load(stream);
            if (context.invalid) {
                throw new IOException("Incomplete or cross-owned world payload: " + key);
            }
            if (!(value instanceof WorldContent)) {
                throw new IOException("Expected world-owned content: " + key);
            }
            WorldContent content = (WorldContent) value;
            if (!worldId.equals(content.worldId) || !objectId.equals(content.objectId)) {
                throw new IOException("World content identity mismatch: " + key);
            }
            boolean[] nested = {false};
            content.depthFirstTraversal(child -> {
                if (child != content && (child instanceof WorldContent || child instanceof WorldNode)) {
                    nested[0] = true;
                }
            });
            if (nested[0]) {
                throw new IOException("World payload contains another world or private payload: " + key);
            }
            isolateTerrainWeights(content, assets);
            return content;
        } finally {
            if (previous == null) {
                OWNER.remove();
            } else {
                OWNER.set(previous);
            }
        }
    }

    private static void isolateTerrainWeights(WorldContent content, AssetManager assets) {
        Set<Material> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<Texture, Texture> copies = new IdentityHashMap<>();
        Set<AssetKey<?>> privateKeys = new HashSet<>();
        content.depthFirstTraversal(spatial -> {
            if (!(spatial instanceof Geometry)) {
                return;
            }
            Material material = ((Geometry) spatial).getMaterial();
            if (material == null || !visited.add(material)) {
                return;
            }
            String definition = material.getMaterialDef().getAssetName();
            if (definition == null || !(definition.endsWith("/PBRTerrain.j3md")
                    || definition.endsWith("/AdvancedPBRTerrain.j3md") || definition.endsWith("/TerrainLighting.j3md"))) {
                return;
            }
            for (String parameter : new String[]{"AlphaMap", "AlphaMap_1", "AlphaMap_2"}) {
                Texture source = (Texture) material.getParamValue(parameter);
                if (source == null || source.getImage() == null) {
                    continue;
                }
                Texture texture = copies.get(source);
                if (texture == null) {
                    texture = source.clone();
                    Image image = source.getImage().clone();
                    image.setColorSpace(com.jme3.texture.image.ColorSpace.Linear);
                    for (int layer = 0; layer < source.getImage().getData().size(); layer++) {
                        ByteBuffer original = source.getImage().getData(layer);
                        if (original != null) {
                            ByteBuffer view = original.duplicate();
                            view.position(0);
                            ByteBuffer pixels = BufferUtils.createByteBuffer(view.remaining());
                            pixels.put(view);
                            pixels.flip();
                            image.setData(layer, pixels);
                        }
                    }
                    texture.setImage(image);
                    copies.put(source, texture);
                    if (source.getKey() != null && source.getKey().getName().replace('\\', '/')
                            .toLowerCase(java.util.Locale.ROOT).contains(".j3o.world-data/")) {
                        privateKeys.add(source.getKey());
                    }
                }
                material.setTexture(parameter, texture);
            }
        });
        for (AssetKey<?> key : privateKeys) {
            assets.deleteFromCache(key);
        }
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        super.write(exporter);
        OutputCapsule out = exporter.getCapsule(this);
        out.write(worldId, "ownerWorld", null);
        out.write(objectId, "objectId", null);
        out.write(1, "contentVersion", 0);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        InputCapsule in = importer.getCapsule(this);
        worldId = in.readString("ownerWorld", null);
        objectId = in.readString("objectId", null);
        LoadContext context = OWNER.get();
        if (context == null || !worldIdEquals(context.world) || !Objects.equals(objectId, context.object)) {
            if (context != null) {
                context.invalid = true;
            }
            throw new IOException("WORLD_INTERNAL: Open the owning world to access this J3O");
        }
        if (objectId == null || in.readInt("contentVersion", 0) != 1) {
            throw new IOException("Invalid world content version or identity");
        }
        super.read(importer);
    }

    private boolean worldIdEquals(String expected) {
        return worldId != null && worldId.equals(expected);
    }

    private static final class LoadContext {
        final String world;
        final String object;
        boolean constructed;
        boolean invalid;

        LoadContext(String world, String object) {
            this.world = world;
            this.object = object;
        }
    }
}
