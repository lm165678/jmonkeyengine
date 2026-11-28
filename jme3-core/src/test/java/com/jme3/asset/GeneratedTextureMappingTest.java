package com.jme3.asset;

import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.asset.plugins.ZipLocator;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import com.jme3.shader.VarType;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.texture.plugins.DDSLoader;
import com.jme3.util.BufferUtils;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Generated-texture routing must work without an SDK or graphics context. */
public class GeneratedTextureMappingTest {
    private static final String SOURCE = "Textures/source.png";
    private static final String OUTPUT = "Textures/dds/source.png.dds";
    private static final String MANIFEST = ".jme-textures.properties";
    private static final String ENTRY = "00000000-0000-0000-0000-000000000001";
    private static final String PROFILE = "compressonator-4.6.0:BC3:mips-full:cpu:v1";
    private static final byte[] SOURCE_BYTES = {23, 47, 89, (byte) 255};
    private static TextureKey observedDdsKey;

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void textureKeyAndSamplingFlagsSurviveBothTextureLoadEntrypoints() throws Exception {
        Path root = directory(fixture());
        DesktopAssetManager assets = files(root);
        assertTrue(assets.isUseGeneratedTextures());
        TextureKey key = new TextureKey(SOURCE, true);
        key.setGenerateMips(true);
        key.setAnisotropy(8);
        Texture texture = assets.loadTexture(key);
        assertMapped(texture, key);
        assertEquals(Texture.MinFilter.Trilinear, texture.getMinFilter());
        assertEquals(8, texture.getAnisotropicFilter());
        assertNotNull(observedDdsKey);
        assertTrue(observedDdsKey.isFlipY());
        assertTrue(observedDdsKey.isGenerateMips());
        assertEquals(8, observedDdsKey.getAnisotropy());
        assertArrayEquals(new int[]{16, 16, 16}, texture.getImage().getMipMapSizes());
        assets.clearCache();
        assertMapped(assets.loadAsset(key), key);
        assertEquals("Logical keys must not be rewritten in place", SOURCE, key.getName());
    }

    @Test
    public void ordinaryJ3oLoadingResolvesEmbeddedMaterialTexturesAutomatically() throws Exception {
        Map<String, byte[]> fixture = fixture();
        DesktopAssetManager writer = configured();
        MaterialDef definition = new MaterialDef(writer, "Generated fixture");
        definition.setAssetName("Fixture.j3md");
        definition.addMaterialParamTexture(VarType.Texture2D, "ColorMap", ColorSpace.sRGB, null);
        TextureKey logical = new TextureKey(SOURCE, false);
        logical.setGenerateMips(true);
        logical.setAnisotropy(4);
        Texture2D original = new Texture2D(sourceImage(SOURCE_BYTES));
        original.setKey(logical);
        original.setName(SOURCE);
        original.setMinFilter(Texture.MinFilter.Trilinear);
        original.setAnisotropicFilter(4);
        Material material = new Material(definition);
        material.setTexture("ColorMap", original);
        Geometry geometry = new Geometry("receiver", new Box(1f, 1f, 1f));
        geometry.setMaterial(material);
        Node model = new Node("model");
        model.attachChild(geometry);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(model, bytes);
        fixture.put("Scenes/model.j3o", bytes.toByteArray());
        fixture.put("Fixture.j3md", ("MaterialDef Generated fixture {\n"
                + "    MaterialParameters {\n        Texture2D ColorMap\n    }\n}\n")
                .getBytes(StandardCharsets.UTF_8));
        DesktopAssetManager assets = files(directory(fixture));
        Node loaded = (Node) assets.loadModel("Scenes/model.j3o");
        Texture decoded = (Texture) ((Geometry) loaded.getChild(0)).getMaterial().getParam("ColorMap").getValue();
        assertMapped(decoded, logical);
        assertEquals(4, decoded.getAnisotropicFilter());
        assertFalse(((TextureKey) decoded.getKey()).isFlipY());
    }

    @Test
    public void togglingPreferenceReloadsWithoutChangingAlreadyLoadedTexturesOrExplicitDds() throws Exception {
        DesktopAssetManager assets = files(directory(fixture()));
        TextureKey logical = new TextureKey(SOURCE, false);
        assets.setUseGeneratedTextures(false);
        Texture source = assets.loadTexture(logical);
        assertEquals(Image.Format.RGBA8, source.getImage().getFormat());
        Texture explicit = assets.loadTexture(new TextureKey(OUTPUT, false));
        assertEquals(Image.Format.DXT5, explicit.getImage().getFormat());
        assets.setUseGeneratedTextures(true);
        Texture generated = assets.loadTexture(logical);
        assertMapped(generated, logical);
        assertEquals(Image.Format.RGBA8, source.getImage().getFormat());
        assets.setUseGeneratedTextures(false);
        Texture restored = assets.loadTexture(logical);
        assertEquals(Image.Format.RGBA8, restored.getImage().getFormat());
        assertEquals(Image.Format.DXT5, generated.getImage().getFormat());
        assertEquals(Image.Format.DXT5, assets.loadTexture(new TextureKey(OUTPUT, false)).getImage().getFormat());
    }

