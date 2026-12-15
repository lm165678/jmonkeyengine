/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.vt;

import com.jme3.renderer.BufferReadback;
import com.jme3.renderer.Limits;
import com.jme3.renderer.RenderManager;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.system.NullRenderer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.*;

class PageCacheGrowthTest {
    private static final Set<Integer> FIRST = Set.of(0, 1, 2);
    private static final VtPoolSettings GROW = new VtPoolSettings(2, 16, 2, true, 4, Map.of());

    private static PageSource source(PageLayout layout) {
        return new PageSource() {
            @Override
            public PageLayout layout() {
                return layout;
            }

            @Override
            public void read(int index, ByteBuffer destination) {
                while (destination.hasRemaining()) {
                    destination.put(pattern(index, destination.position()));
                }
            }
        };
    }

    private static byte pattern(int page, int offset) {
        return (byte) (page * 43 + offset * 13 + (offset >> 8));
    }

    private static final class TestRenderer extends NullRenderer {
        @Override
        public void modifyTexture(Texture2D texture, Image image, int x, int y, int sx, int sy, int w, int h) {
            // No simulated GPU writes. The cache must preserve its own atlas copy.
        }

        @Override
        public void memoryBarrier(int barriers) {
        }

        @Override
        public BufferReadback requestBufferReadback(BufferObject source, long offset, int size) {
            // Report a visible miss for page 3 through the real feedback worker.
            return new BufferReadback() {
                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void read(ByteBuffer destination) {
                    destination.putInt(3 * Integer.BYTES, 1);
                }

                @Override
                public void close() {
                }
            };
        }
    }

    private static final class Session implements AutoCloseable {
        final TestRenderer renderer = new TestRenderer();
        final RenderManager manager = new RenderManager(renderer);
        final PageCache cache;
        final PageCache.Asset asset;
        final Feedback feedback;
        final int uploads;
        int frames;

        Session(VtPoolSettings settings, PageLayout layout, AtlasBudget shared) {
            renderer.initialize();
            uploads = settings.uploadsPerFrame;
            cache = new PageCache(settings);
            cache.sharedBudget = shared;
            asset = cache.register(source(layout), ColorSpace.Linear);
            cache.prepareTable();
            cache.start();
            feedback = new Feedback(renderer, null, cache.pages, false, cache.decoder(), 0f);
        }

        void update() {
            long before = cache.uploaded;
            cache.update(manager, null, feedback, null, null);
            assertTrue(cache.uploaded - before <= uploads);
            frames++;
        }

        void load(Set<Integer> pages) throws InterruptedException {
            cache.pin(pages);
            long started = System.nanoTime();
            while (!cache.ready() || !cache.loaded(pages)) {
                assertTrue(System.nanoTime() - started < 5_000_000_000L, "Pinned VT pages timed out");
                update();
                Thread.sleep(1);
            }
        }

        void pressure(int page, int count) {
            for (int i = 0; i < count; i++) {
                cache.request(page);
                update();
            }
        }

        @Override
        public void close() {
            feedback.close();
            cache.close(renderer);
        }
    }

