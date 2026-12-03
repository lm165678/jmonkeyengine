package com.jme3.scene.world;

import com.jme3.asset.AssetManager;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;

/**
 * Copy-on-write world storage. Completed payloads are published by replacing the entry last.
 * Failed saves leave the previous entry and its generation intact. Older generations are
 * deliberately retained until an explicit asset cleanup, never removed during streaming.
 * Call with a detached snapshot on a worker, and publish the returned entry on the scene thread.
 * <pre>{@code
 * // 第一步：在场景线程复制入口及要保存的内容，停止修改这些快照。
 * WorldNode snapshot = (WorldNode) world.clone();
 * Map<String, WorldContent> changed = new HashMap<>();
 * changed.put(content.getObjectId(), (WorldContent) content.clone());
 * // 第二步：工作线程写新一代数据，最后原子替换入口。
 * WorldFileStore store = new WorldFileStore(assetManager, assetRoot);
 * WorldNode saved = store.commit("Worlds/Test.j3o", snapshot, changed);
 * // 第三步：场景线程发布新引用；保存期间的新编辑继续保留为未保存状态。
 * world.acceptSaved(snapshot, saved);
 * // 若平台不支持 ATOMIC_MOVE，保存失败并保留旧文件，不静默降级覆盖。
 * }</pre>
 */
public final class WorldFileStore {
    private final AssetManager assets;
    private final Path root;

    public WorldFileStore(AssetManager assets, Path assetRoot) throws IOException {
        this.assets = Objects.requireNonNull(assets, "assets");
        root = assetRoot.toRealPath();
    }

    public WorldNode commit(String entryKey, WorldNode snapshot, Map<String, WorldContent> changed) throws IOException {
        return commitChanges(entryKey, snapshot, changed.entrySet());
    }


    /**
     * Commits a bounded, lazily produced sequence of detached payloads on the calling worker.
     * The iterator may wait for scene-thread captures, but must throw on cancellation or
     * capture failure before reporting its end. Only a successfully exhausted sequence
     * publishes the entry. The caller owns and may release each payload after the next
     * iterator request; this store does not retain serialized payloads.
     * <pre>{@code
     * // 第一步：在场景线程生成入口快照，并把独立内容快照放入有界队列。
     * // 第二步：工作线程消费队列，等待期间不阻塞渲染线程。
     * WorldNode saved = store.commitStreaming("Worlds/Main.j3o", entrySnapshot, captures);
     * // 第三步：成功后回场景线程调用 world.acceptSaved(entrySnapshot, saved)。
     * // 捕获失败必须让迭代器抛出异常；不可把失败误报为空序列。
     * }</pre>
     * @param entryKey project-relative world entry
     * @param snapshot detached immutable index including the captured bounds
     * @param changed worker-consumed payload sequence, no duplicates
     * @return committed entry
     * @throws IOException if publication or payload storage fails
     */
    public WorldNode commitStreaming(String entryKey, WorldNode snapshot,
            Iterable<Map.Entry<String, WorldContent>> changed) throws IOException {
        try {
            return commitChanges(entryKey, snapshot, Objects.requireNonNull(changed, "changed"));
        } catch (java.io.UncheckedIOException failure) {
            throw failure.getCause();
        }
    }