    @Test
    public void absentGeneratedFileUsesTheOriginalTexture() throws Exception {
        Map<String, byte[]> fixture = fixture();
        fixture.remove(OUTPUT);
        assertOriginal(files(directory(fixture)).loadTexture(new TextureKey(SOURCE, false)), SOURCE_BYTES);
    }

    @Test
    public void staleSourceAndOutputHashesUseTheOriginalTexture() throws Exception {
        Map<String, byte[]> staleSource = fixture();
        byte[] editedSource = {99, 47, 89, (byte) 255};
        staleSource.put(SOURCE, editedSource);
        assertOriginal(files(directory(staleSource)).loadTexture(new TextureKey(SOURCE, false)), editedSource);
        Map<String, byte[]> staleOutput = fixture();
        byte[] editedDds = staleOutput.get(OUTPUT).clone();
        editedDds[editedDds.length - 1] ^= 1;
        staleOutput.put(OUTPUT, editedDds);
        assertOriginal(files(directory(staleOutput)).loadTexture(new TextureKey(SOURCE, false)), SOURCE_BYTES);
    }

    @Test
    public void corruptDdsWithMatchingManifestHashStillUsesTheOriginalTexture() throws Exception {
        Map<String, byte[]> fixture = fixture();
        byte[] corrupt = "This is not a DDS file".getBytes(StandardCharsets.UTF_8);
        fixture.put(OUTPUT, corrupt);
        fixture.put(MANIFEST, manifest(SOURCE, SOURCE, OUTPUT, SOURCE_BYTES, corrupt, PROFILE));
        assertOriginal(files(directory(fixture)).loadTexture(new TextureKey(SOURCE, false)), SOURCE_BYTES);
    }

    @Test
    public void invalidProfileVersionOrIncompleteManifestUsesTheOriginalTexture() throws Exception {
        Map<String, byte[]> invalidVersion = fixture();
        invalidVersion.put(MANIFEST, manifest(SOURCE, SOURCE, OUTPUT, SOURCE_BYTES,
                invalidVersion.get(OUTPUT), "unsupported-profile:v999"));
        assertOriginal(files(directory(invalidVersion)).loadTexture(new TextureKey(SOURCE, false)), SOURCE_BYTES);
        Map<String, byte[]> unsupportedManifest = fixture();
        Properties wrongVersion = new Properties();
        wrongVersion.load(new ByteArrayInputStream(unsupportedManifest.get(MANIFEST)));
        wrongVersion.setProperty("version", "999");
        ByteArrayOutputStream invalidRegistry = new ByteArrayOutputStream();
        wrongVersion.store(invalidRegistry, null);
        unsupportedManifest.put(MANIFEST, invalidRegistry.toByteArray());
        assertOriginal(files(directory(unsupportedManifest)).loadTexture(new TextureKey(SOURCE, false)), SOURCE_BYTES);
        Map<String, byte[]> missingHash = fixture();
        Properties properties = new Properties();
        properties.load(new java.io.ByteArrayInputStream(missingHash.get(MANIFEST)));
        properties.remove(ENTRY + ".outputHash");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        properties.store(bytes, null);
        missingHash.put(MANIFEST, bytes.toByteArray());
        assertOriginal(files(directory(missingHash)).loadTexture(new TextureKey(SOURCE, false)), SOURCE_BYTES);
    }

    @Test
    public void aManifestAliasCanFallBackToItsAuthoredSourceWhenTheDdsIsMissing() throws Exception {
        Map<String, byte[]> fixture = fixture();
        String alias = "Textures/channel.png";
        fixture.put(MANIFEST, manifest(alias, SOURCE, OUTPUT, SOURCE_BYTES, fixture.get(OUTPUT), PROFILE));
        fixture.remove(OUTPUT);
        TextureKey key = new TextureKey(alias, false);
        DesktopAssetManager assets = files(directory(fixture));
        Texture fallback = assets.loadTexture(key);
        assertOriginal(fallback, SOURCE_BYTES);
        assertEquals(key, fallback.getKey());
        assets.setUseGeneratedTextures(false);
        assertOriginal(assets.loadTexture(key), SOURCE_BYTES);
    }