    private static void checkAtlas(Session session, int side, Map<Integer, Integer> mappings) {
        PageCache.Asset asset = session.asset;
        PageLayout layout = asset.layout;
        Image atlas = asset.pool.texture.getImage();
        assertEquals(side, asset.pool.side);
        assertEquals(side * side, session.cache.capacity());
        assertEquals((long) side * side * layout.bytes, session.cache.allocated);
        assertEquals(side * layout.stride, atlas.getWidth());
        assertEquals(atlas.getWidth(), atlas.getHeight());
        assertTrue(session.cache.loaded(mappings.keySet()));
        ByteBuffer table = session.cache.table.texture.getImage().getData(0);
        ByteBuffer pixels = atlas.getData(0);
        int rows = layout.stride / layout.block;
        int pitch = layout.bytes / rows;
        for (var entry : mappings.entrySet()) {
            int page = entry.getKey();
            assertEquals(entry.getValue().intValue(), table.getInt(page * 4));
            assertEquals(255, table.get(page * 4 + 3) & 255);
            int x = table.get(page * 4) & 255;
            int y = table.get(page * 4 + 1) & 255;
            for (int row = 0; row < rows; row++) {
                int offset = ((y * rows + row) * side + x) * pitch;
                assertEquals(pattern(page, row * pitch), pixels.get(offset));
                assertEquals(pattern(page, (row + 1) * pitch - 1), pixels.get(offset + pitch - 1));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = Image.Format.class, names = {"RGBA8", "DXT1", "BC7_UNORM"})
    void growthRetainsSamplerMappingsAndTileRows(Image.Format format) throws InterruptedException {
        PageLayout layout = new PageLayout(1024, 1024, format);
        long bytes = layout.bytes * 16L;
        AtlasBudget shared = new AtlasBudget(bytes);
        try (Session session = new Session(GROW, layout, shared)) {
            session.load(FIRST);
            Texture2D texture = session.asset.pool.texture;
            Image initial = texture.getImage();
            ByteBuffer table = session.cache.table.texture.getImage().getData(0);
            Map<Integer, Integer> mappings = new HashMap<>();
            for (int page : Set.of(0, 1, 2, session.asset.root)) {
                mappings.put(page, table.getInt(page * 4));
            }
            for (int i = 0; i < 50; i++) {
                session.cache.request(3);
            }
            session.pressure(3, 2);
            assertSame(initial, texture.getImage());
            session.pressure(3, 1);
            int grownAt = session.frames;
            assertNotSame(initial, texture.getImage());
            assertSame(texture, session.asset.pool.texture);
            checkAtlas(session, 3, mappings);
            assertEquals(bytes - session.cache.allocated, shared.remaining());

            Set<Integer> more = Set.of(3, 4, 5, 6, 7);
            session.load(more);
            for (int page : more) {
                mappings.put(page, table.getInt(page * 4));
            }
            session.pressure(8, grownAt + 29 - session.frames);
            assertEquals(3, session.asset.pool.side);
            session.pressure(8, 4);
            assertSame(texture, session.asset.pool.texture);
            checkAtlas(session, 4, mappings);
            assertEquals(0, shared.remaining());
            session.load(Set.of(8, 9, 10, 11, 12, 13, 14));
            session.pressure(15, 50);
            assertEquals(4, session.asset.pool.side);
            assertEquals(16, session.cache.uploaded);
        }
        assertEquals(bytes, shared.remaining());
    }

    @Test
    void feedbackCanGrowSparsePageTables() throws InterruptedException {
        PageLayout layout = new PageLayout(65536, 65536, Image.Format.DXT1);
        try (Session session = new Session(GROW, layout, null)) {
            assertFalse(session.cache.table.direct);
            session.load(Set.of(0, 256, 512));
            long started = System.nanoTime();
            while (session.asset.pool.side == 2) {
                assertTrue(System.nanoTime() - started < 5_000_000_000L, "Feedback growth timed out");
                session.feedback.capture(session.manager, null);
                session.update();
                Thread.sleep(1);
            }
            // Each group of 256 virtual pages needs a separate indirection row.
            session.load(Set.of(768, 1024, 1280, 1536, 1792));
            assertTrue(session.cache.loaded(Set.of(0, 256, 512, session.asset.root)));
            assertEquals(9, session.cache.capacity());
        }
    }

    @Test
    void fixedPoolsAndInsufficientBudgetsKeepTheirStorage() throws InterruptedException {
        PageLayout layout = new PageLayout(1024, 1024, Image.Format.RGBA8, 0, 256);
        VtPoolSettings fixed = new VtPoolSettings(2, 16, 2, false, 4, Map.of());
        VtPoolSettings limited = new VtPoolSettings(2, 2, 2, true, 4, Map.of());
        for (VtPoolSettings settings : new VtPoolSettings[]{fixed, limited, GROW}) {
            long bytes = settings == GROW ? layout.bytes * 9L - 1 : 16L << 20;
            AtlasBudget shared = new AtlasBudget(bytes);
            try (Session session = new Session(settings, layout, shared)) {
                session.load(FIRST);
                Image image = session.asset.pool.texture.getImage();
                session.pressure(3, 40);
                assertSame(image, session.asset.pool.texture.getImage());
                assertEquals(4, session.cache.capacity());
                assertEquals(bytes - 4L * layout.bytes, shared.remaining());
                assertTrue(session.cache.loaded(FIRST));
            }
            assertEquals(bytes, shared.remaining());
        }
    }

    @Test
    void growthRespectsRendererLimitAndRetriesOnceCapacityReturns() throws InterruptedException {
        PageLayout layout = new PageLayout(1024, 1024, Image.Format.DXT5);
        try (Session session = new Session(GROW, layout, null)) {
            session.renderer.getLimits().put(Limits.TextureSize, layout.stride * 3 - 1);
            session.load(FIRST);
            session.pressure(3, 5);
            assertEquals(2, session.asset.pool.side);
            session.renderer.getLimits().put(Limits.TextureSize, layout.stride * 3);
            session.pressure(3, 35);
            assertEquals(3, session.asset.pool.side);
        }
    }

    @Test
    void formatsAndColorSpacesUseDistinctPoolsAndOneAggregateBudget() {
        VtPoolSettings settings = new VtPoolSettings(2, 1, 1, false, 4, Map.of(Image.Format.RGBA8, 3));
        PageCache cache = new PageCache(settings);
        PageLayout bc = new PageLayout(1024, 1024, Image.Format.DXT1);
        PageLayout rgba = new PageLayout(1024, 1024, Image.Format.RGBA8);
        try {
            assertEquals(2, cache.register(source(bc), ColorSpace.Linear).pool.side);
            assertEquals(2, cache.register(source(bc), ColorSpace.sRGB).pool.side);
            assertEquals(3, cache.register(source(rgba), ColorSpace.Linear).pool.side);
            assertThrows(IllegalStateException.class, () -> cache.register(source(rgba), ColorSpace.sRGB));
            assertEquals(17, cache.capacity());
            assertEquals(8L * bc.bytes + 9L * rgba.bytes, cache.allocated);
        } finally {
            cache.close(null);
        }
    }
}