    /**
     * Creates a new world one detached payload at a time. Large NxN plans need
     * only their descriptor index and one generated scene in memory. The generator
     * runs synchronously on the calling worker; it must not access a live scene or
     * renderer. Failure publishes no entry. Existing worlds use commit instead.
     * <pre>{@code
     * // 第一步：登记全部区域/对象的稳定 ID 和包围范围，不创建所有网格。
     * WorldNode plan = new WorldNode("World", 1024);
     * plan.addObject(new WorldObject("tile-0-0", "pending/tile-0-0.j3o", 0, 0, 1024, 1024));
     * // 第二步：工作线程逐个生成和保存；不会同时保留 NxN 个大网格。
     * WorldNode saved = store.create("Worlds/World.j3o", plan, descriptor -> {
     *     WorldContent content = new WorldContent(plan.getWorldId(), descriptor.getId());
     *     content.attachChild(createDetachedTile(descriptor));
     *     return content;
     * });
     * // 第三步：成功后仅打开 saved 入口；编辑器再手动加载所选区域。
     * }</pre>
     * @param entryKey new project-relative J3O entry
     * @param plan detached index with storage version zero
     * @param generator one payload per descriptor, called once in plan order
     * @return committed entry referencing the generated payload files
     * @throws IOException if storage or generation fails
     */
    public WorldNode create(String entryKey, WorldNode plan, ContentGenerator generator) throws IOException {
        Objects.requireNonNull(generator, "generator");
        if (plan.getStorageVersion() != 0 || Files.exists(path(entryKey))) {
            throw new IOException("World creation requires a new entry");
        }
        Iterable<Map.Entry<String, WorldContent>> changes = () -> new Iterator<Map.Entry<String, WorldContent>>() {
            private final Iterator<WorldObject> objects = plan.getObjects().iterator();

            @Override
            public boolean hasNext() {
                return objects.hasNext();
            }

            @Override
            public Map.Entry<String, WorldContent> next() {
                WorldObject object = objects.next();
                try {
                    return new AbstractMap.SimpleImmutableEntry<>(object.getId(), generator.create(object));
                } catch (IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            }
        };
        try {
            return commitChanges(entryKey, plan, changes);
        } catch (java.io.UncheckedIOException failure) {
            throw failure.getCause();
        }
    }

    /** Worker-only detached content factory; see create for the complete lifecycle example. */
    @FunctionalInterface
    public interface ContentGenerator {
        WorldContent create(WorldObject descriptor) throws IOException;
    }

    private WorldNode commitChanges(String entryKey, WorldNode snapshot,
            Iterable<Map.Entry<String, WorldContent>> changed) throws IOException {
        Path entry = path(entryKey);
        Files.createDirectories(entry.getParent());
        Path lockPath = entry.resolveSibling(entry.getFileName() + ".world-lock");
        try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock lock = channel.tryLock()) {
            if (lock == null) {
                throw new IOException("World is being saved by another process");
            }
            if (Files.exists(entry)) {
                BinaryImporter importer = new BinaryImporter();
                importer.setFailOnReadError(true);
                importer.setAssetManager(assets);
                Object existing = importer.load(entry.toFile());
                if (!(existing instanceof WorldNode)
                        || !((WorldNode) existing).getWorldId().equals(snapshot.getWorldId())
                        || ((WorldNode) existing).getStorageVersion() != snapshot.getStorageVersion()) {
                    throw new IOException("World changed on disk; reload before saving");
                }
            } else if (snapshot.getStorageVersion() != 0) {
                throw new IOException("Previously saved world entry is missing");
            }
            WorldNode saved = (WorldNode) snapshot.clone();
            Map<String, WorldObject> descriptors = new HashMap<>();
            for (WorldObject object : saved.getObjects()) {
                descriptors.put(object.getId(), object);
            }
            Path data = entry.resolveSibling(entry.getFileName() + ".world-data");
            path(root.relativize(data.resolve("generations/check.j3o")).toString().replace('\\', '/'));
            Path generation = data.resolve("generations").resolve(UUID.randomUUID().toString());
            Files.createDirectories(generation);
            // Each object is written once, independently of how many cells index it.
            Set<String> written = new HashSet<>();
            Map<String, WorldObject> replacements = new HashMap<>();
            for (Map.Entry<String, WorldContent> change : changed) {
                if (!descriptors.containsKey(change.getKey()) || change.getValue() == null
                        || !written.add(change.getKey()) || !change.getKey().equals(change.getValue().getObjectId())
                        || !snapshot.getWorldId().equals(change.getValue().getWorldId())) {
                    throw new IOException("Invalid world content change: " + change.getKey());
                }
                Path target = generation.resolve(UUID.randomUUID().toString() + ".j3o");
                writeAtomic(target, change.getValue());
                WorldObject old = descriptors.get(change.getKey());
                replacements.put(old.getId(), new WorldObject(old.getId(), root.relativize(target).toString().replace('\\', '/'),
                        old.getMinX(), old.getMinZ(), old.getMaxX(), old.getMaxZ(), old.getEstimatedResidentBytes()));
            }
            saved.replaceStorageReferences(replacements);
            saved.advanceStorageVersion();
            writeAtomic(entry, saved);
            return saved;
        } catch (OverlappingFileLockException busy) {
            throw new IOException("World is already being saved", busy);
        }
    }

    private Path path(String key) throws IOException {
        if (key == null || key.contains("\\") || key.contains(":") || key.startsWith("/")) {
            throw new IOException("Invalid world entry key");
        }
        Path path = root.resolve(key).normalize();
        if (!path.startsWith(root) || !path.toString().endsWith(".j3o")) {
            throw new IOException("World entry must stay within its asset root");
        }
        for (Path parent = path; parent != null && !parent.equals(root); parent = parent.getParent()) {
            if (Files.isSymbolicLink(parent)) {
                throw new IOException("World storage cannot traverse symbolic links");
            }
        }
        return path;
    }

    private static void writeAtomic(Path target, com.jme3.export.Savable value) throws IOException {
        Path temporary = Files.createTempFile(target.getParent(), ".world-save-", ".tmp");
        try {
            new BinaryExporter().save(value, temporary.toFile());
            try (FileChannel output = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                output.force(true);
            }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
