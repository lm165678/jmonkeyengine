package com.jme3.scene.plugins.sdf;

import com.jme3.app.SimpleApplication;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Spatial;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.mesh.IndexBuffer;
import com.jme3.scene.shape.Box;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Offscreen regression for the rolling SDFGI distance and visibility
 * fields. Run {@code gradlew :jme3-examples:sdfGiClipmap :jme3-examples:sdfGiVulkanClipmap}
 * or start this class with no arguments for OpenGL 4.3 or {@code --vulkan}
 * for Vulkan. Requires compute, SSBOs and an RGBA32F color target. No input,
 * external scene or SDK is needed. A failing comparison exits with an error.
 *
 * <p>Each camera position gets an independent, non-shared full reconstruction.
 * The diagnostic reads the complete volumes, including unobserved edges and
 * the visibility filtering gutters. Card mode checks distance seeds before surface lookup.
 * The default 64-cell run includes shared and independent voxelization.
 * Add {@code -Psdfgi.gpuGridSize=128} to compare the two independent layouts
 * at full resolution. The diagnostic enlarges its readback target for this run.
 * With 128, pass {@code -Psdfgi.halfJumpFlood=true} to test rolling versus
 * rebuilding the accelerated field, or time it with the same profile controls.
 *
 * <p>For a separate GPU timestamp run, pass {@code -Psdfgi.profileScroll=true}
 * to the same Gradle task. Requires GPU timestamps. Measures just one eight-cell
 * distance scroll per frame after warmup. Add {@code -Psdfgi.voxelOcclusion=true}
 * to include one probe interval of visibility, then {@code -Psdfgi.sharedVoxelization=true}
 * to compare the shared layout. Optional {@code sdfgi.model} and {@code sdfgi.assets}
 * load an external J3O with its usual runtime dependencies. Set
 * {@code sdfgi.surfaceCards=false} for mesh attributes. Timings exclude CPU
 * indexing, scene rendering, probe integration, readback and presentation.
 *
 * <pre>{@code
 * // 第一步：在渲染线程建立持久网格，按需选择共享体素。
 * SDFGISettings options = new SDFGISettings();
 * options.setGpuDistanceField(true);
 * options.setVoxelOcclusion(true);
 * options.setSharedVoxelization(true);
 * // 第二步：每次移动先刷新几何快照，再更新两级距离和各级可见性。
 * // 第三步：以同一机位全量重建，逐格比较距离、种子、表面索引和遮挡。
 * // 第四步：读回结束再释放当帧参考资源，保留被测网格进入下一帧。
 * }</pre>
 */
public final class TestSdfGiClipmap extends SimpleApplication {
    private static final int WIDTH = 1600;
    private static final int SIDE = Integer.getInteger("sdfgi.gpuGridSize", 64) == 128 ? 128 : 64;
    private static final int DISTANCE_CELLS = SIDE * SIDE * SIDE;
    private static final int VISIBILITY_SIDE = Integer.getInteger("sdfgi.visibilityGridSize", 64);
    private static final int PITCH = VISIBILITY_SIDE + 2;
    private static final int VISIBILITY_CELLS = PITCH * PITCH * PITCH;
    private static final int LEVELS = 3;
    private static final int TOTAL = 2 * DISTANCE_CELLS + LEVELS * VISIBILITY_CELLS;
    private static final int HEIGHT = Math.max(900, (TOTAL + WIDTH - 1) / WIDTH);
    private static final Vector3f[] ROUTE = {
        // Stationary, then negative and positive unit scrolls across zero.
        new Vector3f(0.25f, 0.25f, 0.25f),
        new Vector3f(0.5f, 0.5f, 0.5f),
        new Vector3f(-0.25f, 0.25f, 0.25f),
        new Vector3f(0.25f, 0.25f, 0.25f),
        new Vector3f(-0.25f, -0.25f, -0.25f),
        new Vector3f(0.25f, 0.25f, 0.25f),
        new Vector3f(4.25f, -0.25f, 0.25f),
        new Vector3f(3.75f, 0.25f, -0.25f),
        // Wrap both 64-cell rings and then leave the entire previous window.
        new Vector3f(8.25f, 1.25f, -1.25f),
        new Vector3f(16.25f, 1.25f, -1.25f),
        new Vector3f(27.75f, 1.25f, -1.25f),
        new Vector3f(28.25f, 1.25f, -1.25f),
        new Vector3f(31.75f, 1.25f, -1.25f),
        new Vector3f(32.25f, 1.25f, -1.25f),
        new Vector3f(56.25f, 1.25f, -1.25f),
        new Vector3f(63.75f, 1.25f, -1.25f),
        new Vector3f(64.25f, 1.25f, -1.25f),
        new Vector3f(-68.25f, 0.25f, 1.25f),
        new Vector3f(0.25f, 0.25f, 0.25f),
        // Move the mesh at a fixed camera, then restore its original transform.
        new Vector3f(0.25f, 0.25f, 0.25f),
        new Vector3f(0.25f, 0.25f, 0.25f)
    };

