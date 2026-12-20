package com.jme3.vt;

import com.jme3.app.DetailedProfiler;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.material.Material;
import com.jme3.profile.AppStep;
import com.jme3.profile.SpStep;
import com.jme3.profile.VpStep;
import com.jme3.renderer.BufferReadback;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.framegraph.FrameGraph;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.instancing.InstancedNode;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.system.NullRenderer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class VirtualTextureProfilerTest {
    private final DesktopAssetManager assets = new DesktopAssetManager(true);
    private final ViewPort view = new ViewPort("Main", new Camera(80, 60));
    private final TestRenderer renderer = new TestRenderer();
    private final RenderManager manager = new RenderManager(renderer);
    private final DetailedProfiler profiler = new DetailedProfiler();

    private static final class Samples extends DetailedProfiler {
        final java.util.Map<String, Double> values = new java.util.HashMap<>();

        @Override
        public void spStep(SpStep step, String... names) {
        }

        @Override
        public void metric(String group, String name, double value, String unit) {
            assertEquals("VT/Main", group);
            values.put(name + unit, value);
        }
    }

    @Test
    void livePoolReportsViewportOccupancyAndStopsWithProfiler() throws InterruptedException {
        try (VirtualTextures vt = session(false)) {
            activate(vt);
            Samples samples = new Samples();
            vt.setProfiler(samples);
            vt.preFrame(.01f);
            assertEquals(6.25, samples.values.get("Pool occupancy%"));
            assertEquals(16 * 136 * 136 * 4.0 / (1 << 20), samples.values.get("Pool memoryMiB"));
            assertEquals(0d, samples.values.get("Evictions"));
            samples.values.clear();
            vt.setProfiler(new DetailedProfiler() {
                @Override
                public void spStep(SpStep step, String... names) {
                }

                @Override
                public boolean acceptsMetrics() {
                    return false;
                }

                @Override
                public void metric(String group, String name, double value, String unit) {
                    fail("Timing-only profiler received a metric");
                }
            });
            vt.preFrame(.01f);
            vt.setProfiler(null);
            vt.preFrame(.01f);
            assertTrue(samples.values.isEmpty());
            assertEquals(0, renderer.queries);
        }
    }

    @Test
    void ratesUseWindowDeltasAndResetOnReactivation() {
        PageCache cache = new PageCache(2, 1);
        Samples samples = new Samples();
        try {
            cache.requests = 100;
            cache.transferred = 20L << 20;
            cache.reportMetrics(samples, "VT/Main", 0);
            cache.requests += 20;
            cache.misses += 5;
            cache.transferred += 3L << 20;
            cache.reportMetrics(samples, "VT/Main", 499_999_999L);
            assertEquals(0d, samples.values.get("Miss rate%"));
            cache.reportMetrics(samples, "VT/Main", 500_000_000L);
            assertEquals(25d, samples.values.get("Miss rate%"));
            assertEquals(6d, samples.values.get("Page uploadsMiB/s"));
            cache.reportMetrics(samples, "VT/Main", 1_200_000_000L);
            assertEquals(0d, samples.values.get("Miss rate%"));
            cache.resetMetrics();
            cache.transferred += 100L << 20;
            cache.reportMetrics(samples, "VT/Main", 5_000_000_000L);
            assertEquals(0d, samples.values.get("Page uploadsMiB/s"));
        } finally {
            cache.close(null);
        }
    }

    private static final class TestRenderer extends NullRenderer {
        int uploads;
        int copies;
        int dispatches;
        int queries;
        boolean queryOpen;
        boolean failCopy;

        @Override
        public int[] generateProfilingTasks(int count) {
            return java.util.stream.IntStream.range(0, count).toArray();
        }

        @Override
        public void startProfiling(int id) {
            assertFalse(queryOpen);
            queryOpen = true;
            queries++;
        }

        @Override
        public void stopProfiling() {
            assertTrue(queryOpen);
            queryOpen = false;
        }

        @Override
        public void modifyTexture(Texture2D texture, Image image, int x, int y, int sx, int sy, int w, int h) {
            uploads++;
        }

        @Override
        public void memoryBarrier(int barriers) {
        }

        @Override
        public void dispatchCompute(int x, int y, int z) {
            dispatches++;
        }

        @Override
        public BufferReadback requestBufferReadback(BufferObject source, long offset, int size) {
            if (failCopy) {
                throw new IllegalStateException("Injected copy failure");
            }
            copies++;
            return new BufferReadback() {
                @Override
                public boolean isReady() {
                    return false;
                }

                @Override
                public void read(ByteBuffer destination) {
                    fail("Pending feedback must not block the render thread");
                }

                @Override
                public void close() {
                }
            };
        }
    }

    private static PageSource pages() {
        return new PageSource() {
            @Override
            public PageLayout layout() {
                return new PageLayout(256, 256, Image.Format.RGBA8);
            }

            @Override
            public void read(int index, ByteBuffer destination) {
                destination.position(destination.limit());
            }
        };
    }

    private VirtualTextures session(boolean compute) {
        Geometry wall = new Geometry("wall", new Quad(1, 1));
        wall.setMaterial(new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md"));
        VirtualTextures vt = new VirtualTextures(assets, 4, 2, compute);
        vt.bind(wall, "ColorMap", pages(), ColorSpace.Linear);
        vt.warmFallback(1);
        vt.attach(view);
        vt.initialize(manager, view);
        return vt;
    }

    private void activate(VirtualTextures vt) throws InterruptedException {
        long start = System.nanoTime();
        while (!vt.isActive()) {
            assertTrue(System.nanoTime() - start < 5_000_000_000L, "VT root upload timed out");
            vt.preFrame(.01f);
            Thread.sleep(1);
        }
        assertTrue(renderer.uploads > 0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void instancedBindingsPreserveTheLiveBatchAcrossFrames(boolean preview) throws InterruptedException {
        InstancedNode plants = new InstancedNode("plants");
        Node group = new Node("nested");
        Material original = new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
        original.setBoolean("UseInstancing", true);
        Geometry first = new Geometry("first", new Quad(1, 1));
        first.setMaterial(original);
        Geometry second = first.clone(false);
        group.attachChild(first);
        group.attachChild(second);
        plants.attachChild(group);
        plants.instance();
        plants.updateGeometricState();
        var batch = plants.getInstanceBatch(first);
        var transforms = batch.getTransformUserInstanceData();
        assertNotNull(transforms);
        try (VirtualTextures vt = new VirtualTextures(assets, 4, 2, false)) {
            var owners = new IdentityHashMap<Geometry, Geometry>();
            Material snapshot = original.clone();
            for (Geometry owner : List.of(first, second, batch)) {
                Geometry proxy = new Geometry();
                proxy.setMaterial(snapshot);
                owners.put(proxy, owner);
                vt.bind(preview ? proxy : owner, "ColorMap", pages(), ColorSpace.Linear);
            }
            if (preview) {
                vt.adoptPreview(owners);
            }
            vt.warmFallback(1);
            vt.attach(view);
            vt.initialize(manager, view);
            activate(vt);
            Runnable draw = () -> {
                assertNotSame(original, batch.getMaterial());
                assertSame(batch.getMaterial(), first.getMaterial());
                assertSame(batch.getMaterial(), second.getMaterial());
                assertSame(batch, plants.getInstanceBatch(first));
                assertSame(batch, plants.getInstanceBatch(second));
                assertSame(transforms, batch.getTransformUserInstanceData());
                plants.checkCulling(view.getCamera());
                plants.runControlRender(manager, view);
            };
            for (int frame = 0; frame < 3; frame++) {
                if (preview) {
                    vt.renderPreview(draw);
                } else {
                    draw.run();
                    vt.park();
                }
                assertSame(original, first.getMaterial());
                assertSame(original, second.getMaterial());
                assertSame(original, batch.getMaterial());
                assertSame(transforms, batch.getTransformUserInstanceData());
                plants.runControlRender(manager, view);
                if (!preview) {
                    vt.resume();
                }
            }
        }
        assertSame(original, batch.getMaterial());
        assertSame(plants, batch.getParent());
        assertEquals(2, plants.getQuantity());
    }

    @Test
    void partialInstanceBindingKeepsOrdinaryTextures() throws InterruptedException {
        InstancedNode plants = new InstancedNode("plants");
        Geometry first = new Geometry("first", new Quad(1, 1));
        Material original = new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
        original.setBoolean("UseInstancing", true);
        first.setMaterial(original);
        plants.attachChild(first);
        plants.attachChild(first.clone(false));
        plants.instance();
        var batch = plants.getInstanceBatch(first);
        try (VirtualTextures vt = new VirtualTextures(assets, 4, 2, false)) {
            vt.bind(first, "ColorMap", pages(), ColorSpace.Linear);
            assertFalse(vt.replaces(first, "ColorMap"));
            vt.warmFallback(1);
            vt.attach(view);
            vt.initialize(manager, view);
            activate(vt);
            assertSame(original, first.getMaterial());
            assertSame(original, batch.getMaterial());
            assertSame(batch, plants.getInstanceBatch(first));
        }
    }

    @Test
    void stagesStayUnderProcessorAndRestoreParentDuringFallback() throws InterruptedException {
        try (VirtualTextures vt = session(false)) {
            List<List<String>> marks = new ArrayList<>();
            DetailedProfiler recording = new DetailedProfiler() {
                @Override
                public void spStep(SpStep step, String... names) {
                    marks.add(List.of(names));
                    super.spStep(step, names);
                }
            };
            recording.appStep(AppStep.BeginFrame);
            recording.appStep(AppStep.RenderMainViewPorts);
            recording.vpStep(VpStep.BeginRender, view, null);
            recording.beginScope("FrameGraph/Passes/PreFrame");
            recording.vpStep(VpStep.PreFrame, view, null);
            vt.setProfiler(recording);
            vt.preFrame(.01f);
            assertFalse(vt.isActive());
            assertEquals(List.of(List.of("VirtualTextures", "PageRequests"),
                    List.of("VirtualTextures", "CollectFeedback"), List.of("VirtualTextures", "SchedulePages"),
                    List.of("VirtualTextures", "UploadPages"), List.of("VirtualTextures", "PublishPageTable"),
                    List.of("VirtualTextures")), marks);
            activate(vt);
            recording.endScope();
            recording.appStep(AppStep.EndFrame);
            String prefix = "RenderMainViewPorts/Main/BeginRender/FrameGraph/Passes/PreFrame/"
                    + "RenderMainViewPorts/Main/PreFrame/VirtualTextures/";
            assertTrue(recording.getStats().containsKey(prefix + "SwitchMaterials"));
            assertTrue(recording.getStats().containsKey(prefix + "UploadPages"));
            marks.clear();
            vt.park();
            vt.resume();
            vt.preFrame(.01f);
            assertTrue(marks.isEmpty());
            vt.setProfiler(recording);
            vt.setProfiler(null);
            vt.preFrame(.01f);
            assertTrue(marks.isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void directAndGraphFeedbackHaveOneTimingEach(boolean compute) throws InterruptedException {
        try (VirtualTextures vt = session(compute); FrameGraph graph = new FrameGraph()) {
            activate(vt);
            profiler.setRenderer(renderer);
            vt.postFrame(null);
            assertEquals(1, renderer.copies);
            assertEquals(0, renderer.queries);
            profiler.appStep(AppStep.BeginFrame);
            vt.setProfiler(profiler);
            vt.postFrame(null);
            assertEquals(2, renderer.copies);
            assertTrue(profiler.getStats().containsKey("BeginFrame/VT/Readback"));
            assertEquals(compute, profiler.getStats().containsKey("BeginFrame/VT/Compact"));
            manager.setAppProfiler(profiler);
            graph.beginFrame();
            vt.appendPostFramePasses(graph, view);
            assertTrue(graph.execute(manager, view));
            profiler.appStep(AppStep.EndFrame);
            assertTrue(renderer.queries > 0);
            assertFalse(renderer.queryOpen);
            assertEquals(3, renderer.copies);
            assertEquals(compute ? 3 : 0, renderer.dispatches);
            var keys = profiler.getStats().keySet();
            assertTrue(keys.contains("BeginFrame/FrameGraph/Passes/VT/Readback"));
            assertEquals(compute, keys.contains("BeginFrame/FrameGraph/Passes/VT/Compact"));
            assertEquals(2, keys.stream().filter(key -> key.endsWith("/Readback")).count());
        }
    }

    @Test
    void failedDirectReadbackRestoresEnclosingScope() throws InterruptedException {
        try (VirtualTextures vt = session(false)) {
            activate(vt);
            profiler.appStep(AppStep.BeginFrame);
            profiler.beginScope("Outer");
            vt.setProfiler(profiler);
            renderer.failCopy = true;
            var failure = assertThrows(IllegalStateException.class, () -> vt.postFrame(null));
            assertEquals("Injected copy failure", failure.getMessage());
            profiler.beginScope("Next");
            profiler.endScope();
            profiler.endScope();
            profiler.appStep(AppStep.EndFrame);
            assertTrue(profiler.getStats().containsKey("BeginFrame/Outer/Next"));
            renderer.failCopy = false;
            vt.setProfiler(null);
            vt.postFrame(null);
            assertEquals(1, renderer.copies);
        }
    }
}
