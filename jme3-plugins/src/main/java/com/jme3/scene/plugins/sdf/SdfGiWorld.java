package com.jme3.scene.plugins.sdf;

import com.jme3.asset.AssetInfo;
import com.jme3.asset.AssetKey;
import com.jme3.asset.AssetManager;
import com.jme3.bounding.BoundingBox;
import com.jme3.export.InputCapsule;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.export.OutputCapsule;
import com.jme3.export.Savable;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.jme3.scene.Spatial;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * Optional project-relative index of rigid SDFGI placements. Each distinct
 * content hash names a separate J3O containing only a distance volume and its
 * matching surface bake, without scene meshes, materials, lights or textures.
 * The index stores world transforms and bounds independently of those pixels.
 * Existing embedded models are never rewritten. Export once per baked root,
 * including a root containing several child geometries. Do not separately
 * export children owned by an ancestor bake.
 *
 * <pre>{@code
 * // 第一步：在离线工具的场景线程上载入模型，先完成其全部父子变换。
 * // 导出前检查资产依赖版本。运行时使用不含 GI 数据的可绘制模型才能节省 CPU 内存。
 * Node world = (Node) assetManager.loadModel("Worlds/City.j3o");
 * world.updateGeometricState();
 * // 第二步：逐个登记带匹配 SDF 和表面缓存的根。相同内容的实例共享一个文件。
 * Path assets = Path.of("assets");
 * SdfGiWorld index = new SdfGiWorld();
 * index.add(world.getChild("House-A"), assets, "GI/Chunks");
 * index.add(world.getChild("House-B"), assets, "GI/Chunks");
 * // 第三步：最后发布新索引。重建时使用新的文件名，保留原有资产。
 * index.save(assets.resolve("GI/City-v1.j3o"));
 * // 第四步：在运行时加载小索引，异步加载与卸载见 SdfGiStream。
 * SdfGiWorld loaded = SdfGiWorld.load(assetManager, "GI/City-v1.j3o");
 * }</pre>
 *
 * Export on the owning offline thread, never during rendering. Validate source
 * geometry, materials and external dependency revisions before export. A baked
 * root is the unit of I/O. Split oversized buildings at authoring time. For
 * actual CPU savings use separate renderable assets without embedded bakes.
 * A matching embedded geometry hash and world transform take precedence over
 * the external placement. Do not retain both a static proxy and a moving copy.
 * Only load trusted project J3O files. Hashes detect corruption, not provenance.
 */
public final class SdfGiWorld implements Savable {
    private final List<Placement> placements = new ArrayList<>();

    /** A placement serialized in the index. Use {@link SdfGiWorld#add} to create one. */
    public static final class Placement implements Savable {
        String key;
        Transform transform;
        BoundingBox bounds;
        long bytes;
        int length;

        @Override
        public void write(JmeExporter exporter) throws IOException {
            OutputCapsule out = exporter.getCapsule(this);
            out.write(key, "key", null);
            out.write(transform, "transform", null);
            out.write(bounds, "bounds", null);
            out.write(bytes, "bytes", 0L);
            out.write(length, "length", 0);
        }

        @Override
        public void read(JmeImporter importer) throws IOException {
            InputCapsule in = importer.getCapsule(this);
            key = in.readString("key", null);
            transform = (Transform) in.readSavable("transform", null);
            bounds = (BoundingBox) in.readSavable("bounds", null);
            bytes = in.readLong("bytes", 0);
            length = in.readInt("length", 0);
            if (!relative(key) || !key.matches(".+/[a-f0-9]{64}\\.j3o")
                    || !valid(transform, bounds) || length < 1 || bytes < length) {
                throw new IOException("Invalid SDFGI placement");
            }
        }
    }

    /** Standalone J3O data for one shared, transform-independent bake. */
    public static final class Payload implements Savable {
        SdfVolume volume;
        SurfaceBakeData surfaces;

        long size() {
            return surfaces.getAttributes().getByteSize()
                    + 4L * volume.getSizeX() * volume.getSizeY() * volume.getSizeZ()
                    + 256L * surfaces.getLayout().getCardCount() + 1024;
        }

        @Override
        public void write(JmeExporter exporter) throws IOException {
            OutputCapsule out = exporter.getCapsule(this);
            out.write(1, "version", 0);
            out.write(volume, "volume", null);
            out.write(surfaces, "surfaces", null);
        }

        @Override
        public void read(JmeImporter importer) throws IOException {
            InputCapsule in = importer.getCapsule(this);
            volume = (SdfVolume) in.readSavable("volume", null);
            surfaces = (SurfaceBakeData) in.readSavable("surfaces", null);
            if (in.readInt("version", 0) != 1 || surfaces == null || !surfaces.isCompatibleWith(volume)) {
                throw new IOException("Incompatible SDFGI chunk");
            }
        }
    }

