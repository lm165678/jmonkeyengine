package com.jme3.vt;

import com.jme3.app.DetailedProfiler;
import com.jme3.app.LegacyApplication;
import com.jme3.app.state.ProjectAppStateProvider;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.TextureKey;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.material.Material;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Quad;
import com.jme3.system.NullRenderer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class VirtualTextureAppStateTest {
    @TempDir
    Path root;
    private App app;
    private final Node world = new Node();

    static final class App extends LegacyApplication {
        App(Path root) {
            assetManager = new DesktopAssetManager(true);
            assetManager.registerLocator(root.toString(), FileLocator.class);
            viewPort = new ViewPort("Main", new Camera(4, 4));
            renderer = new NullRenderer() {
                @Override
                public EnumSet<Caps> getCaps() {
                    return EnumSet.of(Caps.ShaderStorageBufferObject, Caps.GLSL430, Caps.TextureCompressionS3TC);
                }
            };
        }

        void configure() {
            ServiceLoader.load(ProjectAppStateProvider.class).forEach(service -> service.configure(this));
        }

        void frame() {
            stateManager.update(0.01f);
            stateManager.render(new com.jme3.renderer.RenderManager(renderer));
        }
    }

    @BeforeEach
    void prepare() throws Exception {
        app = new App(root);
        app.getViewPort().attachScene(world);
        Path file = root.resolve("wall.dds");
        StreamedModelTest.writeDds(file);
        assertTrue(PagePack.build(file));
        Geometry geometry = new Geometry("wall", new Quad(1, 1));
        Material material = new Material(app.getAssetManager(), "Common/MatDefs/Misc/Unshaded.j3md");
        Texture2D texture = new Texture2D(1, 1, Image.Format.RGBA8);
        texture.setKey(new TextureKey("wall.dds", false));
        texture.getImage().setColorSpace(ColorSpace.sRGB);
        material.setTexture("ColorMap", texture);
        geometry.setMaterial(material);
        BinaryExporter.getInstance().save(geometry, root.resolve("wall.j3o").toFile());
        material.setFloat("AlphaDiscardThreshold", 0.3f);
        BinaryExporter.getInstance().save(geometry, root.resolve("cutout.j3o").toFile());
    }

    private Geometry load() {
        return (Geometry) app.getAssetManager().loadModel("wall.j3o");
    }

    private static int width(Geometry model) {
        Texture texture = model.getMaterial().getParamValue("ColorMap");
        return texture.getImage().getWidth();
    }

    private void awaitSession(VirtualTextureAppState state) throws InterruptedException {
        long start = System.nanoTime();
        while (state.getSession(app.getViewPort()) == null) {
            assertTrue(System.nanoTime() - start < 5_000_000_000L, "VT discovery timed out");
            Thread.sleep(1);
            app.frame();
        }
    }

    @Test
    void discoveryReportsOnlyActiveStepsAndRestoresTheStateLabel() {
        var state = new VirtualTextureAppState(root);
        app.getStateManager().attach(state);
        try {
            // Loading after attachment uses the coarse preview and finishes discovery on the first draw.
            world.attachChild(load());
            app.getStateManager().update(0.01f);
            var manager = new RenderManager(app.getRenderer());
            List<List<String>> steps = new ArrayList<>();
            manager.setAppProfiler(new DetailedProfiler() {
                @Override
                public void appSubStep(String... names) {
                    steps.add(List.of(names));
                }
            });

            state.render(manager);
            var session = state.getSession(app.getViewPort());
            assertNotNull(session);
            assertEquals(List.of(
                    List.of("VirtualTextureAppState", "DiscoverModels"),
                    List.of("VirtualTextureAppState", "FinishDiscovery"),
                    List.of("VirtualTextureAppState")), steps);

            steps.clear();
            state.render(manager);
            assertSame(session, state.getSession(app.getViewPort()));
            assertTrue(steps.isEmpty());

            manager.setAppProfiler(null);
            world.detachAllChildren();
            state.render(manager);
            assertNull(state.getSession(app.getViewPort()));
            world.attachChild(load());
            state.render(manager);
            assertNotNull(state.getSession(app.getViewPort()));
            assertTrue(steps.isEmpty());
        } finally {
            app.getStateManager().cleanup();
        }
    }

    @Test
    void hotEnableKeepsOrdinaryMaterialsAndAbandonsOldModels() throws Exception {
        Geometry first = load();
        Material original = first.getMaterial();
        world.attachChild(first);
        var state = new VirtualTextureAppState(root);
        app.getStateManager().attach(state);
        app.frame();
        assertSame(original, first.getMaterial());
        assertEquals(256, width(first));
        first.removeFromParent();
        app.frame();
        assertNull(state.getSession(app.getViewPort()));
        assertTrue(app.getViewPort().getProcessors().isEmpty());
        world.attachChild(first);
        app.frame();
        state.setEnabled(false);
        assertTrue(app.getViewPort().getProcessors().isEmpty());
        state.setEnabled(true);
        app.frame();
        awaitSession(state);
        assertTrue(state.getSession(app.getViewPort()).statistics().contains("assets=1 "));
        state.setEnabled(false);
        assertSame(original, first.getMaterial());
        app.getStateManager().cleanup();
    }

    @Test
    void asynchronousDiscoveryUsesLatestBindingsAndCanBeCancelled() throws Exception {
        var catalog = new TextureCatalog(root);
        Geometry wall = load();
        try (var vt = new VirtualTextures(app.getAssetManager(), 4, 2, false)) {
            vt.beginDiscovery(wall, catalog);
            assertThrows(IllegalStateException.class, () -> vt.attach(app.getViewPort()));
            assertThrows(IllegalStateException.class, () -> vt.beginDiscovery(wall, catalog));
            wall.getMaterial().clearParam("ColorMap");
            long start = System.nanoTime();
            while (!vt.finishDiscovery()) {
                assertTrue(System.nanoTime() - start < 5_000_000_000L, "VT discovery timed out");
                Thread.sleep(1);
            }
            assertFalse(vt.hasBindings());
            assertThrows(IllegalStateException.class, vt::finishDiscovery);
            vt.beginDiscovery(load(), catalog);
        }
        assertTrue(app.getViewPort().getProcessors().isEmpty());
    }

    @Test
    void projectEnabledBeforeFirstUpdateAndDisabledByDefault() throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader saved = thread.getContextClassLoader();
        Path marker = root.resolve(VirtualTextureProject.MARKER);
        Files.createDirectories(marker.getParent());
        try (var loader = new URLClassLoader(new URL[]{root.toUri().toURL()}, saved)) {
            thread.setContextClassLoader(loader);
            Files.writeString(marker, "enabled=false\n");
            app.configure();
            assertNull(app.getStateManager().getState(VirtualTextureAppState.class));
            assertEquals(256, width(load()));
            Files.writeString(marker, "enabled=true\npoolSide=4\nuploadsPerFrame=2\npoolSide.DXT5=3\n"
                    + "budgetMiB=8\nautoGrow=true\nmaxPoolSide=7\nlodBias=0.5\n");
            app.configure();
            var state = app.getStateManager().getState(VirtualTextureAppState.class);
            assertNotNull(state);
            var settings = ProjectPagePacks.settings(root);
            assertEquals(VtPoolSettings.from(settings), state.getPoolSettings());
            assertEquals(.5f, state.getLodBias());
            Geometry model = load();
            assertEquals(128, width(model));
            assertEquals(256, app.getAssetManager().loadTexture("wall.dds").getImage().getWidth());
            app.frame();
            assertTrue(app.getViewPort().getProcessors().isEmpty());
            world.attachChild(model);
            world.attachChild(load());
            app.frame();
            assertEquals(1, app.getViewPort().getProcessors().size());
            assertTrue(state.getSession(app.getViewPort()).statistics().contains("assets=1 "));
            assertTrue(state.getSession(app.getViewPort()).statistics().contains(" capacity=9 "));
            assertThrows(IllegalStateException.class, () -> state.setPoolSide(5));
            state.setEnabled(false);
            try (VirtualTextures preview = VirtualTextures.forProject(app.getAssetManager(), settings)) {
                preview.discover(model, new TextureCatalog(root));
                assertTrue(preview.statistics().contains(" capacity=9 "));
            }
            state.setPoolSide(5).setBudgetMiB(12).setUploadsPerFrame(3);
            assertEquals(3, state.getPoolSettings().sideFor(Image.Format.DXT5));
            assertTrue(state.getPoolSettings().autoGrow);
            assertEquals(12, state.getPoolSettings().budgetMiB);
            assertEquals(3, state.getPoolSettings().uploadsPerFrame);
            assertEquals(256, width(model));
            assertEquals(256, width(load()));
            assertTrue(app.getViewPort().getProcessors().isEmpty());
            state.setEnabled(true);
            app.frame();
            awaitSession(state);
            assertEquals(1, app.getViewPort().getProcessors().size());
            world.detachAllChildren();
            app.frame();
            assertTrue(app.getViewPort().getProcessors().isEmpty());
            app.getStateManager().cleanup();
        } finally {
            thread.setContextClassLoader(saved);
        }
    }

    @Test
    void packagedProjectWithDosTimestampPrecision() throws Exception {
        Path jar = root.resolve("assets.jar");
        long stamp = Files.getLastModifiedTime(root.resolve("wall.dds")).toMillis();
        try (var stream = new java.util.jar.JarOutputStream(Files.newOutputStream(jar))) {
            for (String file : new String[]{VirtualTextureProject.MARKER, "wall.dds", "wall.dds.vt"}) {
                var entry = new java.util.jar.JarEntry(file);
                entry.setTime(stamp - Math.floorMod(stamp, 2000L));
                stream.putNextEntry(entry);
                if (file.equals(VirtualTextureProject.MARKER)) {
                    stream.write("enabled=true\nlodBias=0.25\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                } else {
                    Files.copy(root.resolve(file), stream);
                }
                stream.closeEntry();
            }
        }
        Thread thread = Thread.currentThread();
        ClassLoader saved = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, saved)) {
            thread.setContextClassLoader(loader);
            app.configure();
            var state = app.getStateManager().getState(VirtualTextureAppState.class);
            assertNotNull(state);
            assertEquals(0.25f, state.getLodBias());
            Geometry model = load();
            assertEquals(128, width(model));
            world.attachChild(model);
            app.frame();
            assertNotNull(state.getSession(app.getViewPort()));
            state.setEnabled(false);
            assertEquals(256, width(model));
        } finally {
            app.getStateManager().cleanup();
            thread.setContextClassLoader(saved);
        }
    }

    @Test
    void sceneOptOutRestoresFullTextures() throws Exception {
        var scene = load();
        var settings = new com.jme3.post.WorldSettings();
        settings.setPostProcessing(new com.jme3.post.FilterPostProcessor(app.getAssetManager()),
                java.util.Map.of(com.jme3.post.WorldSettings.GAME_VIRTUAL_TEXTURES, 2d));
        scene.addControl(settings);
        BinaryExporter.getInstance().save(scene, root.resolve("off.j3o").toFile());
        var state = new VirtualTextureAppState(root);
        app.getStateManager().attach(state);
        Geometry loaded = (Geometry) app.getAssetManager().loadModel("off.j3o");
        world.attachChild(loaded);
        app.frame();
        assertNull(state.getSession(app.getViewPort()));
        assertEquals(256, width(loaded));
        app.getStateManager().cleanup();
    }

    @Test
    void explicitStateRestoresUnattachedModelEvenBeforeInitialization() {
        var state = new VirtualTextureAppState(root);
        app.getStateManager().attach(state);
        app.configure();
        assertSame(state, app.getStateManager().getState(VirtualTextureAppState.class));
        Geometry model = load();
        assertEquals(128, width(model));
        app.getStateManager().detach(state);
        assertEquals(256, width(model));
        assertEquals(256, width(load()));
    }

    @Test
    void independentViewsAndAlphaFallback() {
        var state = new VirtualTextureAppState(root);
        assertFalse(state.isPageOverlayEnabled());
        state.setPageOverlayEnabled(true);
        app.getStateManager().attach(state);
        var other = new ViewPort("Other", new Camera(4, 4));
        state.addViewPort(other);
        Geometry mask = (Geometry) app.getAssetManager().loadModel("cutout.j3o");
        world.attachChild(mask);
        other.attachScene(load());
        app.frame();
        assertEquals(256, width(mask));
        assertNotNull(state.getSession(app.getViewPort()));
        assertNotNull(state.getSession(other));
        assertTrue(state.getSession(app.getViewPort()).isPageOverlayEnabled());
        assertTrue(state.getSession(other).isPageOverlayEnabled());
        state.setPageOverlayEnabled(false);
        assertFalse(state.getSession(app.getViewPort()).isPageOverlayEnabled());
        assertFalse(state.getSession(other).isPageOverlayEnabled());
        state.removeViewPort(other);
        assertTrue(other.getProcessors().isEmpty());
        assertEquals(1, app.getViewPort().getProcessors().size());
        app.getStateManager().detach(state);
        assertTrue(app.getViewPort().getProcessors().isEmpty());
    }

    @Test
    void rebakedLightmapOnlyInvalidatesItsOwnPack() throws Exception {
        Path dds = root.resolve("wall.dds");
        Path baked = root.resolve("light.j3o");
        Image image = new Image(Image.Format.RGBA16F, 128, 256,
                java.nio.ByteBuffer.allocateDirect(128 * 256 * 8), ColorSpace.Linear);
        var lightmap = new com.jme3.environment.gi.ProbeLightmapAsset(new Texture2D(image), true);
        BinaryExporter.getInstance().save(lightmap, baked.toFile());
        Geometry wall = load();
        wall.addControl(new com.jme3.environment.gi.ProbeLightmapControl(
                "light.j3o", new com.jme3.math.Transform(), 25f));
        TextureCatalog catalog = new TextureCatalog(root);
        assertEquals(java.util.Set.of(baked.toRealPath(), dds.toRealPath()), catalog.collect(wall));
        assertTrue(ProjectPagePacks.build(root, baked));
        assertFalse(ProjectPagePacks.build(root, baked));
        long length = Files.size(baked);
        long stamp = Files.getLastModifiedTime(baked).toMillis();
        Files.setLastModifiedTime(baked, java.nio.file.attribute.FileTime.fromMillis(stamp + 2000L));
        assertEquals(length, Files.size(baked));
        assertThrows(java.io.IOException.class, () -> PagePack.open(baked));
        assertTrue(ProjectPagePacks.build(root, baked));
        image.getData(0).putShort(0, (short) 0x3c00);
        BinaryExporter.getInstance().save(lightmap, baked.toFile());
        assertThrows(java.io.IOException.class, () -> PagePack.open(baked));
        assertTrue(ProjectPagePacks.build(root, baked));
        assertFalse(ProjectPagePacks.build(root, baked));
        assertFalse(ProjectPagePacks.build(root, dds));
    }

    @Test
    void compressedLightmapPagesValidateTheirIndexAndEachIndividualPayload() throws Exception {
        Path source = root.resolve("packed.j3o");
        Image image = new Image(Image.Format.RGBA16F, 256, 512,
                java.nio.ByteBuffer.allocateDirect(256 * 512 * 8), ColorSpace.Linear);
        BinaryExporter.getInstance().save(new com.jme3.environment.gi.ProbeLightmapAsset(
                new Texture2D(image), true), source.toFile());
        for (int side : new int[]{64, 128, 256}) {
            assertTrue(PagePack.build(source, side));
            assertFalse(PagePack.build(source, side));
            Path path = PagePack.path(source);
            byte[] file = Files.readAllBytes(path);
            file[64] ^= 1;
            Files.write(path, file);
            try (PagePack pages = PagePack.open(source)) {
                int bytes = pages.layout().bytes;
                assertTrue(file.length < bytes);
                var destination = java.nio.ByteBuffer.allocateDirect(bytes);
                pages.read(1, destination);
                assertEquals(bytes, destination.position());
                destination.clear();
                assertThrows(java.io.IOException.class, () -> pages.read(0, destination));
                assertEquals(0, destination.position());
            }
            assertTrue(PagePack.build(source, side));
            file = Files.readAllBytes(path);
            java.nio.ByteBuffer.wrap(file).putInt(file.length - 4, 0);
            Files.write(path, file);
            assertThrows(java.io.IOException.class, () -> PagePack.open(source));
        }
    }

    @Test
    void projectResizeAppliesOnlyToExistingPacksAndPreservesMetadata() throws Exception {
        Path marker = root.resolve(ProjectPagePacks.MARKER);
        Files.createDirectories(marker.getParent());
        Files.writeString(marker, "poolSide=8\n");
        Path second = root.resolve("unpacked.dds");
        StreamedModelTest.writeDds(second);
        assertEquals(1, ProjectPagePacks.apply(root, true, 256, -0.5f));
        assertFalse(Files.exists(PagePack.path(second)));
        assertEquals("8", ProjectPagePacks.settings(root).getProperty("poolSide"));
        assertTrue(ProjectPagePacks.build(root, second));
        assertFalse(ProjectPagePacks.build(root, second));
        assertEquals(0, ProjectPagePacks.apply(root, true, 256, 1f));
        var state = new VirtualTextureAppState(root).setPoolSide(8).setComputeFeedback(false)
                .setSparseHits(true).setUploadsPerFrame(4).setBudgetMiB(12);
        app.getStateManager().attach(state);
        assertEquals(256, state.getPageSize());
        assertEquals(1f, state.getLodBias());
        world.attachChild(load());
        app.frame();
        assertNotNull(state.getSession(app.getViewPort()));
        assertThrows(IllegalStateException.class, () -> state.setLodBias(-1f));
        state.setEnabled(false);
        state.setLodBias(-1f);
        assertEquals(2, ProjectPagePacks.apply(root, false, 128, 0f));
        state.setEnabled(true);
        assertEquals(128, state.getPageSize());
        assertEquals(-1f, state.getLodBias());
        state.setEnabled(false);
        Path pack = PagePack.path(second);
        byte[] before = Files.readAllBytes(pack);
        // The two-mip DDS lacks the third level required by a 64-pixel layout.
        assertThrows(java.io.IOException.class, () -> ProjectPagePacks.apply(root, true, 64, 0f));
        assertArrayEquals(before, Files.readAllBytes(pack));
        assertEquals(128, ProjectPagePacks.pageSize(ProjectPagePacks.settings(root)));
        assertThrows(IllegalArgumentException.class, () -> ProjectPagePacks.apply(root, true, 96, 0f));
    }

    @Test
    void sceneOverrideRoundTripAndManualDisable() throws Exception {
        var scene = load();
        var settings = new com.jme3.post.WorldSettings();
        settings.setPostProcessing(new com.jme3.post.FilterPostProcessor(app.getAssetManager()),
                java.util.Map.of(com.jme3.post.WorldSettings.GAME_VIRTUAL_TEXTURES, 1d));
        scene.addControl(settings);
        BinaryExporter.getInstance().save(scene, root.resolve("on.j3o").toFile());
        var loaded = app.getAssetManager().loadModel("on.j3o");
        var saved = loaded.getControl(com.jme3.post.WorldSettings.class);
        var provider = new VirtualTextureProject();
        provider.worldChanged(app, saved);
        var state = app.getStateManager().getState(VirtualTextureAppState.class);
        assertNotNull(state);
        state.setEnabled(false);
        provider.worldChanged(app, saved);
        assertFalse(state.isEnabled());
    }

    @Test
    void missingPackSkipsProcessor() throws Exception {
        Files.delete(root.resolve("wall.dds.vt"));
        app.getStateManager().attach(new VirtualTextureAppState(root));
        Geometry model = load();
        world.attachChild(model);
        app.frame();
        assertEquals(256, width(model));
        assertTrue(app.getViewPort().getProcessors().isEmpty());
        app.getStateManager().cleanup();
    }
}