    @Test
    public void existingSourceFilesTakePrecedenceOverAnotherEntriesAlias() throws Exception {
        Map<String, byte[]> fixture = fixture();
        String alias = "Textures/channel.png";
        byte[] authoredAlias = {67, 47, 89, (byte) 255};
        fixture.put(alias, authoredAlias);
        fixture.put(MANIFEST, manifest(alias, SOURCE, OUTPUT, SOURCE_BYTES, fixture.get(OUTPUT), PROFILE));
        assertOriginal(files(directory(fixture)).loadTexture(new TextureKey(alias, false)), authoredAlias);
    }

    @Test
    public void clearCacheRefreshesManifestAndFileValidation() throws Exception {
        Map<String, byte[]> fixture = fixture();
        Path root = directory(fixture);
        DesktopAssetManager assets = files(root);
        TextureKey logical = new TextureKey(SOURCE, false);
        assertMapped(assets.loadTexture(logical), logical);
        byte[] editedSource = {99, 47, 89, (byte) 255};
        Files.write(root.resolve(SOURCE), editedSource);
        assets.clearCache();
        assertOriginal(assets.loadTexture(logical), editedSource);
        Files.write(root.resolve(MANIFEST), manifest(SOURCE, SOURCE, OUTPUT,
                editedSource, fixture.get(OUTPUT), PROFILE));
        assets.clearCache();
        assertMapped(assets.loadTexture(logical), logical);
    }

    @Test
    public void manifestAndOutputMustBelongToTheSameLocatorAsTheSource() throws Exception {
        // Identical source hashes cannot authorize borrowing another root's mapping.
        Map<String, byte[]> first = new LinkedHashMap<>();
        first.put(SOURCE, SOURCE_BYTES);
        DesktopAssetManager assets = files(directory(first));
        assets.registerLocator(directory(fixture()).toString(), FileLocator.class);
        assertOriginal(assets.loadTexture(new TextureKey(SOURCE, false)), SOURCE_BYTES);
        // A valid manifest in root A cannot borrow a missing DDS from root B either.
        Map<String, byte[]> missingOutput = fixture();
        missingOutput.remove(OUTPUT);
        assets = files(directory(missingOutput));
        assets.registerLocator(directory(fixture()).toString(), FileLocator.class);
        assertOriginal(assets.loadTexture(new TextureKey(SOURCE, false)), SOURCE_BYTES);
    }

    @Test
    public void aLaterLocatorCanResolveAnAssetThatTheEarlierRootDoesNotOwn() throws Exception {
        Path empty = directory(new LinkedHashMap<>());
        DesktopAssetManager assets = files(empty);
        assets.registerLocator(directory(fixture()).toString(), FileLocator.class);
        assertMapped(assets.loadTexture(new TextureKey(SOURCE, false)), new TextureKey(SOURCE, false));
    }

    @Test
    public void customTextureKeysAndNon2dTexturesKeepTheirOriginalLoadingPolicy() throws Exception {
        DesktopAssetManager assets = files(directory(fixture()));
        TextureKey specialized = new SpecializedTextureKey(SOURCE);
        assertOriginal(assets.loadTexture(specialized), SOURCE_BYTES);
        TextureKey cube = new TextureKey(SOURCE, false);
        cube.setTextureTypeHint(Texture.Type.CubeMap);
        assertEquals(Image.Format.RGBA8, assets.loadTexture(cube).getImage().getFormat());
    }