    private static boolean relative(String path) {
        if (path == null || path.isEmpty() || path.contains(":") || path.contains("\\")) {
            return false;
        }
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                return false;
            }
        }
        return true;
    }

    private static boolean valid(Transform transform, BoundingBox bounds) {
        if (transform == null || bounds == null || !Vector3f.isValidVector(transform.getTranslation())
                || !Vector3f.isValidVector(bounds.getMin(null)) || !Vector3f.isValidVector(bounds.getMax(null))) {
            return false;
        }
        Vector3f scale = transform.getScale();
        return Vector3f.isValidVector(scale) && Math.abs(scale.x) >= 1e-8f && Math.abs(scale.y) >= 1e-8f
                && Math.abs(scale.z) >= 1e-8f && Math.abs(transform.getRotation().norm() - 1f) < .001f;
    }

    /**
     * Serialize the current validated bake, reusing an existing identical file.
     * @param bakedRoot rigid root with a matching SDF and surface cache
     * @param assetDirectory project asset root
     * @param contentFolder project-relative directory without a trailing slash
     * @throws IOException if a bake is absent, invalid or cannot be published
     */
    public void add(Spatial bakedRoot, Path assetDirectory, String contentFolder) throws IOException {
        Payload data = new Payload();
        data.volume = bakedRoot.getUserData(SdfVolume.USER_DATA_KEY);
        data.surfaces = bakedRoot.getUserData(SurfaceBakeData.USER_DATA_KEY);
        if (!relative(contentFolder) || data.surfaces == null || !data.surfaces.isCompatibleWith(data.volume)) {
            throw new IOException("Expected a relative folder and compatible SDFGI bakes");
        }
        Placement entry = new Placement();
        entry.transform = bakedRoot.getWorldTransform().clone();
        entry.bounds = new BoundingBox(data.volume.getMin(), data.volume.getMax());
        entry.bounds.transform(entry.transform.toTransformMatrix(), entry.bounds);
        if (!valid(entry.transform, entry.bounds)) {
            throw new IOException("Invalid SDFGI placement transform");
        }
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        new BinaryExporter().save(data, encoded);
        byte[] chunk = encoded.toByteArray();
        String hash = hash(chunk);
        entry.key = contentFolder + "/" + hash + ".j3o";
        entry.bytes = Math.max(data.size(), chunk.length);
        entry.length = chunk.length;
        Path destination = assetDirectory.resolve(entry.key);
        if (Files.exists(destination)) {
            if (Files.size(destination) != entry.length || !hash(Files.readAllBytes(destination)).equals(hash)) {
                throw new IOException("Existing SDFGI content differs from its hash");
            }
        } else {
            publish(destination, chunk);
        }
        placements.add(entry);
    }

    /** @return number of rigid instances, including repeated content */
    public int size() {
        return placements.size();
    }

    List<Placement> entries() {
        return List.copyOf(placements);
    }

    /**
     * Publish a new, independent index after writing all of its chunk files.
     * @param indexFile destination path, which must not exist
     * @throws IOException on write failure or if the destination exists
     */
    public void save(Path indexFile) throws IOException {
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        new BinaryExporter().save(this, encoded);
        publish(indexFile, encoded.toByteArray());
    }

    private static void publish(Path path, byte[] bytes) throws IOException {
        Path parent = path.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temp = Files.createTempFile(parent, ".sdfgi-", ".tmp");
        try {
            Files.write(temp, bytes);
            Files.move(temp, path);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String hash(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder result = new StringBuilder(64);
            for (byte value : digest) {
                result.append(Character.forDigit((value & 255) >>> 4, 16));
                result.append(Character.forDigit(value & 15, 16));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static InputStream open(AssetManager assets, String key) throws IOException {
        try {
            AssetInfo asset = assets.locateAsset(new AssetKey<>(key));
            InputStream input = asset == null ? null : asset.openStream();
            if (input == null) {
                throw new IOException("Missing SDFGI asset " + key);
            }
            return input;
        } catch (RuntimeException error) {
            throw new IOException("Cannot open SDFGI asset " + key, error);
        }
    }

    private static BinaryImporter importer(AssetManager assets) {
        BinaryImporter importer = new BinaryImporter();
        importer.setFailOnReadError(true);
        importer.setAssetManager(assets);
        return importer;
    }

    /**
     * Read just the placement index, without populating the AssetManager model cache.
     * @param assets application asset manager
     * @param key project-relative J3O key
     * @return detached index
     * @throws IOException on missing data, unsupported format or incomplete import
     */
    public static SdfGiWorld load(AssetManager assets, String key) throws IOException {
        if (!relative(key)) {
            throw new IOException("Expected a relative SDFGI index asset");
        }
        try (InputStream source = open(assets, key)) {
            Savable loaded = importer(assets).load(source);
            if (!(loaded instanceof SdfGiWorld)) {
                throw new IOException("Expected an SDFGI world index");
            }
            return (SdfGiWorld) loaded;
        }
    }

    static Payload loadChunk(AssetManager assets, Placement entry) throws IOException {
        byte[] bytes = new byte[entry.length];
        try (InputStream input = open(assets, entry.key)) {
            int offset = 0;
            while (offset < bytes.length) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("SDFGI read cancelled");
                }
                int read = input.read(bytes, offset, Math.min(65536, bytes.length - offset));
                if (read < 1) {
                    throw new IOException("Truncated SDFGI chunk");
                }
                offset += read;
            }
            if (input.read() != -1 || !entry.key.endsWith("/" + hash(bytes) + ".j3o")) {
                throw new IOException("SDFGI chunk hash mismatch");
            }
        }
        Savable loaded = importer(assets).load(bytes);
        if (!(loaded instanceof Payload) || ((Payload) loaded).size() > entry.bytes) {
            throw new IOException("Invalid SDFGI chunk size or type");
        }
        return (Payload) loaded;
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        OutputCapsule out = exporter.getCapsule(this);
        out.write(1, "version", 0);
        out.write(placements.toArray(new Savable[0]), "placements", null);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        InputCapsule in = importer.getCapsule(this);
        Savable[] entries = in.readSavableArray("placements", null);
        if (in.readInt("version", 0) != 1 || entries == null) {
            throw new IOException("Unsupported SDFGI index");
        }
        placements.clear();
        for (Savable value : entries) {
            if (!(value instanceof Placement)) {
                throw new IOException("Invalid SDFGI placement");
            }
            placements.add((Placement) value);
        }
    }
}
