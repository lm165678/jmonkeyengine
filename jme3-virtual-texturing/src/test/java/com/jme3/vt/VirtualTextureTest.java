package com.jme3.vt;

import com.jme3.math.Vector4f;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.renderer.Caps;
import com.jme3.texture.image.ColorSpace;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class VirtualTextureTest {
    @TempDir
    Path root;

    @Test
    void atlasReservationsIncludeOnlyDistinctPoolsAndReleaseOnce() {
        PageCache cache = new PageCache(4, 2);
        RuntimePages source = new RuntimePages(1024, 1024, (manager, u, v, w, h) -> {});
        int bytes = 16 * source.layout().bytes;
        AtlasBudget shared = new AtlasBudget(bytes * 2);
        cache.sharedBudget = shared;
        AtlasBudget.Reservation cards = shared.reserve(bytes);
        try {
            cache.register(source, ColorSpace.Linear);
            cache.register(source, ColorSpace.Linear);
            assertEquals(0, shared.remaining());
            assertThrows(IllegalStateException.class, () -> cache.register(source, ColorSpace.sRGB));
            cards.close();
            cards.close();
            assertEquals(bytes, shared.remaining());
            cache.register(source, ColorSpace.sRGB);
            assertEquals(0, shared.remaining());
        } finally {
            cards.close();
            cache.close(null);
        }
        assertEquals(2 * bytes, shared.remaining());
    }

    @Test
    void directTableRetainsLastEntryAcrossRowRecycling() {
        PageTable table = new PageTable(262144, 16);
        assertTrue(table.direct);
        assertFalse(new PageTable(262145, 16).direct);
        table.map(262143, 4, 7);
        table.map(255, 7, 4);
        table.remove(255);
        ByteBuffer data = table.texture.getImage().getData(0);
        assertEquals(0, data.get(1023));
        assertEquals(4, data.get(262143 * 4));
        assertEquals(7, data.get(262143 * 4 + 1));
        assertEquals(255, data.get(262143 * 4 + 3) & 255);
    }

    @Test
    void terrainResolutionChangesAtRestWithoutRenumberingParents() {
        PageLayout layout = new PageLayout(65536, 65536, Image.Format.DXT1);
        TerrainFocus terrain = new TerrainFocus(layout, 128f, 125);
        var eye = new com.jme3.math.Vector3f(-20, .001f, 42);
        var pages = new java.util.HashSet<Integer>();
        terrain.setResolution(1024);
        terrain.select(eye);
        terrain.request(0, pages::add);
        assertEquals(6, pages.stream().mapToInt(layout::level).min().orElseThrow());
        terrain.setResolution(65536);
        terrain.select(eye);
        var detail = new java.util.HashSet<Integer>();
        terrain.request(0, detail::add);
        assertTrue(detail.contains(layout.count - 1));
        assertEquals(0, detail.stream().mapToInt(layout::level).min().orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> terrain.setResolution(700));
        assertThrows(IllegalArgumentException.class, () -> terrain.setResolution(131072));
    }

    @Test
    void editableHybridKeepsEditedCoarsePagesAndGuttersLive() {
        PageSource disk = new PageSource() {
            private final PageLayout layout = new PageLayout(4096, 4096, Image.Format.DXT1, 7);

            @Override
            public PageLayout layout() {
                return layout;
            }

            @Override
            public void read(int index, ByteBuffer dst) {
                fail("No disk reads during invalidation");
            }
        };
        RuntimePages.Painter painter = (manager, u, v, w, h) -> {};
        RuntimePages fixed = new RuntimePages(disk, 2, painter);
        RuntimePages edited = RuntimePages.editable(disk, 2, painter);
        PageLayout layout = edited.layout();
        assertEquals(0, layout.tailMips);
        assertFalse(edited.dynamic(layout.count - 1));
        edited.markEdits(.5f, .5f, .51f, .51f);
        fixed.markEdits(.5f, .5f, .51f, .51f);
        assertTrue(edited.dynamic(layout.index(2, 3, 3)));
        assertTrue(edited.dynamic(layout.index(2, 4, 4)));
        assertFalse(edited.dynamic(layout.index(2, 0, 0)));
        assertTrue(edited.dynamic(layout.count - 1));
        assertFalse(fixed.dynamic(layout.count - 1));
        assertTrue(edited.dynamic(layout.index(1, 0, 0)));
    }

    @Test
    void rectangularLevelsReachOneParent() {
        PageLayout layout = new PageLayout(1024, 256, Image.Format.DXT5);
        assertEquals(23, layout.count);
        assertEquals(4, layout.levels);
        assertEquals(136 * 136, layout.bytes);
        assertEquals(136 * 136 / 2, new PageLayout(128, 128, Image.Format.DXT1).bytes);
        for (int i = 0; i < layout.count; i++) {
            assertEquals(i, layout.index(layout.level(i), layout.x(i), layout.y(i)));
            int parent = i;
            for (int step = 0; step < layout.levels; step++) {
                parent = layout.parent(parent);
            }
            assertEquals(layout.count - 1, parent);
        }
        assertThrows(IllegalArgumentException.class, () -> new PageLayout(127, 256, Image.Format.DXT5));
        assertThrows(IllegalArgumentException.class, () -> new PageLayout(128, 128, Image.Format.ETC1));
        assertFalse(layout.supported(Set.of(Caps.TextureCompressionBPTC)));
        assertTrue(layout.supported(Set.of(Caps.TextureCompressionS3TC)));
        assertThrows(IndexOutOfBoundsException.class, () -> layout.index(1, 4, 0));
    }

    @Test
    void terrainRefinesLocallyAndCoarsensAfterTeleport() {
        PageLayout layout = new PageLayout(16384, 16384, Image.Format.DXT1);
        TerrainFocus focus = new TerrainFocus(layout, 128f, 61);
        var ids = new java.util.LinkedHashSet<Integer>();
        focus.select(new com.jme3.math.Vector3f(-54, .1f, 42));
        focus.request(0, ids::add);
        assertEquals(61, ids.size());
        assertTrue(ids.contains(layout.index(1, 5, 11)));
        assertFalse(ids.contains(layout.index(1, 40, 40)));
        for (int id : ids) {
            assertTrue(ids.contains(layout.parent(id)));
        }
        ids.clear();
        focus.select(new com.jme3.math.Vector3f(0, 1000, 0));
        focus.request(0, ids::add);
        assertEquals(Set.of(layout.count - 1), ids);
    }

    @Test
    void pinningIsAtomicAndSharedAcrossLayers() {
        PageCache cache = new PageCache(2, 2);
        PageSource source = new PageSource() {
            public PageLayout layout() {
                return new PageLayout(256, 256, Image.Format.RGBA8);
            }

            public void read(int index, ByteBuffer dst) {
                fail("Pinning must not read pages synchronously");
            }
        };
        try {
            PageCache.Asset first = cache.register(source, ColorSpace.Linear);
            PageCache.Asset second = cache.register(source, ColorSpace.Linear);
            assertSame(first.pool, second.pool);
            int base = cache.stack(List.of(first, second));
            assertEquals(10, base);
            assertEquals(base, cache.stack(List.of(first, second)));
            assertEquals(15, cache.pages);
            cache.pin(Set.of(first.root, second.root, 0));
            cache.pin(Set.of(0));
            assertThrows(IllegalStateException.class, () -> cache.pin(Set.of(1, 2)));
            assertEquals(1, first.pool.locked);
            cache.unpin(Set.of(0));
            assertEquals(1, first.pool.locked);
            cache.pin(Set.of(second.base));
            assertEquals(2, first.pool.locked);
            cache.unpin(Set.of(first.root, second.root, 0, second.base));
            assertEquals(0, first.pool.locked);
        } finally {
            cache.close(null);
        }
    }

    @Test
    void virtualDirectoryReclaimsSparseRegions() {
        PageTable table = new PageTable(5000000, 3);
        assertEquals(80, table.texture.getImage().getHeight());
        table.map(0, 2, 1);
        table.map(255, 2, 2);
        table.map(4999999, 3, 5);
        ByteBuffer data = table.texture.getImage().getData(0);
        int row = data.get(0) & 255;
        assertEquals(77, row);
        assertEquals(2, data.get(row * 1024));
        table.remove(0);
        assertEquals(row, data.get(0));
        table.remove(255);
        assertEquals(0, data.get(0));
        for (int i = 1; i < 8192; i++) {
            table.map(i * 256, 1, 2);
            table.remove(i * 256);
        }
        assertEquals(0, data.get(row * 1024 + 3));
    }

    @Test
    void catalogResolvesSourcesAliasesAndDirectKeys() throws IOException {
        Path dds = Files.createFile(root.resolve("surface.dds"));
        Path source = Files.createFile(root.resolve("a.png"));
        String empty = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
        Files.writeString(root.resolve(".jme-textures.properties"),
                "version=1\ns.output=surface.dds\ns.source=a.png\ns.key=b.jpg\ns.aliases=map/alias.png\n"
                + "s.profile=jsquish:BC3:mips-full:cpu:v1\ns.sourceHash=" + empty + "\ns.outputHash=" + empty + "\n");
        TextureCatalog catalog = new TextureCatalog(root);
        for (String key : new String[]{"a.png", "b.jpg", "map/alias.png", "surface.dds"}) {
            assertEquals(dds.toRealPath(), catalog.resolve(key));
        }
        assertNull(catalog.resolve("../surface.dds"));
        assertNull(catalog.resolve("unmapped.png"));
        Files.write(source, new byte[]{1});
        assertNull(new TextureCatalog(root).resolve("a.png"));
        Files.write(source, new byte[0]);
        Files.write(dds, new byte[]{2});
        assertNull(new TextureCatalog(root).resolve("b.jpg"));
        assertEquals(dds.toRealPath(), new TextureCatalog(root).resolve("surface.dds"));
    }

    private Path createPack() throws IOException {
        Path file = Files.createFile(root.resolve("texture.dds"));
        int[] mips = {256 * 128, 128 * 64};
        ByteBuffer src = ByteBuffer.allocate(mips[0] + mips[1]);
        for (int i = 0; i < src.capacity() / 16; i++) {
            src.putInt(i * 16, i);
        }
        Image image = new Image(Image.Format.DXT5, 256, 128, src, mips, ColorSpace.Linear);
        PagePack.write(file, image, Files.getLastModifiedTime(file).toMillis(), 0);
        return file;
    }

    @Test
    void originalPackRemainsReadableAndInvalidTailIsRejected() throws IOException {
        Path file = createPack();
        try (var channel = java.nio.channels.FileChannel.open(PagePack.path(file), StandardOpenOption.WRITE)) {
            channel.write(ByteBuffer.wrap(new byte[]{1}), 7);
        }
        try (PagePack pack = PagePack.open(file)) {
            assertEquals(0, pack.layout().tailMips);
            assertEquals(2048, pack.preview(false).getData(0).duplicate().getInt(0));
        }
        try (var channel = java.nio.channels.FileChannel.open(PagePack.path(file), StandardOpenOption.WRITE)) {
            channel.write(ByteBuffer.wrap(new byte[]{2}), 7);
            channel.write(ByteBuffer.wrap(new byte[]{8}), 59);
        }
        assertThrows(IOException.class, () -> PagePack.open(file));
    }

    @Test
    void packedTailPreservesAuthoredMipsGuttersPreviewAndOnePageAddress() throws IOException {
        Path file = Files.createFile(root.resolve("full.dds"));
        int[] mips = {32768, 8192, 2048, 512, 128, 32, 16, 16, 16};
        ByteBuffer data = ByteBuffer.allocate(java.util.Arrays.stream(mips).sum());
        for (int level = 0; level < mips.length; level++) {
            for (int block = 0; block < mips[level] / 16; block++) {
                data.putInt(data.position(), level * 10000 + block);
                data.position(data.position() + 16);
            }
        }
        data.flip();
        Image image = new Image(Image.Format.DXT5, 256, 128, data, mips, ColorSpace.Linear);
        PagePack.write(file, image, Files.getLastModifiedTime(file).toMillis(), 0);
        try (PagePack pack = PagePack.open(file)) {
            PageLayout layout = pack.layout();
            assertEquals(7, layout.tailMips);
            assertEquals(4, layout.count);
            assertEquals(3, layout.parent(2));
            assertEquals(3, layout.parent(3));
            assertEquals(10000, pack.preview(false).getData(0).duplicate().getInt(0));
            ByteBuffer tile = ByteBuffer.allocate(layout.bytes);
            pack.read(3, tile);
            AtlasTexture atlas = new AtlasTexture(new Image(Image.Format.DXT5, 4, 4,
                    ByteBuffer.allocateDirect(16), ColorSpace.sRGB));
            Vector4f address = new Vector4f(256, 128, 25, 512 + 2 + 4);
            atlas.requestColor(address);
            assertNull(atlas.coarseColor(address));
            atlas.publishColor(25, pack, tile, null);
            Texture2D view = atlas.coarseColor(address);
            assertSame(view, atlas.coarseColor(address));
            assertNull(atlas.coarseColor(new Vector4f(256, 128, 26, address.w)));
            assertEquals(Texture.WrapMode.MirroredRepeat, view.getWrap(Texture.WrapAxis.S));
            assertEquals(Texture.WrapMode.EdgeClamp, view.getWrap(Texture.WrapAxis.T));
            Image mip = view.getImage();
            assertEquals(32, mip.getWidth());
            assertEquals(16, mip.getHeight());
            assertEquals(ColorSpace.sRGB, mip.getColorSpace());
            assertEquals(512, mip.getData(0).remaining());
            assertEquals(30000, mip.getData(0).duplicate().getInt(0));
            assertEquals(30031, mip.getData(0).duplicate().getInt(496));
            assertEquals(layout.bytes, tile.position());
            int[] x = {1, 19, 29, 1, 5, 8, 11};
            for (int i = 0; i < x.length; i++) {
                int y = i < 3 ? 1 : 19;
                int w = Math.max(1, 16 >> i);
                int h = Math.max(1, 8 >> i);
                int first = (y * 34 + x[i]) * 16;
                int base = (i + 2) * 10000;
                assertEquals(base, tile.getInt(first));
                assertEquals(base + w * h - 1, tile.getInt(first - 35 * 16));
                assertEquals(base, tile.getInt(first + (h * 34 + w) * 16));
            }
        }
        assertFalse(PagePack.build(file));
    }

    @Test
    void coarsePreviewStripsGuttersAndReadsOnlyTheLastMip() throws Exception {
        try (PagePack pack = PagePack.open(createPack())) {
            Image image = pack.preview(false);
            assertEquals(128, image.getWidth());
            assertEquals(64, image.getHeight());
            assertEquals(8192, image.getData(0).remaining());
            assertEquals(2048, image.getData(0).duplicate().getInt(0));
            assertEquals(2559, image.getData(0).duplicate().getInt(8192 - 16));
        }
    }

    @Test
    void blockGuttersAndConcurrentPositionalReads() throws Exception {
        Path file = createPack();
        try (PagePack pack = PagePack.open(file)) {
            CompletableFuture<?>[] tasks = new CompletableFuture<?>[24];
            for (int i = 0; i < tasks.length; i++) {
                int page = i % 3;
                tasks[i] = CompletableFuture.runAsync(() -> {
                    ByteBuffer result = ByteBuffer.allocateDirect(pack.layout().bytes);
                    try {
                        pack.read(page, result);
                    } catch (IOException e) {
                        throw new AssertionError(e);
                    }
                    assertFalse(result.hasRemaining());
                    int start = page == 2 ? 2048 : 32 * page;
                    assertEquals(start, result.getInt(35 * 16));
                    assertEquals(page == 0 ? 63 : start - 1 + (page == 2 ? 32 : 0), result.getInt(34 * 16));
                    assertEquals(page == 0 ? 32 : page == 1 ? 0 : 2048, result.getInt(67 * 16));
                });
            }
            CompletableFuture.allOf(tasks).join();
        }
    }

    @Test
    void checksumAndStaleOrTruncatedPacksFailClosed() throws IOException {
        Path file = createPack();
        Path pages = PagePack.path(file);
        try (var channel = java.nio.channels.FileChannel.open(pages, StandardOpenOption.WRITE)) {
            channel.write(ByteBuffer.wrap(new byte[]{66}), 70);
        }
        try (PagePack pack = PagePack.open(file)) {
            assertThrows(IOException.class, () -> pack.read(0, ByteBuffer.allocate(pack.layout().bytes)));
        }
        Files.write(file, new byte[]{1});
        assertThrows(IOException.class, () -> PagePack.open(file));
        Files.write(pages, new byte[1]);
        assertThrows(IOException.class, () -> PagePack.open(file));
    }

    @Test
    void lightmapDoesNotInventUnsafeMipLevels() throws IOException {
        Path file = Files.createFile(root.resolve("light.j3o"));
        Image image = new Image(Image.Format.RGBA16F, 512, 256,
                ByteBuffer.allocate(512 * 256 * 8), ColorSpace.Linear);
        PagePack.write(file, image, Files.getLastModifiedTime(file).toMillis(), 0);
        try (PagePack pack = PagePack.open(file)) {
            assertEquals(1, pack.storedLevels);
            assertThrows(IOException.class, () -> pack.read(8, ByteBuffer.allocate(pack.layout().bytes)));
        }
    }
}