    @Test
    public void mappingsWorkInsideZipAndClasspathJarResources() throws Exception {
        Map<String, byte[]> fixture = fixture();
        Path zip = temporary.newFile("assets.zip").toPath();
        writeZip(zip, fixture, "");
        DesktopAssetManager zipped = configured();
        zipped.registerLocator(zip.toString(), ZipLocator.class);
        assertMapped(zipped.loadTexture(new TextureKey(SOURCE, false)), new TextureKey(SOURCE, false));
        String prefix = "generated-fixture-" + UUID.randomUUID() + "/";
        Path jar = temporary.newFile("resources.jar").toPath();
        writeZip(jar, fixture, prefix);
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader resources = new URLClassLoader(new URL[]{jar.toUri().toURL()}, previous)) {
            Thread.currentThread().setContextClassLoader(resources);
            DesktopAssetManager classpath = configured();
            classpath.registerLocator(prefix, ClasspathLocator.class);
            assertMapped(classpath.loadTexture(new TextureKey(SOURCE, false)), new TextureKey(SOURCE, false));
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    @Test
    public void oneClasspathLocatorDoesNotMixSeparateJarContainers() throws Exception {
        for (boolean manifestInFirstJar : new boolean[]{false, true}) {
            Map<String, byte[]> first = new LinkedHashMap<>();
            first.put(SOURCE, SOURCE_BYTES);
            if (manifestInFirstJar) {
                first.put(MANIFEST, fixture().get(MANIFEST));
            }
            String prefix = "generated-fixture-" + UUID.randomUUID() + "/";
            Path firstJar = temporary.newFile(UUID.randomUUID() + "-first.jar").toPath();
            Path secondJar = temporary.newFile(UUID.randomUUID() + "-second.jar").toPath();
            writeZip(firstJar, first, prefix);
            writeZip(secondJar, fixture(), prefix);
            ClassLoader previous = Thread.currentThread().getContextClassLoader();
            try (URLClassLoader resources = new URLClassLoader(
                    new URL[]{firstJar.toUri().toURL(), secondJar.toUri().toURL()}, previous)) {
                Thread.currentThread().setContextClassLoader(resources);
                DesktopAssetManager assets = configured();
                assets.registerLocator(prefix, ClasspathLocator.class);
                assertOriginal(assets.loadTexture(new TextureKey(SOURCE, false)), SOURCE_BYTES);
            } finally {
                Thread.currentThread().setContextClassLoader(previous);
            }
        }
    }

    @Test
    public void unusedEagerStreamsCloseForCachedValidAndRejectedMappings() throws Exception {
        for (boolean valid : new boolean[]{true, false}) {
            Map<String, byte[]> files = fixture();
            if (!valid) {
                files.put(SOURCE, new byte[]{99, 47, 89, (byte) 255});
            }
            EagerFixture fixture = new EagerFixture(files);
            String root = UUID.randomUUID().toString();
            EagerLocator.fixtures.put(root, fixture);
            try {
                DesktopAssetManager assets = configured();
                assets.registerLocator(root, EagerLocator.class);
                for (boolean flip : new boolean[]{false, true}) {
                    for (boolean mips : new boolean[]{false, true}) {
                        TextureKey key = new TextureKey(SOURCE, flip);
                        key.setGenerateMips(mips);
                        Texture loaded = assets.loadTexture(key);
                        assertEquals(valid ? Image.Format.DXT5 : Image.Format.RGBA8, loaded.getImage().getFormat());
                        assertEquals("Unused locator connections must be closed", 0, fixture.openStreams.get());
                    }
                }
            } finally {
                EagerLocator.fixtures.remove(root);
            }
        }
    }

    private static DesktopAssetManager configured() {
        DesktopAssetManager assets = new DesktopAssetManager(false);
        assets.registerLoader(SourceLoader.class, "png");
        assets.registerLoader(RecordingDdsLoader.class, "dds");
        assets.registerLoader(BinaryImporter.class, "j3o");
        assets.registerLoader(J3MLoader.class, "j3md");
        return assets;
    }

    private DesktopAssetManager files(Path root) {
        DesktopAssetManager assets = configured();
        assets.registerLocator(root.toString(), FileLocator.class);
        return assets;
    }

    private Path directory(Map<String, byte[]> fixture) throws IOException {
        Path root = temporary.newFolder().toPath();
        for (Map.Entry<String, byte[]> entry : fixture.entrySet()) {
            Path path = root.resolve(entry.getKey());
            Files.createDirectories(path.getParent());
            Files.write(path, entry.getValue());
        }
        return root;
    }

    private static Map<String, byte[]> fixture() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        byte[] dds = dxt5();
        files.put(SOURCE, SOURCE_BYTES);
        files.put(OUTPUT, dds);
        files.put(MANIFEST, manifest(SOURCE, SOURCE, OUTPUT, SOURCE_BYTES, dds, PROFILE));
        return files;
    }

    private static byte[] manifest(String logical, String source, String output, byte[] sourceBytes,
            byte[] outputBytes, String profile) throws Exception {
        Properties properties = new Properties();
        properties.setProperty("version", "1");
        properties.setProperty(ENTRY + ".key", logical);
        properties.setProperty(ENTRY + ".source", source);
        properties.setProperty(ENTRY + ".output", output);
        properties.setProperty(ENTRY + ".sourceHash", sha256(sourceBytes));
        properties.setProperty(ENTRY + ".outputHash", sha256(outputBytes));
        properties.setProperty(ENTRY + ".profile", profile);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        properties.store(bytes, "Generated fixture");
        return bytes.toByteArray();
    }