    private final ByteBuffer pixels = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 16);
    private final FrameBuffer target = new FrameBuffer(WIDTH, HEIGHT, 1);
    private final SdfGiGrid grid = new SdfGiGrid(LEVELS, 1f);
    private GlobalDistanceField fields;
    private Geometry fixture;
    private Geometry quad;
    private SdfGiVoxels live;
    private Material copyOwners;
    private final BufferObject[] ownerCopies = new BufferObject[4];
    private int variant;
    private int step;
    private int failures;
    private int[] queries;
    private Spatial profileScene;
    private java.util.List<Spatial> profileMeshes;
    private final Vector4f profileGrid = new Vector4f();
    private final boolean profile = Boolean.getBoolean("sdfgi.profileScroll");
    private final boolean includeVisibility = Boolean.getBoolean("sdfgi.voxelOcclusion");

    public static void main(String[] args) {
        TestSdfGiClipmap app = new TestSdfGiClipmap();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(Arrays.asList(args).contains("--vulkan")
                ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setResolution(WIDTH, HEIGHT);
        settings.setSamples(0);
        settings.setFullscreen(false);
        settings.setVSync(false);
        settings.setFrameRate(-1);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setPauseOnLostFocus(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        viewPort.setRenderPath(RenderPath.Forward);
        fields = new GlobalDistanceField(64, LEVELS, 0.5f, true);
        if (profile) {
            initProfile();
            return;
        }
        fixture = obstacles();
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA32F));
        quad = new Geometry("Full-volume difference", new Quad(1, 1));
        quad.setMaterial(new Material(assetManager, "MatDefs/SdfGi/CompareClipmap.j3md"));
        quad.updateGeometricState();
    }

    private void initProfile() {
        String model = System.getProperty("sdfgi.model");
        if (model == null) {
            profileScene = obstacles();
        } else {
            Path assets = Path.of(System.getProperty("sdfgi.assets", "assets"));
            assetManager.registerLocator(assets.toString(), FileLocator.class);
            BinaryImporter importer = BinaryImporter.getInstance();
            importer.setAssetManager(assetManager);
            try {
                profileScene = (Spatial) importer.load(assets.resolve(model).toFile());
            } catch (IOException failure) {
                throw new IllegalStateException("Cannot load " + model, failure);
            }
            profileScene.updateGeometricState();
        }
        SDFGISettings options = new SDFGISettings();
        options.setGpuDistanceField(true);
        options.setGpuGridSize(SIDE);
        options.setHalfJumpFlood(Boolean.getBoolean("sdfgi.halfJumpFlood"));
        options.setVisibilityGridSize(VISIBILITY_SIDE);
        options.setHalfVisibility(Boolean.getBoolean("sdfgi.halfVisibility"));
        options.setPropagationCells(Integer.getInteger("sdfgi.propagationCells", 6));
        options.setProbeCascades(1);
        options.setSurfaceCards(Boolean.parseBoolean(System.getProperty("sdfgi.surfaceCards", "true")));
        options.setVoxelOcclusion(includeVisibility);
        if (Boolean.getBoolean("sdfgi.sharedVoxelization")) {
            options.setSharedVoxelization(true);
        }
        live = new SdfGiVoxels(assetManager, renderManager, options, !options.isSurfaceCards());
        if (live.attributes) {
            // The profile scene is static. Keep index construction outside the timed scroll.
            float cell = Math.max(options.getBaseProbeSpacing(), fields.getCellSize(1));
            try (SurfaceSceneIndex index = new SurfaceSceneIndex(profileScene, 16 * cell, null)) {
                profileMeshes = java.util.List.copyOf(index.query(Vector3f.ZERO, 72 * cell));
            }
        }
        queries = renderer.generateProfilingTasks(400);
    }

    private void profileScroll() {
        int sample = step++ - 100;
        if (sample >= queries.length) {
            if (live == null || !renderer.isTaskResultAvailable(queries[queries.length - 1])) {
                return;
            }
            long[] times = new long[queries.length];
            for (int i = 0; i < queries.length; i++) {
                times[i] = renderer.getProfilingTime(queries[i]);
            }
            Arrays.sort(times);
            System.out.printf(java.util.Locale.ROOT,
                    "SDFGI_SCROLL_GPU triangles=%d visibility=%b samples=%d medianMs=%.5f p99Ms=%.5f%n",
                    profileScene.getTriangleCount(), includeVisibility, times.length,
                    times[times.length / 2] / 1e6, times[times.length * 99 / 100] / 1e6);
            live.close();
            live = null;
            fields.close();
            stop();
            return;
        }
        // 第一步：在 0.5 单位的距离网格边界两侧往返，每次只新增 8 个切片。
        Vector3f eye = new Vector3f((step & 1) == 0 ? 3.75f : 4.25f, 2.25f, 0.25f);
        fields.index(profileScene, eye, null);
        if (!live.prepare(fields, eye, profileMeshes, null)) {
            throw new AssertionError("Missing GPU input: " + live.reason);
        }
        grid.move(eye);
        // 第二步：保持同一份网格快照，单独记录第一级距离和可选的遮挡调度。
        if (sample >= 0) {
            renderer.startProfiling(queries[sample]);
        }
        live.distance(0, fields.getCellSize(0), eye, profileGrid);
        if (includeVisibility) {
            live.updateVisibility(new Vector3f[]{grid.origins[0]}, 1f);
        }
        if (sample >= 0) {
            renderer.stopProfiling();
        }
    }

    // Keep a single mesh so that triangle IDs are comparable across independently
    // created snapshots. Include sloped, intersecting and grid-aligned thin walls
    // and a partial final workgroup. Binary fractions avoid input rounding noise.
    private static Geometry obstacles() {
        FloatBuffer vertices = BufferUtils.createFloatBuffer(44 * 12 * 9);
        addBox(vertices, 96f, 0.125f, 40f, 0f, -2.125f, 0f, 0f);
        addBox(vertices, 96f, 4f, 0.125f, 0f, 1f, 4.125f, 0f);
        addBox(vertices, 96f, 1.25f, 0.0625f, 0f, 0f, -2f, 0f);
        for (int i = -20; i <= 20; i++) {
            addBox(vertices, 0.125f, 3f, 4f, i * 4f + 0.125f, 0.5f, 0f, (i % 3) * 0.25f);
        }
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, vertices.flip());
        mesh.updateBound();
        Geometry geometry = new Geometry("Thin walls", mesh);
        geometry.updateGeometricState();
        SdfGenerator.bake(geometry, new SdfSettings(8, 8, 8, 0.01f, SdfSettings.SignMode.UNSIGNED), null)
                .attachTo(geometry);
        return geometry;
    }

    private static void addBox(FloatBuffer destination, float x, float y, float z,
            float cx, float cy, float cz, float shear) {
        Box box = new Box(x, y, z);
        FloatBuffer positions = box.getFloatBuffer(VertexBuffer.Type.Position);
        IndexBuffer indices = box.getIndicesAsList();
        for (int i = 0; i < indices.size(); i++) {
            int offset = 3 * indices.get(i);
            float depth = positions.get(offset + 2);
            destination.put(cx + positions.get(offset) + shear * depth);
            destination.put(cy + positions.get(offset + 1));
            destination.put(cz + depth);
        }
    }

    private SdfGiVoxels create(boolean shared) {
        SDFGISettings options = new SDFGISettings();
        options.setGpuDistanceField(true);
        options.setGpuGridSize(SIDE);
        options.setHalfJumpFlood(Boolean.getBoolean("sdfgi.halfJumpFlood"));
        options.setVisibilityGridSize(VISIBILITY_SIDE);
        options.setHalfVisibility(Boolean.getBoolean("sdfgi.halfVisibility"));
        options.setPropagationCells(Integer.getInteger("sdfgi.propagationCells", 6));
        options.setSurfaceCards((variant & 2) == 0);
        options.setVoxelOcclusion(true);
        options.setSharedVoxelization(shared);
        return new SdfGiVoxels(assetManager, renderManager, options, !options.isSurfaceCards());
    }

    private void update(SdfGiVoxels source, Vector3f eye, String prefix) {
        if (!source.prepare(fields, eye, java.util.List.of(fixture), null)) {
            throw new AssertionError("Missing GPU input: " + source.reason);
        }
        Material material = quad.getMaterial();
        for (int level = 0; level < 2; level++) {
            material.setTexture(prefix + "Field" + level,
                    source.distance(level, fields.getCellSize(level), eye, new Vector4f()));
            BufferObject seeds = source.seeds(level);
            if (source.seedOwners(level) != null) {
                // The comparison fragment shader reads storage buffers.
                // Keep this diagnostic copy out of the rendering path.
                int slot = level + (source == live ? 0 : 2);
                if (ownerCopies[slot] == null) {
                    ownerCopies[slot] = new BufferObject();
                    ownerCopies[slot].initializeEmpty(2 * DISTANCE_CELLS * Integer.BYTES);
                }
                if (copyOwners == null) {
                    copyOwners = new Material(assetManager, "MatDefs/SdfGi/CopyOwners.j3md");
                }
                seeds = ownerCopies[slot];
                copyOwners.setParam("Owners", VarType.Image3D, source.seedOwners(level));
                copyOwners.setShaderStorageBufferObject("SeedCopy", seeds);
                copyOwners.dispatchCompute(renderManager, SIDE / 4, SIDE / 4, SIDE / 2);
                renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER);
            }
            material.setShaderStorageBufferObject(prefix + "Seeds" + level, seeds);
        }
        source.updateVisibility(grid.origins, 1f);
        material.setTexture(prefix + "Atlas", source.atlas());
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (profile) {
            profileScroll();
            return;
        }
        if (variant == 4) {
            return;
        }
        boolean shared = (variant & 1) != 0;
        if (step == 0) {
            live = create(shared);
            grid.reset();
            quad.getMaterial().setBoolean("StoreSurface", (variant & 2) != 0);
        }
        Vector3f eye = ROUTE[step];
        if (step >= ROUTE.length - 2) {
            fixture.setLocalTranslation(step == ROUTE.length - 2 ? 0.375f : 0f, 0f, 0f);
            fixture.updateGeometricState();
        }
        fields.index(fixture, eye, null);
        grid.move(eye);
        try (SdfGiVoxels reference = create(false)) {
            update(live, eye, "Live");
            update(reference, eye, "Full");
            if (reference.rasterCells != 2 * DISTANCE_CELLS) {
                throw new AssertionError("Missing full reconstruction");
            }
            int overlap = SIDE - 8;
            if ((step == 1 && live.rasterCells != 0)
                    || ((step == 2 || step == 3) && live.rasterCells != 2 * 8 * SIDE * SIDE)
                    || ((step == 4 || step == 5) && live.rasterCells != 2 * (DISTANCE_CELLS - overlap * overlap * overlap))
                    || (step == 9 && live.rasterCells != (16 + 8) * SIDE * SIDE)
                    || (step >= ROUTE.length - 2 && live.rasterCells != 2 * DISTANCE_CELLS)) {
                throw new AssertionError("Unexpected distance update at step " + step + ": " + live.rasterCells);
            }
            compare(manager);
        }
        step++;
        if (step == ROUTE.length) {
            live.close();
            live = null;
            System.out.println("SDFGI_CLIPMAP_CASE cards=" + ((variant & 2) == 0)
                    + " shared=" + shared + " frames=" + step + " totalFailures=" + failures);
            step = 0;
            variant += SIDE == 128 ? 2 : 1;
        }
        if (variant == 4) {
            for (BufferObject copy : ownerCopies) {
                if (copy != null) {
                    if (copy.getId() < 0) {
                        renderer.deleteBuffer(copy);
                    }
                    copy.dispose();
                }
            }
            fields.close();
            renderer.deleteFrameBuffer(target);
            if (failures != 0) {
                throw new AssertionError("SDFGI clipmap: " + failures + " differing frames");
            }
            System.out.println("SDFGI_CLIPMAP_PASS frames=" + ((SIDE == 128 ? 2 : 4) * ROUTE.length)
                    + " distanceCellsPerFrame=" + 2 * DISTANCE_CELLS
                    + " visibilityCellsPerFrame=" + LEVELS * VISIBILITY_CELLS);
            stop();
        }
    }

    private void compare(RenderManager manager) {
        FrameBuffer previous = renderer.getCurrentFrameBuffer();
        try {
            renderer.setFrameBuffer(target);
            renderer.setViewPort(0, 0, WIDTH, HEIGHT);
            renderer.clearBuffers(true, false, false);
            quad.getMaterial().render(quad, null, manager);
            renderer.readFrameBufferWithFormat(target, pixels.clear(), Image.Format.RGBA32F);
        } finally {
            renderer.setFrameBuffer(previous);
        }
        // RGB contains exact comparison errors. Alpha tags the output domain
        // and checks that every cascade actually exercised occupied cells.
        int[] counts = new int[6];
        float[] maxima = new float[6];
        int[] occupied = new int[2 + LEVELS];
        String[] first = new String[6];
        for (int i = 0; i < TOTAL; i++) {
            int offset = i * 16;
            int visible = i - 2 * DISTANCE_CELLS;
            int level = visible < 0 ? i / DISTANCE_CELLS : 2 + visible / VISIBILITY_CELLS;
            float flag = pixels.getFloat(offset + 12) - (visible < 0 ? 1f : 3f);
            if (flag != 0f && flag != 1f) {
                throw new AssertionError("Invalid or missing comparison pixel " + i);
            }
            occupied[level] += (int) flag;
            for (int c = 0; c < 3; c++) {
                float difference = pixels.getFloat(offset + c * 4);
                if (difference != 0f) {
                    int channel = visible < 0 ? c : 3 + c;
                    if (first[channel] == null) {
                        int size = visible < 0 ? SIDE : PITCH;
                        int address = visible < 0 ? i : visible;
                        first[channel] = (visible < 0 ? level : level - 2) + "/"
                                + address % size + "/" + (address / size) % size + "/" + (address / size / size) % size;
                    }
                    counts[channel]++;
                    maxima[channel] = Math.max(maxima[channel], difference);
                }
            }
        }
        if (Arrays.stream(counts).sum() != 0 || Arrays.stream(occupied).min().orElse(0) == 0) {
            failures++;
            System.err.println("SDFGI_CLIPMAP_DIFF variant=" + variant + " step=" + step + " eye=" + ROUTE[step]
                    + " firstLevelXYZ=" + Arrays.toString(first) + " occupied=" + Arrays.toString(occupied)
                    + " [distance,owners,seeds,lo,hi,faces] counts=" + Arrays.toString(counts)
                    + " maxima=" + Arrays.toString(maxima));
        }
    }

    @Override
    public void handleError(String message, Throwable failure) {
        failure.printStackTrace();
        System.exit(1);
    }
}