    private static String sha256(byte[] bytes) throws Exception {
        StringBuilder hex = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        }
        return hex.toString();
    }

    private static byte[] dxt5() {
        ByteBuffer bytes = ByteBuffer.allocate(128 + 48).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(0x20534444);
        bytes.putInt(124);
        bytes.putInt(0x000a1007);
        bytes.putInt(4);
        bytes.putInt(4);
        bytes.putInt(16);
        bytes.putInt(0);
        bytes.putInt(3);
        for (int i = 0; i < 11; i++) {
            bytes.putInt(0);
        }
        bytes.putInt(32);
        bytes.putInt(4);
        bytes.putInt(0x35545844);
        for (int i = 0; i < 5; i++) {
            bytes.putInt(0);
        }
        bytes.putInt(0x00401008);
        bytes.putInt(0);
        bytes.putInt(0);
        bytes.putInt(0);
        bytes.putInt(0);
        for (int mip = 0; mip < 3; mip++) {
            bytes.put((byte) 255);
            bytes.put((byte) 0);
            for (int i = 0; i < 6; i++) {
                bytes.put((byte) 0);
            }
            bytes.putShort((short) 0xf800);
            bytes.putShort((short) 0);
            bytes.putInt(0);
        }
        return bytes.array();
    }

    private static void writeZip(Path path, Map<String, byte[]> fixture, String prefix) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path))) {
            for (Map.Entry<String, byte[]> entry : fixture.entrySet()) {
                zip.putNextEntry(new ZipEntry(prefix + entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
    }

    private static Image sourceImage(byte[] bytes) {
        ByteBuffer rgba = BufferUtils.createByteBuffer(64);
        byte[] color = Arrays.copyOf(bytes, 4);
        for (int pixel = 0; pixel < 16; pixel++) {
            rgba.put(color);
        }
        rgba.flip();
        return new Image(Image.Format.RGBA8, 4, 4, rgba, ColorSpace.sRGB);
    }

    private static void assertOriginal(Texture texture, byte[] expected) {
        assertEquals(Image.Format.RGBA8, texture.getImage().getFormat());
        assertEquals(expected[0], texture.getImage().getData(0).get(0));
    }

    private static void assertMapped(Texture texture, TextureKey logical) {
        assertEquals(Image.Format.DXT5, texture.getImage().getFormat());
        assertEquals(logical, texture.getKey());
        assertEquals(logical.getName(), texture.getName());
    }

    /** Source decoding is deliberately independent of PNG/STB and any native library. */
    public static final class SourceLoader implements AssetLoader {
        @Override
        public Object load(AssetInfo info) throws IOException {
            try (InputStream stream = info.openStream()) {
                return sourceImage(stream.readAllBytes());
            }
        }
    }

    /** The actual DDS decoder observes the cloned physical key's sampling options. */
    public static final class RecordingDdsLoader extends DDSLoader {
        @Override
        public Object load(AssetInfo info) throws IOException {
            observedDdsKey = (TextureKey) info.getKey().clone();
            return super.load(info);
        }
    }

    private static final class SpecializedTextureKey extends TextureKey {
        SpecializedTextureKey(String name) {
            super(name, false);
        }
    }

    private static final class EagerFixture {
        final Map<String, byte[]> files;
        final AtomicInteger openStreams = new AtomicInteger();

        EagerFixture(Map<String, byte[]> files) {
            this.files = files;
        }

        InputStream open(byte[] bytes) {
            openStreams.incrementAndGet();
            return new ByteArrayInputStream(bytes) {
                private boolean closed;

                @Override
                public void close() throws IOException {
                    if (!closed) {
                        closed = true;
                        openStreams.decrementAndGet();
                    }
                    super.close();
                }
            };
        }
    }

    /** Mirrors UrlAssetInfo's eager initial connection, including repeat opens. */
    public static final class EagerLocator implements AssetLocator {
        static final Map<String, EagerFixture> fixtures = new ConcurrentHashMap<>();
        private EagerFixture fixture;

        @Override
        public void setRootPath(String rootPath) {
            fixture = fixtures.get(rootPath);
        }

        @Override
        public AssetInfo locate(AssetManager manager, AssetKey key) {
            byte[] data = fixture.files.get(key.getName());
            if (data == null) {
                return null;
            }
            return new AssetInfo(manager, key) {
                private InputStream initial = fixture.open(data);

                @Override
                public InputStream openStream() {
                    if (initial != null) {
                        InputStream input = initial;
                        initial = null;
                        return input;
                    }
                    return fixture.open(data);
                }
            };
        }
    }
}
